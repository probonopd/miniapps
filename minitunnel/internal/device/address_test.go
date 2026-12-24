// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package device

import (
	"net"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func TestAppHostedAddressIsAlwaysLoopback(t *testing.T) {
	dir := t.TempDir()
	s := &Service{dir: dir, AppHosted: true}
	if a, err := s.adbAddress(); err == nil {
		t.Fatalf("no port file, yet %q", a)
	}
	for text, want := range map[string]string{
		"32889\n": "127.0.0.1:32889", "": "", "0": "", "70000": "", "192.0.2.1:80": "", "80@192.0.2.1": "",
	} {
		if err := os.WriteFile(filepath.Join(dir, PortFile), []byte(text), 0o600); err != nil {
			t.Fatal(err)
		}
		got, err := s.adbAddress()
		if got != want || (err == nil) != (want != "") {
			t.Errorf("%q: got %q, %v; want %q", text, got, err, want)
		}
	}
	if a, err := (&Service{dir: dir}).adbAddress(); err != nil || a != ADBAddress {
		t.Errorf("without the app: %q, %v", a, err)
	}
}

func TestDialStartsADBAndFollowsItsNewPort(t *testing.T) {
	dir := t.TempDir()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	asked := 0
	s := &Service{dir: dir, AppHosted: true, StartADB: func() {
		asked++
		time.AfterFunc(300*time.Millisecond, func() {
			_, port, _ := net.SplitHostPort(ln.Addr().String())
			os.WriteFile(filepath.Join(dir, PortFile), []byte(port), 0o600)
		})
	}}
	for range 2 {
		conn, err := s.dialADB()
		if err != nil {
			t.Fatal(err)
		}
		conn.Close()
	}
	if asked != 1 {
		t.Errorf("asked %d times, want once: the second time adb was running", asked)
	}
}
