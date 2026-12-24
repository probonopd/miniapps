// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

// Package androiddns makes Go's own resolver work on Android, which has no /etc/resolv.conf: without it every name
// (the broker, the STUN servers) would be looked up at 127.0.0.1:53, where nothing answers. The servers are the ones
// Android itself uses (net.dns1 to net.dns4).
package androiddns

import (
	"context"
	"errors"
	"net"
	"os"
	"os/exec"
	"strings"
	"sync"
	"time"
)

const getprop = "/system/bin/getprop"

// OnAndroid tells whether this runs on Android.
func OnAndroid() bool {
	_, err := os.Stat(getprop)
	return err == nil
}

// File, when set, holds the DNS servers, one address per line. The Android app that hosts minitunnel writes it:
// Android 8 and newer no longer have the net.dns properties.
var File string

var (
	mu      sync.Mutex
	cached  []string
	fetched time.Time
)

// servers are reread every minute: they change with the network (another WLAN, mobile data).
func servers() []string {
	mu.Lock()
	defer mu.Unlock()
	if time.Since(fetched) < time.Minute && len(cached) > 0 {
		return cached
	}
	var list []string
	if File != "" {
		data, err := os.ReadFile(File)
		if err != nil {
			return nil
		}
		return parse(string(data))
	}
	for _, p := range []string{"net.dns1", "net.dns2", "net.dns3", "net.dns4"} {
		out, err := exec.Command(getprop, p).Output()
		if err != nil {
			continue
		}
		if ip := net.ParseIP(strings.TrimSpace(string(out))); ip != nil {
			list = append(list, net.JoinHostPort(ip.String(), "53"))
		}
	}
	cached, fetched = list, time.Now()
	return list
}

func parse(text string) []string {
	var list []string
	for _, line := range strings.Fields(text) {
		if ip := net.ParseIP(line); ip != nil {
			list = append(list, net.JoinHostPort(ip.String(), "53"))
		}
	}
	return list
}

// Install points net.DefaultResolver at Android's DNS servers, trying them in order.
func Install() {
	net.DefaultResolver = &net.Resolver{
		PreferGo: true,
		Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
			var d net.Dialer
			var last error = errors.New("android: no DNS servers known")
			for _, s := range servers() {
				c, err := d.DialContext(ctx, network, s)
				if err == nil {
					return c, nil
				}
				last = err
			}
			return nil, last
		},
	}
}

// Logcat is a writer for log output that also goes to Android's log (tag minitunnel): init sends a service's
// stdout and stderr nowhere. Each write is one line; tunnels and refusals are rare, so a process per line is fine.
type Logcat struct{}

func (Logcat) Write(p []byte) (int, error) {
	line := strings.TrimSpace(string(p))
	if line != "" {
		exec.Command("/system/bin/log", "-t", "minitunnel", line).Run()
	}
	return len(p), nil
}
