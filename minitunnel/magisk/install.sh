#!/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Install minitunnel as a Magisk module on a rooted Android device whose system partition stays untouched (the
# HY310 projectors). Over USB or the home LAN; then reboot once and run "minitunnel provision NAME --serial S".
#
#   ./install.sh SERIAL [path/to/minitunnel-armv7]
set -eu
here=$(cd "$(dirname "$0")" && pwd)
serial=${1:?usage: install.sh SERIAL [BINARY]}
bin=${2:-$here/../build/minitunnel-armv7}
[ -f "$bin" ] || { echo "no $bin: build it first (make)" >&2; exit 1; }
a() { adb -s "$serial" "$@"; }
[ "$(a shell 'su -c id -u' | tr -d '\r')" = 0 ] || { echo "$serial: no Magisk su for the adb shell" >&2; exit 1; }
tmp=/data/local/tmp/minitunnel-module
a shell "rm -rf $tmp && mkdir $tmp"
for f in module.prop post-fs-data.sh service.sh; do a push "$here/$f" "$tmp/$f" >/dev/null; done
a push "$bin" "$tmp/minitunnel" >/dev/null
# Replacing the files of a running module: its loop starts the new binary at the next restart (or reboot).
a shell "su -c 'M=/data/adb/modules/minitunnel
    mkdir -p \$M && cp $tmp/* \$M/ && rm -rf $tmp
    rm -f \$M/disable
    chown -R root:root \$M && chmod 755 \$M \$M/minitunnel \$M/*.sh && chmod 644 \$M/module.prop
    sh \$M/post-fs-data.sh'"
echo "installed; reboot once (Magisk starts the module's service at boot), then: minitunnel provision NAME --serial $serial"
