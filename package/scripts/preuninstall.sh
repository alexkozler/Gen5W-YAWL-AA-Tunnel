#!/system/bin/sh
export PATH=/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
base=/data/nemesis/apps/yawl.aa.tunnel
# NEMESIS stops the service before calling this hook. Wait for the cleanup guard.
if [ -x "$base/bin/yawl-aa-tunnel" ]; then
    "$base/bin/yawl-aa-tunnel" --cleanup "$base" || exit 1
fi
exit 0
