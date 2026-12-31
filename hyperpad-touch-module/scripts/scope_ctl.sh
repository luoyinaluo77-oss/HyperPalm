#!/system/bin/sh
# 作用域切换入口：scope_ctl.sh <full|casual|stock>
# 全局服务关闭时不生效；须在 init 全局 mount namespace 执行并持有全局锁。
case "$0" in
  /*) _HP_SELF="$0" ;;
  *)  _HP_SELF="$(cd "$(dirname "$0")" 2>/dev/null && pwd)/$(basename "$0")" ;;
esac
if [ "${HYPERPAD_GLOBAL_NS:-0}" != "1" ] && [ -x /system/bin/nsenter ] && [ -r /proc/1/ns/mnt ]; then
  export HYPERPAD_GLOBAL_NS=1
  exec /system/bin/nsenter -t 1 -m /system/bin/sh "$_HP_SELF" "$@"
fi

MODDIR=$(cd "$(dirname "$0")/.." 2>/dev/null && pwd)
. "$MODDIR/scripts/common.sh"
DATA=$HP_DATA
LOG=$HP_LOG_DIR/scope.log
TGT=$HP_TGT
mkdir -p "$HP_LOG_DIR"
log() { hp_log "scope_ctl[$1]" "$2" scope.log; }

want="${1:-}"
case "$want" in
  full|casual|stock) ;;
  *) echo "usage: $0 full|casual|stock"; exit 2;;
esac

mkdir -p "$DATA"
hp_lock_acquire

# 全局服务开关关闭：保持原厂触控，绝不覆盖用户的总开关状态。
if hp_service_disabled; then
  log "$want" "service disabled, skip"
  hp_lock_release
  exit 0
fi

case "$want" in
  full|casual)
    rm -f "$DATA/scope_stock" 2>/dev/null
    hp_md5_var "$TGT"; cur=$HP_MD5
    mounts=$(hp_hal_mount_count)
    if ! hp_hal_is_patch_md5 "$cur" || [ "$mounts" != "1" ]; then
      if ! sh "$MODDIR/scripts/hal_hook.sh"; then
        log "$want" "hal_hook failed"
        hp_lock_release
        exit 1
      fi
    fi
    if ! pidof palmd-arm64 >/dev/null 2>&1; then
      if ! sh "$MODDIR/scripts/palmd_ctl.sh" start "$want"; then
        log "$want" "palmd start failed"
        hp_lock_release
        exit 1
      fi
    else
      pid=$(pidof palmd-arm64 2>/dev/null)
      if [ "$want" = "casual" ]; then
        kill -USR2 $pid 2>/dev/null
      else
        kill -USR1 $pid 2>/dev/null
      fi
    fi
    echo "$want" > "$DATA/scope_mode"
    chmod 644 "$DATA/scope_mode" 2>/dev/null
    log "$want" "applied palmd=$(pidof palmd-arm64 2>/dev/null)"
    hp_lock_release
    exit 0
    ;;
  stock)
    if ! hp_wait_touch_idle 3000; then
      log stock "touch active, defer"
      hp_lock_release
      exit 3
    fi
    prev=$(cat "$DATA/scope_mode" 2>/dev/null)
    case "$prev" in full|casual) ;; *) prev=full ;; esac
    if ! sh "$MODDIR/scripts/palmd_ctl.sh" stop >/dev/null 2>&1; then
      log stock "palmd stop busy, defer"
      hp_lock_release
      exit 3
    fi
    hp_md5_var "$TGT"; cur=$HP_MD5
    unrc=0
    if hp_hal_is_patch_md5 "$cur" || hp_hal_mounted; then
      sh "$MODDIR/scripts/hal_unhook.sh"
      unrc=$?
    fi
    hp_md5_var "$TGT"; new=$HP_MD5
    mounts=$(hp_hal_mount_count)
    # 仅 hal_unhook 干净返回 0 且校验通过才落盘 scope_stock，否则回滚
    if [ "$unrc" != "0" ] || [ "$mounts" != "0" ] || hp_hal_is_patch_md5 "$new"; then
      log stock "unhook not clean rc=$unrc md5=$new mounts=$mounts, rollback to $prev"
      hp_restore_running "$prev" || log stock "rollback failed, retry later"
      hp_lock_release
      if [ "$unrc" = "4" ]; then exit 3; fi
      exit 1
    fi
    touch "$DATA/scope_stock"
    echo stock > "$DATA/scope_mode"
    chmod 644 "$DATA/scope_mode" 2>/dev/null
    log stock "applied hal=$new mounts=$mounts"
    hp_lock_release
    exit 0
    ;;
esac
