#!/system/bin/sh
export PATH=/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
if [ "$(getprop sys.boot_completed)" = 1 ]; then
    am stopservice -n com.nemesis.internet.hu/.InternetService >/dev/null 2>&1
fi
exit 0
