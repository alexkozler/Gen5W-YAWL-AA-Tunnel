#!/system/bin/sh
export PATH=/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
base=/data/nemesis/apps/nemesis.internet
# NEMESIS stops the service before calling this hook. Wait for the cleanup guard.
if [ -x "$base/bin/nemesis-internet" ]; then
    "$base/bin/nemesis-internet" --cleanup "$base" || exit 1
fi
exit 0
