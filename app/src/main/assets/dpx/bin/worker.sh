#!/system/bin/sh
# Isolate only this worker from the manager application's freezer hierarchy.
# Never change the freeze state of the app cgroup or migrate its other tasks.
case "$1" in
  */bin/holdwatch.sh) ;;
  *) exit 2 ;;
esac
mountpoint=$(awk '$3=="cgroup2" {print $2; exit}' /proc/mounts)
if [ -n "$mountpoint" ]; then
  group=$(awk -F: '$1==0 && $2=="" {print $3;exit}' "/proc/$$/cgroup")
  case "$group" in
    /apps/*)
      if ! printf '%s\n' "$$" > "$mountpoint/cgroup.procs" ||
         ! grep -Fxq '0::/' "/proc/$$/cgroup"; then
        echo '[dpx-worker] cannot leave app freezer cgroup' >&2
        exit 1
      fi
      ;;
  esac
fi
# Workers must never inherit controller/watch lock descriptors or handshake
# environment markers, even when invoked by a recovery controller.
unset DPX_CONTROL_LOCK DPX_WATCH_LOCK
case "$1" in
  */bin/holdwatch.sh) exec sh "$@" 8>&- 9>&- ;;
  *) exec "$@" 8>&- 9>&- ;;
esac
