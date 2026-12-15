#!/system/bin/sh
# KernelSU 热安装后执行（MODULE_HOT_RUN_SCRIPT）：
# 此时 /data/adb/modules/wifiaudio 已经是新版本；KernelSU 不会替你停旧进程，
# 所以这里自己「停旧 → 起新」。
#
# 手动模式：服务没在跑就什么都不做（默认零进程）。
# 安装器最多等 30 秒；wifiaudio.sh start 内部是 setsid nohup … & + sleep 2，很快返回。

MODDIR="$(cd "$(dirname "$0")" 2>/dev/null && pwd)"
[ -n "$MODDIR" ] || MODDIR=/data/adb/modules/wifiaudio

SDIR=/storage/emulated/0/WiFiAudio
PIDFILE="$SDIR/capture.pid"
LOG="$SDIR/service.log"

log() { echo "[$(date '+%m-%d %H:%M:%S')] hotinstall: $*" >> "$LOG" 2>/dev/null; }

if [ -f "$PIDFILE" ] && kill -0 "$(cat "$PIDFILE" 2>/dev/null)" 2>/dev/null; then
    log "旧服务在运行 (pid=$(cat "$PIDFILE"))，切换到新版本 ..."
    sh "$MODDIR/bin/wifiaudio.sh" stop
    sleep 1
    sh "$MODDIR/bin/wifiaudio.sh" start
    log "已重启 (pid=$(cat "$PIDFILE" 2>/dev/null))"
else
    log "服务未运行（手动模式），跳过自动启动"
fi
