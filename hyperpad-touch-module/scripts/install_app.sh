#!/system/bin/sh
# 安装/更新模块内置 HyperPalm APK，仅在 APK 变更或未安装时执行。
MODDIR=$(cd "$(dirname "$0")/.." 2>/dev/null && pwd)
. "$MODDIR/scripts/common.sh"
DATA=$HP_DATA
APK="$MODDIR/app/HyperPadTouch.apk"
PKG=top.hyperpad.touch
log() { hp_log "install_app" "$*" boot.log; }

[ -f "$APK" ] || { log "apk missing: $APK"; exit 1; }
hp_md5_var "$APK"; md5=$HP_MD5
old=$(cat "$DATA/app.md5" 2>/dev/null)
if [ "$md5" = "$old" ] && pm path "$PKG" >/dev/null 2>&1; then
  exit 0
fi

# 等待系统包管理服务就绪（最多 120 秒）
n=0
while [ $n -lt 120 ]; do
  pm path android >/dev/null 2>&1 && break
  sleep 1
  n=$((n+1))
done
# system_server 无法读取 /data/adb/modules（adb_data_file 标签），先转存到 /data/local/tmp 再安装
TMP=/data/local/tmp/HyperPadTouch.apk
cp -f "$APK" "$TMP"
chmod 644 "$TMP"
out=$(pm install -r --user 0 "$TMP" 2>&1)
rc=$?
rm -f "$TMP"
log "pm install rc=$rc out=$(echo "$out" | tr '\n' ' ')"
if [ $rc -eq 0 ] || echo "$out" | grep -qi "Success"; then
  echo "$md5" > "$DATA/app.md5"
  chmod 644 "$DATA/app.md5" 2>/dev/null
  log "app installed/updated ($PKG)"
  exit 0
fi
log "app install failed"
exit 1
