package com.wifiaudio;

import com.wifiaudio.Mixer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import org.json.JSONException;

/* loaded from: classes.dex */
public final class StreamServer implements Mixer.Sink {
    private static final int MAX_QUEUE_FRAMES = 12;
    /** v4.21 音乐模式（稳定优先）：每客户端发送队列 256 帧 ≈ 2.7s @48k/512 */
    private static final int STABLE_QUEUE_FRAMES = 256;
    private static final int STABLE_SEND_BUF_BYTES = 512 * 1024;
    private static final int BATCH_MAX_FRAMES = 32;
    private final int queueFrames;
    private final boolean stable;
    private Thread acceptThread;
    private final int channels;
    private final int mode;
    private final int port;
    private final int sampleRate;
    private ServerSocket serverSocket;
    private final boolean useUdp;
    private volatile boolean running = false;
    private final List<Client> clients = new CopyOnWriteArrayList();

    private static final class Client {
        final OutputStream out;
        final ArrayBlockingQueue<byte[]> queue;
        final Socket socket;
        volatile Thread thread;

        Client(Socket socket, OutputStream outputStream, int i) {
            this.socket = socket;
            this.out = outputStream;
            this.queue = new ArrayBlockingQueue<>(i);
        }
    }

    public StreamServer(int i, int i2, int i3, int i4, boolean z) {
        this.port = i;
        this.sampleRate = i2;
        this.channels = i3;
        this.mode = i4;
        this.useUdp = z;
        this.stable = i4 == 2;                       // 2 = 音乐模式（稳定优先）
        this.queueFrames = this.stable ? STABLE_QUEUE_FRAMES : MAX_QUEUE_FRAMES;
    }

    public void start() throws IOException {
        this.serverSocket = new ServerSocket(this.port);
        this.running = true;
        Thread thread = new Thread(new Runnable() { // from class: com.wifiaudio.StreamServer.1
            @Override // java.lang.Runnable
            public void run() {
                try {
                    StreamServer.this.acceptLoop();
                } catch (Exception ignored) {
                }
            }
        }, "tcp-accept");
        this.acceptThread = thread;
        thread.start();
        Util.log("Tcp", "TCP stream server listening on port " + this.port + " (PCM16)");
    }

    /* JADX INFO: Access modifiers changed from: private */
    public void acceptLoop() throws JSONException, IOException {
        while (this.running) {
            try {
                Socket socketAccept = this.serverSocket.accept();
                if (this.stable) {
                    // 音乐模式：延迟无所谓 → 允许 Nagle 合包 + 加大内核发送缓冲，减少发送侧卡顿
                    try {
                        socketAccept.setTcpNoDelay(false);
                        socketAccept.setSendBufferSize(STABLE_SEND_BUF_BYTES);
                    } catch (Throwable ignored) {
                    }
                } else {
                    socketAccept.setTcpNoDelay(true);
                }
                socketAccept.setSoTimeout(15000);
                final Client client = new Client(socketAccept, socketAccept.getOutputStream(), this.queueFrames);
                int iSenderLatencyMs = Status.senderLatencyMs();
                byte[] bArr = {87, 70, 65, 85, 1, 0, 0, 0, 0, 0, (byte) this.channels, 16, (byte) this.mode, this.useUdp ? (byte) 1 : (byte) 0, (byte) (iSenderLatencyMs & 255), (byte) ((iSenderLatencyMs >> 8) & 255)};
                putIntLE(bArr, 6, this.sampleRate);
                client.out.write(bArr);
                client.out.flush();
                this.clients.add(client);
                Status.setTcpClients(this.clients.size());
                updateClientsList();
                Thread thread = new Thread(new Runnable() { // from class: com.wifiaudio.StreamServer.2
                    @Override // java.lang.Runnable
                    public void run() {
                        try {
                            StreamServer.this.sendLoop(client);
                        } catch (Exception ignored) {
                        }
                    }
                }, "tcp-client");
                client.thread = thread;
                thread.start();
                Util.log("Tcp", "client connected, total=" + this.clients.size());
                Status.save();
            } catch (IOException e) {
                if (this.running) {
                    Util.log("Tcp", "accept error: " + Util.causeMsg(e));
                }
            }
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public void sendLoop(Client client) throws JSONException, IOException {
        while (this.running) {
            try {
                byte[] bArr = client.queue.take();
                if (this.stable) {
                    // 音乐模式：合批写 —— 队列里已有的帧拼成一次 write（最多 32 帧），
                    // 少 write 次数、少 TCP 小包，发送侧更不容易被拖慢
                    java.util.ArrayList<byte[]> arrayList = new java.util.ArrayList<>(BATCH_MAX_FRAMES);
                    arrayList.add(bArr);
                    client.queue.drainTo(arrayList, BATCH_MAX_FRAMES - 1);
                    int iTotal = 0;
                    for (byte[] bArr2 : arrayList) {
                        iTotal += bArr2.length;
                    }
                    byte[] bArr3 = new byte[iTotal];
                    int iOff = 0;
                    for (byte[] bArr4 : arrayList) {
                        System.arraycopy(bArr4, 0, bArr3, iOff, bArr4.length);
                        iOff += bArr4.length;
                    }
                    client.out.write(bArr3);
                    client.out.flush();
                    Status.bytesSent += iTotal;
                } else {
                    client.out.write(bArr);
                    client.out.flush();
                    Status.bytesSent += bArr.length;
                }
            } catch (IOException | InterruptedException unused) {
            } catch (Throwable th) {
                removeClient(client);
                throw th;
            }
        }
        removeClient(client);
    }

    private void removeClient(Client client) throws JSONException, IOException {
        this.clients.remove(client);
        try {
            client.socket.close();
        } catch (IOException unused) {
        }
        Status.setTcpClients(this.clients.size());
        updateClientsList();
        Util.log("Tcp", "client disconnected, total=" + this.clients.size());
        Status.save();
    }

    private void updateClientsList() {
        StringBuilder sb = new StringBuilder();
        for (Client client : this.clients) {
            if (sb.length() > 0) {
                sb.append(",");
            }
            InetSocketAddress inetSocketAddress = (InetSocketAddress) client.socket.getRemoteSocketAddress();
            if (inetSocketAddress != null && inetSocketAddress.getAddress() != null) {
                sb.append(inetSocketAddress.getAddress().getHostAddress());
            }
        }
        Status.clientsList = sb.toString();
    }

    @Override // com.wifiaudio.Mixer.Sink
    public void onPcm(byte[] bArr, int i) {
        if (this.running) {
            int i2 = i * 2 * this.channels;
            byte[] bArr2 = new byte[i2];
            System.arraycopy(bArr, 0, bArr2, 0, i2);
            pushToAll(bArr2);
        }
    }

    private void pushToAll(byte[] bArr) {
        int i = 0;
        for (Client client : this.clients) {
            if (!client.queue.offer(bArr)) {
                client.queue.poll();
                client.queue.offer(bArr);
            }
            int size = client.queue.size();
            if (size > i) {
                i = size;
            }
        }
        Status.tcpQueueFrames = i;
    }

    public void stop() throws IOException {
        this.running = false;
        try {
            ServerSocket serverSocket = this.serverSocket;
            if (serverSocket != null) {
                serverSocket.close();
            }
        } catch (IOException unused) {
        }
        for (Client client : this.clients) {
            try {
                client.socket.close();
            } catch (IOException unused2) {
            }
            if (client.thread != null) {
                client.thread.interrupt();
            }
        }
        this.clients.clear();
        Thread thread = this.acceptThread;
        if (thread != null) {
            thread.interrupt();
            this.acceptThread = null;
        }
        Status.setTcpClients(0);
    }

    private static void putIntLE(byte[] bArr, int i, int i2) {
        bArr[i] = (byte) (i2 & 255);
        bArr[i + 1] = (byte) ((i2 >> 8) & 255);
        bArr[i + 2] = (byte) ((i2 >> 16) & 255);
        bArr[i + 3] = (byte) ((i2 >> 24) & 255);
    }
}
