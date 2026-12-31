#!/system/bin/sh

# 须在 init 全局 mount namespace 执行：KernelSU 给 App 的 su 处于隔离命名空间，
# 在其内 bind mount 对 init/watchdog/HAL 不可见，会导致重复重启与断触。
case "$0" in
  /*) _HP_SELF="$0" ;;
  *)  _HP_SELF="$(cd "$(dirname "$0")" 2>/dev/null && pwd)/$(basename "$0")" ;;
esac
if [ "${HYPERPAD_GLOBAL_NS:-0}" != "1" ] && [ -x /system/bin/nsenter ] && [ -r /proc/1/ns/mnt ]; then
  export HYPERPAD_GLOBAL_NS=1
  exec /system/bin/nsenter -t 1 -m /system/bin/sh "$_HP_SELF" "$@"
fi

# HyperPalm 控制入口：ctl.sh on | off | restart [all|palmd|hal] | status
MODDIR=$(cd "$(dirname "$0")/.." 2>/dev/null && pwd)
. "$MODDIR/scripts/common.sh"
DATA=$HP_DATA
TGT=$HP_TGT
mkdir -p "$HP_LOG_DIR"
log() { hp_log "ctl[$1]" "$2" ctl.log; }

ensure_monitor() {
  if [ -f "$MODDIR/scripts/scope_monitor.sh" ]; then
    ( sh "$MODDIR/scripts/scope_monitor.sh" >/dev/null 2>&1 & )
  fi
}

case "$1" in
  on)
    mkdir -p "$DATA"
    hp_lock_acquire
    # 仍有触点按下时拒绝切换，避免物理触点残留
    if ! hp_wait_touch_idle 3000; then
      log on "touch active, abort on"
      hp_lock_release
      exit 3
    fi
    rm -f "$DATA/disable" "$MODDIR/disable" "$MODDIR/remove" "$DATA/scope_stock" "$DATA/hal_unsupported" 2>/dev/null
    if ! sh "$MODDIR/scripts/hal_hook.sh"; then
      log on "hal_hook failed"
      hp_lock_release
      exit 1
    fi
    if ! sh "$MODDIR/scripts/palmd_ctl.sh" start; then
      log on "palmd start failed"
      hp_lock_release
      exit 1
    fi
    rm -f "$DATA/scope_mode" 2>/dev/null
    echo enabled > "$DATA/state"
    log on "service enabled"
    hp_lock_release
    ensure_monitor
    exit 0
    ;;
  off)
    mkdir -p "$DATA"
    hp_lock_acquire
    # 提前读取回滚 profile 与 HAL 状态，缩短 palmd 释放 grab 到进入 --guard 的空窗
    prof=$(cat "$DATA/scope_mode" 2>/dev/null)
    case "$prof" in full|casual) ;; *) prof=full ;; esac
    hp_md5_var "$TGT"; cur=$HP_MD5
    need_unhook=0
    if hp_hal_is_patch_md5 "$cur" || hp_hal_mounted; then
      need_unhook=1
    fi
    # 先安全停止 palmd；若忙退出则保持原状态不变
    if ! sh "$MODDIR/scripts/palmd_ctl.sh" stop; then
      log off "palmd stop busy, abort off"
      hp_lock_release
      exit 3
    fi
    unrc=0
    if [ "$need_unhook" = "1" ]; then
      sh "$MODDIR/scripts/hal_unhook.sh"
      unrc=$?
    fi
    hp_md5_var "$TGT"; new=$HP_MD5
    mounts=$(hp_hal_mount_count)
    # 仅 hal_unhook 干净返回 0 且校验通过才落盘停用标记，否则回滚到可用态
    if [ "$unrc" != "0" ] || [ "$mounts" != "0" ] || hp_hal_is_patch_md5 "$new"; then
      log off "hal_unhook not clean rc=$unrc md5=$new mounts=$mounts, rollback to enabled"
      if hp_restore_running "$prof"; then
        log off "rollback restored"
      else
        log off "rollback failed (watchdog will retry when idle)"
      fi
      hp_lock_release
      if [ "$unrc" = "4" ]; then exit 3; fi
      exit 1
    fi
    touch "$DATA/disable"
    rm -f "$DATA/scope_stock" 2>/dev/null
    echo off > "$DATA/scope_mode"
    echo disabled > "$DATA/state"
    log off "service disabled halmd5=$new mounts=$mounts"
    hp_lock_release
    exit 0
    ;;
  restart)
    mkdir -p "$DATA"
    hp_lock_acquire
    if ! hp_wait_touch_idle 3000; then
      log restart "touch active, abort restart"
      hp_lock_release
      exit 3
    fi
    rm -f "$DATA/disable" "$MODDIR/disable" "$MODDIR/remove" "$DATA/scope_stock" "$DATA/hal_unsupported" 2>/dev/null
    mode="${2:-all}"
    ok=1
    case "$mode" in
      palmd)
        if ! sh "$MODDIR/scripts/palmd_ctl.sh" stop; then
          log restart "palmd stop busy"; hp_lock_release; exit 3
        fi
        if ! sh "$MODDIR/scripts/palmd_ctl.sh" start; then log restart "palmd start failed"; ok=0; fi
        ;;
      hal|all)
        if ! sh "$MODDIR/scripts/palmd_ctl.sh" stop; then
          log restart "palmd stop busy"; hp_lock_release; exit 3
        fi
        if ! sh "$MODDIR/scripts/hal_hook.sh" force; then log restart "hal_hook failed"; ok=0; fi
        if [ "$ok" = "1" ] && ! sh "$MODDIR/scripts/palmd_ctl.sh" start; then log restart "palmd start failed"; ok=0; fi
        ;;
      *)
        log restart "bad mode=$mode"
        hp_lock_release
        exit 2
        ;;
    esac
    if [ "$ok" = "1" ] && pidof palmd-arm64 >/dev/null 2>&1; then
      rm -f "$DATA/scope_mode" 2>/dev/null
      echo enabled > "$DATA/state"
      log restart "service restarted mode=$mode"
      hp_lock_release
      ensure_monitor
      exit 0
    fi
    log restart "restart failed mode=$mode"
    hp_lock_release
    exit 1
    ;;
  lockdis)
    case "$2" in
      on|1)  val=1 ;;
      off|0) val=0 ;;
      *)
        echo "usage: $0 lockdis {on|off}"
        exit 2
        ;;
    esac
    mkdir -p "$DATA"
    hp_lock_acquire
    tmp_ld="$HP_LOCKDIS_CONF.tmp.$$"
    printf 'low_lock_dis=%s\n' "$val" > "$tmp_ld" && chmod 644 "$tmp_ld" && mv -f "$tmp_ld" "$HP_LOCKDIS_CONF"
    if hp_service_disabled || [ -f "$DATA/scope_stock" ]; then
      log lockdis "saved low_lock_dis=$val (service inactive)"
      hp_lock_release
      exit 0
    fi
    hp_md5_var "$TGT"; cur=$HP_MD5
    if hp_hal_matches_desired_patch "$cur" && hp_hal_mounted && pidof palmd-arm64 >/dev/null 2>&1; then
      log lockdis "already applied low_lock_dis=$val md5=$cur"
      hp_lock_release
      exit 0
    fi
    prof=$(cat "$DATA/scope_mode" 2>/dev/null)
    case "$prof" in full|casual) ;; *) prof=full ;; esac
    if ! sh "$MODDIR/scripts/palmd_ctl.sh" stop; then
      log lockdis "palmd stop busy, saved low_lock_dis=$val"
      hp_lock_release
      exit 3
    fi
    ok=1
    if ! sh "$MODDIR/scripts/hal_hook.sh" force; then
      log lockdis "hal_hook force failed"
      ok=0
    fi
    if [ "$ok" = "1" ] && ! sh "$MODDIR/scripts/palmd_ctl.sh" start "$prof"; then
      log lockdis "palmd start failed"
      ok=0
    fi
    if [ "$ok" = "1" ] && pidof palmd-arm64 >/dev/null 2>&1; then
      hp_md5_var "$TGT"; new=$HP_MD5
      log lockdis "applied low_lock_dis=$val halmd5=$new"
      hp_lock_release
      exit 0
    fi
    hp_restore_running "$prof" >/dev/null 2>&1 || true
    hp_lock_release
    exit 1
    ;;
  status)
    echo "module=$MODDIR"
    echo "disabled=$([ -f "$DATA/disable" ] && echo 1 || echo 0)"
    echo "palmd=$(pidof palmd-arm64 2>/dev/null)"
    echo "hal=$(hp_md5 "$TGT")"
    echo "service=$(getprop init.svc.touchfeature-service)"
    echo "mounts=$(hp_hal_mount_count)"
    echo "scope_stock=$([ -f "$DATA/scope_stock" ] && echo 1 || echo 0)"
    echo "scope_mode=$(cat "$DATA/scope_mode" 2>/dev/null)"
    echo "hal_unsupported=$([ -f "$DATA/hal_unsupported" ] && echo 1 || echo 0)"
    echo "lockdis=$(hp_lockdis_val)"
    exit 0
    ;;
  *)
    echo "usage: $0 {on|off|restart [all|palmd|hal]|lockdis {on|off}|status}"
    exit 2
    ;;
esac
