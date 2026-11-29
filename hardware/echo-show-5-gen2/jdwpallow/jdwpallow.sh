#!/system/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Loads the SELinux policy with the JDWP rule (see README.md) at boot, but only when the running policy is the very
# one it was made from: after a new boot image the stored policy would be stale, and loading it could break the
# system. Then nothing is loaded and the reason is in the log (logcat -s jdwpallow).
dir=/system/etc/jdwpallow
if ! cmp -s /sys/fs/selinux/policy "$dir/base.policy"; then
	log -t jdwpallow "running policy is not the one this was made for (loaded already, or a new boot image): not loaded"
# The kernel takes a policy only in one single write (cat writes in small pieces and is refused): dd with one
# block larger than the file.
elif dd if="$dir/patched.policy" of=/sys/fs/selinux/load bs=1048576 2>/dev/null; then
	log -t jdwpallow "loaded: apps may reach adbd's jdwp-control"
else
	log -t jdwpallow "loading failed"
fi
