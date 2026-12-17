#!/system/bin/sh
MODDIR=$(cd "${0%/*}" && pwd)
if [ "$#" -eq 0 ]; then
  exec sh "$MODDIR/bin/dpxctl.sh" toggle
fi
if [ "$1" = stop ] && [ "$#" -eq 1 ]; then
  exec sh "$MODDIR/bin/dpxctl.sh" stop
fi
exec sh "$MODDIR/bin/dpxctl.sh" apply "$@"
