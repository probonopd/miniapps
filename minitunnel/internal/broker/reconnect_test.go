// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package broker

import (
	"sync/atomic"
	"testing"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/brokertest"
)

// The broker cuts a connection that was made a moment ago, and the loss is reported while the attempt that made
// it is not yet finished: the report must not be lost, or nobody ever connects again.
func TestALossDuringTheEndOfAnAttemptIsNotForgotten(t *testing.T) {
	b := brokertest.Start(t)
	b.SetLogin("device", brokertest.Login{Password: "secret"})
	oldFirst, oldMax := RetryFirst, RetryMax
	RetryFirst, RetryMax = 20*time.Millisecond, 50*time.Millisecond
	defer func() { RetryFirst, RetryMax = oldFirst, oldMax }()
	var losses atomic.Int32
	var once atomic.Bool
	afterAttempt = func() {
		if once.Swap(true) {
			return
		}
		seen := losses.Load()
		b.Cut("device")
		for end := time.Now().Add(5 * time.Second); losses.Load() == seen && time.Now().Before(end); {
			time.Sleep(time.Millisecond)
		}
		// The loss is reported; what it started has had its time to run.
		time.Sleep(50 * time.Millisecond)
	}
	defer func() { afterAttempt = nil }()
	cl, err := ConnectWith(Config{Host: b.Host, Port: b.Port, User: "device", Password: "secret", Topic: "tv/test"}, "test",
		Options{OnLost: func(*Client) { losses.Add(1) }})
	if err != nil {
		t.Fatal(err)
	}
	defer cl.Close()
	// The first loss starts the attempts; the second comes at the end of the attempt that answers the first.
	b.Cut("device")
	for end := time.Now().Add(5 * time.Second); losses.Load() < 2; time.Sleep(5 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatalf("%d losses seen, want 2", losses.Load())
		}
	}
	for end := time.Now().Add(5 * time.Second); !cl.Connected() || cl.Err() != nil; time.Sleep(5 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatalf("the client never connected again (connected %v, error %v)", cl.Connected(), cl.Err())
		}
	}
}
