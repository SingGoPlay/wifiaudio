#!/bin/bash
# 打包发送端模块 zip（纯 KernelSU 模块）
# 结构：customize.sh（安装 + 热安装请求）+ service.sh（手动模式）+ bin/ 等
#       （不再带 Magisk 的 META-INF/update-binary 与 install.sh）
set -e
cd "$(dirname "$0")"

[ -f module/bin/wifiaudio.jar ] || { echo "缺少 module/bin/wifiaudio.jar，请先运行 build_server.sh"; exit 1; }

# 修正 CRLF 与权限
find module -type f -name "*.sh" -exec sed -i 's/\r$//' {} \;
chmod 0755 module/bin/wifiaudio.sh module/service.sh module/uninstall.sh module/customize.sh module/hotinstall.sh

OUT=wifiaudio-ksu-v3.9.zip
rm -f "$OUT"
( cd module && zip -r -9 "../$OUT" . > /dev/null )

echo "OK -> $OUT ($(stat -c%s "$OUT") bytes)"
unzip -l "$OUT"
