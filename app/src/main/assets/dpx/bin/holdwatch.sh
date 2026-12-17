#!/system/bin/sh
MODDIR=$(cd "${0%/*}/.." && pwd)
. "$MODDIR/common.sh"
[ -d "$RUN" ] || exit 0
# The controller closes FD 9 before spawning us. Do not pass its lock marker
# to the controller when invoking stop/recover from the watchdog.
unset DPX_CONTROL_LOCK
if [ "$DPX_WATCH_LOCK" != "$MODDIR" ]; then
  DPX_WATCH_LOCK="$MODDIR" exec sh "$0" "$@" 8> "$RUN/watch.lock" 9> "$RUN/control.lock"
fi
unset DPX_WATCH_LOCK
flock -n 8 || exit 1
watch_stat=$(cat "/proc/$$/stat") || exit 1
WATCH_START=$(printf '%s\n' "${watch_stat##*) }" | awk '{print $20}')
watch_publish() {
  [ -f "$STATE/hold" ] || return 0
  generation=$(cat "$RUN/hold.generation" 2>/dev/null) || return 0
  [ -n "$generation" ] || return 1
  [ "$generation" != "$PUBLISHED_GENERATION" ] || return 0
  printf '%s %s %s\n' "$$" "$WATCH_START" "$generation" > "$RUN/watch.ready.$$" &&
    mv -f "$RUN/watch.ready.$$" "$RUN/watch.ready" || return 1
  PUBLISHED_GENERATION=$generation
}
watch_retire() {
  # Decide handoff under the same lock as apply/stop. Release watch first so
  # the next controller can always spawn a successor after acquiring control.
  flock -n 9 || return 0
  if [ ! -f "$STATE/hold" ]; then
    rm -f "$RUN/watch.ready"
    flock -u 8
    exit 0
  fi
  flock -u 9
}
watch_child() {
  # Recovery must not wait for this watch to acknowledge while we wait for it.
  # Only one asynchronous controller may be outstanding from this guard.
  if [ -n "$CONTROL_CHILD" ] && kill -0 "$CONTROL_CHILD" 2>/dev/null; then return; fi
  [ -z "$CONTROL_CHILD" ] || wait "$CONTROL_CHILD" 2>/dev/null
  sh "$MODDIR/bin/dpxctl.sh" "$@" 8>&- 9>&- &
  CONTROL_CHILD=$!
}
CONTROL_CHILD=
MISS_SINCE=0
LAST_FIX=0
LAST_PACE=0
PACE_INTERVAL=10
# Poll the generation faster than the five-second health audit. Publishing is
# independent of control.lock, including while our own recover waits for ready.
WATCH_TICK=0
while :; do
  if [ ! -f "$STATE/hold" ]; then watch_retire; sleep 1; continue; fi
  watch_publish || exit 1
  sleep 1
  WATCH_TICK=$((WATCH_TICK+1))
  [ "$WATCH_TICK" -ge 5 ] || continue
  WATCH_TICK=0
  [ -f "$STATE/hold" ] || continue
  if [ -f "$RUN/stopping" ]; then
    watch_child stop
    continue
  fi
  NOW=$(date +%s)
  state=$(connector_status)
  if [ "$state" = disconnected ]; then
    [ "$MISS_SINCE" -gt 0 ] || MISS_SINCE=$NOW
    if [ "$((NOW - MISS_SINCE))" -ge 30 ]; then
      watch_child stop
    fi
    continue
  fi
  # Unknown connector state does not prove continuous disconnection.
  MISS_SINCE=0
  [ "$state" = connected ] || continue
  set -- $(cat "$STATE/hold")
  [ "$#" -eq 4 ] && valid_mode "$1" "$2" "$3" "$4" || exit 1
  target="$1x$2@$3"Hz
  bpp=$4
  D=$(find_drm_dp)
  set -- $(read_stream "$D")
  healthy=1
  [ "$1" = "$target" ] && [ "$2" = "$bpp" ] || healthy=0
  # Audit scheduling even when mode is healthy. Ignore control lock contention (75).
  if [ "$((NOW - LAST_PACE))" -ge "$PACE_INTERVAL" ]; then
    LAST_PACE=$NOW
    rc=0
    pace_out=$(sh "$MODDIR/bin/dpxctl.sh" pace120 reconcile 8>&- 9>&-) || rc=$?
    if [ "$rc" -eq 0 ]; then
      PACE_INTERVAL=10
      [ -z "$pace_out" ] || log "$pace_out"
    elif [ "$rc" -ne 75 ]; then
      PACE_INTERVAL=30
      log "⚠ 自动调度核验失败（30秒后重试）：$pace_out"
    fi
  fi
  [ "$healthy" -eq 1 ] && continue
  if [ "$((NOW - LAST_FIX))" -ge 60 ]; then
    LAST_FIX=$NOW
    # Re-resolve target under controller's exclusive lock.
    watch_child recover
  fi
done
