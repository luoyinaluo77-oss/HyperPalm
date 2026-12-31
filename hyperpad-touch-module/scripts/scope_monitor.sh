#!/system/bin/sh
# 前台应用作用域监控：按 scope.conf 在 full / casual / stock 间切换。
# 全局服务关闭或 HAL 不在白名单时待机。
MODDIR=$(cd "$(dirname "$0")/.." 2>/dev/null && pwd)
. "$MODDIR/scripts/common.sh"
DATA=$HP_DATA
CONF=$DATA/scope.conf
LOG=$HP_LOG_DIR/scope.log
PIDFILE=$DATA/scope_monitor.pid
MON_LOCK=$DATA/scope_monitor.lock
mkdir -p "$HP_LOG_DIR"

# 单实例原子目录锁，防止 service.sh 与 ctl.sh 并发拉起双实例
if ! mkdir "$MON_LOCK" 2>/dev/null; then
  old=$(cat "$PIDFILE" 2>/dev/null)
  if hp_pid_matches "$old" "scope_monitor.sh"; then
    exit 0
  fi
  # 持有者已不存在（被 kill -9 / 异常退出）：回收陈旧锁后重试一次
  rm -rf "$MON_LOCK" 2>/dev/null
  if ! mkdir "$MON_LOCK" 2>/dev/null; then
    exit 0
  fi
fi
echo $$ > "$PIDFILE"

cleanup() {
  if [ "$(cat "$PIDFILE" 2>/dev/null)" = "$$" ]; then rm -f "$PIDFILE"; fi
  rmdir "$MON_LOCK" 2>/dev/null
}
trap cleanup EXIT
trap 'exit 0' INT TERM

log() { hp_log "monitor" "$*" scope.log; }

# 读取当前前台包名；解析失败返回空串（调用方保持上一次决策）。
front_pkg() {
  p=$(dumpsys activity activities 2>/dev/null \
    | grep -m1 'ResumedActivity' \
    | sed -n 's/.* \([A-Za-z0-9_.]*\)\/[^ ]*.*/\1/p')
  if [ -z "$p" ]; then
    p=$(dumpsys window 2>/dev/null \
      | grep -m1 'mCurrentFocus' \
      | sed -n 's/.* \([A-Za-z0-9_.]*\)\/.*/\1/p')
  fi
  echo "$p"
}

last_pid=""
cooldown=0
last_ctx=""

# 笔迹日志开启时记录前台包名与屏幕方向到 log/stroke/context.log
current_rotation() {
  dumpsys window displays 2>/dev/null | sed -n 's/.*mCurrentRotation=\([^ ]*\).*/\1/p' | head -1
}

now_uptime_ms() {
  u=$(cut -d' ' -f1 /proc/uptime 2>/dev/null)
  s=${u%%.*}
  cs=${u#*.}
  [ "$cs" = "$u" ] && cs=0
  cs=$(printf '%s' "$cs" | cut -c1-2 | sed 's/^0*//')
  [ -z "$s" ] && s=0
  [ -z "$cs" ] && cs=0
  echo $((s * 1000 + cs * 10))
}

log_stroke_context() {
  if ! hp_strokelog_enabled; then
    last_ctx=""
    return 0
  fi
  [ -n "$1" ] || return 0
  rot=$(current_rotation)
  mode=$(cat "$DATA/scope_mode" 2>/dev/null)
  ctx="pkg=$1 rot=${rot:-unknown} mode=${mode:-unknown}"
  if [ "$ctx" != "$last_ctx" ]; then
    mkdir -p "$HP_LOG_DIR/stroke" 2>/dev/null
    echo "$(date '+%m-%d %H:%M:%S') up_ms=$(now_uptime_ms) $ctx" >> "$HP_LOG_DIR/stroke/context.log"
    last_ctx="$ctx"
  fi
}

while true; do
  sleep 0.6

  # 全局开关关闭 -> 监控待机（ctl/watchdog 负责保持原厂触控）
  if hp_service_disabled; then
    last_pid=""
    cooldown=0
    continue
  fi

  # 当前原厂 HAL 版本不在补丁配方白名单 -> 保持原厂触控待机（避免反复重试/重启 HAL）
  if [ -f "$DATA/hal_unsupported" ]; then
    last_pid=""
    cooldown=0
    continue
  fi

  if [ ! -f "$CONF" ]; then
    cp -f "$MODDIR/scope.conf" "$CONF" 2>/dev/null || printf 'global 1\ncom.miui.notes 1 casual\n' > "$CONF"
  fi

  global=$(awk '$1=="global"{print $2; exit}' "$CONF" 2>/dev/null)
  [ -z "$global" ] && global=1

  pkg=""
  if [ "$global" = "1" ]; then
    want="full"
  else
    pkg=$(front_pkg)
    if [ -z "$pkg" ]; then
      # 暂时读不到前台（系统忙碌/锁屏切换）时保持上一次决策，避免误切 stock
      continue
    fi
    entry=$(awk -v p="$pkg" '$1==p && $2!="global" {print $2" "$3; exit}' "$CONF" 2>/dev/null)
    if [ -z "$entry" ]; then
      en=0
      fb=casual
    else
      en=${entry%% *}
      fb=${entry#* }
    fi
    if [ "$en" = "1" ]; then
      want="full"
    elif [ "$fb" = "stock" ]; then
      want="stock"
    else
      want="casual"
    fi
  fi

  # 记录上下文（仅笔迹日志开启时；global=1 时 pkg 仍为空，则由函数查询前台包名）
  ctx_pkg="$pkg"
  if hp_strokelog_enabled && [ -z "$ctx_pkg" ]; then
    ctx_pkg=$(front_pkg)
  fi
  log_stroke_context "$ctx_pkg"

  pid=$(pidof palmd-arm64 2>/dev/null)
  applied=$(cat "$DATA/scope_mode" 2>/dev/null)
  need=0
  case "$want" in
    full|casual)
      if [ "$want" != "$applied" ] || [ -z "$pid" ]; then
        need=1
      elif [ -n "$last_pid" ] && [ "$last_pid" != "$pid" ]; then
        # palmd 被 watchdog/手动重启过 -> 重新下发当前 profile
        need=1
      fi
      ;;
    stock)
      if [ "$want" != "$applied" ] || [ -n "$pid" ] || [ ! -f "$DATA/scope_stock" ]; then
        need=1
      fi
      ;;
  esac

  if [ "$need" = "1" ] && [ "$cooldown" -le 0 ]; then
    sh "$MODDIR/scripts/scope_ctl.sh" "$want"
    rc=$?
    newpid=$(pidof palmd-arm64 2>/dev/null)
    newapplied=$(cat "$DATA/scope_mode" 2>/dev/null)
    log "pkg=${pkg:-ALL} want=$want rc=$rc applied=$newapplied pid=${newpid:-0}"
    if [ "$rc" != "0" ] || [ "$newapplied" != "$want" ]; then
      cooldown=4
    else
      cooldown=0
    fi
    last_pid="$newpid"
    pid="$newpid"
  else
    if [ "$cooldown" -gt 0 ]; then cooldown=$((cooldown-1)); fi
    last_pid="$pid"
  fi
done
