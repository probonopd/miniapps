// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package client

import (
	"context"
	"strings"
	"testing"
)

const testAddr = "127.0.0.1:4711"

// failing answers the first n connects as adb does when adbd drops the connection: with exit status 0.
func failing(n int, connects *int, devices, key string) ADBRunner {
	return func(_ context.Context, args ...string) (string, error) {
		switch args[0] {
		case "connect":
			*connects++
			if *connects <= n {
				return "failed to connect to " + testAddr, nil
			}
			return "connected to " + testAddr, nil
		case "devices":
			return devices, nil
		}
		return key, nil
	}
}

func TestConnectADBTriesAgain(t *testing.T) {
	connects := 0
	if err := ConnectADB(context.Background(), failing(2, &connects, "", ""), Device{Name: "tv", Key: "k"}, testAddr); err != nil {
		t.Fatal(err)
	}
	if connects != 3 {
		t.Fatalf("%d connects, want 3", connects)
	}
}

func TestConnectADBGivesUp(t *testing.T) {
	connects := 0
	err := ConnectADB(context.Background(), failing(99, &connects, "", ""), Device{Name: "tv", Key: "k"}, testAddr)
	if err == nil || !strings.Contains(err.Error(), "failed to connect") || strings.Contains(err.Error(), "nil") {
		t.Fatalf("got %v", err)
	}
	if connects != connectTries {
		t.Fatalf("%d connects, want %d", connects, connectTries)
	}
}

func TestConnectADBNamesTheLANConnection(t *testing.T) {
	connects := 0
	run := failing(99, &connects, "List of devices attached\n192.0.2.1:5555\tdevice", "k")
	err := ConnectADB(context.Background(), run, Device{Name: "tv", Key: "k"}, testAddr)
	if err == nil || !strings.Contains(err.Error(), "already connected") {
		t.Fatalf("got %v", err)
	}
	if connects != 1 {
		t.Fatalf("%d connects, want 1", connects)
	}
}
