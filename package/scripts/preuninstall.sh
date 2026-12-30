#!/system/bin/sh
export PATH=/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
base=/data/nemesis/apps/yawl.aa.tunnel
prefs=/data/data/com.yawl.aatunnel.hu/shared_prefs/internet_link.xml
# NEMESIS stops the service before calling this hook. Wait for the cleanup guard.
if [ -x "$base/bin/yawl-aa-tunnel" ]; then
    "$base/bin/yawl-aa-tunnel" --cleanup "$base" || exit 1
fi
# An update removes the app and its settings too. The new version is laid out here already, and only during an update:
# it brings the settings along, and postinstall.sh puts them back.
new=/data/nemesis/stage/yawl.aa.tunnel
if [ -f "$new/NEMESIS.data" ]; then
    for file in "$prefs" "$prefs.bak"; do # Android's .bak, if there is one, is the last whole version
        [ -f "$file" ] && cat "$file" > "$new/settings.xml"
    done
fi
exit 0
