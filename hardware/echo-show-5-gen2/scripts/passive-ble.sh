#!/bin/bash
# Make the Echo's BLE scan passive: it then only listens and never sends scan requests (Android 7 always scans
# actively and has no setting for it, neither in its API nor in Amazon's BTPM layer).
#
#   ./passive-ble.sh          make a patched copy of the device's own Bluetooth stack and use it
#   ./passive-ble.sh --revert stop using it and remove it
#
# /system keeps Amazon's original. The patched copy lives in /data/minible, and passivebt (an init service at
# post-fs-data) bind-mounts it over the original at every boot, before the Bluetooth process loads it, as long as
# the original is still the build the copy was made from. Amazon's file never leaves the device except as the
# backup in backup-bluetooth/ (ignored by git: not ours to publish).
#
# The patch: in bluetooth.default.so, BTM_BleSetScanParams keeps the scan mode its callers pass (always 1, active)
# with "mov r7, r3"; "movs r7, #0" makes it 0, passive. The stack stores that mode, builds HCI LE Set Scan
# Parameters from it and decides by it whether to hold a connectable device's advertisement back for a scan
# response, so all three stay consistent. (Forcing the type only in the HCI command made the stack wait for scan
# responses that never came: every connectable device disappeared.) Two bytes, at one place, only in the build
# whose SHA-256 is checked below. Details: BLE.md section 6.
source "$(dirname "$0")/lib.sh"

LIB=/system/lib/hw/bluetooth.default.so
COPY=/data/minible/bluetooth.default.so.passive
SUMS=/data/minible/bluetooth.default.so.sha1
OLD_BACKUP=/data/minible/bluetooth.default.so.orig
HOST_BACKUP=$ROOT_DIR/backup-bluetooth/bluetooth.default.so.orig
ORIGINAL_SHA=18f9e41b6af5cbbf88d5c9a32b491faa60e3a2d4a306375c64850669a54038e7
PATCHED_SHA=51bbd503505fa89429b0db23d2a8c63064ecd530c1543379d05f4e92063809e7
OFFSET=$((0xa0468))

require_device
require_root
require_booted

# A new process loads the library from what is mounted now; disabling Bluetooth alone keeps the old process.
# 8 and 6 are IBluetoothManager.disable(pkg, persist) and enable(pkg); svc has no bluetooth command here.
restart_bluetooth() {
    dsh 'service call bluetooth_manager 8 s16 com.android.settings i32 0' >/dev/null
    sleep 6
    dsh 'pid=$(pidof com.android.bluetooth) && kill $pid' || true
    sleep 2
    dsh 'service call bluetooth_manager 6 s16 com.android.settings' >/dev/null
    sleep 10
    dsh 'dumpsys bluetooth_manager 2>/dev/null | grep -m1 "state:"'
}

# No awk on the Echo: cut. Where the running Bluetooth process has its stack from: through the bind mount it is a file on /data, so its
# device (major:minor in /proc/PID/maps) is /data's, not /system's.
loaded_from() {
    dsh 'pid=$(pidof com.android.bluetooth)
         echo "stack $(grep -m1 bluetooth.default.so /proc/$pid/maps | cut -d" " -f4),' \
             '/data $(grep -m1 " /data " /proc/self/mountinfo | cut -d" " -f3),' \
             '/system $(grep -m1 " /system " /proc/self/mountinfo | cut -d" " -f3)"'
}

TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
# The file in /system, not the mounted copy: the system file is reached through a bind mount of /system itself
# (the mount over the library does not cover it). The Echo has no sha256sum: hash on the PC.
dsh 'mkdir -p /data/local/tmp/sysroot && mount -o bind,ro /system /data/local/tmp/sysroot'
adbs pull "/data/local/tmp/sysroot/lib/hw/bluetooth.default.so" "$TMP/current.so" >/dev/null
dsh 'umount /data/local/tmp/sysroot; rmdir /data/local/tmp/sysroot'
current=$(sha256sum "$TMP/current.so" | cut -d' ' -f1)

# An earlier version of this script patched /system itself; put the original back first.
if [ "$current" = "$PATCHED_SHA" ]; then
    note "putting Amazon's original back into /system"
    # Writing a library a running process has mapped kills that process: stop Bluetooth first.
    dsh 'service call bluetooth_manager 8 s16 com.android.settings i32 0' >/dev/null
    sleep 6
    dsh 'pid=$(pidof com.android.bluetooth) && kill $pid' || true
    dsh "umount $LIB" >/dev/null 2>&1 || true
    [ -f "$HOST_BACKUP" ] || die "no backup at $HOST_BACKUP"
    [ "$(sha256sum "$HOST_BACKUP" | cut -d' ' -f1)" = "$ORIGINAL_SHA" ] || die "backup $HOST_BACKUP is damaged"
    remount_rw
    adbs push "$HOST_BACKUP" "$LIB" >/dev/null
    dsh "chown root:root $LIB; chmod 644 $LIB; chcon u:object_r:system_file:s0 $LIB"
    remount_ro
    dsh "rm -f $OLD_BACKUP"
    cp "$HOST_BACKUP" "$TMP/current.so"
    current=$ORIGINAL_SHA
fi

if [ "${1:-}" = --revert ]; then
    dsh "rm -f $COPY $SUMS; umount $LIB" >/dev/null 2>&1 || true
    restart_bluetooth
    note "original Bluetooth stack in use; passivebt finds no copy at the next boot"
    exit 0
fi

[ "$current" = "$ORIGINAL_SHA" ] || die "unknown build of $LIB (sha256 $current); the offset is only right for $ORIGINAL_SHA"
mkdir -p "$(dirname "$HOST_BACKUP")"
cp "$TMP/current.so" "$HOST_BACKUP"
python3 -I - "$TMP/current.so" "$TMP/passive.so" "$OFFSET" <<'PY'
import sys
d = bytearray(open(sys.argv[1], 'rb').read())
o = int(sys.argv[3])
assert d[o:o + 2] == b'\x1f\x46', 'expected mov r7, r3'
d[o:o + 2] = b'\x00\x27'
open(sys.argv[2], 'wb').write(d)
PY
[ "$(sha256sum "$TMP/passive.so" | cut -d' ' -f1)" = "$PATCHED_SHA" ] || die "patched file has an unexpected hash"
{ sha1sum "$TMP/current.so" | cut -d' ' -f1; sha1sum "$TMP/passive.so" | cut -d' ' -f1; } > "$TMP/sums"

dsh 'mkdir -p /data/minible; chmod 700 /data/minible'
adbs push "$TMP/passive.so" "$COPY" >/dev/null
adbs push "$TMP/sums" "$SUMS" >/dev/null
# The Bluetooth process may only map files labelled like the stack it replaces.
dsh "chown root:root $COPY $SUMS; chmod 644 $COPY; chmod 600 $SUMS; chcon u:object_r:system_file:s0 $COPY"
remount_rw
adbs push "$ROOT_DIR/passivebt/passivebt.sh" /system/bin/passivebt.sh >/dev/null
adbs push "$ROOT_DIR/passivebt/passivebt.rc" /system/etc/init/passivebt.rc >/dev/null
dsh 'chown root:root /system/bin/passivebt.sh /system/etc/init/passivebt.rc
     chmod 755 /system/bin/passivebt.sh
     chmod 644 /system/etc/init/passivebt.rc
     chcon u:object_r:system_file:s0 /system/bin/passivebt.sh /system/etc/init/passivebt.rc'
remount_ro
# Now, without waiting for a boot: the same script init runs at post-fs-data. Bluetooth off first: its process
# must not have the old file mapped while the mount changes under it.
dsh 'service call bluetooth_manager 8 s16 com.android.settings i32 0' >/dev/null
sleep 6
dsh "umount $LIB" >/dev/null 2>&1 || true
dsh 'sh /system/bin/passivebt.sh; logcat -d -s passivebt | grep -v "^-" | tail -1'
restart_bluetooth
note "passive; device numbers: $(loaded_from) (maps shows hex, mountinfo decimal: the stack's must be /data's)"
