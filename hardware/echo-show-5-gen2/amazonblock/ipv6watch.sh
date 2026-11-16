#!/system/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Renews IPv6 on wlan0 when it stops working. While amazonblock.sh reloads the firewall (at boot,
# and again whenever netd starts) the OUTPUT policy is closed before the chain is loaded, so the
# kernel's IPv6 housekeeping (duplicate address detection, router solicitation, MLD reports) is
# dropped. A WLAN that connects in such a moment keeps addresses the router never learned, or
# gets none: IPv6 then has no answers while IPv4 is fine, every app waits about 3 s per
# connection before falling back to IPv4, and minitv streams time out. Switching IPv6 off and on
# for wlan0 makes the kernel register again. Doing that once in amazonblock.sh never took effect
# at boot, most likely because wlan0 was not up yet; a watcher also covers netd restarts.
#
# Two failures were seen: addresses but no answers, and (after a reboot) no global address at
# all. Without an address the network may simply have no IPv6, so that case gets one renew per
# connection only. A network that is down (no IPv4 answer either) is left alone. A renew that
# does not help is retried with a growing pause, so a router with broken IPv6 is not hit every
# minute.
IF=wlan0
CONF=/proc/sys/net/ipv6/conf/$IF/disable_ipv6
V6="2001:4860:4860::8888 2606:4700:4700::1111"
V4="8.8.8.8 1.1.1.1"
CHECK=60
# Router advertisements and DHCP need a moment after a (re)connect.
SETTLE=20
# After a renew the router's answer to the solicitation took between 25 s and 2 min here.
RENEWWAIT=120
MAXPAUSE=3840

wlog() { log -t amzblock "ipv6watch: $*"; }

answers() { # ping6|ping target...
    p=$1; shift
    for t in "$@"; do
        "$p" -c1 -W3 "$t" >/dev/null 2>&1 && return 0
    done
    return 1
}

has_v6() {
    ip -6 addr show dev "$IF" scope global 2>/dev/null | grep -q inet6 ||
        ip -6 route show table all 2>/dev/null | grep -q "^default .* dev $IF "
}

# The link state plus the IPv4 address change on every reconnect, also to the same network.
link() { echo "$(cat /sys/class/net/$IF/operstate 2>/dev/null) $(ip -4 addr show dev $IF 2>/dev/null | grep inet)"; }

renew() { # reason
    echo 1 > "$CONF"
    echo 0 > "$CONF"
    w=0
    while [ "$w" -lt "$RENEWWAIT" ]; do
        sleep 5
        w=$((w + 5))
        has_v6 && answers ping6 $V6 && { wlog "$1, renewed: works again after ${w}s"; return 0; }
    done
    return 1
}

last=$(link)
due=$SETTLE
pause=$CHECK
tried=
while true; do
    sleep 5
    now=$(link)
    if [ "$now" != "$last" ]; then
        last=$now
        due=$SETTLE
        pause=$CHECK
        tried=
        continue
    fi
    due=$((due - 5))
    [ "$due" -le 0 ] || continue
    due=$CHECK

    # Switched off on purpose (or an Android setting): not ours to change.
    [ "$(cat "$CONF" 2>/dev/null)" = 0 ] || continue
    case "$now" in up*inet*) ;; *) continue ;; esac
    if ! has_v6; then
        [ -z "$tried" ] || continue
        answers ping $V4 || continue
        tried=1
        renew "no IPv6 address on $IF" ||
            wlog "no IPv6 address on $IF, renewed: still none, network without IPv6?"
    else
        answers ping6 $V6 && { pause=$CHECK; continue; }
        answers ping $V4 || continue
        renew "IPv6 on $IF did not answer" && { pause=$CHECK; continue; }
        wlog "IPv6 on $IF did not answer, renewed: still no answer, next try in ${pause}s"
        due=$pause
        [ "$pause" -ge "$MAXPAUSE" ] || pause=$((pause * 2))
    fi
    # A renew is no reconnect; only the WLAN changing again starts a new connection.
    last=$(link)
done
