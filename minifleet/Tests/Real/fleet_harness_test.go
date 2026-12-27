// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: BSD-2-Clause

package main

// Not part of minitunnel: Fleet's test of its reader against the real set-login command. Tests/real-set-login.sh
// lays this file over minitunnel/cmd/minitunnel for one `go test` run, so that it can use minitunnel's own test
// broker and device (as TestSetLoginCommand does) without a file being added there. Everything is on the loopback
// interface and in temporary directories; this computer's real configuration is never read.

import (
	"context"
	"crypto/ed25519"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/broker"
	"github.com/probonopd/miniapps/minitunnel/internal/brokertest"
	"github.com/probonopd/miniapps/minitunnel/internal/device"
	"github.com/probonopd/miniapps/minitunnel/internal/keys"
)

func TestFleetReader(t *testing.T) {
	command := os.Getenv("FLEET_READER_COMMAND")
	if command == "" {
		t.Skip("only run by Fleet's Tests/real-set-login.sh")
	}
	b := brokertest.Start(t)
	b.SetLogin("old", brokertest.Login{Password: "old-password", Allow: []string{testTopic}})
	b.SetLogin("new", brokertest.Login{Password: "new-secret", Allow: []string{testTopic}})
	dir := t.TempDir()
	os.Chmod(dir, 0o700)
	devKey, err := device.LoadOrCreateKey(dir)
	if err != nil {
		t.Fatal(err)
	}
	owner := home(t, b, devKey.Public().(ed25519.PublicKey))
	cfg, _ := json.Marshal(device.Config{Broker: broker.Config{Host: b.Host, Port: b.Port, User: "old",
		Password: "old-password", Topic: testTopic}})
	os.WriteFile(filepath.Join(dir, device.ConfigFile), cfg, 0o600)
	os.WriteFile(filepath.Join(dir, device.AuthorizedFile),
		[]byte("ed25519 "+keys.Encode(owner.Public().(ed25519.PublicKey))+" test\n"), 0o600)
	device.GatewayAddress = fmt.Sprintf("@minitunnel-mqtt-fleet-test-%d", os.Getpid())
	s, err := device.New(dir, io.Discard)
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() {
		s.Run(ctx)
		close(done)
	}()
	defer func() {
		cancel()
		<-done
	}()
	for end := time.Now().Add(10 * time.Second); !b.Subscribed("old", testTopic+"/tunnel/req"); time.Sleep(20 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatal("the device did not come up")
		}
	}
	// The reader runs the minitunnel program as Fleet does; it finds the test's configuration through the
	// environment set by home().
	c := exec.Command("/bin/sh", "-c", command)
	c.Env = append(os.Environ(), "FLEET_REAL_SERVER="+b.Host, fmt.Sprintf("FLEET_REAL_PORT=%d", b.Port),
		"FLEET_REAL_TOPIC="+testTopic)
	c.Stdout, c.Stderr = os.Stdout, os.Stderr
	if err := c.Run(); err != nil {
		t.Fatalf("Fleet's reader: %v", err)
	}
	var onDevice device.Config
	data, _ := os.ReadFile(filepath.Join(dir, device.ConfigFile))
	// The reader changes the login, changes it back, and stops a third change in its trial.
	if err := json.Unmarshal(data, &onDevice); err != nil || onDevice.Broker.User != "old" {
		t.Errorf("after Fleet's changes the device has the login %q (%v), want \"old\"", onDevice.Broker.User, err)
	}
}
