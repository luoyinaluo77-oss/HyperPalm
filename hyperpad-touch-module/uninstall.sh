#!/system/bin/sh
# HyperPalm 卸载脚本：停止监控与过滤进程，恢复原厂 HAL 并清理运行期文件。
MODDIR=${0%/*}
DATA=/data/adb/hyperpad_touch

# 扫描 /proc 结束全部 scope_monitor 实例，避免仅靠 pidfile 漏杀
for p in /proc/[0-9]*; do
  pid=${p#/proc/}
  [ "$pid" = "$$" ] && continue
  if tr '\0' ' ' < "$p/cmdline" 2>/dev/null | grep -q "scope_monitor.sh"; then
    kill "$pid" 2>/dev/null
  fi
done

sh "$MODDIR/scripts/palmd_ctl.sh" stop 2>/dev/null
if [ -f "$MODDIR/scripts/hal_unhook.sh" ]; then
  sh "$MODDIR/scripts/hal_unhook.sh" >/dev/null 2>&1
fi
rm -f /data/local/tmp/p0_work/libtouchreport_alg_patched.so /data/local/tmp/p0_work/libtouchreport_alg_patched.so.tmp.* 2>/dev/null
rm -f "$DATA/disable" "$DATA/scope_stock" "$DATA/hal_unsupported" "$DATA/scope_monitor.pid" "$DATA/algo.conf" "$DATA/log.conf" "$DATA/lock/"* 2>/dev/null
rmdir "$DATA/lock" "$DATA/scope_monitor.lock" 2>/dev/null
exit 0
