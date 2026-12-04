// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package client

import (
	"context"
	"strings"
	"testing"
)

func fakeADB(keys map[string]string) ADBRunner {
	return func(ctx context.Context, args ...string) (string, error) {
		if args[0] == "devices" {
			return "List of devices attached\n" +
				"127.0.0.1:40001\toffline\n" +
				"192.0.2.10:5555\tdevice\n" +
				"192.0.2.20:5555\tdevice\n" +
				"192.0.2.99:5555\tunauthorized\n", nil
		}
		if args[0] == "-s" && strings.Contains(strings.Join(args, " "), devicePub) {
			return keys[args[1]] + "\n", nil
		}
		return "", nil
	}
}

func TestFindConnected(t *testing.T) {
	d := Device{Name: "wohnzimmer", Key: "KEYA"}
	run := fakeADB(map[string]string{"192.0.2.10:5555": "KEYB", "192.0.2.20:5555": "KEYA", "192.0.2.99:5555": "KEYA"})
	got, err := FindConnected(context.Background(), run, d, "127.0.0.1:40001")
	if err != nil || got != "192.0.2.20:5555" {
		t.Fatalf("got %q, %v; want 192.0.2.20:5555", got, err)
	}
	// The tunnel's own address is never reported, and a device with another key is not this one.
	got, err = FindConnected(context.Background(), run, Device{Key: "KEYC"}, "")
	if err != nil || got != "" {
		t.Fatalf("got %q, %v; want none", got, err)
	}
}
