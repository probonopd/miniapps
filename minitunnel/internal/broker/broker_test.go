// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package broker_test

import (
	"bytes"
	"errors"
	"log"
	"net"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/broker"
	"github.com/probonopd/miniapps/minitunnel/internal/brokertest"
)

func config(b *brokertest.Broker, user, password string) broker.Config {
	return broker.Config{Host: b.Host, Port: b.Port, User: user, Password: password, Topic: "tv/test", TLS: b.TLS,
		CAFile: b.CAFile}
}

func fast(t *testing.T) {
	t.Helper()
	oldFirst, oldMax := broker.RetryFirst, broker.RetryMax
	broker.RetryFirst, broker.RetryMax = 50*time.Millisecond, 200*time.Millisecond
	t.Cleanup(func() { broker.RetryFirst, broker.RetryMax = oldFirst, oldMax })
}

type syncBuffer struct {
	mu sync.Mutex
	b  bytes.Buffer
}

func (s *syncBuffer) Write(p []byte) (int, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.b.Write(p)
}

func (s *syncBuffer) String() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.b.String()
}

func logTo(t *testing.T) *syncBuffer {
	t.Helper()
	buf := &syncBuffer{}
	broker.SetLogger(log.New(buf, "", 0))
	t.Cleanup(func() { broker.SetLogger(nil) })
	return buf
}

func waitFor(t *testing.T, what string, cond func() bool) {
	t.Helper()
	for end := time.Now().Add(10 * time.Second); time.Now().Before(end); time.Sleep(20 * time.Millisecond) {
		if cond() {
			return
		}
	}
	t.Fatalf("never happened: %s", what)
}

func TestARefusedSubscriptionIsAnError(t *testing.T) {
	b := brokertest.Start(t)
	b.SetLogin("u", brokertest.Login{Password: "p", Allow: []string{"tv/test"}})
	cl, err := broker.ConnectWith(config(b, "u", "p"), "test", broker.Options{Once: true})
	if err != nil {
		t.Fatal(err)
	}
	defer cl.Close()
	if err := cl.Subscribe("tv/test/tunnel/req", func([]byte) {}); err != nil {
		t.Fatalf("an allowed subscription: %v", err)
	}
	err = cl.Subscribe("tv/other/tunnel/req", func([]byte) {})
	if !errors.Is(err, broker.ErrRefused) {
		t.Fatalf("a forbidden subscription: got %v, want ErrRefused", err)
	}
	err = cl.SubscribeAll("tv/other/#", func(string, []byte, bool) {})
	if !errors.Is(err, broker.ErrRefused) {
		t.Fatalf("a forbidden filter: got %v, want ErrRefused", err)
	}
}

func TestAWrongPasswordIsAnErrorAtOnce(t *testing.T) {
	b := brokertest.Start(t)
	b.SetLogin("u", brokertest.Login{Password: "p"})
	start := time.Now()
	_, err := broker.ConnectWith(config(b, "u", "wrong"), "test", broker.Options{Once: true})
	if !errors.Is(err, broker.ErrLogin) {
		t.Fatalf("got %v, want ErrLogin", err)
	}
	if strings.Contains(err.Error(), "wrong") {
		t.Fatalf("the error names the password: %v", err)
	}
	if time.Since(start) > 5*time.Second {
		t.Fatalf("took %s", time.Since(start))
	}
}

// The service's connection keeps trying, as a device must, but says why it fails, and comes up once the login works.
func TestAWrongPasswordIsRetriedWithAnError(t *testing.T) {
	fast(t)
	out := logTo(t)
	b := brokertest.Start(t)
	b.SetLogin("u", brokertest.Login{Password: "other"})
	connected := make(chan struct{}, 4)
	cl, err := broker.ConnectWith(config(b, "u", "p"), "test", broker.Options{OnConnect: func(*broker.Client) { connected <- struct{}{} }})
	if err != nil {
		t.Fatal(err)
	}
	defer cl.Close()
	if cl.Connected() {
		t.Fatal("connected with a wrong password")
	}
	if !errors.Is(cl.Err(), broker.ErrLogin) {
		t.Fatalf("Err: %v, want ErrLogin", cl.Err())
	}
	if !strings.Contains(out.String(), "refuses the login") {
		t.Fatalf("nothing in the log about the login: %q", out.String())
	}
	b.SetLogin("u", brokertest.Login{Password: "p"})
	select {
	case <-connected:
	case <-time.After(10 * time.Second):
		t.Fatal("did not connect after the login was put right")
	}
	if cl.Err() != nil {
		t.Fatalf("Err after connecting: %v", cl.Err())
	}
}

func TestALostConnectionComesBack(t *testing.T) {
	fast(t)
	logTo(t)
	b := brokertest.Start(t)
	b.SetLogin("u", brokertest.Login{Password: "p"})
	var mu sync.Mutex
	ups, downs := 0, 0
	got := make(chan string, 8)
	cl, err := broker.ConnectWith(config(b, "u", "p"), "test", broker.Options{
		OnConnect: func(cl *broker.Client) {
			if err := cl.Subscribe("tv/test/x", func(p []byte) { got <- string(p) }); err != nil {
				t.Errorf("subscribe: %v", err)
			}
			mu.Lock()
			ups++
			mu.Unlock()
		},
		OnLost: func(*broker.Client) {
			mu.Lock()
			downs++
			mu.Unlock()
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	defer cl.Close()
	count := func(n *int) int {
		mu.Lock()
		defer mu.Unlock()
		return *n
	}
	waitFor(t, "first connect", func() bool { return count(&ups) == 1 })
	for round := 2; round <= 3; round++ {
		b.Stop()
		waitFor(t, "loss noticed", func() bool { return count(&downs) == round-1 && !cl.Connected() })
		time.Sleep(300 * time.Millisecond)
		if err := b.Resume(); err != nil {
			t.Fatal(err)
		}
		waitFor(t, "reconnect", func() bool { return count(&ups) == round })
		if err := cl.Publish("tv/test/x", []byte("hello")); err != nil {
			t.Fatalf("publish after reconnect %d: %v", round-1, err)
		}
		select {
		case <-got:
		case <-time.After(5 * time.Second):
			t.Fatalf("no message after reconnect %d", round-1)
		}
	}
}

// A broker that accepts a login and cuts the connection in the same moment, many times over: the loss arrives while
// the attempt that made the connection is still being finished, and the client must go on trying all the same.
func TestAConnectionCutRightAfterItsLoginComesBack(t *testing.T) {
	b := brokertest.Start(t)
	b.SetLogin("device", brokertest.Login{Password: "secret"})
	oldFirst, oldMax := broker.RetryFirst, broker.RetryMax
	broker.RetryFirst, broker.RetryMax = time.Millisecond, 2*time.Millisecond
	t.Cleanup(func() { broker.RetryFirst, broker.RetryMax = oldFirst, oldMax })
	for round := 0; round < 20; round++ {
		b.DropAfterConnect(40)
		cl, err := broker.ConnectWith(config(b, "device", "secret"), "test", broker.Options{})
		if err != nil {
			t.Fatal(err)
		}
		for end := time.Now().Add(10 * time.Second); b.Dropping() > 0 || !cl.Connected() || cl.Err() != nil; time.Sleep(5 * time.Millisecond) {
			if time.Now().After(end) {
				cl.Close()
				t.Fatalf("round %d: the client gave up with %d cuts to go (connected %v, error %v)", round, b.Dropping(),
					cl.Connected(), cl.Err())
			}
		}
		cl.Close()
	}
}

func TestAClosedClientStaysClosed(t *testing.T) {
	fast(t)
	logTo(t)
	b := brokertest.Start(t)
	b.SetLogin("u", brokertest.Login{Password: "p"})
	cl, err := broker.ConnectWith(config(b, "u", "p"), "test", broker.Options{})
	if err != nil {
		t.Fatal(err)
	}
	cl.Close()
	time.Sleep(time.Second)
	if n := b.Connections("u"); n != 0 {
		t.Fatalf("%d connections after Close", n)
	}
	if n := b.Connects("u"); n != 1 {
		t.Fatalf("%d logins, want 1", n)
	}
}

func TestTLS(t *testing.T) {
	b := brokertest.StartTLS(t)
	b.SetLogin("u", brokertest.Login{Password: "p"})
	cl, err := broker.ConnectWith(config(b, "u", "p"), "test", broker.Options{Once: true})
	if err != nil {
		t.Fatal(err)
	}
	cl.Close()

	t.Run("an unknown authority is refused", func(t *testing.T) {
		other := brokertest.StartTLS(t)
		cfg := config(b, "u", "p")
		cfg.CAFile = other.CAFile
		_, err := broker.ConnectWith(cfg, "test", broker.Options{Once: true})
		if !errors.Is(err, broker.ErrTLS) {
			t.Fatalf("got %v, want ErrTLS", err)
		}
	})
	t.Run("TLS to a broker without it is refused", func(t *testing.T) {
		plain := brokertest.Start(t)
		plain.SetLogin("u", brokertest.Login{Password: "p"})
		cfg := config(plain, "u", "p")
		cfg.TLS, cfg.CAFile = true, b.CAFile
		if _, err := broker.ConnectWith(cfg, "test", broker.Options{Once: true}); err == nil {
			t.Fatal("connected")
		}
	})
}

func TestCheckProvesBothDirections(t *testing.T) {
	b := brokertest.Start(t)
	b.SetLogin("ok", brokertest.Login{Password: "p", Allow: []string{"tv/test"}})
	b.SetLogin("mute", brokertest.Login{Password: "p", Allow: []string{"tv/test"}, NoPublish: true})
	b.SetLogin("deaf", brokertest.Login{Password: "p", Allow: []string{"tv/test"}, NoSubscribe: true})
	b.SetLogin("elsewhere", brokertest.Login{Password: "p", Allow: []string{"tv/other"}})
	for user, want := range map[string]error{"ok": nil, "mute": broker.ErrSilent, "deaf": broker.ErrRefused,
		"elsewhere": broker.ErrRefused} {
		cl, err := broker.ConnectWith(config(b, user, "p"), "test", broker.Options{Once: true})
		if err != nil {
			t.Fatal(err)
		}
		err = cl.Check("tv/test/tunnel/check/reply", 2*time.Second)
		cl.Close()
		if !errors.Is(err, want) {
			t.Errorf("%s: got %v, want %v", user, err, want)
		}
	}
}

func TestDescribeNamesTheCause(t *testing.T) {
	err := broker.Describe(&net.DNSError{Err: "no such host", Name: "broker.example", IsNotFound: true})
	if !errors.Is(err, broker.ErrName) {
		t.Fatalf("got %v, want ErrName", err)
	}
}
