#!/system/bin/sh
# Only this package's runtime rules/table are managed here. No system files are written.
export PATH=/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
base=$1
action=$2
shift 2
state="$base/runtime"
table=197
priority=17690
tun=nemnet0
in_chain=NEMAAI_IN
out_chain=NEMAAI_OUT

say() { echo "network: $*"; }
run() {
    "$@" || { say "failed: $*"; return 1; }
}
ndc_ok() {
    result=$(ndc resolver "$@" 2>&1)
    rc=$?
    say "ndc resolver $*: $result"
    [ "$rc" = 0 ] || return 1
    case "$result" in 200\ *) return 0 ;; *) return 1 ;; esac
}

cleanup_routes() {
    failed=0
    if [ -f "$state/dns-owned" ]; then
        mode=$(cat "$state/dns-owned")
        cleared=0
        case "$mode" in
            range) ndc_ok clearifaceforuidrange 0 19999 && cleared=1 ;;
            uid) ndc_ok clearifaceforuid "$tun" 0 19999 && cleared=1 ;;
        esac
        # EINVAL from KitKat's clear command means the exact mapping is already absent.
        case "$result" in *'Invalid argument'*) cleared=1 ;; esac
        if [ "$cleared" = 1 ]; then
            ndc_ok flushif "$tun" >/dev/null 2>&1
            rm -f "$state/dns-owned"
        else
            say 'DNS cleanup could not be confirmed; retaining recovery marker'
            failed=1
        fi
    fi
    if [ -f "$state/route-owned" ]; then
        ip rule del pref "$priority" lookup "$table" >/dev/null 2>&1
        ip route flush table "$table" >/dev/null 2>&1
        rules=$(ip rule show 2>&1)
        rc=$?
        routes=$(ip route show table "$table" 2>/dev/null)
        case "$rules" in *"$priority:"*|*"lookup $table"*) rc=1 ;; esac
        if [ "$rc" = 0 ] && [ -z "$routes" ]; then
            rm -f "$state/route-owned"
            say 'removed tunnel policy rule and routing table'
        else
            say 'route cleanup could not be confirmed; retaining recovery marker'
            failed=1
        fi
    fi
    return "$failed"
}

cleanup_firewall() {
    [ -f "$state/firewall-owned" ] || return 0
    # Only uniquely named chains created by this package, and their own jumps.
    while iptables -D INPUT -j "$in_chain" >/dev/null 2>&1; do :; done
    while iptables -D OUTPUT -j "$out_chain" >/dev/null 2>&1; do :; done
    iptables -F "$in_chain" >/dev/null 2>&1
    iptables -F "$out_chain" >/dev/null 2>&1
    iptables -X "$in_chain" >/dev/null 2>&1
    iptables -X "$out_chain" >/dev/null 2>&1
    rules=$(iptables -S 2>&1)
    rc=$?
    case "$rules" in *"$in_chain"*|*"$out_chain"*) rc=1 ;; esac
    if [ "$rc" = 0 ]; then
        rm -f "$state/firewall-owned"
        say 'removed package firewall chains'
    else
        say 'firewall cleanup could not be confirmed; retaining recovery marker'
        return 1
    fi
}

ensure_rule() {
    chain=$1
    shift
    iptables -C "$chain" "$@" >/dev/null 2>&1 || run iptables -A "$chain" "$@"
}

firewall() {
    iface=$1 local_ip=$2 peer=$3
    if [ ! -f "$state/firewall-owned" ]; then
        if iptables -L "$in_chain" -n >/dev/null 2>&1 || iptables -L "$out_chain" -n >/dev/null 2>&1; then
            say 'firewall chain name is occupied; leaving existing rules alone'
            return 1
        fi
        echo 1 > "$state/firewall-owned" || return 1
    fi
    iptables -L "$in_chain" -n >/dev/null 2>&1 || run iptables -N "$in_chain" || return 1
    iptables -L "$out_chain" -n >/dev/null 2>&1 || run iptables -N "$out_chain" || return 1
    ensure_rule "$in_chain" -i "$iface" -s "$peer" -d "$local_ip/32" -p tcp --dport 39831 -j ACCEPT || return 1
    ensure_rule "$in_chain" -i "$iface" -s "$peer" -d "$local_ip/32" -p tcp --sport 39831 -j ACCEPT || return 1
    ensure_rule "$out_chain" -o "$iface" -s "$local_ip/32" -d "$peer" -p tcp --dport 39831 -j ACCEPT || return 1
    ensure_rule "$out_chain" -o "$iface" -s "$local_ip/32" -d "$peer" -p tcp --sport 39831 -j ACCEPT || return 1
    # This interface is owned by the tunnel daemon and exists only during a relay session.
    ensure_rule "$in_chain" -i "$tun" -j ACCEPT || return 1
    ensure_rule "$out_chain" -o "$tun" -j ACCEPT || return 1
    iptables -C INPUT -j "$in_chain" >/dev/null 2>&1 || run iptables -I INPUT 1 -j "$in_chain" || return 1
    iptables -C OUTPUT -j "$out_chain" >/dev/null 2>&1 || run iptables -I OUTPUT 1 -j "$out_chain" || return 1
}

activate() {
    # Refuse another component's routing policy/table rather than replacing it.
    rules=$(ip rule show 2>&1) || return 1
    case "$rules" in *"$priority:"*|*"lookup $table"*) say 'routing rule or table already in use'; return 1 ;; esac
    routes=$(ip route show table "$table" 2>/dev/null)
    [ -z "$routes" ] || { say 'routing table already contains entries'; return 1; }
    echo 1 > "$state/route-owned" || return 1
    run ip addr add 198.18.0.1/32 dev "$tun" || return 1
    run ip link set dev "$tun" mtu 16384 up || return 1
    # Throw routes fall through to the original routing policy for local/vehicle networks.
    for prefix in 0.0.0.0/8 10.0.0.0/8 100.64.0.0/10 127.0.0.0/8 169.254.0.0/16 172.16.0.0/12 192.0.0.0/24 192.168.0.0/16 198.18.0.0/15 224.0.0.0/3 "$@"; do
        # The daemon passes only normalized IPv4 CIDRs. Duplicate prefixes are harmless.
        case " $seen " in *" $prefix "*) continue ;; esac
        seen="$seen $prefix"
        run ip route add throw "$prefix" table "$table" || return 1
    done
    run ip route add default dev "$tun" src 198.18.0.1 table "$table" || return 1
    run ip rule add pref "$priority" lookup "$table" || return 1
    say 'installed temporary IPv4 internet policy'

    # KitKat supports an exact UID range resolver mapping. Existing overlapping ranges
    # are rejected by netd; leave their DNS alone if that happens.
    ndc_ok setifdns "$tun" '' 1.1.1.1 8.8.8.8 || return 1
    if ndc_ok setifaceforuidrange "$tun" 0 19999; then
        echo range > "$state/dns-owned" || { ndc_ok clearifaceforuidrange 0 19999; return 1; }
    else
        # Some KitKat revisions expose the same operation under a different command.
        case "$result" in *'Unknown'*|*'unknown'*|*'invalid command'*|*'Invalid command'*)
            ndc_ok setifaceforuid "$tun" 0 19999 || return 1
            echo uid > "$state/dns-owned" || { ndc_ok clearifaceforuid "$tun" 0 19999; return 1; } ;;
            *) return 1 ;;
        esac
    fi
    say 'configured temporary resolver for HU UIDs 0-19999'
    ip route get 1.1.1.1
    return 0
}

case "$action" in
    firewall) firewall "$@" ;;
    activate) activate "$@" ;;
    routes-down) cleanup_routes ;;
    cleanup) cleanup_routes; routes_rc=$?; cleanup_firewall; firewall_rc=$?; [ "$routes_rc" = 0 ] && [ "$firewall_rc" = 0 ] ;;
    *) say "unknown action $action"; exit 1 ;;
esac
