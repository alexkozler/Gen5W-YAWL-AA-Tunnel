#!/system/bin/sh
export PATH=/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
base=/data/nemesis/apps/yawl.aa.tunnel
logs=/data/nemesis/logs/yawl.aa.tunnel
usb=
# Only a mounted removable volume is accepted. Prefer its actual media_rw mount.
while read -r device mountpoint filesystem rest; do
    case "$mountpoint" in
        /mnt/media_rw/usb[0-9]|/storage/usb[0-9])
            if [ -d "$mountpoint" ] && [ -w "$mountpoint" ]; then
                usb=$mountpoint
                case "$mountpoint" in /mnt/media_rw/*) break ;; esac
            fi ;;
    esac
done < /proc/mounts
[ -n "$usb" ] || { echo 'No mounted writable USB drive detected.'; exit 1; }
stamp=$(date +%Y%m%d_%H%M%S)
report="$usb/YAWL-AA-TUNNEL-REPORT-$stamp-$$"
mkdir "$report" || { echo 'Could not create the report on USB.'; exit 1; }
for name in internet.log internet.log.1; do
    [ ! -f "$logs/$name" ] || cat "$logs/$name" > "$report/$name"
done
[ ! -f "$base/runtime/status.txt" ] || cat "$base/runtime/status.txt" > "$report/status.txt"
[ ! -f "$base/runtime/recovery.log" ] || cat "$base/runtime/recovery.log" > "$report/recovery.log"
{
    echo 'YAWL AA Tunnel 0.3.2 network snapshot'
    for property in ro.board.platform ro.product.device ro.build.version.release ro.build.version.sdk ro.build.product ro.build.product2 sys.boot_completed persist.service.adb.tcp.enable init.svc.iptrules; do
        echo "$property=$(getprop "$property")"
    done
    echo '--- kernel ---'
    if command -v uname >/dev/null 2>&1; then uname -a; else cat /proc/version; fi
    echo '--- interfaces ---'; ip addr show
    echo '--- reverse path filtering ---'; for f in /proc/sys/net/ipv4/conf/*/rp_filter; do echo "$f=$(cat "$f")"; done
    echo '--- routing rules ---'; ip rule show
    echo '--- routes ---'; ip route show table all
    echo '--- tunnel table ---'; ip route show table 197
    echo '--- preserved stock table ---'; ip route show table 198
    echo '--- main route view used by Manager ---'; cat /proc/net/route
    echo '--- virtual default registration ---'; ls -l "$base/runtime/network-registered"
    echo '--- TCP sockets ---'; cat /proc/net/tcp
    echo '--- IPv6 TCP sockets ---'; cat /proc/net/tcp6
    echo '--- ARP peers ---'; cat /proc/net/arp
    echo '--- firewall ---'; iptables -S
    echo '--- mangle firewall ---'; iptables -t mangle -S
    echo '--- resolver ---'; ndc resolver
    echo '--- Android connectivity ---'; dumpsys connectivity
    echo '--- TUN devices ---'; ls -l /dev/tun /dev/net/tun; cat /proc/misc
} > "$report/network.txt" 2>&1
logcat -d -v time -t 1000 YawlAATunnel:V ConnectivityService:V Netd:V Vpn:V '*:S' > "$report/logcat.txt" 2>&1
sync
echo "Saved $report"
