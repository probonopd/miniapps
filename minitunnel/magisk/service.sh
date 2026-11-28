#!/system/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# Runs minitunnel like init does on the Echo (minitunnel.rc there): its own uid 2970, not root, group inet (3003)
# for network sockets; restarted whenever it ends (crash, or provisioning, which ends it to load new settings).
# Started by Magisk late in the boot.
MODDIR=${0%/*}
until [ "$(getprop sys.boot_completed)" = 1 ]; do sleep 2; done
while true; do
    "$MODDIR/minitunnel" serve --dir /data/minitunnel --uid 2970 --gids 2970,3003
    log -t minitunnel "exited ($?), restarting in 5 s"
    sleep 5
done
