#!/system/bin/sh
# HyperPalm 看门狗：维持 HAL 补丁挂载与 palmd 存活，连续失败 3 次后回退原厂并写 disable。
MODDIR=$(cd "$(dirname "$0")/.." 2>/dev/null && pwd)
. "$MODDIR/scripts/common.sh"
DATA=$HP_DATA
TGT=$HP_TGT
mkdir -p "$HP_LOG_DIR"
log() { hp_log "watchdog" "$*" watchdog.log; }

fails=0

while true; do
  sleep 3
  hp_lock_acquire
  if hp_service_disabled || [ -f "$DATA/scope_stock" ]; then
    # 全局服务已关闭，或当前前台应用要求回退原厂 HAL（scope_stock）。
    if pidof palmd-arm64 >/dev/null 2>&1; then
      if ! sh "$MODDIR/scripts/palmd_ctl.sh" stop >/dev/null 2>&1; then
        log "disabled/scope-stock: touch active, defer stop"
        hp_lock_release
        continue
      fi
    fi
    hp_md5_var "$TGT"; cur=$HP_MD5
    if hp_hal_is_patch_md5 "$cur" || hp_hal_mounted; then
      sh "$MODDIR/scripts/hal_unhook.sh"
      rc=$?
      if [ "$rc" = "4" ]; then
        log "disabled/scope-stock: touch active, defer unhook"
      elif [ "$rc" != "0" ]; then
        log "restore stock failed"
      fi
    fi
    fails=0
    hp_lock_release
    continue
  fi
  # 当前原厂 HAL 版本不在配方白名单：保持原厂触控待机，不反复重试/重启 HAL。
  if [ -f "$DATA/hal_unsupported" ]; then
    if pidof palmd-arm64 >/dev/null 2>&1; then
      sh "$MODDIR/scripts/palmd_ctl.sh" stop >/dev/null 2>&1
    fi
    fails=0
    hp_lock_release
    continue
  fi
  hp_md5_var "$TGT"; cur=$HP_MD5
  if ! hp_hal_matches_desired_patch "$cur" || ! hp_hal_mounted; then
    log "HAL not hooked or variant mismatch (md5=$cur), rehooking"
    sh "$MODDIR/scripts/hal_hook.sh"
    rc=$?
    if [ "$rc" = "0" ]; then
      fails=0
    elif [ "$rc" = "4" ]; then
      log "HAL rehook deferred (touch active)"
    else
      fails=$((fails+1))
    fi
  fi
  if ! pidof palmd-arm64 >/dev/null 2>&1; then
    log "palmd not running, restarting"
    hp_md5_var "$TGT"
    if hp_hal_is_patch_md5 "$HP_MD5" && sh "$MODDIR/scripts/palmd_ctl.sh" start >/dev/null 2>&1; then
      fails=0
    else
      fails=$((fails+1))
    fi
  else
    fails=0
  fi
  if [ "$fails" -ge 3 ]; then
    log "too many failures, fallback to stock (disabled)"
    touch "$DATA/failed" "$DATA/disable"
    sh "$MODDIR/scripts/palmd_ctl.sh" stop >/dev/null 2>&1
    sh "$MODDIR/scripts/hal_unhook.sh" >/dev/null 2>&1
    fails=0
  fi
  hp_lock_release
done
