// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package gateway

import (
	"bufio"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net"
	"os"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/broker"
)

type fakeBroker struct {
	mu        sync.Mutex
	published []string
	subs      map[string]func(string, []byte, bool)
	up        bool
}

func (f *fakeBroker) PublishRetained(topic string, payload []byte, retain bool) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	if !f.up {
		return fmt.Errorf("not connected")
	}
	f.published = append(f.published, fmt.Sprintf("%s=%s retain=%v", topic, payload, retain))
	return nil
}

func (f *fakeBroker) SubscribeAll(filter string, h func(string, []byte, bool)) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.subs[filter] = h
	return nil
}

func (f *fakeBroker) Unsubscribe(filter string) {
	f.mu.Lock()
	defer f.mu.Unlock()
	delete(f.subs, filter)
}

func (f *fakeBroker) Connected() bool { return f.up }

func (f *fakeBroker) all() []string {
	f.mu.Lock()
	defer f.mu.Unlock()
	return append([]string(nil), f.published...)
}

func TestTopics(t *testing.T) {
	g := New("tv/wohnzimmer", "homeassistant", nil, nil, nil, nil)
	for topic, want := range map[string]bool{
		"tv/wohnzimmer/scale":           true,
		"tv/wohnzimmer/status":          true,
		"homeassistant/sensor/x/config": true,
		"tv/wohnzimmer":                 false,
		"tv/wohnzimmer/tunnel/req":      false,
		"tv/wohnzimmer/tunnel":          false,
		"tv/kueche/scale":               false,
		"tv/wohnzimmer/+":               false,
		"tv/wohnzimmerX/scale":          false,
		"other/topic":                   false,
	} {
		if g.Allowed(topic) != want {
			t.Errorf("Allowed(%q) = %v", topic, !want)
		}
	}
	for filter, want := range map[string]bool{
		"tv/wohnzimmer/set/#":    true,
		"tv/wohnzimmer/cmd/+":    true,
		"tv/wohnzimmer/#":        false,
		"tv/wohnzimmer/+/req":    false,
		"tv/wohnzimmer/tunnel/#": false,
		"tv/#":                   false,
		"tv/wohnzimmer/set/a#":   false,
		"tv/wohnzimmer/set/#/x":  false,
	} {
		if g.AllowedFilter(filter) != want {
			t.Errorf("AllowedFilter(%q) = %v", filter, !want)
		}
	}
	for _, c := range []struct {
		f, t string
		want bool
	}{
		{"a/set/#", "a/set/volume", true},
		{"a/set/#", "a/set", true},
		{"a/+/x", "a/b/x", true},
		{"a/+/x", "a/b/c/x", false},
		{"a/b", "a/b/c", false},
	} {
		if Matches(c.f, c.t) != c.want {
			t.Errorf("Matches(%q, %q) = %v", c.f, c.t, !c.want)
		}
	}
}

func TestUIDs(t *testing.T) {
	list := "org.minitv 10153 0 /data/user/0/org.minitv default:targetSdkVersion=28 3003\n" +
		"org.other 10154 0 /data/user/0/org.other default 3003\n"
	got := UIDs(strings.NewReader(list), []string{"org.minitv", "org.missing"})
	if len(got) != 1 || got[10153] != "org.minitv" {
		t.Errorf("UIDs = %v", got)
	}
}

type testClient struct {
	conn net.Conn
	r    *bufio.Reader
}

func (c *testClient) send(t *testing.T, l Line) {
	b, _ := json.Marshal(l)
	if _, err := c.conn.Write(append(b, '\n')); err != nil {
		t.Fatal(err)
	}
}

func (c *testClient) next(t *testing.T) Line {
	c.conn.SetReadDeadline(time.Now().Add(5 * time.Second))
	s, err := c.r.ReadString('\n')
	if err != nil {
		t.Fatalf("read: %v", err)
	}
	var l Line
	if err := json.Unmarshal([]byte(s), &l); err != nil {
		t.Fatal(err)
	}
	return l
}

// deviceWill is what the gateway reported as the device's will.
type deviceWill struct {
	mu sync.Mutex
	w  broker.Will
}

func (d *deviceWill) payload() string {
	d.mu.Lock()
	defer d.mu.Unlock()
	return d.w.Payload
}

func start(t *testing.T, allowed func(int) bool) (*fakeBroker, string, *deviceWill) {
	fb := &fakeBroker{subs: map[string]func(string, []byte, bool){}, up: true}
	addr := fmt.Sprintf("@minitunnel-mqtt-test-%d-%s", os.Getpid(), t.Name())
	ln, err := net.Listen("unix", addr)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { ln.Close() })
	dw := &deviceWill{}
	g := New("tv/wohnzimmer", "homeassistant", allowed, func() Broker { return fb },
		func(w broker.Will) {
			dw.mu.Lock()
			dw.w = w
			dw.mu.Unlock()
		}, log.New(io.Discard, "", 0))
	go g.Serve(ln)
	return fb, addr, dw
}

func dial(t *testing.T, addr string) *testClient {
	conn, err := net.Dial("unix", addr)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { conn.Close() })
	return &testClient{conn: conn, r: bufio.NewReader(conn)}
}

func waitFor(t *testing.T, what string, ok func() bool) {
	for i := 0; i < 100; i++ {
		if ok() {
			return
		}
		time.Sleep(20 * time.Millisecond)
	}
	t.Fatalf("timed out waiting for %s", what)
}

func TestClient(t *testing.T) {
	me := os.Getuid()
	fb, addr, dw := start(t, func(uid int) bool { return uid == me })
	c := dial(t, addr)
	if h := c.next(t); h.Op != "hello" || h.Topic != "tv/wohnzimmer" || h.Connected == nil || !*h.Connected {
		t.Fatalf("hello: %+v", h)
	}
	c.send(t, Line{Op: "hello", Name: "test"})

	c.send(t, Line{Op: "pub", Topic: "tv/wohnzimmer/scale", Payload: `{"w":1}`, Retain: true, ID: 1})
	if a := c.next(t); a.Op != "ack" || a.ID != 1 || a.OK == nil || !*a.OK {
		t.Fatalf("ack: %+v", a)
	}
	c.send(t, Line{Op: "pub", Topic: "tv/wohnzimmer/tunnel/req", Payload: "x", ID: 2})
	if a := c.next(t); a.Op != "ack" || a.ID != 2 || a.OK == nil || *a.OK {
		t.Fatalf("tunnel topic was not refused: %+v", a)
	}

	c.send(t, Line{Op: "sub", Topic: "tv/wohnzimmer/set/#"})
	waitFor(t, "subscription", func() bool {
		fb.mu.Lock()
		defer fb.mu.Unlock()
		return fb.subs["tv/wohnzimmer/set/#"] != nil
	})
	fb.mu.Lock()
	h := fb.subs["tv/wohnzimmer/set/#"]
	fb.mu.Unlock()
	h("tv/wohnzimmer/set/volume", []byte("5"), true)
	if m := c.next(t); m.Op != "msg" || m.Topic != "tv/wohnzimmer/set/volume" || m.Payload != "5" || !m.Retain {
		t.Fatalf("msg: %+v", m)
	}

	c.send(t, Line{Op: "will", Topic: "tv/wohnzimmer/status", Payload: "offline", Retain: true, Device: true})
	waitFor(t, "device will", func() bool { return dw.payload() == "offline" })
	c.conn.Close()
	waitFor(t, "will on disconnect", func() bool {
		for _, p := range fb.all() {
			if p == "tv/wohnzimmer/status=offline retain=true" {
				return true
			}
		}
		return false
	})
	waitFor(t, "unsubscribe", func() bool {
		fb.mu.Lock()
		defer fb.mu.Unlock()
		return fb.subs["tv/wohnzimmer/set/#"] == nil
	})
}

func TestByeSkipsWill(t *testing.T) {
	me := os.Getuid()
	fb, addr, _ := start(t, func(uid int) bool { return uid == me })
	c := dial(t, addr)
	c.next(t)
	c.send(t, Line{Op: "will", Topic: "tv/wohnzimmer/status", Payload: "offline", Retain: true})
	c.send(t, Line{Op: "bye"})
	c.send(t, Line{Op: "pub", Topic: "tv/wohnzimmer/status", Payload: "stopped", Retain: true, ID: 1})
	c.next(t)
	c.conn.Close()
	time.Sleep(200 * time.Millisecond)
	for _, p := range fb.all() {
		if strings.Contains(p, "=offline") {
			t.Fatalf("will published after bye: %v", fb.all())
		}
	}
}

func TestRefused(t *testing.T) {
	_, addr, _ := start(t, func(int) bool { return false })
	c := dial(t, addr)
	c.conn.SetReadDeadline(time.Now().Add(5 * time.Second))
	if _, err := c.r.ReadString('\n'); err == nil {
		t.Fatal("a refused client got an answer")
	}
}
