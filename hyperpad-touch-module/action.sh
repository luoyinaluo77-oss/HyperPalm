#!/system/bin/sh
# KernelSU 模块操作入口：切换 HyperPalm 过滤服务开关。
MODDIR=${0%/*}
if [ -f /data/adb/hyperpad_touch/disable ]; then
  echo "HyperPalm: enabling..."
  sh "$MODDIR/scripts/ctl.sh" on
else
  echo "HyperPalm: disabling..."
  sh "$MODDIR/scripts/ctl.sh" off
fi
sh "$MODDIR/scripts/ctl.sh" status
