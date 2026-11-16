// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package device

import (
	"sync"
	"time"
)

// lease is the one tunnel a device serves at a time. It is held only as long as it is renewed: a tunnel whose
// handler stopped renewing (stuck in a library call after the connection dropped, a deadlock, a bug) loses it after
// the lease time, and the next request takes over and closes the old tunnel. So the device can never stay busy
// for longer than the lease, whatever happens to a tunnel. A crash of the whole service frees it too: init starts
// it again, and the lease lives only in memory.
type lease struct {
	mu      sync.Mutex
	holder  *tenancy
	timeout time.Duration
}

// tenancy is one holder of the lease.
type tenancy struct {
	until time.Time
	// Closes the holder's tunnel when another request takes over an expired lease.
	evict func()
}

// acquire gives the lease to a new tunnel, or reports that a live one holds it. An expired holder is evicted:
// its close function runs in its own goroutine, so a holder that is stuck cannot block the new one.
func (l *lease) acquire(now time.Time, evict func()) (*tenancy, bool) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.holder != nil && now.Before(l.holder.until) {
		return nil, false
	}
	if old := l.holder; old != nil && old.evict != nil {
		go old.evict()
	}
	l.holder = &tenancy{until: now.Add(l.timeout), evict: evict}
	return l.holder, true
}

// renew keeps the lease for another timeout; false when it was lost meanwhile (taken over after expiring).
func (l *lease) renew(t *tenancy, now time.Time) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.holder != t {
		return false
	}
	t.until = now.Add(l.timeout)
	return true
}

// release gives the lease back, if this tunnel still holds it.
func (l *lease) release(t *tenancy) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.holder == t {
		l.holder = nil
	}
}
