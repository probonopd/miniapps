// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package device

import (
	"testing"
	"time"
)

var t0 = time.Unix(1_800_000_000, 0)

func TestALiveTunnelKeepsTheLease(t *testing.T) {
	l := &lease{timeout: 3 * time.Minute}
	a, ok := l.acquire(t0, nil)
	if !ok {
		t.Fatal("first acquire failed")
	}
	// Renewed every minute for an hour: nobody else gets in.
	for m := 1; m <= 60; m++ {
		now := t0.Add(time.Duration(m) * time.Minute)
		if !l.renew(a, now) {
			t.Fatalf("renew at %d min failed", m)
		}
		if _, ok := l.acquire(now.Add(time.Second), nil); ok {
			t.Fatalf("taken over at %d min although renewed", m)
		}
	}
}

func TestAStuckTunnelLosesTheLeaseAndIsClosed(t *testing.T) {
	l := &lease{timeout: 3 * time.Minute}
	closed := make(chan struct{})
	a, _ := l.acquire(t0, func() { close(closed) })
	// Never renewed (its handler is stuck): still busy just before the lease ends...
	if _, ok := l.acquire(t0.Add(3*time.Minute-time.Second), nil); ok {
		t.Fatal("taken over before the lease ended")
	}
	// ...and free right after, with the stuck tunnel closed.
	b, ok := l.acquire(t0.Add(3*time.Minute+time.Second), nil)
	if !ok || b == nil {
		t.Fatal("still busy after the lease ended")
	}
	select {
	case <-closed:
	case <-time.After(time.Second):
		t.Fatal("the stuck tunnel was not closed")
	}
	// The old holder cannot renew any more, nor release the new one's lease.
	if l.renew(a, t0.Add(4*time.Minute)) {
		t.Fatal("the evicted holder renewed")
	}
	l.release(a)
	if _, ok := l.acquire(t0.Add(4*time.Minute), nil); ok {
		t.Fatal("the evicted holder's release freed the new holder's lease")
	}
}

func TestAStuckEvictionDoesNotBlockTheNewTunnel(t *testing.T) {
	l := &lease{timeout: time.Minute}
	l.acquire(t0, func() { select {} })
	done := make(chan bool)
	go func() {
		_, ok := l.acquire(t0.Add(2*time.Minute), nil)
		done <- ok
	}()
	select {
	case ok := <-done:
		if !ok {
			t.Fatal("not acquired")
		}
	case <-time.After(time.Second):
		t.Fatal("a close function that hangs blocked the new tunnel")
	}
}

func TestReleaseFreesAtOnce(t *testing.T) {
	l := &lease{timeout: time.Hour}
	a, _ := l.acquire(t0, nil)
	l.release(a)
	if _, ok := l.acquire(t0.Add(time.Second), nil); !ok {
		t.Fatal("still busy after release")
	}
}
