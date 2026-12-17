#!/system/bin/sh
# Scheduling state only; this interface does not measure application FPS.
MODDIR=$(cd "${0%/*}/.." && pwd)
. "$MODDIR/common.sh"
HASH=43598f06ca2c3c96b9eb243e4acb177a5ee77c01794d1cbac92c3934ae32c40e
OWNER="$RUN/pace120.owner"
PAUSE="$RUN/auto_pace_paused"
pref() {
  if [ -f "$STATE/auto_pace120" ]; then
    [ "$(cat "$STATE/auto_pace120" 2>/dev/null)" = 0 ] && echo 0 || echo 1
  elif [ -f "$MODDIR/auto_pace120" ]; then
    [ "$(cat "$MODDIR/auto_pace120" 2>/dev/null)" = 0 ] && echo 0 || echo 1
  else
    echo 1
  fi
}
sf_identity() {
  p=$(pidof surfaceflinger)
  case "$p" in ''|*[!0-9]*) return 1 ;; esac
  # comm may contain spaces or parentheses; field 22 follows the final ') '.
  start=$(sed 's/^.*) //' "/proc/$p/stat" 2>/dev/null | awk '{print $20}')
  case "$start" in ''|*[!0-9]*) return 1 ;; esac
  printf '%s %s\n' "$p" "$start"
}
verified() {
  firmware_ok || return 1
  sum=$(sha256sum /system_ext/lib64/libsurfaceflinger.so) || return 1
  [ "${sum%% *}" = "$HASH" ] || return 1
  service list | grep -Eq '[[:space:]]SurfaceFlingerAIDL: \[android.gui.ISurfaceComposer\]'
}
eligible() {
  [ ! -f "$RUN/stopping" ] && [ -f "$STATE/hold" ] && ext_connected || return 1
  set -- $(cat "$STATE/hold")
  [ "$#" -eq 4 ] && valid_mode "$1" "$2" "$3" "$4" || return 1
  target="${1}x${2}@${3}Hz"
  bpp=$4
  d=$(find_drm_dp)
  [ -n "$d" ] || return 1
  set -- $(read_stream "$d")
  [ "$1" = "$target" ] && [ "$2" = "$bpp" ]
}
snapshot() {
  identity=$(sf_identity) || identity=
  # Parse the full SF dump in a stream: Android's external printf has a small
  # argv limit. Sentinels also preserve missing fields without temporary files.
  values=$({ timeout 5 dumpsys SurfaceFlinger || echo '#DPX_DUMP_FAILED'; } | awk -F= '
    /^#DPX_DUMP_FAILED$/ {failed=1}
    /^[[:space:]]*forcedPacesetterDisplayId=/ && !f++ {gsub(/[[:space:]]/,"",$2); forced=$2}
    /^[[:space:]]*pacesetterDisplayId=/ && !a++ {gsub(/[[:space:]]/,"",$2); actual=$2}
    END {if(failed) print "? ?"; else print (forced?forced:"?"), (actual?actual:"?")}')
  set -- $values
  active=${1:-?}
  actual=${2:-?}
  owned=0; owner_id=
  if [ -n "$identity" ] && [ -f "$OWNER" ]; then
    read -r owner_id owner_pid owner_start extra < "$OWNER"
    [ -z "$extra" ] && [ "$owner_pid $owner_start" = "$identity" ] && owned=1
  fi
  state=unknown
  [ -n "$identity" ] && [ "$(sf_identity)" = "$identity" ] || return 0
  case "$actual" in ''|*[!0-9]*) return 0 ;; esac
  case "$active" in
    nullopt) state=auto ;;
    ''|*[!0-9]*) ;;
    *) state=other
       if [ "$owned" = 1 ] && [ "$active" = "$owner_id" ]; then
         state=unknown
         [ "$actual" != "$active" ] || state=on
       fi ;;
  esac
}
ui_state() {
  snapshot
  ready=0; paused=0
  [ ! -f "$PAUSE" ] || paused=1
  if [ "$state" = auto ] && eligible && verified; then ready=1; fi
  printf '#PACE120 %s %s %s %s %s\n' "$state" "$ready" "$owned" "$(pref)" "$paused"
}
turn_off() {
  [ -f "$OWNER" ] || return 0
  snapshot
  # An owner from another SF lifetime cannot authorize changing this SF.
  [ -n "$identity" ] || { echo '✗ 无法核验 SurfaceFlinger 身份'; return 4; }
  if [ "$owned" != 1 ]; then rm -f "$OWNER"; return $?; fi
  case "$active" in
    nullopt) rm -f "$OWNER"; return $? ;;
    ''|*[!0-9]*) echo '✗ 无法核验调度覆盖，保留清理记录'; return 4 ;;
  esac
  if [ "$active" = "$owner_id" ]; then
    verified && [ "$(sf_identity)" = "$identity" ] || { echo '✗ 调度接口或 SF 身份未核验'; return 4; }
    timeout 5 service call SurfaceFlingerAIDL 96 >/dev/null || { echo '✗ 撤销调度覆盖失败'; return 4; }
    old_identity=$identity
    snapshot
    [ "$identity" = "$old_identity" ] && [ "$active" = nullopt ] || { echo '✗ 撤销调度覆盖未确认'; return 4; }
  fi
  rm -f "$OWNER" || return 4
  echo '已停止 DPX 的调度主屏覆盖'
}
turn_on() {
  eligible || { echo '✗ 需要已连接外屏且实际处于保持目标档位'; return 2; }
  snapshot
  case "$state" in
    on) return 0 ;;
    other) echo '✗ 已存在其他调度主屏覆盖，未接管'; return 4 ;;
    unknown)
      # An owned forced value with readable actual state may have drifted.
      # Only the same SF lifetime grants permission to reassert our value.
      case "$actual" in ''|*[!0-9]*) echo '✗ 调度状态或 SF 身份未知'; return 4 ;; esac
      [ "$owned" = 1 ] && [ "$active" = "$owner_id" ] &&
        [ "$(sf_identity)" = "$identity" ] || { echo '✗ 调度状态或 SF 身份未知'; return 4; } ;;
  esac
  verified || { echo '✗ 未验证此固件的调度主屏接口'; return 3; }
  id=$(timeout 5 dumpsys SurfaceFlinger --display-id | awk '$3=="(HWC" && $4=="display" && $5=="0):" {print $2}')
  case "$id" in ''|*[!0-9]*) echo '✗ 无法确定内屏 ID'; return 4 ;; esac
  [ "$(sf_identity)" = "$identity" ] || { echo '✗ SF 身份已变化'; return 4; }
  mkdir -p "$STATE" "$RUN" && chmod 700 "$STATE" "$RUN" && printf '%s %s\n' "$id" "$identity" > "$OWNER" || return 4
  timeout 5 service call SurfaceFlingerAIDL 95 i64 "$id" >/dev/null || { echo '✗ 调度覆盖调用失败，保留清理记录'; return 4; }
  snapshot
  [ "$state" = on ] || { echo '✗ forced 与实际调度主屏未确认一致，保留清理记录'; return 4; }
  echo '已指定内屏为调度主屏（内屏 120Hz 节奏，仅核验调度状态，非实测 fps）'
}
reconcile() {
  [ "$(pref)" = 1 ] && [ ! -f "$PAUSE" ] && eligible || return 0
  turn_on
}
save_pref() {
  mkdir -p "$STATE" && chmod 700 "$STATE" &&
    printf '%s\n' "$1" > "$STATE/auto_pace120.tmp" && mv -f "$STATE/auto_pace120.tmp" "$STATE/auto_pace120"
}
case "$1" in
  ui-state) ui_state ;;
  status) ui_state; echo '仅核验调度状态，不代表应用实测 fps' ;;
  on) rm -f "$PAUSE" && turn_on ;;
  off) mkdir -p "$STATE" "$RUN" && chmod 700 "$STATE" "$RUN" && touch "$PAUSE" && turn_off ;;
  internal-off) turn_off ;;
  reconcile) reconcile ;;
  preference)
    case "$2" in
      on) save_pref 1 && rm -f "$PAUSE" || { echo '✗ 无法保存自动调度偏好'; exit 4; }
          reconcile || { echo '⚠ 偏好已开启，但当前调度应用失败'; exit 4; }
          echo '自动调度偏好已开启' ;;
      off) save_pref 0 || { echo '✗ 无法保存自动调度偏好'; exit 4; }
           turn_off || { echo '⚠ 偏好已关闭，但撤销覆盖失败，请重试'; exit 4; }
           echo '自动调度偏好已关闭' ;;
      *) echo 'usage: pace120 preference on|off'; exit 2 ;;
    esac ;;
  *) echo 'usage: pace120.sh on|off|status|ui-state|reconcile|preference on|off'; exit 2 ;;
esac
