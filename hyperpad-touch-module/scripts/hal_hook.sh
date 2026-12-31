#!/system/bin/sh
# 将现场生成的补丁库 bind mount 覆盖到 /odm 并重启 touchfeature-service。
# 调用方须已持有 /data/adb/hyperpad_touch/lock。
MODDIR=$(cd "$(dirname "$0")/.." 2>/dev/null && pwd)
. "$MODDIR/scripts/common.sh"
DATA=$HP_DATA
TGT=$HP_TGT
SRC=/data/local/tmp/p0_work/libtouchreport_alg_patched.so
log() { hp_log "hal_hook" "$*" boot.log; }
FORCE="${1:-}"

cur=
# 守卫重试内跳过幂等短路，确保真正重做一次干净重启
if [ "${HP_GUARDED:-0}" != "1" ] && [ "$FORCE" != "force" ]; then
  hp_md5_var "$TGT"; cur=$HP_MD5
  svc=$(getprop init.svc.touchfeature-service)
  mounts=$(hp_hal_mount_count)
  if hp_hal_matches_desired_patch "$cur" && [ "$svc" = "running" ] && [ "$mounts" = "1" ]; then
    log "already hooked md5=$cur svc=$svc"
    exit 0
  fi
fi

# 进入 --guard 守卫：切换期间独占物理屏，若期间出现触摸则由守卫等空闲后重试；忙退 4。
if [ "${HP_GUARDED:-0}" != "1" ]; then
  if [ -x "$HP_PALMD_BIN" ]; then
    export HP_GUARDED=1
    exec "$HP_PALMD_BIN" --guard 3000 -- /system/bin/sh "$0" "$@"
  fi
  if ! hp_wait_touch_idle 3000; then
    log "touch active, refuse hook"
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

# 禁止堆叠 bind mount：挂载前先清理目标路径上已有的补丁库挂载层，露出真实原厂库。
i=0
while [ $i -lt 8 ]; do
  hp_hal_mounted || break
  umount -l "$TGT" 2>/dev/null || break
  i=$((i+1))
done

# 原厂库版本白名单：不支持的系统版本不接管，留在原厂触控。
hp_md5_var "$TGT"; orig=$HP_MD5
if ! hp_hal_is_orig_md5 "$orig"; then
  [ "$old" = "Enforcing" ] && setenforce 1 2>/dev/null
  echo "$orig" > "$DATA/hal_unsupported" 2>/dev/null
  log "unsupported HAL library md5=${orig:-none}, refuse to hook"
  exit 3
fi

if ! sh "$MODDIR/scripts/hal_patch_ensure.sh"; then
  [ "$old" = "Enforcing" ] && setenforce 1 2>/dev/null
  log "generate patched HAL failed (orig=$orig)"
  exit 1
fi
if [ ! -f "$SRC" ]; then
  [ "$old" = "Enforcing" ] && setenforce 1 2>/dev/null
  log "patched HAL missing after ensure: $SRC"
  exit 1
fi

mount --bind "$SRC" "$TGT"
rc=$?
if [ "$rc" -ne 0 ]; then
  [ "$old" = "Enforcing" ] && setenforce 1 2>/dev/null
  log "bind failed rc=$rc"
  exit 1
fi
hp_md5_var "$TGT"; new=$HP_MD5
if ! hp_hal_matches_desired_patch "$new"; then
  umount -l "$TGT" 2>/dev/null
  [ "$old" = "Enforcing" ] && setenforce 1 2>/dev/null
  log "mounted md5 unexpected got=${new:-none}"
  exit 1
fi
[ "$old" = "Enforcing" ] && setenforce 1 2>/dev/null

if ! hp_hal_restart_wait; then
  log "service not running after restart: [$(getprop init.svc.touchfeature-service)]"
  exit 1
fi
svc=$(getprop init.svc.touchfeature-service)
log "hooked md5=$new svc=$svc"
exit 0
