#!/system/bin/sh
# Lightweight projection watcher. The Android VPN service only runs during projection.
export PATH=/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
prefs=/data/data/com.nemesis.internet.hu/shared_prefs/internet_link.xml
component=com.nemesis.internet.hu/.InternetService

stop_link() {
    if [ "$(getprop sys.boot_completed)" = 1 ]; then
        am stopservice -n "$component" >/dev/null 2>&1
    fi
}
trap 'stop_link; exit 0' TERM INT

projection_active() {
    for table in /proc/net/tcp /proc/net/tcp6; do
        [ -r "$table" ] || continue
        while read -r slot local remote state rest; do
            [ "$state" = 01 ] || continue
            hex=${local##*:}
            case "$hex" in *[!0-9A-Fa-f]*|'') continue ;; esac
            port=$((16#$hex))
            for wanted in $ports; do
                case "$wanted" in *[!0-9]*|'') continue ;; esac
                [ "$port" -eq "$wanted" ] && return 0
            done
        done < "$table"
    done
    return 1
}

ticks=0
while true; do
    if [ "$(getprop sys.boot_completed)" = 1 ] && [ -f "$prefs" ]; then
        enabled=0
        require_aa=1
        ports='40515 5277'
        while IFS= read -r line; do
            case "$line" in
                *'name="enabled" value="true"'*) enabled=1 ;;
                *'name="require_aa" value="false"'*) require_aa=0 ;;
                *'<string name="projection_ports">'*)
                    value=${line#*'<string name="projection_ports">'}
                    value=${value%%'</string>'*}
                    ports=${value//,/ }
                    ;;
            esac
        done < "$prefs"
        if [ "$enabled" = 1 ] && { [ "$require_aa" = 0 ] || projection_active; }; then
            if [ "$ticks" = 0 ]; then
                am startservice -n "$component" >/dev/null 2>&1
            fi
            ticks=$(( (ticks + 1) % 6 ))
        else
            ticks=0
        fi
    else
        ticks=0
    fi
    sleep 5
done
