package com.wifiaudio;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 虚拟麦克风服务（发射端）：把接收端发回的网络麦克风 PCM 提供给发射端 App。
 *
 * 上行端口 = tcp_port + 3（默认 47803）：
 *   接收端连接后发 16 字节 WFAU 格式头（rate、channels、bits=16），之后是连续的 PCM16 采样（单声道或立体声）。
 * 本地拉流端口 = 127.0.0.1:47804：
 *   Zygisk/LSPosed 模块在 App 进程里连接本端口，发送 12 字节请求 "WFMC" + rate(LE u32) + channels(u8) + bytes=2 + 2 字节保留；
 *   上行在线时回 16 字节 WFAU 头并按请求的采样率/声道实时输出 PCM16；上行不在线时回 "NOAU" 并立即断开。
 */
public final class MicServer {

    /** 上行端口相对 tcp_port 的偏移 */
    public static final int UPLINK_PORT_OFFSET = 3;
    /** 本机 App 拉流端口（仅 127.0.0.1） */
    public static final int LOCAL_PORT = 47804;
    private static final int RING_SECONDS = 2;

    private final int uplinkPort;
    private volatile boolean running = false;
    private ServerSocket uplinkSrv;
    private ServerSocket localSrv;

    // 环形缓冲：单声道 16bit 采样，采样率 srcRate
    private final Object ringLock = new Object();
    private short[] ring = new short[48000 * RING_SECONDS];
    private int ringMask = ring.length - 1;
    private long ringWritten = 0;
    private int srcRate = 48000;

    private volatile long lastRxAt = 0;
    private volatile boolean uplinkOnline = false;
    private volatile String uplinkClient = "";
    private final List<Socket> localClients = Collections.synchronizedList(new ArrayList<Socket>());

    public MicServer(int uplinkPort) {
        this.uplinkPort = uplinkPort;
    }

    public void start() {
        running = true;
        try {
            uplinkSrv = new ServerSocket();
            uplinkSrv.setReuseAddress(true);
            uplinkSrv.bind(new InetSocketAddress("0.0.0.0", uplinkPort));
        } catch (Throwable t) {
            Util.log("Mic", "上行端口 " + uplinkPort + " 监听失败: " + Util.causeMsg(t));
            uplinkSrv = null;
        }
        try {
            localSrv = new ServerSocket();
            localSrv.setReuseAddress(true);
            localSrv.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), LOCAL_PORT));
        } catch (Throwable t) {
            Util.log("Mic", "本地端口 " + LOCAL_PORT + " 监听失败: " + Util.causeMsg(t));
            localSrv = null;
        }
        if (uplinkSrv != null) startThread("mic-uplink-accept", new Runnable() {
            @Override
            public void run() { uplinkAcceptLoop(); }
        });
        if (localSrv != null) startThread("mic-local-accept", new Runnable() {
            @Override
            public void run() { localAcceptLoop(); }
        });
        startThread("mic-watchdog", new Runnable() {
            @Override
            public void run() { watchdogLoop(); }
        });
        Util.log("Mic", "虚拟麦克风服务已启动 (uplink=" + uplinkPort + " local=" + LOCAL_PORT + ")");
    }

    public void stop() {
        running = false;
        closeQuietly(uplinkSrv);
        closeQuietly(localSrv);
        uplinkOnline = false;
        closeAllLocalClients();
        Status.micUplink = false;
        Status.micClients = 0;
    }

    private static void startThread(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }

    // ================= 上行接收（接收端 → 发射端） =================

    private void uplinkAcceptLoop() {
        while (running) {
            try {
                final Socket s = uplinkSrv.accept();
                s.setTcpNoDelay(true);
                startThread("mic-uplink", new Runnable() {
                    @Override
                    public void run() { uplinkReadLoop(s); }
                });
            } catch (Throwable t) {
                if (running) {
                    try { Thread.sleep(300); } catch (InterruptedException ignored) { }
                }
            }
        }
    }

    private void uplinkReadLoop(Socket s) {
        String who = String.valueOf(s.getRemoteSocketAddress());
        try {
            InputStream in = s.getInputStream();
            byte[] header = new byte[16];
            if (!readFully(in, header, 0, 16)) {
                Util.log("Mic", "上行连接未收到格式头: " + who);
                return;
            }
            if (header[0] != 'W' || header[1] != 'F' || header[2] != 'A' || header[3] != 'U') {
                Util.log("Mic", "上行连接格式头不正确: " + who);
                return;
            }
            int rate = (int) leInt(header, 6);
            int channels = header[10] & 0xFF;
            if (rate < 8000 || rate > 192000) rate = 48000;
            if (channels <= 0 || channels > 2) channels = 1;
            resetRing(rate);
            uplinkClient = who;
            lastRxAt = System.currentTimeMillis();
            uplinkOnline = true;
            Status.micUplink = true;
            Util.log("Mic", "上行已连接: " + who + " " + rate + "Hz/" + channels + "ch，本地拉流端口 " + LOCAL_PORT);

            byte[] buf = new byte[8192];
            byte[] carry = new byte[4];
            int carryLen = 0;
            short[] mono = new short[4096];
            while (running) {
                int n = in.read(buf);
                if (n < 0) break;
                if (n == 0) continue;
                lastRxAt = System.currentTimeMillis();
                int frameBytes = channels * 2;
                int total = carryLen + n;
                byte[] data;
                if (carryLen > 0) {
                    data = new byte[total];
                    System.arraycopy(carry, 0, data, 0, carryLen);
                    System.arraycopy(buf, 0, data, carryLen, n);
                } else {
                    data = buf;
                }
                int frames = total / frameBytes;
                int monoIdx = 0;
                for (int i = 0; i < frames; i++) {
                    int base = i * frameBytes;
                    int v;
                    if (channels == 2) {
                        int l = (short) ((data[base] & 0xFF) | (data[base + 1] << 8));
                        int r = (short) ((data[base + 2] & 0xFF) | (data[base + 3] << 8));
                        v = (l + r) / 2;
                    } else {
                        v = (short) ((data[base] & 0xFF) | (data[base + 1] << 8));
                    }
                    if (monoIdx >= mono.length) {
                        writeRing(mono, monoIdx);
                        monoIdx = 0;
                    }
                    mono[monoIdx++] = (short) v;
                }
                if (monoIdx > 0) writeRing(mono, monoIdx);
                int used = frames * frameBytes;
                carryLen = total - used;
                if (carryLen > 0) System.arraycopy(data, used, carry, 0, carryLen);
            }
        } catch (Throwable t) {
            if (running) Util.log("Mic", "上行连接结束: " + who + " (" + Util.causeMsg(t) + ")");
        } finally {
            try { s.close(); } catch (Throwable ignored) { }
            if (who.equals(uplinkClient)) {
                uplinkClient = "";
                uplinkOnline = false;
                Status.micUplink = false;
                closeAllLocalClients();
                Util.log("Mic", "上行已断开，本地拉流回退到硬件麦克风");
            }
        }
    }

    private void resetRing(int rate) {
        synchronized (ringLock) {
            srcRate = rate;
            int cap = 1;
            int need = rate * RING_SECONDS;
            while (cap < need) cap <<= 1;
            ring = new short[cap];
            ringMask = cap - 1;
            ringWritten = 0;
        }
    }

    private void writeRing(short[] samples, int count) {
        synchronized (ringLock) {
            short[] r = ring;
            int mask = ringMask;
            long w = ringWritten;
            for (int i = 0; i < count; i++) {
                r[(int) ((w + i) & mask)] = samples[i];
            }
            ringWritten = w + count;
        }
    }

    private void watchdogLoop() {
        while (running) {
            try { Thread.sleep(500); } catch (InterruptedException ignored) { return; }
            if (uplinkOnline && System.currentTimeMillis() - lastRxAt > 1500) {
                uplinkOnline = false;
                Status.micUplink = false;
                closeAllLocalClients();
                Util.log("Mic", "上行超时无数据，本地拉流回退到硬件麦克风");
            }
        }
    }

    // ================= 本地拉流（发往 App 进程里的 hook） =================

    private void localAcceptLoop() {
        while (running) {
            try {
                final Socket s = localSrv.accept();
                s.setTcpNoDelay(true);
                startThread("mic-local", new Runnable() {
                    @Override
                    public void run() { localServe(s); }
                });
            } catch (Throwable t) {
                if (running) {
                    try { Thread.sleep(300); } catch (InterruptedException ignored) { }
                }
            }
        }
    }

    private void localServe(Socket s) {
        try {
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            byte[] req = new byte[12];
            if (!readFully(in, req, 0, 12)) return;
            if (req[0] != 'W' || req[1] != 'F' || req[2] != 'M' || req[3] != 'C') return;
            int clientRate = (int) leInt(req, 4);
            int clientChannels = req[8] & 0xFF;
            if (clientRate < 8000 || clientRate > 192000) clientRate = 48000;
            if (clientChannels < 1) clientChannels = 1;
            if (clientChannels > 2) clientChannels = 2;
            if (!uplinkOnline) {
                out.write(new byte[]{'N', 'O', 'A', 'U'});
                out.flush();
                return;
            }
            byte[] header = new byte[16];
            header[0] = 'W'; header[1] = 'F'; header[2] = 'A'; header[3] = 'U';
            header[4] = 1; header[5] = 0;
            int r = clientRate;
            header[6] = (byte) (r & 0xFF);
            header[7] = (byte) ((r >> 8) & 0xFF);
            header[8] = (byte) ((r >> 16) & 0xFF);
            header[9] = (byte) ((r >> 24) & 0xFF);
            header[10] = (byte) clientChannels;
            header[11] = 16;
            out.write(header);
            out.flush();
            localClients.add(s);
            Status.micClients = localClients.size();
            Util.log("Mic", "本地拉流已连接: " + s.getRemoteSocketAddress() + " " + clientRate + "Hz/" + clientChannels + "ch");
            streamToClient(s, out, clientRate, clientChannels);
        } catch (Throwable ignored) {
        } finally {
            localClients.remove(s);
            Status.micClients = localClients.size();
            closeQuietly(s);
        }
    }

    private void streamToClient(Socket s, OutputStream out, int clientRate, int clientChannels) throws IOException {
        final long tickNs = 20_000_000L; // 20ms
        final int outFrames = Math.max(1, clientRate / 50);
        final int outBytes = outFrames * clientChannels * 2;
        byte[] outBuf = new byte[outBytes];
        short[] srcBuf = new short[4096];
        int srcRateNow;
        long cursor;
        synchronized (ringLock) {
            srcRateNow = srcRate;
            cursor = Math.max(0, ringWritten - srcRateNow / 50);
        }
        long nextTick = System.nanoTime();
        while (running && uplinkOnline && !s.isClosed()) {
            long sleep = nextTick - System.nanoTime();
            if (sleep > 0) {
                try { Thread.sleep(sleep / 1_000_000L, (int) (sleep % 1_000_000L)); } catch (InterruptedException e) { return; }
            }
            nextTick += tickNs;
            if (nextTick < System.nanoTime() - tickNs * 5) nextTick = System.nanoTime();
            int used;
            int needFrames;
            synchronized (ringLock) {
                srcRateNow = srcRate;
                needFrames = Math.max(1, srcRateNow / 50);
                long written = ringWritten;
                // 落后太多（>80ms）直接跳到最新，保持低延迟
                if (written - cursor > srcRateNow * 80L / 1000) {
                    cursor = Math.max(0, written - srcRateNow / 50);
                }
                if (cursor > written) cursor = written;
                if (srcBuf.length < needFrames) srcBuf = new short[needFrames];
                int avail = (int) Math.min(needFrames, Math.max(0, written - cursor));
                short[] r = ring;
                int mask = ringMask;
                for (int i = 0; i < avail; i++) {
                    srcBuf[i] = r[(int) ((cursor + i) & mask)];
                }
                for (int i = avail; i < needFrames; i++) srcBuf[i] = 0;
                used = needFrames;
                cursor += needFrames;
            }
            // 若本次时间窗内还没收到足够的新数据（avail < needFrames），下一轮会按水位跳帧或补零
            // 线性重采样 srcRate → clientRate
            int p = 0;
            for (int k = 0; k < outFrames; k++) {
                double pos = (double) k * used / outFrames;
                int i0 = (int) pos;
                if (i0 >= used) i0 = used - 1;
                int i1 = i0 + 1 < used ? i0 + 1 : i0;
                double frac = pos - i0;
                int v = (int) Math.round(srcBuf[i0] + (srcBuf[i1] - srcBuf[i0]) * frac);
                if (v > 32767) v = 32767;
                if (v < -32768) v = -32768;
                for (int c = 0; c < clientChannels; c++) {
                    outBuf[p++] = (byte) (v & 0xFF);
                    outBuf[p++] = (byte) ((v >> 8) & 0xFF);
                }
            }
            out.write(outBuf);
            out.flush();
        }
    }

    // ================= 工具 =================

    private void closeAllLocalClients() {
        List<Socket> copy;
        synchronized (localClients) {
            copy = new ArrayList<Socket>(localClients);
            localClients.clear();
        }
        Status.micClients = 0;
        for (Socket c : copy) closeQuietly(c);
    }

    private static void closeQuietly(ServerSocket s) {
        try { if (s != null) s.close(); } catch (Throwable ignored) { }
    }

    private static void closeQuietly(Socket s) {
        try { if (s != null) s.close(); } catch (Throwable ignored) { }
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

    private static long leInt(byte[] b, int off) {
        return (b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8)
                | ((b[off + 2] & 0xFFL) << 16) | ((b[off + 3] & 0xFFL) << 24);
    }
}
