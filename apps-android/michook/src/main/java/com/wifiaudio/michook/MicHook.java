package com.wifiaudio.michook;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.IdentityHashMap;
import java.util.Map;

import android.media.MediaSyncEvent;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * WiFiAudio 虚拟麦克风（LSPosed / Xposed 模块）。
 *
 * 在已启用作用域的 App 进程里 hook android.media.AudioRecord：
 *   - startRecording()：尝试连接发射端本机拉流端口 127.0.0.1:47804；连接成功就不启动硬件麦克风，
 *     改为用网络麦克风的数据；连接失败（发射端虚拟麦克风未在线）则放行原来的 startRecording，继续用硬件麦克风。
 *   - read(...) 各重载：从网络流取 PCM；网络流断开时切回硬件麦克风。
 *   - stop() / release() / getRecordingState() 同步行为。
 */
public final class MicHook implements IXposedHookLoadPackage {

    private static final String TAG = "[WiFiAudioMic]";
    private static final Map<Object, MicStream> STREAMS = new IdentityHashMap<Object, MicStream>();

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) throws Throwable {
        String pkg = lp.packageName;
        if (pkg == null || !shouldHook(pkg)) return;
        try {
            Class<?> audioRecord = XposedHelpers.findClass("android.media.AudioRecord", lp.classLoader);
            hookStartStop(audioRecord);
            hookRead(audioRecord);
            XposedBridge.log(TAG + " AudioRecord hooked in " + pkg + " (" + lp.processName + ")");
        } catch (Throwable t) {
            XposedBridge.log(TAG + " hook failed in " + pkg + ": " + t);
        }
    }

    private static boolean shouldHook(String pkg) {
        if (pkg.equals("com.wifiaudio.michook")
                || pkg.equals("com.wifiaudio.receiver")
                || pkg.equals("com.wifiaudio.manager")) {
            return false;
        }
        // 跳过系统 App，避免影响系统录音/电话/语音助手
        if (pkg.equals("android")
                || pkg.equals("com.android.systemui")
                || pkg.startsWith("com.android.")
                || pkg.startsWith("com.oplus.")
                || pkg.startsWith("com.coloros.")
                || pkg.startsWith("com.heytap.")
                || pkg.startsWith("com.qualcomm.")
                || pkg.startsWith("com.mediatek.")) {
            return false;
        }
        return true;
    }

    private static int readIntFieldOr(Object rec, String field, String getter, int def) {
        try {
            return XposedHelpers.getIntField(rec, field);
        } catch (Throwable ignored) {
        }
        try {
            Object v = XposedHelpers.callMethod(rec, getter);
            if (v instanceof Integer) return (Integer) v;
        } catch (Throwable ignored) {
        }
        return def;
    }

    private static int audioRecordRate(Object rec) {
        return readIntFieldOr(rec, "mSampleRate", "getSampleRate", 48000);
    }

    private static int audioRecordChannels(Object rec) {
        return readIntFieldOr(rec, "mChannelCount", "getChannelCount", 1);
    }

    private static synchronized MicStream streamOf(Object rec) {
        return STREAMS.get(rec);
    }

    private static synchronized void putStream(Object rec, MicStream s) {
        STREAMS.put(rec, s);
    }

    private static synchronized void removeStream(Object rec) {
        STREAMS.remove(rec);
    }

    // ================= start / stop / release / state =================

    private static void hookStartStop(Class<?> clazz) {
        XC_MethodHook startHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Object rec = param.thisObject;
                MicStream old = streamOf(rec);
                if (old != null && old.isNetworkSession()) {
                    // 已经是网络麦克风会话，跳过原 startRecording
                    param.setResult(null);
                    return;
                }
                MicStream s = new MicStream(audioRecordRate(rec), audioRecordChannels(rec));
                s.setStartFallback(rec, param.method instanceof Method ? (Method) param.method : null, param.args);
                if (s.startNetwork()) {
                    putStream(rec, s);
                    param.setResult(null);
                } else {
                    // 发射端虚拟麦克风未在线：放行原来的 startRecording（继续用硬件麦克风）
                    s.close();
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(clazz, "startRecording", startHook);
        } catch (Throwable t) {
            XposedBridge.log(TAG + " hook startRecording() failed: " + t);
        }
        try {
            XposedHelpers.findAndHookMethod(clazz, "startRecording", MediaSyncEvent.class, startHook);
        } catch (Throwable ignored) {
        }

        try {
            XposedHelpers.findAndHookMethod(clazz, "stop", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Object rec = param.thisObject;
                    MicStream s = streamOf(rec);
                    if (s != null && s.isNetworkSession()) {
                        s.stopNetwork();
                        param.setResult(null);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + " hook stop failed: " + t);
        }

        try {
            XposedHelpers.findAndHookMethod(clazz, "release", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Object rec = param.thisObject;
                    MicStream s = streamOf(rec);
                    removeStream(rec);
                    if (s != null) s.close();
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + " hook release failed: " + t);
        }

        try {
            XposedHelpers.findAndHookMethod(clazz, "getRecordingState", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    MicStream s = streamOf(param.thisObject);
                    if (s != null && s.isNetworkSession()) {
                        // RECORDSTATE_RECORDING = 3, RECORDSTATE_STOPPED = 1
                        param.setResult(s.isAlive() ? 3 : 1);
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    // ================= read 重载 =================

    private static void hookRead(Class<?> clazz) {
        hookReadBytes(clazz, false);
        hookReadBytes(clazz, true);
        hookReadShorts(clazz, false);
        hookReadShorts(clazz, true);
        hookReadByteBuffer(clazz, false);
        hookReadByteBuffer(clazz, true);
        hookReadFloats(clazz);
    }

    private static void hookReadBytes(Class<?> clazz, final boolean withMode) {
        XC_MethodHook cb = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Object rec = param.thisObject;
                MicStream s = streamOf(rec);
                if (s == null || !s.isNetworkSession()) return;
                byte[] data = (byte[]) param.args[0];
                int off = (Integer) param.args[1];
                int size = (Integer) param.args[2];
                boolean blocking = !withMode || ((Integer) param.args[3]) == 0;
                int n = s.isAlive() ? s.readBytes(data, off, size, blocking) : -1;
                if (n >= 0) {
                    param.setResult(n);
                    return;
                }
                fallback(param, s);
            }
        };
        try {
            if (withMode) {
                XposedHelpers.findAndHookMethod(clazz, "read", byte[].class, int.class, int.class, int.class, cb);
            } else {
                XposedHelpers.findAndHookMethod(clazz, "read", byte[].class, int.class, int.class, cb);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + " hook read byte[] (" + withMode + ") failed: " + t);
        }
    }

    private static void hookReadShorts(Class<?> clazz, final boolean withMode) {
        XC_MethodHook cb = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Object rec = param.thisObject;
                MicStream s = streamOf(rec);
                if (s == null || !s.isNetworkSession()) return;
                short[] data = (short[]) param.args[0];
                int off = (Integer) param.args[1];
                int size = (Integer) param.args[2];
                boolean blocking = !withMode || ((Integer) param.args[3]) == 0;
                int n = s.isAlive() ? s.readShorts(data, off, size, blocking) : -1;
                if (n >= 0) {
                    param.setResult(n);
                    return;
                }
                fallback(param, s);
            }
        };
        try {
            if (withMode) {
                XposedHelpers.findAndHookMethod(clazz, "read", short[].class, int.class, int.class, int.class, cb);
            } else {
                XposedHelpers.findAndHookMethod(clazz, "read", short[].class, int.class, int.class, cb);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + " hook read short[] (" + withMode + ") failed: " + t);
        }
    }

    private static void hookReadByteBuffer(Class<?> clazz, final boolean withMode) {
        XC_MethodHook cb = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Object rec = param.thisObject;
                MicStream s = streamOf(rec);
                if (s == null || !s.isNetworkSession()) return;
                ByteBuffer buf = (ByteBuffer) param.args[0];
                int size = (Integer) param.args[1];
                boolean blocking = !withMode || ((Integer) param.args[2]) == 0;
                int n = s.isAlive() ? s.readBuffer(buf, size, blocking) : -1;
                if (n >= 0) {
                    param.setResult(n);
                    return;
                }
                fallback(param, s);
            }
        };
        try {
            if (withMode) {
                XposedHelpers.findAndHookMethod(clazz, "read", ByteBuffer.class, int.class, int.class, cb);
            } else {
                XposedHelpers.findAndHookMethod(clazz, "read", ByteBuffer.class, int.class, cb);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + " hook read ByteBuffer (" + withMode + ") failed: " + t);
        }
    }

    private static void hookReadFloats(Class<?> clazz) {
        try {
            XposedHelpers.findAndHookMethod(clazz, "read", float[].class, int.class, int.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Object rec = param.thisObject;
                            MicStream s = streamOf(rec);
                            if (s == null || !s.isNetworkSession()) return;
                            float[] data = (float[]) param.args[0];
                            int off = (Integer) param.args[1];
                            int size = (Integer) param.args[2];
                            boolean blocking = ((Integer) param.args[3]) == 0;
                            int n = s.isAlive() ? s.readFloats(data, off, size, blocking) : -1;
                            if (n >= 0) {
                                param.setResult(n);
                                return;
                            }
                            fallback(param, s);
                        }
                    });
        } catch (Throwable ignored) {
        }
    }

    /** 网络流断开（或已停止）：切回硬件麦克风并执行原 read 方法 */
    private static void fallback(XC_MethodHook.MethodHookParam param, MicStream s) {
        if (s.switchToOriginal()) {
            try {
                param.setResult(XposedBridge.invokeOriginalMethod(param.method, param.thisObject, param.args));
            } catch (Throwable t) {
                XposedBridge.log(TAG + " fallback read failed: " + t);
                param.setResult(-6);
            }
        } else {
            // ERROR_DEAD_OBJECT
            param.setResult(-6);
        }
    }
}
