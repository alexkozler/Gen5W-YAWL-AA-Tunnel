#!/system/bin/sh
export PATH=/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
base=/data/nemesis/apps/yawl.aa.tunnel
prefs=/data/data/com.yawl.aatunnel.hu/shared_prefs/internet_link.xml
echo 'YAWL AA Tunnel 0.3.3: waiting for Android boot'
while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 2; done
if [ ! -f "$base/bin/yawl-aa-tunnel" ]; then
    echo 'YAWL AA Tunnel: native daemon is missing'
    exit 1
fi
chmod 0755 "$base/bin/yawl-aa-tunnel" || exit 1
exec "$base/bin/yawl-aa-tunnel" --run "$base" "$prefs"
