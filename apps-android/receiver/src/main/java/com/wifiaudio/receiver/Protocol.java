package com.wifiaudio.receiver;

/**
 * WiFiAudio 16 字节 WFAU 协议头解析。
 *
 * 偏移：0..3 "WFAU"；4 version；5 codec(0=PCM)；6..9 sampleRate(小端)；10 channels；
 * 11 bitsPerSample；12 mode(0=balanced 1=turbo 2=hifi)；13 transport(0=tcp 1=udp)；
 * 14..15 senderLatencyMs(小端)。
 */
public final class Protocol {

    public static final int HEADER_BYTES = 16;

    public static final class Header {
        public final int version;
        public final int codec;
        public final int rate;
        public final int channels;
        public final int bits;
        public final int mode;
        public final int transport;
        public final int senderLatencyMs;

        Header(int version, int codec, int rate, int channels, int bits, int mode, int transport, int senderLatencyMs) {
            this.version = version;
            this.codec = codec;
            this.rate = rate;
            this.channels = channels;
            this.bits = bits;
            this.mode = mode;
            this.transport = transport;
            this.senderLatencyMs = senderLatencyMs;
        }
    }

    private Protocol() {}

    /** 解析 16 字节头；magic 不对或长度不足返回 null。channels 非法时按约定回退为 2。 */
    public static Header parseHeader(byte[] b) {
        if (b == null || b.length < HEADER_BYTES) return null;
        if (b[0] != 'W' || b[1] != 'F' || b[2] != 'A' || b[3] != 'U') return null;
        int version = b[4] & 0xFF;
        int codec = b[5] & 0xFF;
        int rate = (b[6] & 0xFF) | ((b[7] & 0xFF) << 8) | ((b[8] & 0xFF) << 16) | ((b[9] & 0xFF) << 24);
        int channels = b[10] & 0xFF;
        if (channels <= 0) channels = 2;
        int bits = b[11] & 0xFF;
        int mode = b[12] & 0xFF;
        int transport = b[13] & 0xFF;
        int latency = (b[14] & 0xFF) | ((b[15] & 0xFF) << 8);
        return new Header(version, codec, rate, channels, bits, mode, transport, latency);
    }

    public static String codecName(int codec) {
        switch (codec) {
            case 1: return "AAC";
            case 2: return "OPUS";
            default: return "PCM";
        }
    }

    public static String modeName(int mode) {
        switch (mode) {
            case 1: return "turbo";
            case 2: return "hifi";
            default: return "balanced";
        }
    }
}
