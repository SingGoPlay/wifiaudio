package com.wifiaudio.receiver;

import static org.junit.Assert.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;
import org.junit.Test;

/**
 * 属性测试：WAV 头、分段字节、文件名、协议头解析的隐式不变量。
 * 覆盖 v4.22（AAudio 依赖修复后对协议头/时长换算的依赖）、v4.26（录制 WAV）相关逻辑。
 */
public class WavProtocolPropertyTest {

    @Test
    public void wavHeader_fieldsAreConsistentForAnyRateChannelsAndDataSize() {
        Random rnd = new Random(42);
        for (int i = 0; i < 500; i++) {
            int rate = 8000 + rnd.nextInt(192000);
            int ch = 1 + rnd.nextInt(2);
            long data = Math.abs(rnd.nextLong() % 5_000_000_000L);
            byte[] h = WavUtil.wavHeader(rate, ch, data);
            assertEquals(44, h.length);
            assertEquals("RIFF", new String(h, 0, 4));
            assertEquals("WAVE", new String(h, 8, 4));
            assertEquals("fmt ", new String(h, 12, 4));
            assertEquals("data", new String(h, 36, 4));
            ByteBuffer b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
            long riff = b.getInt(4) & 0xFFFFFFFFL;
            long dataLen = b.getInt(40) & 0xFFFFFFFFL;
            // 不变量：RIFF 长度 = 文件总长 - 8；data 长度不超过 32 位
            assertEquals(Math.min(36 + data, 0xFFFFFFFFL), riff);
            assertEquals(Math.min(data, 0xFFFFFFFFL), dataLen);
            assertEquals(1, b.getShort(20)); // PCM
            assertEquals(ch, b.getShort(22));
            assertEquals(rate, b.getInt(24));
            assertEquals(rate * ch * 2, b.getInt(28)); // byteRate
            assertEquals(ch * 2, b.getShort(32)); // blockAlign
            assertEquals(16, b.getShort(34)); // bits
            // 不变量：未超 32 位上限时 RIFF 长度与 data 长度严格相差 36；超上限时 riff 钳为最大值
            if (36 + data <= 0xFFFFFFFFL) {
                assertEquals(44 + dataLen, riff + 8);
            } else {
                assertEquals(0xFFFFFFFFL, riff);
            }
        }
    }

    @Test
    public void segmentBytes_isClampedAndProportional() {
        for (int rate : new int[]{8000, 16000, 48000, 96000, 192000}) {
            for (int ch = 1; ch <= 2; ch++) {
                for (int minutes : new int[]{1, 5, 15, 30, 60, 360}) {
                    long seg = WavUtil.segmentBytes(rate, ch, minutes);
                    assertTrue(seg > 0);
                    assertTrue("超过 RIFF 上限", seg <= WavUtil.MAX_DATA_BYTES);
                    long expected = (long) rate * ch * 2L * minutes * 60L;
                    assertEquals(Math.min(expected, WavUtil.MAX_DATA_BYTES), seg);
                    assertTrue("应能容纳至少 1 秒", seg >= (long) rate * ch * 2L);
                    // 分段必须按帧对齐
                    assertEquals(0, seg % (ch * 2L));
                }
            }
        }
        // 非法分钟数按至少 1 分钟处理
        assertEquals(WavUtil.segmentBytes(48000, 2, 1), WavUtil.segmentBytes(48000, 2, 0));
    }

    @Test
    public void fileName_isUniqueWithinSameSecond() {
        assertEquals("wifiaudio_20261224_120113.wav", WavUtil.fileName("20261224_120113", 1));
        assertEquals("wifiaudio_20261224_120113_2.wav", WavUtil.fileName("20261224_120113", 2));
        assertEquals("wifiaudio_20261224_120113_17.wav", WavUtil.fileName("20261224_120113", 17));
    }

    @Test
    public void protocolHeader_roundTripsAllFields() {
        Random rnd = new Random(7);
        for (int i = 0; i < 500; i++) {
            int rate = 8000 + rnd.nextInt(184000);
            int ch = 1 + rnd.nextInt(2);
            int mode = rnd.nextInt(3);
            int transport = rnd.nextInt(2);
            int latency = rnd.nextInt(65536);
            byte[] h = new byte[16];
            h[0] = 'W'; h[1] = 'F'; h[2] = 'A'; h[3] = 'U';
            h[4] = 1; h[5] = 0;
            h[6] = (byte) rate; h[7] = (byte) (rate >> 8);
            h[8] = (byte) (rate >> 16); h[9] = (byte) (rate >> 24);
            h[10] = (byte) ch; h[11] = 16;
            h[12] = (byte) mode; h[13] = (byte) transport;
            h[14] = (byte) latency; h[15] = (byte) (latency >> 8);
            Protocol.Header p = Protocol.parseHeader(h);
            assertNotNull(p);
            assertEquals(1, p.version);
            assertEquals(0, p.codec);
            assertEquals(rate, p.rate);
            assertEquals(ch, p.channels);
            assertEquals(16, p.bits);
            assertEquals(mode, p.mode);
            assertEquals(transport, p.transport);
            assertEquals(latency, p.senderLatencyMs);
        }
    }

    @Test
    public void protocolHeader_rejectsInvalidAndNormalizesChannels() {
        assertNull(Protocol.parseHeader(null));
        assertNull(Protocol.parseHeader(new byte[15]));
        byte[] bad = new byte[16];
        bad[0] = 'X';
        assertNull(Protocol.parseHeader(bad));
        // channels = 0 时按协议约定回退为 2（老发送端的兼容行为）
        byte[] h = new byte[16];
        h[0] = 'W'; h[1] = 'F'; h[2] = 'A'; h[3] = 'U';
        h[10] = 0;
        Protocol.Header p = Protocol.parseHeader(h);
        assertNotNull(p);
        assertEquals(2, p.channels);
        assertEquals("PCM", Protocol.codecName(0));
        assertEquals("balanced", Protocol.modeName(0));
        assertEquals("turbo", Protocol.modeName(1));
        assertEquals("hifi", Protocol.modeName(2));
    }
}
