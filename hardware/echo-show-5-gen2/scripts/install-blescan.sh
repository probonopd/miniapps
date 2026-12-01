#!/bin/bash
# Install the root helper that hands received BLE advertisements to minible (blescan/BleScan.java).
#
#   ./install-blescan.sh
source "$(dirname "$0")/lib.sh"

require_device
require_root
require_booted

"$ROOT_DIR/blescan/build.sh"

dsh 'stop blescan' >/dev/null 2>&1 || true
remount_rw
adbs push "$ROOT_DIR/blescan/blescan.jar" /system/framework/blescan.jar >/dev/null
adbs push "$ROOT_DIR/blescan/blescan.sh"  /system/bin/blescan.sh >/dev/null
adbs push "$ROOT_DIR/blescan/blescan.rc"  /system/etc/init/blescan.rc >/dev/null
dsh 'chown root:root /system/framework/blescan.jar /system/bin/blescan.sh /system/etc/init/blescan.rc
     chmod 755 /system/bin/blescan.sh
     chmod 644 /system/framework/blescan.jar /system/etc/init/blescan.rc
     chcon u:object_r:system_file:s0 /system/framework/blescan.jar /system/bin/blescan.sh /system/etc/init/blescan.rc'
remount_ro
note "installed; init reads the rc file at boot, so reboot once (or: adb shell start blescan after a reboot)"
