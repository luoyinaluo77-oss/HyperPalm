#!/system/bin/sh

# 须在 init 全局 mount namespace 执行（同 ctl.sh）。
case "$0" in
  /*) _HP_SELF="$0" ;;
  *)  _HP_SELF="$(cd "$(dirname "$0")" 2>/dev/null && pwd)/$(basename "$0")" ;;
esac
if [ "${HYPERPAD_GLOBAL_NS:-0}" != "1" ] && [ -x /system/bin/nsenter ] && [ -r /proc/1/ns/mnt ]; then
  export HYPERPAD_GLOBAL_NS=1
  exec /system/bin/nsenter -t 1 -m /system/bin/sh "$_HP_SELF" "$@"
fi

# 仅启动/停止 palmd，不处理 HAL。用法：palmd_ctl.sh start [full|casual] | stop
MODDIR=$(cd "$(dirname "$0")/.." 2>/dev/null && pwd)
. "$MODDIR/scripts/common.sh"
DATA=$HP_DATA
mkdir -p "$HP_LOG_DIR"
log() { hp_log "palmd[$1]" "$2" ctl.log; }

case "$1" in
  start)
    mode="${2:-full}"
    case "$mode" in
      full|casual) ;;
      *) mode=full ;;
    esac
    chmod 755 "$MODDIR/bin/palmd-arm64" 2>/dev/null
    if pidof palmd-arm64 >/dev/null 2>&1; then
      log start "already running pid=$(pidof palmd-arm64)"
      exit 0
    fi
    # 日志默认关闭：strokelog=1 写 log/stroke/，worklog=1 写 log/palmd.log，其余丢弃
    if hp_strokelog_enabled; then
      SDIR="$HP_LOG_DIR/stroke"
      mkdir -p "$SDIR"
      # 每次启动保留当前与上一份，避免开发模式长期占用 /data
      [ -f "$SDIR/raw.evrec" ] && mv -f "$SDIR/raw.evrec" "$SDIR/raw.prev.evrec" 2>/dev/null
      [ -f "$SDIR/decision.log" ] && mv -f "$SDIR/decision.log" "$SDIR/decision.prev.log" 2>/dev/null
      [ -f "$SDIR/context.log" ] && mv -f "$SDIR/context.log" "$SDIR/context.prev.log" 2>/dev/null
      OUT="$SDIR/decision.log"
      set -- -v -r "$SDIR/raw.evrec" -m "$mode"
    elif hp_worklog_enabled; then
      mkdir -p "$HP_LOG_DIR"
      OUT="$HP_LOG_DIR/palmd.log"
      set -- -m "$mode"
    else
      OUT=/dev/null
      set -- -m "$mode"
    fi
    "$MODDIR/bin/palmd-arm64" "$@" >> "$OUT" 2>&1 &
    _pid=$!
    sleep 0.1
    if kill -0 "$_pid" 2>/dev/null; then
      log start "started mode=$mode pid=$_pid"
      exit 0
    fi
    log start "start failed"
    exit 1
    ;;
  stop)
    pids=$(pidof palmd-arm64 2>/dev/null)
    if [ -n "$pids" ]; then
      # 仍有触点按下时不发 SIGTERM，避免释放 grab 时残留 DOWN
      if ! hp_wait_touch_idle 3000; then
        log stop "touch active or idle query failed, abort stop"
        exit 3
      fi
      kill -TERM $pids 2>/dev/null
      # 最多等 8s 待 palmd 抬手退出
      n=0
      while [ $n -lt 160 ] && kill -0 $pids 2>/dev/null; do
        sleep 0.05
        n=$((n+1))
      done
      if kill -0 $pids 2>/dev/null; then
        # 超时仍未退出时返回 3，由上层中止切换且不改标记
        log stop "palmd waiting touch up pid=$pids"
        exit 3
      fi
      log stop "stopped"
      exit 0
    else
      log stop "not running"
      exit 0
    fi
    ;;
  *) echo "usage: $0 start|stop"; exit 2;;
esac
