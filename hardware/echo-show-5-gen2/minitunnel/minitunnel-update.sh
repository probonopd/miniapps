#!/system/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Replaces minitunnel with the binary the PC pushed through a tunnel (minitunnel NAME self-update), and rolls back
# by itself if the new one does not come up. Started by init (setprop ctl.start minitunnel_upd), not by the adb
# shell: restarting minitunnel ends the tunnel that shell runs in.
NEW=/data/local/tmp/minitunnel.new
SUM=/data/local/tmp/minitunnel.new.sha256
BIN=/system/bin/minitunnel
PREV=/system/bin/minitunnel.prev
HEALTHY=/data/minitunnel/healthy
say() { log -t minitunnel-update "$*"; }

install_bin() { # source
    mount -o rw,remount /system || return 1
    cp "$1" "$BIN.new" && chown root:root "$BIN.new" && chmod 755 "$BIN.new" \
        && chcon u:object_r:system_file:s0 "$BIN.new" && mv "$BIN.new" "$BIN"
    ok=$?
    mount -o ro,remount /system
    return $ok
}

want=$(cut -c1-64 "$SUM" 2>/dev/null)
# Android 7 has no sha256sum; the installed minitunnel computes it, not the new one (it must not vouch for itself).
have=$("$BIN" sha256 "$NEW" 2>/dev/null)
if [ -z "$want" ] || [ "$want" != "$have" ]; then
    say "refused: $NEW is missing or its checksum does not match"
    rm -f "$NEW" "$SUM"
    exit 1
fi
chmod 755 "$NEW"
if ! "$NEW" help >/dev/null 2>&1; then
    say "refused: the new binary does not run here"
    rm -f "$NEW" "$SUM"
    exit 1
fi
mount -o rw,remount /system && cp "$BIN" "$PREV" && chcon u:object_r:system_file:s0 "$PREV"
mount -o ro,remount /system
if ! install_bin "$NEW"; then
    say "failed: could not write $BIN"
    exit 1
fi
rm -f "$NEW" "$SUM" "$HEALTHY"
say "installed $want, restarting"
stop minitunnel
start minitunnel
# Up means: running, connected to the broker, and it is the new binary (it writes its own checksum there).
i=0
while [ $i -lt 18 ]; do
    sleep 5
    i=$((i + 1))
    if [ "$(cut -c1-64 "$HEALTHY" 2>/dev/null)" = "$want" ]; then
        say "updated to $want"
        exit 0
    fi
done
say "the new binary did not come up within 90 s: rolling back"
install_bin "$PREV" || say "ROLLBACK FAILED: could not write $BIN"
stop minitunnel
start minitunnel
exit 1
