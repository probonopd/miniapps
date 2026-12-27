// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package device

// Shared by the tests of the login change (in this package and in device_test).

import (
	"bufio"
	"encoding/json"
	"fmt"
	"net"
	"os"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/broker"
	"github.com/probonopd/miniapps/minitunnel/internal/brokertest"
	"github.com/probonopd/miniapps/minitunnel/internal/gateway"
)

var gatewayCounter, wordCounter atomic.Int64

// UniqueGateway gives the service of a test its own socket: a real service may run on the machine of the test.
func UniqueGateway() string {
	return fmt.Sprintf("@minitunnel-mqtt-login-test-%d-%d", os.Getpid(), gatewayCounter.Add(1))
}

// TestTopic is the device topic of the login tests.
const TestTopic = "tv/test"

// LoginsForTest puts the logins of the login tests on a broker: two that work, and one for the test itself.
func LoginsForTest(b *brokertest.Broker) {
	b.SetLogin("old", brokertest.Login{Password: "old-password", Allow: []string{TestTopic, "homeassistant"}})
	b.SetLogin("new", brokertest.Login{Password: "new-password", Allow: []string{TestTopic, "homeassistant"}})
	b.SetLogin("admin", brokertest.Login{Password: "admin"})
}

// ConfigForTest is a login of b on the device topic.
func ConfigForTest(b *brokertest.Broker, user, password string) broker.Config {
	return broker.Config{Host: b.Host, Port: b.Port, User: user, Password: password, Topic: TestTopic, TLS: b.TLS,
		CAFile: b.CAFile}
}

// TestApp is an app on the device, as minitv is one: it leaves the device's last will, subscribes to its commands
// and reports "online" each time the gateway says the broker is there. It connects again when the service restarts.
type TestApp struct {
	addr string
	mu   sync.Mutex
	conn net.Conn
	got  []string
	up   bool
	stop chan struct{}
}

// StartTestApp runs an app against the gateway at addr until the test ends.
func StartTestApp(t testing.TB, addr string) *TestApp {
	a := &TestApp{addr: addr, stop: make(chan struct{})}
	go a.run()
	t.Cleanup(func() {
		close(a.stop)
		a.mu.Lock()
		if a.conn != nil {
			a.conn.Close()
		}
		a.mu.Unlock()
	})
	return a
}

func (a *TestApp) run() {
	for {
		select {
		case <-a.stop:
			return
		default:
		}
		conn, err := net.Dial("unix", a.addr)
		if err != nil {
			time.Sleep(50 * time.Millisecond)
			continue
		}
		a.mu.Lock()
		a.conn = conn
		a.mu.Unlock()
		a.serve(conn)
		a.mu.Lock()
		a.up = false
		a.mu.Unlock()
		conn.Close()
	}
}

func (a *TestApp) serve(conn net.Conn) {
	send := func(l gateway.Line) {
		data, _ := json.Marshal(l)
		conn.Write(append(data, '\n'))
	}
	online := func() {
		send(gateway.Line{Op: "pub", Topic: TestTopic + "/status", Payload: "online", Retain: true})
	}
	send(gateway.Line{Op: "hello", Name: "testapp"})
	send(gateway.Line{Op: "will", Topic: TestTopic + "/status", Payload: "offline", Retain: true, Device: true})
	send(gateway.Line{Op: "sub", Topic: TestTopic + "/cmd/#"})
	sc := bufio.NewScanner(conn)
	for sc.Scan() {
		var l gateway.Line
		if json.Unmarshal(sc.Bytes(), &l) != nil {
			return
		}
		switch l.Op {
		case "hello", "state":
			up := l.Connected != nil && *l.Connected
			a.mu.Lock()
			a.up = up
			a.mu.Unlock()
			if up {
				online()
			}
		case "msg":
			a.mu.Lock()
			a.got = append(a.got, l.Payload)
			a.mu.Unlock()
		}
	}
}

// Up tells whether the gateway has told the app that the broker is there.
func (a *TestApp) Up() bool {
	a.mu.Lock()
	defer a.mu.Unlock()
	return a.up
}

// Count is how often the app got the command word.
func (a *TestApp) Count(word string) int {
	a.mu.Lock()
	defer a.mu.Unlock()
	n := 0
	for _, g := range a.got {
		if g == word {
			n++
		}
	}
	return n
}

// ExactlyOnce sends the app a command through the broker and fails unless it arrives once, not twice and not never:
// the apps must be on one working connection, whatever a login change is doing.
func (a *TestApp) ExactlyOnce(t testing.TB, admin *broker.Client, word string) {
	t.Helper()
	deadline := time.Now().Add(15 * time.Second)
	// Sent again until it arrives: while the apps move between connections a command can be lost, as it can
	// whenever a device reconnects. Each try has its own word, so a late one is not taken for a duplicate.
	for try := 0; ; try++ {
		w := fmt.Sprintf("%s-%d-%d", word, wordCounter.Add(1), try)
		if err := admin.Publish(TestTopic+"/cmd/test", []byte(w)); err != nil {
			t.Fatalf("publish: %v", err)
		}
		for end := time.Now().Add(time.Second); time.Now().Before(end) && a.Count(w) == 0; {
			time.Sleep(10 * time.Millisecond)
		}
		if a.Count(w) > 0 {
			// A copy over a second connection would be here by now.
			time.Sleep(150 * time.Millisecond)
			if n := a.Count(w); n != 1 {
				t.Fatalf("the app got %q %d times", w, n)
			}
			return
		}
		if time.Now().After(deadline) {
			t.Fatalf("the app never got %q: it is cut off from the broker", word)
		}
	}
}

// WaitFor fails the test unless cond comes true in time.
func WaitFor(t testing.TB, what string, cond func() bool) {
	t.Helper()
	for end := time.Now().Add(20 * time.Second); time.Now().Before(end); time.Sleep(20 * time.Millisecond) {
		if cond() {
			return
		}
	}
	t.Fatalf("never happened: %s", what)
}

// DiskLogin is the user name of the login in the configuration in dir, read the way the service reads it at its
// start; it fails the test when the file is not whole.
func DiskLogin(t testing.TB, dir string) (user, loginID string) {
	t.Helper()
	data, err := os.ReadFile(dir + "/" + ConfigFile)
	if err != nil {
		t.Fatalf("%s: %v", ConfigFile, err)
	}
	var cfg Config
	if err := json.Unmarshal(data, &cfg); err != nil {
		t.Fatalf("%s is not whole: %v (%q)", ConfigFile, err, data)
	}
	if cfg.Broker.Host == "" || cfg.Broker.Topic != TestTopic {
		t.Fatalf("%s lost its content: %q", ConfigFile, data)
	}
	return cfg.Broker.User, cfg.LoginID
}

// SetConnectPause makes the service slow, by d, in noting a broker connection it has made: what a loaded device
// does by itself now and then.
func SetConnectPause(d time.Duration) {
	connectPause = nil
	if d > 0 {
		connectPause = func() { time.Sleep(d) }
	}
}
