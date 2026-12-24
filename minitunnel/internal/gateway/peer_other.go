// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

//go:build !linux

package gateway

import (
	"errors"
	"net"
)

// The gateway serves the apps on an Android device; other systems only run the PC's end, so everybody is refused.
func peerUID(net.Conn) (int, error) {
	return -1, errors.New("the gateway runs on Android only")
}
