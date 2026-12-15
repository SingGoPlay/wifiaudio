# KernelSU customize.sh —— 安装脚本（KernelSU 的 installer 解压完所有文件后 source 本脚本）
#
# 本模块是「纯 KernelSU 模块」：不再带 Magisk 的 META-INF/update-binary / install.sh，
# 由 KernelSU installer 负责解压到 $MODPATH，再 source 这里。
#
# 目标：刷完 zip 立即生效（热安装），不用重启手机。
#   本模块没有任何 system/ 文件、system.prop、initrc，且 service.sh 是纯手动模式
#   （开机不启动任何东西），所以完全满足 KernelSU 热安装的条件：
#   模块文件立即替换，之后由 hotinstall.sh 把在跑的服务切到新版本。

# 权限：KSU 解压后默认给 0755/0644；这里把可执行脚本再显式设一遍（稳妥）
if type set_perm_recursive >/dev/null 2>&1; then
    set_perm_recursive "$MODPATH" 0 0 0755 0644
    for f in bin/wifiaudio.sh service.sh uninstall.sh customize.sh hotinstall.sh; do
        [ -f "$MODPATH/$f" ] && set_perm "$MODPATH/$f" 0 0 0755
    done
fi

if [ "$KSU_HAS_HOT_INSTALL" = "true" ]; then
    # 请求热安装：安装脚本结束后 KernelSU 会立刻替换 /data/adb/modules/wifiaudio
    # 并执行 MODULE_HOT_RUN_SCRIPT（相对模块目录的路径）
    export MODULE_HOT_INSTALL_REQUEST=true
    export MODULE_HOT_RUN_SCRIPT=hotinstall.sh
    ui_print "- 已请求热安装：无需重启，服务会自动切换到新版本" 2>/dev/null || true
fi
