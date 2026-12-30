#!/system/bin/sh
export PATH=/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
# After an update: the settings that preuninstall.sh of the version before gave along. The service starts after this.
kept=/data/nemesis/apps/yawl.aa.tunnel/settings.xml
app=/data/data/com.yawl.aatunnel.hu
if [ -f "$kept" ]; then
    set -- $(ls -ld "$app") # mode, owner, group
    mkdir -p "$app/shared_prefs"
    cat "$kept" > "$app/shared_prefs/internet_link.xml"
    chown "$2:$3" "$app/shared_prefs" "$app/shared_prefs/internet_link.xml"
    chmod 0771 "$app/shared_prefs"
    chmod 0660 "$app/shared_prefs/internet_link.xml"
    rm "$kept"
fi
# Android keeps the car's broadcasts from an app that has never run since its installation. This one it lets through.
am broadcast --include-stopped-packages -a com.telechips.android.gpm.set \
    -n com.yawl.aatunnel.hu/.AndroidAutoReceiver >/dev/null 2>&1
exit 0
