#!/system/bin/sh
MODDIR=$(cd "${0%/*}/.." && pwd)
. "$MODDIR/common.sh"

# A kernel lock is released on exit and after crashes. Readers never create state.
lock_control() { flock -n 9 || { echo '操作进行中或文件锁不可用，请稍后重试'; return 75; }; }
restore_bpp() {
  [ -f "$RUN/original_bpp" ] || return 0
  saved=$(cat "$RUN/original_bpp")
  case "$saved" in 18|24|30|36|48)
    d=$(find_drm_dp)
    [ -n "$d" ] && printf '%s\n' "$saved" > "$d/max_bpp" && rm -f "$RUN/original_bpp"
    ;;
    *) return 1 ;;
  esac
}
cmd_stop() {
  touch "$RUN/stopping" || return 1
  stop_failed=0
  sh "$MODDIR/bin/pace120.sh" internal-off || { log '✗ 自动调度撤销失败'; stop_failed=1; }
  set_hdmi_cfg '' || { log '✗ 无法清除 vendor.display.hdmi_cfg_idx'; stop_failed=1; }
  restore_bpp || { log '✗ 无法恢复原始 max_bpp'; stop_failed=1; }
  # Keep hold/stopping and each helper's restoration marker on partial failure.
  [ "$stop_failed" -eq 0 ] || return 1
  rm -f "$STATE/hold" "$RUN/hold.generation" "$RUN/stopping" "$RUN/auto_pace_paused" || return 1
  if [ "$(connector_status)" = disconnected ]; then update_desc 未连接; else update_desc 已停止; fi
  log '已停止（已撤销覆盖，无注入进程）'
}
select_target() {
  cap=$1
  fixed_file=
  if [ -f "$STATE/fixed" ]; then fixed_file="$STATE/fixed"
  elif [ -f "$MODDIR/fixed" ]; then fixed_file="$MODDIR/fixed"; fi
  if [ -n "$fixed_file" ]; then
    set -- $(cat "$fixed_file")
    [ "$#" -eq 3 ] && valid_mode "$1" "$2" "$3" 24 || return 1
    printf '%s %s %s\n' "$1" "$2" "$3"
    return
  fi
  edid_modes "$D" | awk -v cap="$cap" -v pref="$(read_pref)" '
    $4<=cap {px=$1*$2; a=(pref=="refresh"?$3:px); b=(pref=="refresh"?px:$3)
      if(a>best || (a==best && b>second)) {best=a; second=b; w=$1; h=$2; hz=$3}}
    END {if(w) print w,h,hz}'
}
request_apply() {
  printf '%s\n' "$BPP" > "$D/max_bpp" || { log '✗ 写入 max_bpp 失败'; return 1; }
  set_hdmi_cfg "${W}:${H}:${HZ}" || { log '✗ 设置 vendor.display.hdmi_cfg_idx 失败'; return 1; }
  printf '0\n' > "$D/hpd" || { log '✗ 触发软 HPD 断开失败'; return 1; }
  sleep 1
  printf '1\n' > "$D/hpd" || { log '✗ 触发软 HPD 重连失败'; return 1; }
  i=0
  while [ "$i" -lt 20 ]; do
    if ext_connected; then
      set -- $(read_stream "$D")
      if [ "$1" = "${W}x${H}@${HZ}Hz" ] && [ "$2" = "$BPP" ]; then
        log "✓ 零注入切换成功 ${W}x${H}@${HZ}Hz ${BPP}bpp"
        return 0
      fi
    fi
    sleep 0.5
    i=$((i+1))
  done
  log "✗ 驱动状态未匹配目标，实际 $(read_stream "$D")"
  return 1
}
# A ready record is published only by the holder of watch.lock. PID start time
# prevents stale records and PID reuse from acknowledging a new generation.
watch_start() {
  watch_stat=$(cat "/proc/$1/stat" 2>/dev/null) || return 1
  printf '%s\n' "${watch_stat##*) }" | awk '{print $20}'
}
watch_ready() {
  [ -f "$RUN/watch.ready" ] || return 1
  set -- $(cat "$RUN/watch.ready")
  [ "$#" -eq 3 ] && [ "$3" = "$generation" ] || return 1
  case "$1:$2" in *[!0-9:]*|:*|*:) return 1 ;; esac
  kill -0 "$1" 2>/dev/null && [ "$(watch_start "$1")" = "$2" ] || return 1
  # Verify this process owns the actual lock, rather than treating every
  # flock error (including bad descriptors) as evidence of a healthy guard.
  [ "$(readlink "/proc/$1/fd/8")" = "$RUN/watch.lock" ] &&
    grep -Eq '^lock:.*FLOCK[[:space:]]+ADVISORY[[:space:]]+WRITE[[:space:]]' "/proc/$1/fdinfo/8"
}
ensure_watch() {
  generation=$(cat "$RUN/hold.generation") || return 1
  watch_ready && return 0
  setsid sh "$MODDIR/bin/worker.sh" "$MODDIR/bin/holdwatch.sh" > "$RUN/watch.log" 2>&1 8>&- 9>&- &
  watch_wait=0
  while [ "$watch_wait" -lt 120 ]; do
    watch_ready && return 0
    sleep 0.1
    watch_wait=$((watch_wait+1))
  done
  log '✗ 保持守护未确认接管当前目标'
  return 1
}
cmd_apply() {
  is_recover=0
  if [ "${1:-}" = recover ]; then
    is_recover=1
    [ -f "$STATE/hold" ] || return 2
    set -- $(cat "$STATE/hold")
  fi
  [ "$#" -eq 0 ] || { [ "$#" -ge 3 ] && [ "$#" -le 4 ] && valid_mode "$1" "$2" "$3" "${4:-24}"; } || { log '✗ 参数无效，格式 W H Hz [24|30]'; return 2; }
  ext_connected || { update_desc 未连接; log '✗ 未检测到外接显示器'; return 2; }
  [ ! -f "$RUN/stopping" ] || { log '✗ 需先完成停止操作'; return 4; }
  D=$(find_drm_dp)
  [ -n "$D" ] || { log '✗ 无 drm_dp'; return 3; }
  [ -w "$D/hpd" ] && [ -w "$D/max_bpp" ] || { log '✗ 缺少可写的 drm_dp/hpd 或 max_bpp 节点'; return 3; }
  budget=$(link_budget "$D") || { log '✗ 无有效链路速率或 lane 数'; return 3; }
  W=$1; H=$2; HZ=$3; BPP=${4:-24}
  set -- $budget
  raw=$4; [ "$BPP" = 30 ] && raw=$5
  cap=$(cap_clock "$raw" "$(phone_cap "$D")" "$(dock_cap)")
  if [ -z "$W" ]; then
    target=$(select_target "$cap") || return 3
    set -- $target; W=$1; H=$2; HZ=$3
  fi
  valid_mode "$W" "$H" "$HZ" "$BPP" || { log '✗ EDID 无可用模式'; return 3; }
  edid_modes "$D" | awk -v w="$W" -v h="$H" -v hz="$HZ" -v cap="$cap" '$1==w && $2==h && $3==hz && $4<=cap {ok=1} END {exit !ok}' || { log '✗ 目标超预算或 EDID 未提供'; return 3; }
  sh "$MODDIR/bin/pace120.sh" internal-off || return 4
  if [ ! -f "$RUN/original_bpp" ]; then
    old=$(max_bpp "$D")
    case "$old" in 18|24|30|36|48) echo "$old" > "$RUN/original_bpp" ;; *) log '✗ 无法保存原始 max_bpp'; return 4 ;; esac
  fi
  rm -f "$STATE/hold"
  if ! request_apply ||
     ! { printf '%s %s %s %s\n' "$W" "$H" "$HZ" "$BPP" > "$STATE/hold.tmp" &&
         printf '%s\n' "hold$(date +%s)-$$" > "$RUN/hold.generation.tmp" &&
         mv -f "$RUN/hold.generation.tmp" "$RUN/hold.generation" &&
         mv -f "$STATE/hold.tmp" "$STATE/hold"; }; then
    rm -f "$STATE/hold.tmp"
    cmd_stop || log '✗ 清理未完成，请再次执行 stop 或重启'
    update_desc 切换失败
    return 6
  fi
  if ! ensure_watch; then
    cmd_stop || log '✗ 清理未完成，请再次执行 stop 或重启'
    update_desc 切换失败
    return 6
  fi
  # Recovery belongs to the existing hold, so preserves its manual pause.
  # Call the helper directly under FD 9; never recurse through the controller.
  [ "$is_recover" = 1 ] || rm -f "$RUN/auto_pace_paused"
  sh "$MODDIR/bin/pace120.sh" reconcile || log '⚠ 显示切换已成功；自动调度核验失败，稍后重试'
  update_desc "已保持 ${W}x${H}@${HZ}Hz ${BPP}bpp"
  log '已进入保持，显示器断开连续 30 秒后退出'
}
cmd_selfcheck() {
  echo "设备 $(getprop ro.product.device) / $(getprop ro.build.version.incremental)"
  echo '运行模式 零注入（无 frida-inject）'
  echo "DP $(connector_status)"
  echo "属性 hdmi_cfg_idx=$(getprop vendor.display.hdmi_cfg_idx) pluggable_high_fps=$(getprop vendor.display.support_builtin_high_fps_when_pluggable_connected)"
  root=$(find_debugfs)
  echo 'DRM 当前驱动模式'
  if [ -n "$root" ]; then
    awk '/^crtc\[/ {crtc=$0} /^[[:space:]]*mode:/ && !/mode: ""/ {print crtc; print}' "$root/dri/0/state" 2>/dev/null
    echo "DP码流 $(read_stream "$root/drm_dp")"
  else echo 'debugfs 不可用'; fi
  echo 'SF 当前模式与策略上限'
  timeout 5 dumpsys SurfaceFlinger | awk '
    /^Display [0-9]+$/ {section=$0; enabled=!seen[section]++; next}
    /^[^[:space:]]/ {enabled=0}
    enabled && /^[[:space:]]+(connectionType=|renderRate=|activeMode=|displayManagerPolicy=)/ {print section " " $0}'
  echo "调度状态 $(sh "$MODDIR/bin/pace120.sh" ui-state 2>/dev/null)"
  if [ -f "$STATE/hold" ]; then echo "保持目标 $(cat "$STATE/hold")"; else echo '保持关闭'; fi
  echo '策略与面板读数无法代表应用实际产帧率'
}

case "$1" in
  selfcheck|status) cmd_selfcheck ;;
  apply|recover|stop|toggle|pace120)
    # mksh closes descriptors opened by a standalone exec before child commands.
    # A descriptor inherited by a re-executed shell remains available to flock.
    if [ "$DPX_CONTROL_LOCK" != "$MODDIR" ]; then
      mkdir -p "$STATE" "$RUN" && chmod 700 "$STATE" "$RUN" || exit 1
      DPX_CONTROL_LOCK="$MODDIR" exec sh "$0" "$@" 9> "$RUN/control.lock"
    fi
    # Only the launch handshake consumes this marker; child controllers must
    # acquire a fresh lock rather than assume they received FD 9.
    unset DPX_CONTROL_LOCK
    lock_control || exit $?
    op=$1; shift
    case "$op" in
      stop) cmd_stop ;;
      pace120) sh "$MODDIR/bin/pace120.sh" "$@" ;;
      apply) cmd_apply "$@" ;;
      recover) cmd_apply recover ;;
      toggle) if [ -f "$STATE/hold" ]; then cmd_stop; else cmd_apply; fi ;;
    esac
    ;;
  *) echo 'usage dpxctl.sh apply [W H Hz BPP] | stop | status | selfcheck | pace120 on|off|status|reconcile|preference on|off'; exit 2 ;;
esac
