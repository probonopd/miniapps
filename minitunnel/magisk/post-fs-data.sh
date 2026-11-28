#!/system/bin/sh
#
# Copyright (c) 2026 Simon Peter
#
# SPDX-License-Identifier: MIT
#
# The service's directory: owned by its own uid, closed to everyone else (provisioning checks this).
mkdir -p /data/minitunnel
chown 2970:2970 /data/minitunnel
chmod 700 /data/minitunnel
