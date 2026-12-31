#!/system/bin/sh
# 撤销补丁库 bind mount，并重启 touchfeature-service 恢复原厂触控。
# 调用方必须已持有 /data/adb/hyperpad_touch/lock（见 ctl.sh / watchdog.sh）。
MODDIR=$(cd "$(dirname "$0")/.." 2>/dev/null && pwd)
. "$MODDIR/scripts/common.sh"
DATA=$HP_DATA
TGT=$HP_TGT
log() { hp_log "hal_unhook" "$*" boot.log; }

# 进入 --guard 守卫，确保 HAL 重启期间无触摸干扰
if [ "${HP_GUARDED:-0}" != "1" ]; then
  if [ -x "$HP_PALMD_BIN" ]; then
    export HP_GUARDED=1
    exec "$HP_PALMD_BIN" --guard 3000 -- /system/bin/sh "$0" "$@"
  fi
  if ! hp_wait_touch_idle 3000; then
    log "touch active, refuse unhook"
    exit 4
  fi
fi

# 守卫内二次确认空闲，忙则返回 5 交由守卫重试
if [ "${HP_GUARDED:-0}" = "1" ]; then
  if ! hp_wait_touch_idle 3000; then
    log "touch active, defer (guarded)"
    exit 5
  fi
fi

old=$(getenforce 2>/dev/null)
[ "$old" = "Enforcing" ] && setenforce 0 2>/dev/null

# 必须使用懒卸载（umount -l）：运行中的 HAL 仍映射着该库文件，普通 umount 会报忙。
# 循环校验，直到 mountinfo 无补丁库挂载且可见文件 md5 恢复为已知原厂库。
i=0
while [ $i -lt 12 ]; do
  if ! hp_hal_mounted; then
    hp_md5_var "$TGT"; cur=$HP_MD5
    hp_hal_is_orig_md5 "$cur" && break
  fi
  umount -l "$TGT" 2>/dev/null
  i=$((i+1))
done
[ "$old" = "Enforcing" ] && setenforce 1 2>/dev/null

hp_hal_restart_wait
svc=$(getprop init.svc.touchfeature-service)
mounts=$(hp_hal_mount_count)
hp_md5_var "$TGT"; new=$HP_MD5
if [ "$mounts" = "0" ] && ! hp_hal_is_patch_md5 "$new" && [ "$svc" = "running" ]; then
  log "unhooked md5=$new mounts=0 svc=$svc"
  exit 0
fi
log "unhook incomplete md5=$new mounts=$mounts svc=$svc"
exit 1
