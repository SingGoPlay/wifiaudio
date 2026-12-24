package com.wifiaudio.manager.mic;

import static org.junit.Assert.*;

import java.io.DataOutputStream;
import java.io.InputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Random;
import org.junit.After;
import org.junit.Test;

/**
 * 属性测试：MicStream 与发射端 47804 拉流端口的握手、数据顺序与停止语义。
 */
public class MicStreamTest {

    private ServerSocket server;

    @After
    public void tearDown() {
        try { if (server != null) server.close(); } catch (Throwable ignored) {}
        server = null;
    }

    private static final class FakeServer extends Thread {
        final ServerSocket ss;
        final byte[] payload;
        volatile boolean headerOk;
        volatile boolean gotRequest;

        FakeServer(ServerSocket ss, byte[] payload) {
            this.ss = ss;
            this.payload = payload;
        }

        @Override
        public void run() {
            try (Socket s = ss.accept()) {
                s.setTcpNoDelay(true);
                InputStream in = s.getInputStream();
                byte[] req = new byte[12];
                int n = 0;
                while (n < 12) { int r = in.read(req, n, 12 - n); if (r < 0) return; n += r; }
                gotRequest = req[0] == 'W' && req[1] == 'F' && req[2] == 'M' && req[3] == 'C';
                DataOutputStream out = new DataOutputStream(s.getOutputStream());
                byte[] head = new byte[16];
                head[0] = 'W'; head[1] = 'F'; head[2] = 'A'; head[3] = 'U'; head[4] = 1;
                head[10] = 1; head[11] = 16;
                out.write(head);
                out.write(payload);
                out.flush();
                headerOk = true;
                Thread.sleep(400);
            } catch (Throwable ignored) {
            }
        }
    }

    @Test
    public void handshakeAndDataOrderArePreserved() throws Exception {
        byte[] payload = new byte[1600];
        new Random(1).nextBytes(payload);
        server = new ServerSocket(47804);
        FakeServer fs = new FakeServer(server, payload);
        fs.start();
        MicStream st = new MicStream(16000, 1);
        assertTrue(st.startNetwork());
        assertTrue(st.isNetworkSession());
        assertTrue(st.isAlive());
        byte[] out = new byte[payload.length];
        int got = 0;
        while (got < payload.length) {
            int n = st.readBytes(out, got, Math.min(640, payload.length - got), true);
            assertTrue(n > 0);
            got += n;
            assertEquals("单次读取必须是整帧（2 字节/帧）", 0, n % 2);
        }
        assertArrayEquals("网络字节必须按顺序无损交给 AudioRecord.read", payload, out);
        // 非阻塞读取在无数据时返回 0，不阻塞且不返回负值
        assertEquals(0, st.readBytes(new byte[64], 0, 64, false));
        st.close();
        // 关闭后读返回 -1（ERROR_DEAD_OBJECT 语义）
        assertEquals(-1, st.readBytes(new byte[64], 0, 64, true));
        assertTrue(fs.gotRequest);
    }

    @Test
    public void afterStopReadingReturnsDeadObject() {
        MicStream st = new MicStream(48000, 2);
        st.stopNetwork();
        assertEquals(-1, st.readBytes(new byte[8], 0, 8, true));
        assertEquals(-1, st.readShorts(new short[4], 0, 4, false));
        assertFalse(st.isNetworkSession());
        assertFalse(st.isAlive());
    }

    @Test
    public void connectFailureReturnsFalse() {
        // 47804 没有监听：不应抛异常，应回退到硬件麦克风
        MicStream st = new MicStream(48000, 1);
        assertFalse(st.startNetwork());
        assertFalse(st.isNetworkSession());
    }
}
