package com.wifiaudio.receiver;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * WAV（RIFF/WAVE PCM16）格式工具：文件头、分段字节数、文件名生成。
 * 纯 Java，无 Android 依赖，便于单元测试。
 */
public final class WavUtil {

    public static final int HEADER_BYTES = 44;
    /** WAV 的 RIFF 长度是 32 位，数据区留余量避免溢出。 */
    public static final long MAX_DATA_BYTES = 0xF0000000L;

    private WavUtil() {}

    /** 生成 44 字节 WAV 头（PCM16）。dataBytes 为已写入的 PCM 数据字节数。 */
    public static byte[] wavHeader(int rate, int channels, long dataBytes) {
        int blockAlign = channels * 2;
        int byteRate = rate * blockAlign;
        long data = Math.max(0, Math.min(dataBytes, 0xFFFFFFFFL));
        ByteBuffer b = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        b.put(new byte[]{'R', 'I', 'F', 'F'});
        b.putInt((int) Math.min(36 + data, 0xFFFFFFFFL));
        b.put(new byte[]{'W', 'A', 'V', 'E'});
        b.put(new byte[]{'f', 'm', 't', ' '});
        b.putInt(16);
        b.putShort((short) 1);
        b.putShort((short) channels);
        b.putInt(rate);
        b.putInt(byteRate);
        b.putShort((short) blockAlign);
        b.putShort((short) 16);
        b.put(new byte[]{'d', 'a', 't', 'a'});
        b.putInt((int) data);
        return b.array();
    }

    /** 每段最多写入的数据字节数（受 RIFF 上限约束）。 */
    public static long segmentBytes(int rate, int channels, int minutes) {
        long bytesPerSec = (long) rate * channels * 2L;
        long raw = bytesPerSec * Math.max(1, minutes) * 60L;
        return Math.min(raw, MAX_DATA_BYTES);
    }

    /** 根据时间戳生成文件名，同秒内重复时追加序号。 */
    public static String fileName(String stamp, int seq) {
        if (seq <= 1) return "wifiaudio_" + stamp + ".wav";
        return "wifiaudio_" + stamp + "_" + seq + ".wav";
    }
}
