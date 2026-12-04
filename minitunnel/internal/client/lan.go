// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package client

import (
	"context"
	"os/exec"
	"strings"
	"time"
)

// devicePub is where the service keeps its public key (provision.Dir + device.PublicFile; provision imports this
// package, so the path is spelled out here).
const devicePub = "/data/minitunnel/device.pub"

// ADBRunner runs an adb command and returns its combined output; tests replace it.
type ADBRunner func(ctx context.Context, args ...string) (string, error)

// RunADB is the real adb.
func RunADB(ctx context.Context, args ...string) (string, error) {
	out, err := exec.CommandContext(ctx, "adb", args...).CombinedOutput()
	return strings.TrimSpace(strings.ReplaceAll(string(out), "\r", "")), err
}

// FindConnected returns the serial under which the adb server already has the device d, other than skip (the
// tunnel's own address), or "" when it has not. Why: with the same device connected over the LAN, adb connect
// through the tunnel fails with nothing but "failed to connect", and the owner needs to know the reason. The device is
// recognized by its minitunnel key, the same one that is pinned, so a different device is never taken for it.
func FindConnected(ctx context.Context, run ADBRunner, d Device, skip string) (string, error) {
	list, err := run(ctx, "devices")
	if err != nil {
		return "", err
	}
	for _, line := range strings.Split(list, "\n") {
		f := strings.Fields(line)
		// Only transports that answer: offline or unauthorized ones would hang or fail the shell command.
		if len(f) != 2 || f[1] != "device" || f[0] == skip {
			continue
		}
		// The key file is root's: adbd runs as root on most of our devices, Magisk's su is the way on the others.
		c, cancel := context.WithTimeout(ctx, 10*time.Second)
		out, _ := run(c, "-s", f[0], "shell", "cat "+devicePub+" 2>/dev/null || su -c 'cat "+devicePub+"' 2>/dev/null")
		cancel()
		if strings.TrimSpace(out) == d.Key {
			return f[0], nil
		}
	}
	return "", nil
}
