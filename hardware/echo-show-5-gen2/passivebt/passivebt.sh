#!/system/bin/sh
# Makes BLE scanning passive without changing /system: mounts the patched copy of the Bluetooth stack that
# scripts/passive-ble.sh left in /data/minible over the original, before the Bluetooth process loads it (see
# BLE.md section 6). Only when the original is still the build the copy was made from and the copy is intact:
# after an update, or with the copy removed, the original stays in use and this says why.
LIB=/system/lib/hw/bluetooth.default.so
COPY=/data/minible/bluetooth.default.so.passive
SUMS=/data/minible/bluetooth.default.so.sha1

[ -f "$COPY" ] && [ -f "$SUMS" ] || exit 0
# Line 1: SHA-1 of the original, line 2: of the patched copy (the Echo has no sha256sum).
original=$(sed -n 1p "$SUMS")
patched=$(sed -n 2p "$SUMS")
if [ "$(sha1sum "$LIB" | cut -d' ' -f1)" != "$original" ]; then
    log -t passivebt "not mounted: $LIB is not the build the copy was made from"
    exit 0
fi
if [ "$(sha1sum "$COPY" | cut -d' ' -f1)" != "$patched" ]; then
    log -t passivebt "not mounted: $COPY is damaged"
    exit 0
fi
# toybox cannot remount a bind mount of a single file read only ("busy"); the copy itself is root's alone.
if mount -o bind "$COPY" "$LIB"; then
    log -t passivebt "passive stack mounted"
else
    log -t passivebt "mount failed"
fi
