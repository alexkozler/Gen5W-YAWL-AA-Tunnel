#!/system/bin/sh
export PATH=/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
base=/data/nemesis/apps/nemesis.internet
prefs=/data/data/com.nemesis.internet.hu/shared_prefs/internet_link.xml
echo 'Nemesis Internet 0.2.0: waiting for Android boot'
while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 2; done
if [ ! -f "$base/bin/nemesis-internet" ]; then
    echo 'Nemesis Internet: native daemon is missing'
    exit 1
fi
chmod 0755 "$base/bin/nemesis-internet" || exit 1
exec "$base/bin/nemesis-internet" --run "$base" "$prefs"
