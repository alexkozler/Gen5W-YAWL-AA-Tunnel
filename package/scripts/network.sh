#!/system/bin/sh
# Only this package's runtime rules/table are managed here. No system files are written.
export PATH=/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
base=$1
action=$2
shift 2
state="$base/runtime"
table=197
priority=17690
tun=enyawl0
fallback=198
fallback_priority=32765
modem_priority=17689
modem_guard=YAWLAA_MGR
in_chain=YAWLAA_IN
out_chain=YAWLAA_OUT

say() { echo "network: $*"; }
run() {
    "$@" || { say "failed: $*"; return 1; }
}
# KitKat's iptables predates the xtables lock; the factory and projection services
# also update it. Retry resource-contention failures without treating them as missing rules.
ipt() {
    local ipt_output ipt_rc tries=0
    while :; do
        ipt_output=$(iptables "$@" 2>&1)
        ipt_rc=$?
        case "$ipt_rc:$ipt_output" in
            4:*|*'Try again'*|*'temporarily unavailable'*)
                tries=$((tries + 1))
                [ "$tries" -lt 4 ] || break
                sleep 1 ;;
            *) break ;;
        esac
    done
    [ -z "$ipt_output" ] || echo "$ipt_output"
    return "$ipt_rc"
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
    cleanup_registration || return 1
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
    while ipt -D INPUT -j "$in_chain" >/dev/null 2>&1; do :; done
    while ipt -D OUTPUT -j "$out_chain" >/dev/null 2>&1; do :; done
    ipt -F "$in_chain" >/dev/null 2>&1
    ipt -F "$out_chain" >/dev/null 2>&1
    ipt -X "$in_chain" >/dev/null 2>&1
    ipt -X "$out_chain" >/dev/null 2>&1
    rules=$(ipt -S 2>&1)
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
    local chain=$1 check
    shift
    ipt -C "$chain" "$@" >/dev/null 2>&1
    check=$?
    case "$check" in
        0) return 0 ;;
        1) run ipt -A "$chain" "$@" ;;
        *) say "firewall rule check failed ($check): $chain $*"; return 1 ;;
    esac
}

ensure_chain() {
    local check
    ipt -L "$1" -n >/dev/null 2>&1
    check=$?
    case "$check" in
        0) return 0 ;;
        1) run ipt -N "$1" ;;
        *) say "firewall chain check failed ($check): $1"; return 1 ;;
    esac
}

# Cooperation with wireless packages: their hotspot chains can stay ahead of ours
# when they only accept, return, or log. A stock drop/reject or unknown chain is
# a blocking rule, so install before it. Never rewrite another package's chain.
nonblocking_rule() {
    local target listing line
    case "$1" in
        *" -j ACCEPT"|*" -j LOG"|*" -j LOG "*|*" -j NFLOG"|*" -j NFLOG "*) return 0 ;;
        *" -j "*) target=${1##*" -j "}; target=${target%% *} ;;
        *) return 1 ;;
    esac
    case "$target" in DROP|REJECT|RETURN|'' ) return 1 ;; esac
    listing=$(ipt -S "$target" 2>/dev/null) || return 1
    # HMG-API may also contain owner-requested restrictions. Respect its managed
    # rules ahead of ours even when it intentionally rejects some traffic.
    case "$target" in HMGAPI_IN|HMGAPI_OUT) return 0 ;; esac
    while read -r line; do
        case "$line" in
            -A\ *)
                case "$line" in
                    *" -j ACCEPT"|*" -j RETURN"|*" -j LOG"|*" -j LOG "*|*" -j NFLOG"|*" -j NFLOG "*) ;;
                    *) return 1 ;;
                esac ;;
        esac
    done <<EOF
$listing
EOF
    return 0
}

ensure_jump() {
    local listing position=1 line check
    listing=$(ipt -S "$1") || { say "cannot read firewall $1"; return 1; }
    while read -r line; do
        case "$line" in
            "-A $1 -j $2") return 0 ;;
            -A\ *) nonblocking_rule "$line" || break; position=$((position + 1)) ;;
        esac
    done <<EOF
$listing
EOF
    # Keep already-working projection allowlists first. Move only our exact jump
    # if it is missing or sits behind a rule that could block the relay.
    while :; do
        ipt -D "$1" -j "$2" >/dev/null 2>&1
        check=$?
        [ "$check" = 0 ] && continue
        [ "$check" = 1 ] || { say "firewall jump removal failed ($check): $1"; return 1; }
        break
    done
    run ipt -I "$1" "$position" -j "$2"
}

firewall() {
    iface=$1 local_ip=$2 peer=$3
    # The factory iptrules service can reload the entire filter table. Wait for
    # an in-progress reload to settle, as NEMESIS's wireless service does.
    local waited=0
    while :; do
        case $(getprop init.svc.iptrules) in
            running|restarting)
                [ "$waited" -lt 8 ] || { say 'factory firewall still loading'; return 1; }
                waited=$((waited + 1)); sleep 1 ;;
            *) break ;;
        esac
    done
    if [ ! -f "$state/firewall-owned" ]; then
        # An absent chain is exit 1; another failure must not establish ownership.
        ipt -L "$in_chain" -n >/dev/null 2>&1; in_rc=$?
        ipt -L "$out_chain" -n >/dev/null 2>&1; out_rc=$?
        if [ "$in_rc" != 1 ] || [ "$out_rc" != 1 ]; then
            say "firewall chain name occupied or unreadable ($in_rc/$out_rc)"
            return 1
        fi
        echo 1 > "$state/firewall-owned" || return 1
    fi
    ensure_chain "$in_chain" || return 1
    ensure_chain "$out_chain" || return 1
    ensure_rule "$in_chain" -i "$iface" -s "$peer" -d "$local_ip/32" -p tcp --dport 39831 -j ACCEPT || return 1
    ensure_rule "$in_chain" -i "$iface" -s "$peer" -d "$local_ip/32" -p tcp --sport 39831 -j ACCEPT || return 1
    ensure_rule "$out_chain" -o "$iface" -s "$local_ip/32" -d "$peer" -p tcp --dport 39831 -j ACCEPT || return 1
    ensure_rule "$out_chain" -o "$iface" -s "$local_ip/32" -d "$peer" -p tcp --sport 39831 -j ACCEPT || return 1
    # This interface is owned by the tunnel daemon and exists only during a relay session.
    ensure_rule "$in_chain" -i "$tun" -d 198.18.0.1/32 -m state --state ESTABLISHED,RELATED -j ACCEPT || return 1
    ensure_rule "$in_chain" -i "$tun" -j DROP || return 1
    ensure_rule "$out_chain" -o "$tun" -s 198.18.0.1/32 -j ACCEPT || return 1
    ensure_jump INPUT "$in_chain" || return 1
    ensure_jump OUTPUT "$out_chain" || return 1
}

# Manager 1.17.4 intentionally rejects a modem default in /proc/net/route even
# when policy routing sends internet traffic down the tunnel. Publish a real
# default on the tunnel's own en* interface. Preserve stock main routes and
# keep the original default available for excluded/explicitly bound traffic.
is_modem() {
    case "$1" in rmnet*|ccmni*|pdp*|ppp*|wwan*|qmi*|cdma*|uwbr*) return 0 ;; *) return 1 ;; esac
}

stock_main() {
    local routes line
    routes=$(ip route show table main 2>&1) || { say "main route read failed: $routes" >&2; return 1; }
    while read -r line; do
        case "$line" in "default dev $tun "*|'') ;; *) echo "$line" ;; esac
    done <<EOF
$routes
EOF
}

stock_rules() {
    local rules line
    rules=$(ip rule show 2>&1) || { say "policy read failed: $rules" >&2; return 1; }
    while read -r line; do
        case "$line" in *"lookup $fallback"|'') ;; *) echo "$line" ;; esac
    done <<EOF
$rules
EOF
}

main_default() {
    local name dest gateway flags refs use metric rest best= best_metric=0
    while read -r name dest gateway flags refs use metric rest; do
        [ "$dest" = 00000000 ] || continue
        if [ -z "$best" ] || [ "$metric" -lt "$best_metric" ]; then
            best=$name; best_metric=$metric
        fi
    done < /proc/net/route
    echo "$best"
}

cleanup_registration() {
    [ -f "$state/registration-owned" ] || return 0
    # Remove the advertised route first. The policy and modem guards remain
    # in place until Manager can no longer see our main default.
    ip route del default dev "$tun" src 198.18.0.1 metric 0 table main >/dev/null 2>&1
    local listing failure=0 address uid device line
    listing=$(ip route show table main 2>&1) || return 1
    case "$listing" in *"default dev $tun "*) say 'main tunnel route still present'; return 1 ;; esac
    rm -f "$state/network-registered"
    ip rule del pref "$fallback_priority" lookup "$fallback" >/dev/null 2>&1
    if [ -f "$state/modem-sources" ]; then
        while read -r address; do
            ip rule del pref "$modem_priority" from "$address/32" lookup "$fallback" >/dev/null 2>&1
        done < "$state/modem-sources"
    fi
    ip route flush table "$fallback" >/dev/null 2>&1
    listing=$(ip rule show 2>&1) || failure=1
    case "$listing" in *"lookup $fallback"*) failure=1 ;; esac
    listing=$(ip route show table "$fallback" 2>/dev/null)
    [ -z "$listing" ] || failure=1
    if [ -f "$state/manager-guards" ]; then
        while read -r uid device; do
            ipt -D "$out_chain" -o "$device" -m owner --uid-owner "$uid" -j REJECT >/dev/null 2>&1
        done < "$state/manager-guards"
        while ipt -t mangle -D OUTPUT -j "$modem_guard" >/dev/null 2>&1; do :; done
        ipt -t mangle -F "$modem_guard" >/dev/null 2>&1
        ipt -t mangle -X "$modem_guard" >/dev/null 2>&1
        listing=$(ipt -t mangle -S 2>&1) || failure=1
        case "$listing" in *"$modem_guard"*) failure=1 ;; esac
        listing=$(ipt -S "$out_chain" 2>/dev/null)
        while read -r uid device; do
            case "$listing" in *"-o $device -m owner --uid-owner $uid -j REJECT"*) failure=1 ;; esac
        done < "$state/manager-guards"
    fi
    if [ "$failure" = 0 ]; then
        rm -f "$state/registration-owned" "$state/main-routes" "$state/stock-rules" "$state/fallback-routes" \
            "$state/modem-sources" "$state/manager-guards"
        say 'removed virtual default and preserved stock routing policy'
    else
        say 'virtual default cleanup incomplete; retaining recovery markers'
    fi
    return "$failure"
}

register_default() {
    local rules routes listing line number destination uid= device address family unused has_modem=0
    [ ! -f "$state/registration-owned" ] || return 1
    listing=$(ip rule show 2>&1) || return 1
    case "$listing" in *"lookup $fallback"*) say "stock fallback table already referenced: $fallback"; return 1 ;; esac
    rules=$(stock_rules) || return 1
    routes=$(stock_main) || return 1
    listing=$(ip route show table "$fallback" 2>/dev/null)
    [ -z "$listing" ] || { say "stock fallback table is in use: $fallback"; return 1; }
    case "$rules" in *"$fallback_priority:"*|*"$modem_priority:"*) say 'compatibility policy priority already in use'; return 1 ;; esac
    # On 260903 netd's priority-99 main lookups are individual destinations
    # with more-specific routes. Prove they're explicitly routed before allowing
    # another main default. A broader/unknown existing rule is left alone.
    while read -r line; do
        case "$line" in
            *"lookup main")
                set -- $line
                if [ "$#" = 5 ] && [ "$1" = '32766:' ] && [ "$2" = from ] && [ "$3" = all ]; then continue; fi
                [ "$#" = 7 ] && [ "$2" = from ] && [ "$3" = all ] && [ "$4" = to ] && [ "$6" = lookup ] || {
                    say "cannot safely publish over existing rule $line"; return 1;
                }
                destination=$5
                case "$destination" in */*) ;; *) destination="$destination/32" ;; esac
                listing=$(ip route show table main exact "$destination" 2>/dev/null)
                [ -n "$listing" ] || { say "stock rule lacks a specific main route: $destination"; return 1; } ;;
        esac
    done <<EOF
$rules
EOF
    listing=$(ip route show table default 2>/dev/null)
    [ -z "$listing" ] || { say 'stock default table is in use; main publication skipped'; return 1; }
    # Determine Manager's UID from PackageManager's actual package list.
    if [ -r /data/system/packages.list ]; then
        while read -r name number unused; do
            [ "$name" = com.nemesis.manager ] && { uid=$number; break; }
        done < /data/system/packages.list
    fi
    case "$uid" in ''|*[!0-9]*) say 'Manager UID unavailable; main publication skipped'; return 1 ;; esac
    [ "$uid" -ge 10000 ] || { say 'Manager has a system UID; main publication skipped'; return 1; }
    while read -r name number unused; do
        if [ "$number" = "$uid" ] && [ "$name" != com.nemesis.manager ]; then
            say 'Manager UID is shared; main publication skipped'; return 1
        fi
    done < /data/system/packages.list
    # Discover modem interfaces before changing anything. Protect built-in modem
    # paths and never allow Manager to fall back to them on our advertised link.
    for path in /sys/class/net/*; do
        device=${path##*/}
        is_modem "$device" && has_modem=1
    done
    if [ "$has_modem" = 1 ]; then
        ipt -t mangle -S "$modem_guard" >/dev/null 2>&1
        [ "$?" = 1 ] || { say 'modem guard chain occupied or unreadable'; return 1; }
    fi
    echo "$rules" > "$state/stock-rules" || return 1
    echo "$routes" > "$state/main-routes" || return 1
    : > "$state/modem-sources" || return 1
    echo 1 > "$state/registration-owned" || return 1
    # Install on-link entries first so gateways resolve when defaults are copied.
    while read -r line; do
        case "$line" in default*|'') continue ;; esac
        run ip route add table "$fallback" $line || return 1
    done < "$state/main-routes"
    while read -r line; do
        case "$line" in default*) run ip route add table "$fallback" $line || return 1 ;; esac
    done < "$state/main-routes"
    # A stock main table with no route must not fall through to the new default.
    run ip route add unreachable default metric 2147483647 table "$fallback" || return 1
    ip route show table "$fallback" > "$state/fallback-routes" || return 1
    run ip rule add pref "$fallback_priority" lookup "$fallback" || return 1
    if [ "$has_modem" = 1 ]; then
        : > "$state/manager-guards" || return 1
        run ipt -t mangle -N "$modem_guard" || return 1
        for path in /sys/class/net/*; do
            device=${path##*/}
            is_modem "$device" || continue
            listing=$(ip -4 addr show dev "$device" 2>/dev/null)
            while read -r family address unused; do
                [ "$family" = inet ] || continue
                address=${address%/*}
                echo "$address" >> "$state/modem-sources" || return 1
                run ip rule add pref "$modem_priority" from "$address/32" lookup "$fallback" || return 1
            done <<EOF
$listing
EOF
        done
        # Match the modem interface families used by Manager's own policy, so
        # a modem reconnect with a new interface number stays protected.
        for device in rmnet+ ccmni+ pdp+ ppp+ wwan+ qmi+ cdma+ uwbr+; do
            echo "$uid $device" >> "$state/manager-guards" || return 1
            run ipt -t mangle -A "$modem_guard" -o "$device" -m owner --uid-owner "$uid" -j DROP || return 1
            run ipt -I "$out_chain" 1 -o "$device" -m owner --uid-owner "$uid" -j REJECT || return 1
        done
        run ipt -t mangle -I OUTPUT 1 -j "$modem_guard" || return 1
    fi
    # Unlike replace, prepend leaves every stock default intact. The virtual
    # route is visible as the lowest-metric default in Manager's route reader.
    run ip route prepend default dev "$tun" src 198.18.0.1 metric 0 table main || return 1
    verify_registration || return 1
    echo 1 > "$state/network-registered" || return 1
    say 'virtual default published; stock modem paths preserved'
    return 0
}

verify_registration() {
    local routes rules expected listing uid device address
    routes=$(stock_main) || return 1
    [ "$routes" = "$(cat "$state/main-routes")" ] || return 1
    rules=$(stock_rules) || return 1
    [ "$rules" = "$(cat "$state/stock-rules")" ] || return 1
    expected=$(cat "$state/fallback-routes")
    [ "$(ip route show table "$fallback" 2>/dev/null)" = "$expected" ] || return 1
    [ "$(main_default)" = "$tun" ] || return 1
    listing=$(ip rule show) || return 1
    case "$listing" in *"$fallback_priority:"*"lookup $fallback"*) ;; *) return 1 ;; esac
    while read -r address; do
        case "$listing" in *"$modem_priority:"*"from $address lookup $fallback"*|*"$modem_priority:"*"from $address/32 lookup $fallback"*) ;; *) return 1 ;; esac
    done < "$state/modem-sources"
    if [ -f "$state/manager-guards" ]; then
        ipt -t mangle -C OUTPUT -j "$modem_guard" >/dev/null 2>&1 || return 1
        while read -r uid device; do
            ipt -t mangle -C "$modem_guard" -o "$device" -m owner --uid-owner "$uid" -j DROP >/dev/null 2>&1 || return 1
            ipt -C "$out_chain" -o "$device" -m owner --uid-owner "$uid" -j REJECT >/dev/null 2>&1 || return 1
        done < "$state/manager-guards"
    fi
    # If a modem appeared while the tunnel was up, require a newly guarded registration.
    for path in /sys/class/net/*; do
        device=${path##*/}
        is_modem "$device" || continue
        [ -f "$state/manager-guards" ] || return 1
        [ -s "$state/manager-guards" ] || return 1
    done
    verify_route 1.1.1.1 >/dev/null || return 1
    verify_route 8.8.8.8 >/dev/null || return 1
    return 0
}

refresh_registration() {
    if [ -f "$state/network-registered" ] && verify_registration; then return 0; fi
    if [ -f "$state/registration-owned" ]; then
        say 'stock routes or firewall changed; withdrawing virtual default before rebuilding'
        cleanup_registration || return 1
    fi
    register_default && return 0
    say 'main route publication unavailable; the policy tunnel remains usable'
    cleanup_registration || return 1
    return 2
}

peer_route() {
    local selected
    say "phone path to $3 from $2 on $1"
    ip route get "$3" from "$2"
    selected=$(ip route get "$3" from "$2" oif "$1" 2>&1) || { say "bound phone route failed: $selected"; return 1; }
    say "bound phone path: $selected"
    case " $selected " in *" dev $1 "*) return 0 ;; *) return 1 ;; esac
}

verify_route() {
    local route
    route=$(ip route get "$1" 2>&1) || { say "route check $1 failed: $route"; return 1; }
    say "route check $1: $route"
    case " $route " in *" dev $tun "*) return 0 ;; *) return 1 ;; esac
}

activate() {
    iface=$1 local_ip=$2 peer_ip=$3
    shift 3
    # Refuse another component's routing policy/table rather than replacing it.
    rules=$(ip rule show 2>&1) || return 1
    case "$rules" in *"$priority:"*|*"lookup $table"*) say 'routing rule or table already in use'; return 1 ;; esac
    routes=$(ip route show table "$table" 2>/dev/null)
    [ -z "$routes" ] || { say 'routing table already contains entries'; return 1; }
    echo 1 > "$state/route-owned" || return 1
    run ip addr add 198.18.0.1/32 dev "$tun" || return 1
    run ip link set dev "$tun" mtu 16384 up || return 1
    # Throw routes fall through to the original routing policy for local/vehicle networks.
    for prefix in 0.0.0.0/8 10.0.0.0/8 100.64.0.0/10 127.0.0.0/8 169.254.0.0/16 172.16.0.0/12 192.0.0.0/24 192.168.0.0/16 198.18.0.0/15 224.0.0.0/3 "$peer_ip/32" "$@"; do
        # The daemon passes only normalized IPv4 CIDRs. Duplicate prefixes are harmless.
        case " $seen " in *" $prefix "*) continue ;; esac
        seen="$seen $prefix"
        run ip route add throw "$prefix" table "$table" || return 1
    done
    run ip route add default dev "$tun" src 198.18.0.1 table "$table" || return 1
    run ip rule add pref "$priority" lookup "$table" || return 1
    say 'installed temporary IPv4 internet policy'
    verify_route 1.1.1.1 || return 1
    verify_route 8.8.8.8 || return 1
    peer_route "$iface" "$local_ip" "$peer_ip" || return 1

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
    return 0
}

case "$action" in
    firewall) firewall "$@" ;;
    activate) activate "$@" ;;
    routes-down) cleanup_routes ;;
    check) firewall "$@" || say 'firewall check failed'; refresh_registration ;;
    cleanup) cleanup_routes; routes_rc=$?; cleanup_firewall; firewall_rc=$?; [ "$routes_rc" = 0 ] && [ "$firewall_rc" = 0 ] ;;
    *) say "unknown action $action"; exit 1 ;;
esac
