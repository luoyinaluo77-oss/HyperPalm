#!/system/bin/sh
# HyperPalm late_start 服务：安装 App、启动看门狗与作用域监控，并启用过滤服务。
MODDIR=${0%/*}
. "$MODDIR/scripts/common.sh"
DATA=$HP_DATA
mkdir -p "$DATA"
chmod 755 "$MODDIR/bin/palmd-arm64" 2>/dev/null
# 首次启动种入默认配置，已存在时不覆盖
if [ ! -f "$DATA/scope.conf" ] && [ -f "$MODDIR/scope.conf" ]; then
  cp -f "$MODDIR/scope.conf" "$DATA/scope.conf"
  chmod 644 "$DATA/scope.conf" 2>/dev/null
fi
# 首次安装（尚未记录过启停状态）默认关闭过滤服务，待用户在 App 中手动开启
if [ ! -f "$DATA/state" ] && [ ! -f "$DATA/disable" ]; then
  touch "$DATA/disable"
  echo disabled > "$DATA/state"
fi
hp_log "service" "start" boot.log

# 系统启动完成后安装/更新内置 App
if [ -f "$MODDIR/app/HyperPadTouch.apk" ]; then
  (
    n=0
    while [ "$(getprop sys.boot_completed)" != "1" ] && [ $n -lt 180 ]; do
      sleep 1
      n=$((n+1))
    done
    sh "$MODDIR/scripts/install_app.sh"
  ) >/dev/null 2>&1 &
fi

# 保持看门狗常驻（服务停用时仅待机）
if [ -f "$MODDIR/scripts/watchdog.sh" ]; then
  ( sh "$MODDIR/scripts/watchdog.sh" >/dev/null 2>&1 & )
fi

if [ -f "$MODDIR/scripts/scope_monitor.sh" ]; then
  ( sh "$MODDIR/scripts/scope_monitor.sh" >/dev/null 2>&1 & )
fi

if [ -f "$DATA/disable" ] || [ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ]; then
  hp_log "service" "disabled, staying stock" boot.log
  exit 0
fi

sh "$MODDIR/scripts/hal_patch_ensure.sh" >/dev/null 2>&1 || true

sh "$MODDIR/scripts/ctl.sh" on >/dev/null 2>&1
exit 0
