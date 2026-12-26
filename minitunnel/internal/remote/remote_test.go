// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package remote

import (
	"bytes"
	"net"
	"testing"
	"time"
)

// TestRoundTrip drives Do against Serve over an in-memory pipe, with the host shell standing in for the device's.
func TestRoundTrip(t *testing.T) {
	old := deviceShell
	deviceShell = "/bin/sh"
	defer func() { deviceShell = old }()

	pc, dev := net.Pipe()
	go func() { _ = Serve(dev) }()

	var out bytes.Buffer
	type result struct {
		code int
		err  error
	}
	res := make(chan result, 1)
	go func() {
		code, err := Do(pc, "printf 'hi\\n'; exit 3", &out)
		res <- result{code, err}
	}()

	select {
	case r := <-res:
		if r.err != nil {
			t.Fatalf("Do: %v", r.err)
		}
		if r.code != 3 {
			t.Fatalf("exit code = %d, want 3", r.code)
		}
		if out.String() != "hi\n" {
			t.Fatalf("output = %q, want %q", out.String(), "hi\n")
		}
	case <-time.After(10 * time.Second):
		t.Fatal("timeout waiting for the command to finish")
	}
}

// TestEmptyCommand: the device rejects an empty command rather than running a bare shell.
func TestEmptyCommand(t *testing.T) {
	pc, dev := net.Pipe()
	errc := make(chan error, 1)
	go func() { errc <- Serve(dev) }()

	go func() {
		var out bytes.Buffer
		_, _ = Do(pc, "", &out)
	}()

	select {
	case err := <-errc:
		if err == nil {
			t.Fatal("Serve accepted an empty command")
		}
	case <-time.After(10 * time.Second):
		t.Fatal("timeout")
	}
}
