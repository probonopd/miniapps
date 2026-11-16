#!/bin/bash
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Install minitunnel (adb from anywhere, see minitunnel/DESIGN.md of miniapps): the binary, the init service that
# runs it under its own uid 2970, and that uid in the firewall's allow list. Then set it up from the PC with
#   minitunnel provision NAME --serial SERIAL
#
#   ./install-minitunnel.sh [path/to/minitunnel-armv7]
source "$(dirname "$0")/lib.sh"
require_device
require_root
require_booted
BIN=${1:-$ROOT_DIR/../../minitunnel/build/minitunnel-armv7}
[ -f "$BIN" ] || die "no $BIN: build it first (cd minitunnel && make)"
dsh 'stop minitunnel' >/dev/null 2>&1 || true
remount_rw
adbs push "$BIN" /system/bin/minitunnel >/dev/null
adbs push "$ROOT_DIR/minitunnel/minitunnel.rc" /system/etc/init/minitunnel.rc >/dev/null
adbs push "$ROOT_DIR/minitunnel/minitunnel-update.sh" /system/bin/minitunnel-update.sh >/dev/null
dsh 'chown root:root /system/bin/minitunnel /system/bin/minitunnel-update.sh /system/etc/init/minitunnel.rc
     chmod 755 /system/bin/minitunnel /system/bin/minitunnel-update.sh
     chmod 644 /system/etc/init/minitunnel.rc
     chcon u:object_r:system_file:s0 /system/bin/minitunnel /system/bin/minitunnel-update.sh /system/etc/init/minitunnel.rc
     f=/system/etc/amazonblock.allow
     grep -qx 2970 $f || echo 2970 >> $f'
remount_ro
# Created by init at boot from the next boot on; made here too, so that no reboot is needed for an update.
dsh 'mkdir -p /data/minitunnel && chmod 700 /data/minitunnel && chown 2970:2970 /data/minitunnel 2>/dev/null
     [ "$(stat -c %u /data/minitunnel)" = 2970 ] || echo "note: /data/minitunnel gets its owner at the next boot"' 
# The firewall reads its allow list again.
dsh 'start amazonblock' >/dev/null 2>&1 || true
dsh 'start minitunnel' >/dev/null 2>&1 || true
note "installed; on a first install init reads the rc file at boot, so reboot once, then: minitunnel provision"
