// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package client

import (
	"context"
	"io"

	"github.com/probonopd/miniapps/minitunnel/internal/remote"
)

// Run opens a command channel to the device and runs cmd there, straight through the device's own minitunnel rather
// than adb, so it still works when the device's adbd does not. The combined output goes to out; it returns the
// command's exit code.
func (t *Tunnel) Run(ctx context.Context, cmd string, out io.Writer) (int, error) {
	c, err := t.peer.Open(ctx, remote.Label)
	if err != nil {
		return 0, err
	}
	defer c.Close()
	return remote.Do(c, cmd, out)
}
