#!/system/bin/sh
# Shared display, link, and zero-injection property helpers.
if [ -n "${DPX_STATE_DIR:-}" ]; then
  STATE="$DPX_STATE_DIR"
else
  case "$MODDIR" in
    /data/adb/*) STATE=/data/adb/dpx ;;
    *) STATE="$MODDIR" ;;
  esac
fi
RUN="$STATE/.runtime"
DP_STATUS=/sys/class/drm/card0-DP-1/status
SUPPORTED=Redmi/myron/myron:17/CP2A.260605.016/OS4.0.6.0.XPMCNXM:user/release-keys

log() {
  if [ -d "$RUN" ]; then printf '[%s] %s\n' "$(date '+%F %T')" "$*" >> "$RUN/dpxctl.log"; fi
  printf '%s\n' "$*"
}
firmware_ok() { [ "$(getprop ro.build.fingerprint)" = "$SUPPORTED" ]; }
connector_status() {
  if [ -r "$DP_STATUS" ]; then
    IFS= read -r s 2>/dev/null < "$DP_STATUS" || s=unknown
    case "$s" in connected|disconnected) printf '%s\n' "$s"; return 0 ;; esac
  fi
  found=unknown
  for node in /sys/class/drm/card*-DP-*/status; do
    [ -r "$node" ] || continue
    IFS= read -r s 2>/dev/null < "$node" || continue
    case "$s" in
      connected) printf '%s\n' connected; return 0 ;;
      disconnected) found=disconnected ;;
    esac
  done
  printf '%s\n' "$found"
}
ext_connected() { [ "$(connector_status)" = connected ]; }

set_hdmi_cfg() {
  val=$1
  setprop vendor.display.hdmi_cfg_idx "$val" 2>/dev/null || true
  if [ "$(getprop vendor.display.hdmi_cfg_idx 2>/dev/null)" = "$val" ]; then return 0; fi
  for rp in /data/adb/ksu/bin/resetprop /data/adb/magisk/resetprop "$(command -v resetprop 2>/dev/null)"; do
    [ -x "$rp" ] || continue
    if [ -n "$val" ]; then
      "$rp" -n vendor.display.hdmi_cfg_idx "$val" 2>/dev/null
    else
      "$rp" --delete vendor.display.hdmi_cfg_idx 2>/dev/null
    fi
    [ "$(getprop vendor.display.hdmi_cfg_idx 2>/dev/null)" = "$val" ] && return 0
  done
  return 1
}

find_debugfs() {
  awk '$3=="debugfs" {print $2}' /proc/mounts | while IFS= read -r m; do
    if [ -d "$m/drm_dp" ]; then printf '%s\n' "$m"; break; fi
  done
}
find_drm_dp() { m=$(find_debugfs); [ -n "$m" ] && printf '%s/drm_dp\n' "$m"; }
# Consume only the first value following each exact key, never concatenate numbers.
read_stream() {
  awk -F= '
    $1 ~ /^[[:space:]]*resolution$/ {if (match($2,/^[1-9][0-9]*x[1-9][0-9]*@[1-9][0-9]*Hz/)) mode=substr($2,1,RLENGTH)}
    $1 ~ /^[[:space:]]*bpp$/ && $2 ~ /^[1-9][0-9]*[[:space:]]*$/ {bpp=$2+0}
    $1 ~ /^[[:space:]]*pclock$/ && $2 ~ /^[1-9][0-9]*/ {pclk=$2+0}
    $1 ~ /^[[:space:]]*link_rate$/ && $2 ~ /^[0-9]+[[:space:]]*$/ {rate=$2+0}
    $1 ~ /^[[:space:]]*num_lanes$/ && $2 ~ /^[0-9]+[[:space:]]*$/ {lanes=$2+0}
    END {print (mode?mode:"-"), (bpp?bpp:0), (pclk?pclk:0), (rate?rate:0), (lanes?lanes:0)}' "$1/dp_debug" 2>/dev/null
}
max_bpp() { awk '/^[[:space:]]*[1-9][0-9]?[[:space:]]*$/ {print $1; exit}' "$1/max_bpp" 2>/dev/null; }
phone_cap() { awk -F= '/max_pclk_khz/ && $2 ~ /^[[:space:]]*[1-9][0-9]*/ {print $2+0; exit}' "$1/max_pclk_khz" 2>/dev/null; }
read_pref() {
  p=resolution
  if [ -f "$STATE/prefer" ]; then IFS= read -r p < "$STATE/prefer"
  elif [ -f "$MODDIR/prefer" ]; then IFS= read -r p < "$MODDIR/prefer"; fi
  case "$p" in refresh) echo refresh ;; *) echo resolution ;; esac
}
# Returns lanes, rate (100x Mbps), effective Mbps, raw RGB clock limits at 24/30bpp.
link_budget() {
  set -- $(read_stream "$1")
  case "$4" in 162000|270000|540000|810000) ;; *) return 1 ;; esac
  case "$5" in 1|2|4) ;; *) return 1 ;; esac
  bw=$(( $4 * $5 * 8 / 1000 ))
  printf '%s %s %s %s %s\n' "$5" "$4" "$bw" "$((bw * 1000 / 24))" "$((bw * 1000 / 30))"
}
# Legacy HDMI dock assumption (pixel-clock heuristic, not TMDS validation).
# Put 0 in dock_pclk_khz when using native DP.
dock_cap() {
  c=600000
  if [ -f "$STATE/dock_pclk_khz" ]; then IFS= read -r c < "$STATE/dock_pclk_khz"
  elif [ -f "$MODDIR/dock_pclk_khz" ]; then IFS= read -r c < "$MODDIR/dock_pclk_khz"; fi
  case "$c" in 0|[1-9][0-9][0-9][0-9][0-9]|[1-9][0-9][0-9][0-9][0-9][0-9]) echo "$c" ;; *) echo 600000 ;; esac
}
cap_clock() {
  c=$1
  for v in "$2" "$3"; do [ "${v:-0}" -gt 0 ] && [ "$v" -lt "$c" ] && c=$v; done
  printf '%s\n' "$c"
}
# 7 tokens per mode; tolerate whitespace and line breaks. If duplicate timings
# share the same UI tuple, use the largest pixel clock for conservative budgeting.
edid_modes() {
  awk '
    {for(i=1;i<=NF;i++) {
      field=++n%7
      if(field==1) {split($i,a,"x"); w=a[1]; h=a[2]; valid=($i ~ /^[1-9][0-9]*x[1-9][0-9]*$/)}
      if(field==2) r=$i
      if(field==6) p=$i
      if(field==0 && valid && r ~ /^[1-9][0-9]*$/ && p ~ /^[1-9][0-9]*$/) {
        k=w " " h " " r; if (p+0>clk[k]) clk[k]=p+0
      }
    }}
    END {for(k in clk) print k, clk[k]}' "$1/edid_modes" 2>/dev/null
}
valid_mode() {
  for v in "$1" "$2" "$3"; do
    case "$v" in ''|0*|*[!0-9]*) return 1 ;; esac
    [ "${#v}" -le 5 ] || return 1
  done
  [ "$3" -le 1000 ] || return 1
  case "$4" in 24|30) return 0 ;; *) return 1 ;; esac
}

# Only exact physical display blocks, never global matches from the SF dump.
sf_block() {
  awk -v id="$1" '$0==("Display " id) && !seen {inside=1; seen=1; next} inside && /^[^[:space:]]/ {inside=0} inside'
}
sf_mode_ids() {
  sf_block "$1" | awk -v res="$2" -v hz="$3" '
    /^[[:space:]]+displayModes=$/ {m=1; next}
    m && /^[[:space:]]+\{id=[0-9]+, hwcId=[0-9]+, resolution=/ {
      split($0,a,", "); sub(/^.*id=/,"",a[1]); sub(/^hwcId=/,"",a[2]); sub(/^resolution=/,"",a[3]); sub(/^vsyncRate=/,"",a[4]);
      d=a[4]+0-hz; if(d<0) d=-d
      if(a[3]==res && d<=0.11 && (!found || d<best)) {best=d; id=a[1]; cfg=a[2]; fps=a[4]+0; found=1; ambiguous=0}
      else if(a[3]==res && d==best && (a[1]!=id || a[2]!=cfg)) ambiguous=1
      next
    }
    m {exit}
    END {if(found && !ambiguous) print id,cfg,fps}'
}
phys_hwc() {
  awk -v id="$1" '$1=="Display" && ("x" $2)==("x" id) && $3=="(HWC" && $4=="display" {
    sub(/\):$/,"",$5); if($5 ~ /^[0-9]+$/) print $5
  }'
}
ext_phys() {
  timeout 5 cmd display get-displays 2>/dev/null | sed -n '/type EXTERNAL/s/.*uniqueId "local:\([0-9][0-9]*\)".*/\1/p' | sort -u
}

update_desc() {
  [ -f "$MODDIR/module.prop" ] || return 0
  tmp="$MODDIR/module.prop.tmp.$$"
  awk -v d="$1" '/^description=/ {print "description=当前状态：" d "。零注入外屏高刷解锁（基于高通原生属性与软HPD，无Frida注入），支持分辨率/刷新率/8&10bit选择、目标保持、断屏清理及任意档位默认内屏120Hz调度绕行。开机不自动切档。"; next} {print}' \
    "$MODDIR/module.prop" > "$tmp" && chmod 644 "$tmp" && mv -f "$tmp" "$MODDIR/module.prop"
}
