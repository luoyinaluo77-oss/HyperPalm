#!/system/bin/sh
# 从设备原厂 HAL 库现场生成补丁副本并校验 md5 与 vendor_file SELinux 标签。
# 退出码：0=成功，3=原厂版本不在白名单，1=生成或校验失败。
MODDIR=$(cd "$(dirname "$0")/.." 2>/dev/null && pwd)
. "$MODDIR/scripts/common.sh"

DATA=$HP_DATA
TGT=$HP_TGT
CONF=$HP_PATCH_CONF
DST=/data/local/tmp/p0_work/libtouchreport_alg_patched.so
mkdir -p "$HP_LOG_DIR" /data/local/tmp/p0_work
log() { hp_log "hal_patch" "$*" boot.log; }

# 已有与当前期望形态一致的补丁副本时直接复用（重启/重复调用幂等）。
hp_md5_var "$DST"; cur=$HP_MD5
if hp_hal_matches_desired_patch "$cur"; then
  log "patched copy ready md5=$cur"
  exit 0
fi

hp_md5_var "$TGT"; orig=$HP_MD5
if [ -z "$orig" ]; then
  log "cannot read original HAL: $TGT"
  exit 1
fi

entry=$(hp_hal_entry_by_orig "$orig")
if [ -z "$entry" ]; then
  echo "$orig" > "$DATA/hal_unsupported" 2>/dev/null
  log "unsupported original HAL md5=$orig, refuse to generate patch"
  exit 3
fi

# 配方字段：patch_md5 offset orig_hex new_hex bin_name
set -- $entry
want_patch="$1"
offset="$2"
orig_hex="$3"
new_hex="$4"
bin_name="$5"
offset_dec=$((offset))

BIN="$MODDIR/lib/$bin_name"
if [ ! -f "$BIN" ]; then
  log "patch byte file missing: $BIN"
  exit 1
fi
bin_len=$(wc -c < "$BIN" 2>/dev/null)
while [ "${bin_len# }" != "$bin_len" ]; do bin_len=${bin_len# }; done
hex_len=${#new_hex}
if [ -z "$bin_len" ] || [ $((bin_len * 2)) -ne "$hex_len" ]; then
  log "patch byte file size mismatch bin=${bin_len:-0} hex=$hex_len"
  exit 1
fi

# 用 head/cat/tail 拼接（不依赖 dd seek/notrunc），原字节由 md5 白名单保证
tmp="${DST}.tmp.$$"
rm -f "$tmp"
if ! head -c "$offset_dec" "$TGT" > "$tmp"; then
  rm -f "$tmp"
  log "copy prefix failed"
  exit 1
fi
if ! cat "$BIN" >> "$tmp"; then
  rm -f "$tmp"
  log "append patch bytes failed"
  exit 1
fi
skip=$((offset_dec + bin_len + 1))
if ! tail -c +"$skip" "$TGT" >> "$tmp"; then
  rm -f "$tmp"
  log "copy suffix failed"
  exit 1
fi

hp_md5_var "$tmp"; got=$HP_MD5
if [ "$got" != "$want_patch" ]; then
  rm -f "$tmp"
  log "patched md5 mismatch got=${got:-none} want=$want_patch orig=$orig"
  exit 1
fi

# 可选低锁距增强（low_lock_dis=1）：核对 0x34ddc 原字节后叠加 4 字节补丁并校验最终 md5。
if hp_lockdis_enabled && [ "$got" = "$HP_LOCKDIS_BASE_MD5" ]; then
  LD_BIN="$MODDIR/lib/$HP_LOCKDIS_BIN"
  if [ ! -f "$LD_BIN" ]; then
    rm -f "$tmp"
    log "lockdis patch byte file missing: $LD_BIN"
    exit 1
  fi
  ld_off=$((HP_LOCKDIS_OFFSET))
  ld_orig=$(dd if="$tmp" bs=1 skip="$ld_off" count=4 2>/dev/null | od -An -tx1 | tr -d ' \t\r\n')
  if [ "$ld_orig" != "$HP_LOCKDIS_ORIG_HEX" ]; then
    rm -f "$tmp"
    log "lockdis orig bytes mismatch got=${ld_orig:-none} want=$HP_LOCKDIS_ORIG_HEX"
    exit 1
  fi
  tmp_ld="${DST}.ld.$$"
  rm -f "$tmp_ld"
  if ! head -c "$ld_off" "$tmp" > "$tmp_ld" ||
     ! cat "$LD_BIN" >> "$tmp_ld" ||
     ! tail -c +"$((ld_off + 5))" "$tmp" >> "$tmp_ld"; then
    rm -f "$tmp" "$tmp_ld"
    log "assemble lockdis patch failed"
    exit 1
  fi
  hp_md5_var "$tmp_ld"; got_ld=$HP_MD5
  if [ "$got_ld" != "$HP_LOCKDIS_PATCH_MD5" ]; then
    rm -f "$tmp" "$tmp_ld"
    log "lockdis patched md5 mismatch got=${got_ld:-none} want=$HP_LOCKDIS_PATCH_MD5"
    exit 1
  fi
  mv -f "$tmp_ld" "$tmp"
  got=$got_ld
fi

chmod 644 "$tmp" 2>/dev/null
chown 0:0 "$tmp" 2>/dev/null
chcon u:object_r:vendor_file:s0 "$tmp" 2>/dev/null
if ! mv -f "$tmp" "$DST"; then
  rm -f "$tmp"
  log "move patched lib failed"
  exit 1
fi
chmod 644 "$DST" 2>/dev/null
chown 0:0 "$DST" 2>/dev/null
chcon u:object_r:vendor_file:s0 "$DST" 2>/dev/null
rm -f "$DATA/hal_unsupported" 2>/dev/null
log "generated patched HAL from device original (orig=$orig patch=$got)"
exit 0
