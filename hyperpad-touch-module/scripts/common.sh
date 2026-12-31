#!/system/bin/sh
# 共享 shell 工具：提供常量、锁、日志与进程判断，供各脚本 source。
# 不执行业务流程；具体调用方以脚本目录为准。

HP_DATA=/data/adb/hyperpad_touch
HP_LOG_DIR=$HP_DATA/log
HP_LOCK=$HP_DATA/lock
HP_LOCKDIS_CONF=$HP_DATA/lockdis.conf
HP_TGT=/odm/lib64/libtouchreport_alg.so
# 仅保存偏移与补丁字节，运行时基于设备原厂 libtouchreport_alg.so 生成副本（格式见 hal_patch.conf）。
HP_PATCH_CONF=${MODDIR:-/data/adb/modules/hyperpad_touch}/lib/hal_patch.conf
HP_PALMD_BIN=${MODDIR:-/data/adb/modules/hyperpad_touch}/bin/palmd-arm64
# 可选低锁距补丁（get_lock_dis 出口 0x34ddc -> mov w0, #300），叠加在标准补丁之上。
HP_LOCKDIS_BASE_MD5=c8bb87dadf90367c83f0d883562d736e
HP_LOCKDIS_PATCH_MD5=77873f61b44fdf23636033123402b933
HP_LOCKDIS_OFFSET=0x34ddc
HP_LOCKDIS_ORIG_HEX=e003182a
HP_LOCKDIS_BIN=hal_patch_lockdis_80258052.bin

# 取文件 md5 写入全局 HP_MD5（无外层命令替换，节省子 shell 开销；失败时为空）。
hp_md5_var() {
  HP_MD5=
  [ -n "$1" ] || return 1
  _hp_m=$(md5sum "$1" 2>/dev/null) || return 1
  HP_MD5=${_hp_m%% *}
}

# 取文件 md5 并输出（供命令替换使用）。
hp_md5() {
  hp_md5_var "$1" && printf '%s\n' "$HP_MD5"
}

# 统计 /proc/self/mountinfo 中补丁库挂载层数（纯 shell 内建读取，避免 grep 进程开销）。
hp_hal_mount_count() {
  _hp_mc=0
  while IFS= read -r _hp_line; do
    case "$_hp_line" in
      *libtouchreport_alg*) _hp_mc=$((_hp_mc + 1)) ;;
    esac
  done < /proc/self/mountinfo 2>/dev/null
  printf '%s\n' "$_hp_mc"
}

# 是否存在补丁库挂载（0=有挂载，非0=无）。比 grep -q 少一次进程启动。
hp_hal_mounted() {
  [ -r /proc/self/mountinfo ] || return 1
  while IFS= read -r _hp_line; do
    case "$_hp_line" in
      *libtouchreport_alg*) return 0 ;;
    esac
  done < /proc/self/mountinfo
  return 1
}

# 停 palmd 或重启 HAL 前等屏幕抬手，避免释放 grab/重启时残留 DOWN 事件。
# 返回：0 空闲 / 1 超时或仍有触点 / 2 查询失败或缺少 palmd
hp_wait_touch_idle() {
  _hp_ms="${1:-3000}"
  [ -x "$HP_PALMD_BIN" ] || return 2
  "$HP_PALMD_BIN" --wait-idle "$_hp_ms" >/dev/null 2>&1
}

# 重启 touchfeature-service 并确认完成初始化：init 异步处理 ctl.restart，仅查
# pid 变化 + svc=running 过早，需继续等待新实例打开触控设备节点并额外静置，
# 确保初始化窗口完全落在 --guard 保护期内。返回 0=就绪；1=超时未确认。
hp_hal_restart_wait() {
  _hp_out=$(pidof vendor.xiaomi.hw.touchfeature-service 2>/dev/null)
  _hp_old=${_hp_out%% *}
  setprop ctl.restart touchfeature-service
  _hp_n=0
  while [ $_hp_n -lt 20 ]; do
    sleep 0.06
    _hp_out=$(pidof vendor.xiaomi.hw.touchfeature-service 2>/dev/null)
    _hp_cur=${_hp_out%% *}
    if [ -n "$_hp_cur" ] && [ "$_hp_cur" != "$_hp_old" ]; then
      if [ "$(getprop init.svc.touchfeature-service)" = "running" ]; then
        _hp_w=0
        while [ $_hp_w -lt 25 ]; do
          _hp_fds=$(ls -l "/proc/$_hp_cur/fd" 2>/dev/null)
          case "$_hp_fds" in
            */dev/input/event*)
              case "$_hp_fds" in
                */dev/xiaomi-touch*) break ;;
              esac
              ;;
          esac
          sleep 0.06
          _hp_w=$((_hp_w + 1))
        done
        if [ $_hp_w -lt 2 ]; then
          sleep 0.6
        else
          sleep 0.5
        fi
        return 0
      fi
    fi
    _hp_n=$((_hp_n + 1))
  done
  return 1
}

# 切换失败后的回滚：确保 HAL 补丁已挂载并拉起 palmd，使服务停在“可用”态而非半关状态。
# 调用方需已持有全局锁且 palmd 已停止。参数：目标 profile（full|casual）。
# 返回：0=已恢复；非 0=恢复失败（后续由 watchdog 在空闲时继续自愈）。
hp_restore_running() {
  _hp_prof="${1:-full}"
  case "$_hp_prof" in full|casual) ;; *) _hp_prof=full ;; esac
  hp_md5_var "$HP_TGT"; _hp_cur=$HP_MD5
  _hp_mounts=$(hp_hal_mount_count)
  if ! hp_hal_matches_desired_patch "$_hp_cur" || [ "$_hp_mounts" != "1" ]; then
    sh "${MODDIR}/scripts/hal_hook.sh" || return 1
  fi
  if ! pidof palmd-arm64 >/dev/null 2>&1; then
    sh "${MODDIR}/scripts/palmd_ctl.sh" start "$_hp_prof" || return 1
  fi
  return 0
}

# 按原厂库 md5 查询补丁配方，输出：patch_md5 offset orig_hex new_hex bin_name
hp_hal_entry_by_orig() {
  [ -n "$1" ] && [ -r "$HP_PATCH_CONF" ] || return 1
  while read -r _hp_o _hp_p _hp_off _hp_oh _hp_nh _hp_bn _hp_rest; do
    case "$_hp_o" in ''|\#*) continue ;; esac
    if [ "$_hp_o" = "$1" ] && [ -n "$_hp_bn" ]; then
      printf '%s %s %s %s %s\n' "$_hp_p" "$_hp_off" "$_hp_oh" "$_hp_nh" "$_hp_bn"
      return 0
    fi
  done < "$HP_PATCH_CONF"
  return 1
}

# 读取低锁距增强开关（lockdis.conf 中 low_lock_dis=1 时返回 0，否则返回 1）。
hp_lockdis_enabled() {
  [ -r "$HP_LOCKDIS_CONF" ] || return 1
  while IFS= read -r _hp_line; do
    case "$_hp_line" in
      low_lock_dis=1) return 0 ;;
    esac
  done < "$HP_LOCKDIS_CONF"
  return 1
}

hp_lockdis_val() {
  hp_lockdis_enabled && printf '1\n' || printf '0\n'
}

# 判断 md5 是否为 hal_patch.conf 中的标准补丁（仅 palm_process 旁路）。
hp_hal_is_base_patch_md5() {
  [ -n "$1" ] && [ -r "$HP_PATCH_CONF" ] || return 1
  while read -r _hp_o _hp_p _hp_off _hp_oh _hp_nh _hp_bn _hp_rest; do
    case "$_hp_o" in ''|\#*) continue ;; esac
    if [ -n "$_hp_bn" ] && [ "$_hp_p" = "$1" ]; then
      return 0
    fi
  done < "$HP_PATCH_CONF"
  return 1
}

# 判断 md5 是否为任一已知补丁库（标准补丁或叠加低锁距增强补丁）。
hp_hal_is_patch_md5() {
  [ -n "$1" ] || return 1
  [ "$1" = "$HP_LOCKDIS_PATCH_MD5" ] && return 0
  hp_hal_is_base_patch_md5 "$1"
}

# 判断 md5 是否与当前 lockdis.conf 期望的补丁形态一致。
hp_hal_matches_desired_patch() {
  [ -n "$1" ] || return 1
  if hp_lockdis_enabled; then
    [ "$1" = "$HP_LOCKDIS_PATCH_MD5" ]
  else
    hp_hal_is_base_patch_md5 "$1"
  fi
}

# 判断 md5 是否为已知原厂库（受支持的系统版本）的 md5。
hp_hal_is_orig_md5() {
  [ -n "$1" ] && [ -r "$HP_PATCH_CONF" ] || return 1
  while read -r _hp_o _hp_p _hp_off _hp_oh _hp_nh _hp_bn _hp_rest; do
    case "$_hp_o" in ''|\#*) continue ;; esac
    if [ -n "$_hp_bn" ] && [ "$_hp_o" = "$1" ]; then
      return 0
    fi
  done < "$HP_PATCH_CONF"
  return 1
}

# 默认都关，在 /data/adb/hyperpad_touch/log.conf 设 1 开启：
#   worklog=1   系统与服务切换日志
#   strokelog=1 触摸与判定日志（palmd_ctl.sh 启动时生效）
HP_LOG_CONF=$HP_DATA/log.conf

# 读取日志开关（纯 shell 内建，避免每次 hp_log 都起 grep 进程）。
hp_log_flag() {
  [ -r "$HP_LOG_CONF" ] || return 1
  while IFS= read -r _hp_line; do
    case "$_hp_line" in
      "$1=1") return 0 ;;
    esac
  done < "$HP_LOG_CONF"
  return 1
}

hp_worklog_enabled() {
  hp_log_flag worklog
}

hp_strokelog_enabled() {
  hp_log_flag strokelog
}

# 写工作日志：hp_log <tag> <message> [logfile=ctl.log]；未开启工作日志时直接返回。
hp_log() {
  hp_worklog_enabled || return 0
  [ -d "$HP_LOG_DIR" ] || mkdir -p "$HP_LOG_DIR" 2>/dev/null
  echo "$(date '+%m-%d %H:%M:%S') $1: $2" >> "$HP_LOG_DIR/${3:-ctl.log}"
}

# 目录锁：
#   - 持有者把 pid 写入锁目录；等待方发现持有进程已不存在可立即回收（脚本被强杀残留锁不会死等）；
#   - 持有进程仍存活时一直等待、不按固定超时抢锁（切换守卫可能在等用户抬手而耗时较长）；
#   - 兼容无 pid 文件的旧锁：等待 20s 后按 stale 回收，避免升级瞬间死锁。
hp_lock_acquire() {
  n=0
  while ! mkdir "$HP_LOCK" 2>/dev/null; do
    holder=$(cat "$HP_LOCK/pid" 2>/dev/null)
    if [ -n "$holder" ] && ! kill -0 "$holder" 2>/dev/null; then
      rm -rf "$HP_LOCK" 2>/dev/null
      continue
    fi
    sleep 0.2
    n=$((n+1))
    if [ -z "$holder" ] && [ $n -ge 100 ]; then
      rm -rf "$HP_LOCK" 2>/dev/null
      n=0
    fi
  done
  echo $$ > "$HP_LOCK/pid" 2>/dev/null
}

hp_lock_release() {
  rm -rf "$HP_LOCK" 2>/dev/null
}

# 全局服务开关是否关闭：运行期 disable 或模块标记。
# 调用方需先定义 MODDIR。
hp_service_disabled() {
  [ -f "$HP_DATA/disable" ] || [ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ]
}

# 判断指定 pid 是否仍是匹配 pattern 的进程（防 pid 复用后误杀）。
hp_pid_matches() {
  [ -n "$1" ] && [ -d "/proc/$1" ] && \
    tr '\0' ' ' < "/proc/$1/cmdline" 2>/dev/null | grep -q "$2"
}
