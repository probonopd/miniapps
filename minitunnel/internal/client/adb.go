// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package client

import (
	"context"
	"fmt"
	"strings"
)

// The PC's adb sometimes (9 of 300 connects with 34.0.5) sends its TLS hello before the STLS packet that announces
// it, to a device with Wireless debugging. adbd then drops the connection, and adb says only "failed to connect". A
// new connection through the same tunnel is a new draw, so four tries leave about one failure in a million.
const connectTries = 4

// ConnectADB connects the adb server to addr, the PC's end of a tunnel to d.
func ConnectADB(ctx context.Context, run ADBRunner, d Device, addr string) error {
	var out string
	var err error
	for try := 1; try <= connectTries; try++ {
		out, err = run(ctx, "connect", addr)
		if err == nil && strings.Contains(out, "connected") {
			return nil
		}
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if try > 1 {
			continue
		}
		// The same device connected over the LAN makes adb connect through the tunnel fail without saying why; trying
		// again does not help then.
		if lan, ferr := FindConnected(ctx, run, d, addr); ferr == nil && lan != "" {
			return fmt.Errorf("%s is already connected to this PC's adb server as %s: use that (adb -s %s ...), "+
				"or run adb disconnect %s first", d.Name, lan, lan, lan)
		}
	}
	if err != nil {
		return fmt.Errorf("adb connect %s: %s: %w", addr, out, err)
	}
	return fmt.Errorf("adb connect %s: %s", addr, out)
}
