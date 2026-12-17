package com.wifiaudio;

import java.io.File;
import org.json.JSONObject;

/* loaded from: classes.dex */
public final class Config {
    public static final String CONFIG_PATH = "/storage/emulated/0/WiFiAudio/config.json";
    private JSONObject json = new JSONObject();
    private final String path;

    public Config(String str) {
        this.path = str;
        reload();
    }

    public synchronized void reload() {
        try {
            String file = Util.readFile(this.path);
            if (file == null || file.trim().isEmpty()) {
                file = Util.readFile(CONFIG_PATH);
            }
            if (file != null && !file.trim().isEmpty()) {
                this.json = new JSONObject(file);
            } else {
                this.json = new JSONObject();
            }
        } catch (Exception e) {
            Util.log("Config", "reload failed, using defaults: " + Util.causeMsg(e));
            this.json = new JSONObject();
        }
    }

    private String get(String str, String str2) {
        return this.json.optString(str, str2);
    }

    public boolean isEnabled() {
        return "1".equals(get("enabled", "0"));
    }

    public boolean localRender() {
        return "1".equals(get("local_render", "0"));
    }

    public int tcpPort() {
        return parseInt(get("tcp_port", "47800"), 47800);
    }

    public int httpPort() {
        return parseInt(get("http_port", "47801"), 47801);
    }

    public boolean captureCall() {
        return "1".equals(get("capture_call", "0"));
    }

    public int autoOffMinutes() {
        return parseInt(get("auto_off_min", "0"), 0);
    }

    /**
     * v4.22 三档模式（0/1/2 会写进协议头 mode 字节，接收端照它设缓冲）：
     *   0 = balanced 均衡
     *   1 = turbo    极致低延迟（UDP + 2.5ms 小包 + 接收端 20ms 缓冲 + 丢包补静音）
     *   2 = hifi     极致高音质（TCP + 大队列/合批写 + 接收端 160ms 缓冲）
     * 兼容旧值：game→1、music_stable/stable→2、music→0
     */
    public int modeCode() {
        String str = get("mode", "balanced").trim();
        if ("turbo".equalsIgnoreCase(str) || "game".equalsIgnoreCase(str)) {
            return 1;
        }
        if ("hifi".equalsIgnoreCase(str) || "music_stable".equalsIgnoreCase(str) || "stable".equalsIgnoreCase(str)) {
            return 2;
        }
        return 0;
    }

    public boolean turboMode() { return modeCode() == 1; }

    public boolean hifiMode() { return modeCode() == 2; }

    public boolean useUdp() {
        return "udp".equalsIgnoreCase(get("transport", "tcp"));
    }

    public int pcmRate() {
        String strTrim = get("pcm_rate", "auto").trim();
        if ("auto".equalsIgnoreCase(strTrim) || strTrim.isEmpty()) {
            return 0;
        }
        return parseInt(strTrim, 0);
    }

    private static int parseInt(String str, int i) throws NumberFormatException {
        try {
            int i2 = Integer.parseInt(str.trim());
            return (i2 <= 0 || i2 >= 65536) ? i : i2;
        } catch (Exception unused) {
            return i;
        }
    }

    public String getPath() {
        return this.path;
    }

    public String getDir() {
        try {
            File file = new File(this.path);
            return file.getParent() != null ? file.getParent() : "/storage/emulated/0/WiFiAudio";
        } catch (Exception unused) {
            return "/storage/emulated/0/WiFiAudio";
        }
    }
}
