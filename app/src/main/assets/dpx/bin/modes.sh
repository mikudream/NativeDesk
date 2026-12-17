#!/system/bin/sh
MODDIR=$(cd "${0%/*}/.." && pwd)
. "$MODDIR/common.sh"
ext_connected || { echo '#ERROR no_display'; exit 2; }
D=$(find_drm_dp)
[ -n "$D" ] || { echo '#ERROR no_drm_dp'; exit 3; }
budget=$(link_budget "$D") || { echo '#ERROR no_link'; exit 3; }
set -- $budget
ln=$1; lr=$2; bw=$3
phone=$(phone_cap "$D"); dock=$(dock_cap)
cap24=$(cap_clock "$4" "$phone" "$dock"); cap30=$(cap_clock "$5" "$phone" "$dock")
set -- $(read_stream "$D")
cur=$1; bpp=$2
pref=$(read_pref)
echo "#LINK $ln $((lr / 100)) $bw $((cap24 / 1000)) $((cap30 / 1000)) $bpp $pref"
echo "#CURRENT $cur $bpp"
if [ -f "$STATE/hold" ]; then echo '#HOLD on'; else echo '#HOLD off'; fi
edid_modes "$D" | awk -v a="$cap24" -v b="$cap30" -v cur="$cur" -v depth="$bpp" '
  {for(i=24;i<=30;i+=6) printf "#MODE %d %d %d %d %d %d %d\n",$1,$2,$3,$4,i,($4<=(i==24?a:b)),(i==depth && ($1 "x" $2 "@" $3 "Hz")==cur)}' |
  sort -k8,8nr -k2,2nr -k3,3nr -k4,4nr -k6,6n
