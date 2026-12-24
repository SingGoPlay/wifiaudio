#!/bin/bash
# 不变量检查：libwifiaudio_aaudio.so 必须声明 liblog/libc 依赖，避免 dlopen 时
# 出现 "cannot locate symbol __android_log_print / calloc" 导致接收端闪退（v4.22 修复的 bug）。
set -e
cd "$(dirname "$0")/.."
fail=0
for f in apps-android/receiver/src/main/jniLibs/arm64-v8a/libwifiaudio_aaudio.so \
         apps-android/receiver/src/main/jniLibs/armeabi-v7a/libwifiaudio_aaudio.so \
         wifiaudio/server/jni/libwifiaudio_aaudio.so wifiaudio/server/jni/libwifiaudio_aaudio_v7.so; do
  [ -f "$f" ] || { echo "缺少 $f"; fail=1; continue; }
  needed=$(readelf -dW "$f" | grep NEEDED | sed 's/.*\[//; s/\].*//')
  for lib in libaaudio.so liblog.so libc.so libm.so libdl.so; do
    if ! echo "$needed" | grep -qx "$lib"; then echo "$f 缺少 NEEDED $lib"; fail=1; fi
  done
  if ! readelf -sW "$f" | grep -q "Java_com_wifiaudio_AaudioNative_open"; then
    echo "$f 缺少 JNI 入口 Java_com_wifiaudio_AaudioNative_open"; fail=1
  fi
done
[ $fail -eq 0 ] && echo "OK: aaudio so 依赖检查通过"
exit $fail
