#!/system/bin/sh
MODDIR=$(cd "${0%/*}/.." && pwd)
. "$MODDIR/common.sh"
ext_connected || { echo '#ERROR no_display'; exit 2; }
D=$(find_drm_dp)
[ -n "$D" ] || { echo '#ERROR no_drm_dp'; exit 3; }
budget=$(link_budget "$D") || { echo '#ERROR no_link'; exit 3; }
phone=$(phone_cap "$D"); dock=$(dock_cap)
mon=$(edid_modes "$D" | awk '{if($4>p)p=$4; if($1==2560 && $2==1440 && $3>r)r=$3; if($1*$2>px)px=$1*$2} END {print p+0,r+0,px+0}')
[ -z "$phone" ] || echo "#PHONE $phone"
echo "#LINK $budget"
echo "#DOCK $dock"
echo "#MON $mon"
echo "#CUR $(read_stream "$D")"
set -- $budget
best=$4; name='DP链路(8bit)'
set -- $mon
for pair in "手机DP:${phone:-0}" "扩展坞HDMI假设:$dock" "显示器EDID:$1"; do
  v=${pair##*:}
  if [ "$v" -gt 0 ] && [ "$v" -lt "$best" ]; then best=$v; name=${pair%:*}; fi
done
echo "#LIMIT $name $best"
