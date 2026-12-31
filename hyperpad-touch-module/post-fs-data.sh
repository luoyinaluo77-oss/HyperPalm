#!/system/bin/sh
# HyperPalm post-fs-data：初始化运行目录并预生成 HAL 补丁副本。
MODDIR=${0%/*}
. "$MODDIR/scripts/common.sh"
DATA=$HP_DATA
mkdir -p "$DATA" /data/local/tmp/p0_work
if [ ! -f "$DATA/scope.conf" ] && [ -f "$MODDIR/scope.conf" ]; then
  cp -f "$MODDIR/scope.conf" "$DATA/scope.conf"
  chmod 644 "$DATA/scope.conf" 2>/dev/null
fi
chmod 755 "$DATA" /data/local/tmp/p0_work 2>/dev/null
chmod 755 "$MODDIR/bin/palmd-arm64" 2>/dev/null
hp_log "post-fs-data" "start" boot.log
# 从设备原厂 HAL 现场生成补丁副本；未命中白名单时留待 service/watchdog 处理
sh "$MODDIR/scripts/hal_patch_ensure.sh" >/dev/null 2>&1 || true
hp_log "post-fs-data" "done" boot.log
