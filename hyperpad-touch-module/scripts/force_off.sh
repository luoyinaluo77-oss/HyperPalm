#!/system/bin/sh
# 应急关闭触控过滤并恢复原厂 HAL（实际停进程、清补丁与加锁在 ctl.sh off）。
# 用法：adb shell su -c "sh /data/adb/modules/hyperpad_touch/scripts/force_off.sh"
# 注意：仅关闭过滤并写 disable 标记，不卸载模块；可在 App 内重新打开。
MODDIR=$(cd "$(dirname "$0")/.." 2>/dev/null && pwd)
exec sh "$MODDIR/scripts/ctl.sh" off
