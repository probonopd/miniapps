#!/bin/bash
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Stops the JDWP refusals that wear down the Echo's log and adb (jdwpallow/README.md): adds the rule to the policy
# the Echo runs now and loads it at every boot.
#
#   ./install-jdwpallow.sh
source "$(dirname "$0")/lib.sh"
require_device
require_root
require_booted

TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
gcc -O2 -Wall -Wextra -o "$TMP/jdwpallow" "$ROOT_DIR/jdwpallow/jdwpallow.c" \
    "$(gcc -print-file-name=libsepol.a)" || die "cannot build jdwpallow (libsepol-dev installed?)"

# The policy as loaded at boot is the base; once the patched one runs, it is no base to patch again.
dsh '[ -f /system/etc/jdwpallow/base.policy ] && ! cmp -s /system/etc/jdwpallow/base.policy /sys/fs/selinux/policy &&
     echo patched' | grep -qx patched && die "the patched policy is running already: reboot first to install over it"
adbs exec-out 'cat /sys/fs/selinux/policy' > "$TMP/base.policy"
[ -s "$TMP/base.policy" ] || die "cannot read the running policy"
"$TMP/jdwpallow" "$TMP/base.policy" "$TMP/patched.policy" appdomain system_server

confirm "This writes /system/bin/jdwpallow.sh, /system/etc/init/jdwpallow.rc and /system/etc/jdwpallow/ on $SERIAL
and loads the patched policy now."
remount_rw
dsh 'mkdir -p /system/etc/jdwpallow'
adbs push "$TMP/base.policy"                       /system/etc/jdwpallow/base.policy
adbs push "$TMP/patched.policy"                    /system/etc/jdwpallow/patched.policy
adbs push "$ROOT_DIR/jdwpallow/jdwpallow.sh"       /system/bin/jdwpallow.sh
adbs push "$ROOT_DIR/jdwpallow/jdwpallow.rc"       /system/etc/init/jdwpallow.rc
dsh 'chown -R root:root /system/etc/jdwpallow /system/bin/jdwpallow.sh /system/etc/init/jdwpallow.rc
     chmod 755 /system/etc/jdwpallow /system/bin/jdwpallow.sh
     chmod 644 /system/etc/jdwpallow/base.policy /system/etc/jdwpallow/patched.policy /system/etc/init/jdwpallow.rc
     chcon -R u:object_r:system_file:s0 /system/etc/jdwpallow /system/bin/jdwpallow.sh /system/etc/init/jdwpallow.rc'
remount_ro

# The proof is the effect: before, every app's JDWP thread was refused about once a second.
refusals() { dsh 'dmesg | grep -c "avc: denied { connectto } .*tcontext=u:r:su:s0"'; }
note "loading now"
before=$(refusals)
dsh 'sh /system/bin/jdwpallow.sh'
dsh 'cmp -s /system/etc/jdwpallow/base.policy /sys/fs/selinux/policy || echo changed' | grep -qx changed \
    || die "the policy did not change, see logcat -s jdwpallow"
sleep 20
after=$(refusals)
note "JDWP refusals in the kernel log: $before before loading, $after 20 s later"
[ "$after" -le "$before" ] || die "apps are still refused"
note "installed: the patched policy runs and is loaded again at every boot"
