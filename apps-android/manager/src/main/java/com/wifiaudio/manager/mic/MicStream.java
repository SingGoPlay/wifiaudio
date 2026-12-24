package com.wifiaudio.manager.mic;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.Arrays;

import de.robv.android.xposed.XposedBridge;

/**
 * 单个 AudioRecord 实例对应的网络麦克风流。
 *
 * 连接发射端本机拉流端口 127.0.0.1:47804，按请求的采样率/声道持续读取 PCM16。
 * 有独立读线程把数据放进有界队列；AudioRecord.read 被 hook 后从队列取数据。
 */
final class MicStream {

    static final int LOCAL_PORT = 47804;
    private static final int MAX_READ = 16384;
    private static final int MAX_QUEUE_BYTES = 64 * 1024;

    private final Object lock = new Object();
    private final ArrayDeque<byte[]> queue = new ArrayDeque<byte[]>();
    private int headOffset = 0;
    private int queuedBytes = 0;

    private final int rate;
    private final int channels;
    private final int frameBytes;
    private final byte[] scratch = new byte[MAX_READ];

    private Socket socket;
    private InputStream in;
    private Thread readerThread;

    private volatile boolean alive = false;
    private volatile boolean networkSession = false;
    private volatile boolean originalOk = false;
    private volatile boolean closed = false;
    private volatile boolean stopped = false;

    private Object record;
    private java.lang.reflect.Method startMethod;
    private Object[] startArgs;

    MicStream(int rate, int channels) {
        this.rate = rate > 0 ? rate : 48000;
        this.channels = channels > 0 ? channels : 1;
        this.frameBytes = this.channels * 2;
    }

    int frameBytes() {
        return frameBytes;
    }

    boolean isNetworkSession() {
        return networkSession;
    }

    boolean isAlive() {
        return alive;
    }

    void setStartFallback(Object record, java.lang.reflect.Method method, Object[] args) {
        this.record = record;
        this.startMethod = method;
        try {
            this.startArgs = args == null ? null : Arrays.copyOf(args, args.length);
        } catch (Throwable t) {
            this.startArgs = args;
        }
        // 判断是否无参版本：若是有参 startRecording(MediaSyncEvent)，记录一下参数类型不变即可
        if (this.startArgs != null && this.startArgs.length == 0) {
            this.startArgs = new Object[0];
        }
    }

    /** 连接发射端本地拉流服务并完成握手；成功返回 true */
    boolean startNetwork() {
        Socket s = null;
        try {
            s = new Socket();
            s.connect(new InetSocketAddress("127.0.0.1", LOCAL_PORT), 500);
            s.setTcpNoDelay(true);
            s.setSoTimeout(1500);
            OutputStream out = s.getOutputStream();
            ByteBuffer req = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
            req.put((byte) 'W');
            req.put((byte) 'F');
            req.put((byte) 'M');
            req.put((byte) 'C');
            req.putInt(rate);
            req.put((byte) channels);
            req.put((byte) 2);
            req.put((byte) 0);
            req.put((byte) 0);
            out.write(req.array());
            out.flush();

            InputStream is = s.getInputStream();
            byte[] head = new byte[4];
            if (!readFully(is, head, 0, 4)) {
                closeQuietly(s);
                return false;
            }
            if (head[0] != 'W' || head[1] != 'F' || head[2] != 'A' || head[3] != 'U') {
                // NOAU：发射端上行不在线，回退硬件麦克风
                closeQuietly(s);
                return false;
            }
            byte[] rest = new byte[12];
            if (!readFully(is, rest, 0, 12)) {
                closeQuietly(s);
                return false;
            }
            s.setSoTimeout(0);
            synchronized (lock) {
                if (closed) {
                    closeQuietly(s);
                    return false;
                }
                this.socket = s;
                this.in = is;
                this.headOffset = 0;
                this.queuedBytes = 0;
                this.queue.clear();
                this.alive = true;
                this.stopped = false;
                this.networkSession = true;
            }
            final Socket fs = s;
            final InputStream fis = is;
            readerThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    readerLoop(fs, fis);
                }
            }, "wifiaudio-mic-reader");
            readerThread.setDaemon(true);
            readerThread.start();
            return true;
        } catch (Throwable t) {
            closeQuietly(s);
            return false;
        }
    }

    private void readerLoop(Socket s, InputStream is) {
        byte[] buf = new byte[4096];
        try {
            while (true) {
                int n = is.read(buf);
                if (n < 0) break;
                if (n == 0) continue;
                byte[] copy = new byte[n];
                System.arraycopy(buf, 0, copy, 0, n);
                synchronized (lock) {
                    queue.addLast(copy);
                    queuedBytes += n;
                    while (queuedBytes > MAX_QUEUE_BYTES && !queue.isEmpty()) {
                        byte[] head = queue.peekFirst();
                        if (head == null) break;
                        int avail = head.length - headOffset;
                        if (queuedBytes - avail >= MAX_QUEUE_BYTES) {
                            queue.pollFirst();
                            queuedBytes -= avail;
                            headOffset = 0;
                        } else {
                            break;
                        }
                    }
                    lock.notifyAll();
                }
            }
        } catch (Throwable ignored) {
        }
        synchronized (lock) {
            alive = false;
            lock.notifyAll();
        }
        closeQuietly(s);
    }

    /** App 调用 AudioRecord.stop()：停止网络会话 */
    void stopNetwork() {
        Socket s;
        synchronized (lock) {
            stopped = true;
            networkSession = false;
            alive = false;
            s = socket;
            socket = null;
            in = null;
            lock.notifyAll();
        }
        closeQuietly(s);
    }

    /** App 调用 AudioRecord.release() */
    void close() {
        synchronized (lock) {
            closed = true;
            stopped = true;
            networkSession = false;
            alive = false;
            lock.notifyAll();
        }
        Socket s;
        synchronized (lock) {
            s = socket;
            socket = null;
        }
        closeQuietly(s);
    }

    /** 网络流断了：切回系统硬件麦克风（调用一次原 startRecording） */
    boolean switchToOriginal() {
        java.lang.reflect.Method m;
        Object[] a;
        Object rec;
        Socket s;
        synchronized (lock) {
            if (closed || stopped) return false;
            if (!networkSession && originalOk) return true;
            networkSession = false;
            alive = false;
            s = socket;
            socket = null;
            in = null;
            rec = record;
            m = startMethod;
            a = startArgs;
        }
        closeQuietly(s);
        if (rec == null || m == null) return false;
        try {
            XposedBridge.invokeOriginalMethod(m, rec, a == null ? new Object[0] : a);
            originalOk = true;
            return true;
        } catch (Throwable t) {
            XposedBridge.log("[WiFiAudioMic] 切回硬件麦克风失败: " + t);
            return false;
        }
    }

    /** 读取原始字节；返回读到的字节数（≥0），-1 表示流已断开 */
    int readBytes(byte[] dst, int off, int size, boolean blocking) {
        synchronized (lock) {
            if (closed || stopped) return -1;
            int max = Math.min(size, scratch.length);
            max -= max % frameBytes;
            if (max <= 0) return 0;
            if (!blocking) {
                if (queuedBytes < frameBytes) return alive ? 0 : -1;
            } else {
                while (queuedBytes < max && alive && !closed && !stopped) {
                    try {
                        lock.wait(20);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                if (queuedBytes < frameBytes) {
                    if (!alive) return -1;
                    return 0;
                }
            }
            int want = Math.min(max, queuedBytes);
            want -= want % frameBytes;
            int written = 0;
            while (written < want) {
                byte[] head = queue.peekFirst();
                if (head == null) break;
                int avail = head.length - headOffset;
                int take = Math.min(want - written, avail);
                System.arraycopy(head, headOffset, dst, off + written, take);
                written += take;
                if (take == avail) {
                    queue.pollFirst();
                    headOffset = 0;
                } else {
                    headOffset += take;
                }
            }
            queuedBytes -= written;
            return written;
        }
    }

    int readShorts(short[] dst, int off, int size, boolean blocking) {
        int maxBytes = Math.min(size * 2, scratch.length);
        maxBytes -= maxBytes % frameBytes;
        if (maxBytes <= 0) return 0;
        int n = readBytes(scratch, 0, maxBytes, blocking);
        if (n < 0) return -1;
        n -= n % 2;
        int count = n / 2;
        for (int i = 0; i < count; i++) {
            dst[off + i] = (short) ((scratch[i * 2] & 0xFF) | (scratch[i * 2 + 1] << 8));
        }
        return count;
    }

    int readBuffer(ByteBuffer dst, int size, boolean blocking) {
        int maxBytes = Math.min(size, scratch.length);
        maxBytes -= maxBytes % frameBytes;
        if (maxBytes <= 0) return 0;
        int n = readBytes(scratch, 0, maxBytes, blocking);
        if (n < 0) return -1;
        if (dst.remaining() < n) n = dst.remaining();
        dst.put(scratch, 0, n);
        return n;
    }

    int readFloats(float[] dst, int off, int size, boolean blocking) {
        int maxBytes = Math.min(size * 2, scratch.length);
        maxBytes -= maxBytes % frameBytes;
        if (maxBytes <= 0) return 0;
        int n = readBytes(scratch, 0, maxBytes, blocking);
        if (n < 0) return -1;
        n -= n % 2;
        int count = n / 2;
        for (int i = 0; i < count; i++) {
            short v = (short) ((scratch[i * 2] & 0xFF) | (scratch[i * 2 + 1] << 8));
            dst[off + i] = v / 32768f;
        }
        return count;
    }

    private static boolean readFully(InputStream in, byte[] buf, int off, int len) throws IOException {
        int n = 0;
        while (n < len) {
            int r = in.read(buf, off + n, len - n);
            if (r < 0) return false;
            n += r;
        }
        return true;
    }

    private static void closeQuietly(Socket s) {
        try {
            if (s != null) s.close();
        } catch (Throwable ignored) {
        }
    }
}
