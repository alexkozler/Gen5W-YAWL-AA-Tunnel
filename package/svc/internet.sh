#!/system/bin/sh
export PATH=/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
base=/data/nemesis/apps/yawl.aa.tunnel
prefs=/data/data/com.yawl.aatunnel.hu/shared_prefs/internet_link.xml
if [ ! -f "$base/bin/yawl-aa-tunnel" ]; then
    echo 'YAWL AA Tunnel: native daemon is missing'
    exit 1
fi
chmod 0755 "$base/bin/yawl-aa-tunnel" || exit 1
# Routes, rules and DNS settings of an earlier start of the head unit went with it. So there is nothing to take back,
# and nothing of ours comes between Android's own network setup, which has no lock.
boot=$(cat /proc/sys/kernel/random/boot_id)
if [ -n "$boot" ] && [ "$boot" != "$(cat "$base/runtime/boot" 2>/dev/null)" ]; then
    mkdir -p "$base/runtime"
    for file in dns-owned dns-refused route-owned firewall-owned registration-owned network-registered main-routes \
            stock-rules fallback-routes modem-sources manager-guards; do rm -f "$base/runtime/$file"; done
    echo "$boot" > "$base/runtime/boot"
fi
exec "$base/bin/yawl-aa-tunnel" --run "$base" "$prefs"
