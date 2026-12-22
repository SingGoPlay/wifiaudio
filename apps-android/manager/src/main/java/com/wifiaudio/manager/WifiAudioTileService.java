package com.wifiaudio.manager;

import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.util.Log;

import org.json.JSONObject;

/**
 * 控制中心快捷磁贴：一键开启 / 关闭发射端（WiFiAudio 发送端 root 服务）。
 *
 * 状态读取与启停走 RootShell（su + 模块 wifiaudio.sh），与管理器 App 逻辑一致。
 * 开启：确保 config.json enabled=1 → wifiaudio.sh start
 * 关闭：wifiaudio.sh stop → config.json enabled=0
 */
public class WifiAudioTileService extends TileService {

    private static final String TAG = "WifiAudioTile";
    private static final String TILE_LABEL = "WiFiAudio 发射";

    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean working = false;

    @Override
    public void onTileAdded() {
        refresh();
    }

    @Override
    public void onStartListening() {
        refresh();
    }

    @Override
    public void onClick() {
        if (working) return;
        working = true;
        main.post(new Runnable() {
            @Override
            public void run() {
                Tile t = getQsTile();
                if (t != null) {
                    // 先给个视觉反馈：正在切换
                    if (t.getState() == Tile.STATE_ACTIVE) t.setState(Tile.STATE_INACTIVE);
                    else if (t.getState() == Tile.STATE_INACTIVE) t.setState(Tile.STATE_ACTIVE);
                    try { t.updateTile(); } catch (Throwable ignored) {}
                }
            }
        });
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    toggle();
                } catch (Throwable t) {
                    Log.e(TAG, "toggle failed", t);
                }
                working = false;
                refresh();
            }
        }, "wifiaudio-tile").start();
    }

    /** 后台线程：读状态 → 启停发射端 */
    private void toggle() {
        if (!RootShell.hasRoot()) {
            Log.w(TAG, "no root");
            return;
        }
        JSONObject status = readStatus();
        boolean running = status != null && status.optBoolean("running", false);

        String cfgStr = RootShell.readConfig();
        JSONObject cfg;
        try {
            cfg = new JSONObject(cfgStr == null ? "{}" : cfgStr);
        } catch (Throwable t) {
            cfg = new JSONObject();
        }

        if (running) {
            RootShell.service("stop");
            try {
                cfg.put("enabled", 0);
                RootShell.writeConfig(cfg.toString());
            } catch (Throwable t) {
                Log.w(TAG, "write config failed", t);
            }
        } else {
            try {
                // 缺省字段补齐（对应 wifiaudio.sh 的默认配置）
                cfg.put("enabled", 1);
                if (!cfg.has("mode")) cfg.put("mode", "balanced");
                if (!cfg.has("local_render")) cfg.put("local_render", 0);
                if (!cfg.has("transport")) cfg.put("transport", "tcp");
                if (!cfg.has("tcp_port")) cfg.put("tcp_port", 47800);
                if (!cfg.has("http_port")) cfg.put("http_port", 47801);
                if (!cfg.has("pcm_rate")) cfg.put("pcm_rate", "auto");
                if (!cfg.has("capture_call")) cfg.put("capture_call", 0);
                if (!RootShell.writeConfig(cfg.toString())) {
                    Log.w(TAG, "write config failed, try shell 'set enabled 1'");
                    RootShell.exec("sh " + RootShell.MODDIR + "/bin/wifiaudio.sh set enabled 1 2>&1");
                }
            } catch (Throwable t) {
                Log.w(TAG, "write config failed", t);
            }
            RootShell.service("start");
        }
    }

    /** 后台线程：读状态并刷新磁贴 */
    private void refresh() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                final JSONObject st = readStatus();
                if (st == null) {
                    Log.w(TAG, "status unavailable (no root / module missing)");
                    postTile(null);
                    return;
                }
                postTile(st);
            }
        }, "wifiaudio-tile-refresh").start();
    }

    /** 读状态；不可用（无 root / 模块未装 / 脚本报错）返回 null */
    private JSONObject readStatus() {
        try {
            if (!RootShell.hasRoot()) return null;
            String s = RootShell.readStatus();
            if (s == null) return null;
            s = s.trim();
            if (!s.startsWith("{")) return null;
            return new JSONObject(s);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 主线程更新磁贴 */
    private void postTile(final JSONObject st) {
        main.post(new Runnable() {
            @Override
            public void run() {
                Tile t = getQsTile();
                if (t == null) return;
                try {
                    t.setLabel(TILE_LABEL);
                    int iconRes = getResources().getIdentifier("tile_icon", "drawable", getPackageName());
                    if (iconRes == 0) iconRes = getApplicationInfo().icon;
                    t.setIcon(Icon.createWithResource(WifiAudioTileService.this, iconRes));
                } catch (Throwable ignored) {}
                if (st == null) {
                    t.setState(Tile.STATE_UNAVAILABLE);
                    if (Build.VERSION.SDK_INT >= 29) t.setSubtitle("无 Root 或模块未安装");
                } else {
                    boolean running = st.optBoolean("running", false);
                    t.setState(running ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
                    if (Build.VERSION.SDK_INT >= 29) {
                        if (running) {
                            String ip = st.optString("ip", "");
                            t.setSubtitle(ip != null && !ip.isEmpty() && !"127.0.0.1".equals(ip)
                                    ? "已开启 · " + ip : "已开启");
                        } else {
                            t.setSubtitle("已关闭");
                        }
                    }
                }
                try { t.updateTile(); } catch (Throwable ignored) {}
            }
        });
    }
}
