// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

// Package gateway lets the device's own apps and root helpers use minitunnel's broker connection, so that a device
// holds one connection instead of one per app (DESIGN.md, "MQTT gateway"). Clients connect to an abstract Unix
// socket and speak JSON lines; who may connect is decided by the peer's uid, which topics by the device topic.
package gateway

import (
	"bufio"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net"
	"strings"
	"sync"
	"unicode/utf8"

	"github.com/probonopd/miniapps/minitunnel/internal/broker"
)

// Address of the socket ("@": abstract, no file, nothing to clean up after a crash).
const Address = "@minitunnel-mqtt"

// queueLines: a client that does not read its messages is closed when this many wait for it.
const queueLines = 100

// maxLine: the broker takes 1 MB per message; a line carries one message and its JSON around it.
const maxLine = 2 << 20

// Broker is what the gateway needs of the broker connection (broker.Client; a fake in the tests).
type Broker interface {
	PublishRetained(topic string, payload []byte, retain bool) error
	SubscribeAll(filter string, handle func(topic string, payload []byte, retained bool)) error
	Unsubscribe(filter string)
	Connected() bool
}

// Line is one JSON line, either way.
type Line struct {
	Op        string `json:"op"`
	Name      string `json:"name,omitempty"`
	Topic     string `json:"topic,omitempty"`
	Payload   string `json:"payload,omitempty"`
	Retain    bool   `json:"retain,omitempty"`
	ID        int64  `json:"id,omitempty"`
	Device    bool   `json:"device,omitempty"`
	Connected *bool  `json:"connected,omitempty"`
	OK        *bool  `json:"ok,omitempty"`
	Error     string `json:"error,omitempty"`
}

// Gateway serves the clients.
type Gateway struct {
	topic     string
	discovery string
	allowed   func(uid int) bool
	broker    func() Broker
	// The device's last will, from a client: the service keeps it and puts it on its own connection.
	onDeviceWill func(broker.Will)
	logger       *log.Logger

	mu      sync.Mutex
	clients map[*client]bool
	// Subscriptions on the broker, with how many clients want each.
	subs map[string]int
	// The service stops: no client is taken any more.
	closed bool
}

// New makes a gateway for the device topic and the Home Assistant discovery prefix. allowed decides by the peer's
// uid; brokerFn gives the current broker connection (it can be replaced, for a new last will).
func New(topic, discovery string, allowed func(uid int) bool, brokerFn func() Broker, onDeviceWill func(broker.Will),
	logger *log.Logger) *Gateway {
	return &Gateway{topic: topic, discovery: discovery, allowed: allowed, broker: brokerFn, onDeviceWill: onDeviceWill,
		logger: logger, clients: map[*client]bool{}, subs: map[string]int{}}
}

type client struct {
	g    *Gateway
	conn net.Conn
	name string
	out  chan []byte
	once sync.Once
	will *broker.Will
	bye  bool
	mu   sync.Mutex
	subs map[string]bool
	gone chan struct{}
}

// Serve accepts clients until the listener is closed.
func (g *Gateway) Serve(ln net.Listener) error {
	for {
		conn, err := ln.Accept()
		if err != nil {
			return err
		}
		uid, err := peerUID(conn)
		if err != nil || !g.allowed(uid) {
			g.logger.Printf("gateway: refused a client (uid %d, %v)", uid, err)
			conn.Close()
			continue
		}
		c := &client{g: g, conn: conn, name: fmt.Sprintf("uid %d", uid), out: make(chan []byte, queueLines),
			subs: map[string]bool{}, gone: make(chan struct{})}
		g.mu.Lock()
		if g.closed {
			g.mu.Unlock()
			conn.Close()
			continue
		}
		g.clients[c] = true
		g.mu.Unlock()
		go c.write()
		go c.read()
	}
}

// SetConnected tells the clients that the broker connection went up or down. After up, the subscriptions are
// made again (a clean session forgot them) before the clients hear of it, so that their state goes out complete.
func (g *Gateway) SetConnected(up bool) {
	if up {
		if err := g.Resubscribe(); err != nil {
			g.logger.Printf("gateway: %v", err)
		}
	}
	g.Notify(up)
}

// Filters are the subscriptions the clients hold now.
func (g *Gateway) Filters() []string {
	g.mu.Lock()
	defer g.mu.Unlock()
	filters := make([]string, 0, len(g.subs))
	for f := range g.subs {
		filters = append(filters, f)
	}
	return filters
}

// Resubscribe makes the clients' subscriptions on the broker connection of now. It tries them all and returns the
// first failure: a login that may not have one of them must not carry the apps.
func (g *Gateway) Resubscribe() error {
	var first error
	for _, f := range g.Filters() {
		if err := g.broker().SubscribeAll(f, g.Deliver); err != nil && first == nil {
			first = fmt.Errorf("subscribe %s: %w", f, err)
		}
	}
	return first
}

// Notify tells the clients that the broker connection is up or down; after up they send their state again.
func (g *Gateway) Notify(up bool) {
	for _, c := range g.all() {
		c.send(Line{Op: "state", Connected: &up})
	}
}

// Close ends every client, when the service stops: one that stayed connected would wait for ever on a service
// that is gone, instead of connecting to the next one.
func (g *Gateway) Close() {
	g.mu.Lock()
	// A client that was accepted a moment ago and is not in the list yet must not slip through.
	g.closed = true
	g.mu.Unlock()
	for _, c := range g.all() {
		c.mu.Lock()
		// The device's own last will tells of the stop; the clients' wills could not be published any more.
		c.bye = true
		c.mu.Unlock()
		c.close()
	}
}

// Clients is how many clients are connected.
func (g *Gateway) Clients() int {
	g.mu.Lock()
	defer g.mu.Unlock()
	return len(g.clients)
}

// HasWill tells whether a connected client has left a will on topic: the app that reports the device's state
// there is running.
func (g *Gateway) HasWill(topic string) bool {
	for _, c := range g.all() {
		c.mu.Lock()
		has := c.will != nil && c.will.Topic == topic
		c.mu.Unlock()
		if has {
			return true
		}
	}
	return false
}

// all is a copy of the client set: sending happens outside the lock (a full queue closes the client, which locks).
func (g *Gateway) all() []*client {
	g.mu.Lock()
	defer g.mu.Unlock()
	out := make([]*client, 0, len(g.clients))
	for c := range g.clients {
		out = append(out, c)
	}
	return out
}

// Deliver hands a broker message to every client whose subscription matches it.
func (g *Gateway) Deliver(topic string, payload []byte, retained bool) {
	if !g.Allowed(topic) {
		return
	}
	text := string(payload)
	if !utf8.Valid(payload) {
		text = strings.ToValidUTF8(text, "�")
	}
	for _, c := range g.all() {
		c.mu.Lock()
		match := false
		for f := range c.subs {
			if Matches(f, topic) {
				match = true
				break
			}
		}
		c.mu.Unlock()
		if match {
			c.send(Line{Op: "msg", Topic: topic, Payload: text, Retain: retained})
		}
	}
}

// Allowed tells whether clients may use a topic (no wildcards): below the device topic but not its tunnel, or below
// the discovery prefix.
func (g *Gateway) Allowed(topic string) bool {
	if topic == "" || strings.ContainsAny(topic, "+#") {
		return false
	}
	if g.discovery != "" && strings.HasPrefix(topic, g.discovery+"/") {
		return true
	}
	rest, ok := strings.CutPrefix(topic, g.topic+"/")
	if !ok || rest == "" {
		return false
	}
	first, _, _ := strings.Cut(rest, "/")
	return first != "tunnel"
}

// AllowedFilter tells whether clients may subscribe to a filter: its first level below the device topic must be
// written out and not the tunnel's, so that no wildcard can reach the tunnel's signaling.
func (g *Gateway) AllowedFilter(filter string) bool {
	if g.discovery != "" && strings.HasPrefix(filter, g.discovery+"/") {
		return validFilter(filter)
	}
	rest, ok := strings.CutPrefix(filter, g.topic+"/")
	if !ok || rest == "" {
		return false
	}
	first, _, _ := strings.Cut(rest, "/")
	return first != "tunnel" && first != "+" && first != "#" && validFilter(filter)
}

// validFilter: "+" and "#" only as whole levels, "#" only last.
func validFilter(f string) bool {
	levels := strings.Split(f, "/")
	for i, l := range levels {
		if strings.ContainsAny(l, "+#") && len(l) != 1 {
			return false
		}
		if l == "#" && i != len(levels)-1 {
			return false
		}
	}
	return true
}

// Matches is MQTT's topic filter match.
func Matches(filter, topic string) bool {
	f := strings.Split(filter, "/")
	t := strings.Split(topic, "/")
	for i, l := range f {
		if l == "#" {
			return true
		}
		if i >= len(t) || (l != "+" && l != t[i]) {
			return false
		}
	}
	return len(f) == len(t)
}

func (c *client) label() string {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.name
}

func (c *client) send(l Line) {
	b, err := json.Marshal(l)
	if err != nil {
		return
	}
	select {
	case c.out <- append(b, '\n'):
	default:
		// Not reading: closing it is better than holding up every other client. Not here: the caller may hold
		// the client's lock.
		c.g.logger.Printf("gateway: %s does not read, closed", c.label())
		go c.close()
	}
}

func (c *client) write() {
	for {
		select {
		case b := <-c.out:
			if _, err := c.conn.Write(b); err != nil {
				c.close()
				return
			}
		case <-c.gone:
			return
		}
	}
}

func (c *client) read() {
	defer func() {
		// A bug in one client's handling ends that client, not the service and its tunnels.
		if r := recover(); r != nil {
			c.g.logger.Printf("gateway: %s: panic: %v", c.label(), r)
		}
		c.close()
	}()
	up := c.g.broker().Connected()
	c.send(Line{Op: "hello", Topic: c.g.topic, Connected: &up})
	sc := bufio.NewScanner(c.conn)
	sc.Buffer(make([]byte, 64<<10), maxLine)
	for sc.Scan() {
		var l Line
		if err := json.Unmarshal(sc.Bytes(), &l); err != nil {
			c.g.logger.Printf("gateway: %s: %v", c.label(), err)
			return
		}
		if err := c.handle(l); err != nil {
			c.g.logger.Printf("gateway: %s: %v", c.label(), err)
			if l.ID != 0 {
				no := false
				c.send(Line{Op: "ack", ID: l.ID, OK: &no, Error: err.Error()})
			}
		}
	}
}

func (c *client) handle(l Line) error {
	switch l.Op {
	case "hello":
		if l.Name != "" {
			c.mu.Lock()
			c.name = l.Name
			c.mu.Unlock()
		}
		c.g.logger.Printf("gateway: %s connected", c.label())
	case "pub":
		if !c.g.Allowed(l.Topic) {
			return fmt.Errorf("topic not allowed: %s", l.Topic)
		}
		if err := c.g.broker().PublishRetained(l.Topic, []byte(l.Payload), l.Retain); err != nil {
			return err
		}
		if l.ID != 0 {
			yes := true
			c.send(Line{Op: "ack", ID: l.ID, OK: &yes})
		}
	case "sub":
		if !c.g.AllowedFilter(l.Topic) {
			return fmt.Errorf("filter not allowed: %s", l.Topic)
		}
		c.mu.Lock()
		had := c.subs[l.Topic]
		c.subs[l.Topic] = true
		c.mu.Unlock()
		if had {
			return nil
		}
		c.g.mu.Lock()
		c.g.subs[l.Topic]++
		first := c.g.subs[l.Topic] == 1
		c.g.mu.Unlock()
		// A second client of the same filter gets no retained messages (the broker sends those to a new
		// subscription only); our clients never need them from each other.
		if first {
			if err := c.g.broker().SubscribeAll(l.Topic, c.g.Deliver); err != nil {
				return err
			}
		}
	case "will":
		if !c.g.Allowed(l.Topic) {
			return fmt.Errorf("will topic not allowed: %s", l.Topic)
		}
		w := broker.Will{Topic: l.Topic, Payload: l.Payload, Retain: l.Retain}
		c.mu.Lock()
		c.will = &w
		c.mu.Unlock()
		if l.Device && c.g.onDeviceWill != nil {
			c.g.onDeviceWill(w)
		}
	case "bye":
		c.mu.Lock()
		c.bye = true
		c.mu.Unlock()
	default:
		return errors.New("unknown op " + l.Op)
	}
	return nil
}

// close ends the client once: its will (unless it said bye), its subscriptions.
func (c *client) close() {
	c.once.Do(func() {
		close(c.gone)
		c.conn.Close()
		g := c.g
		g.mu.Lock()
		delete(g.clients, c)
		var drop []string
		c.mu.Lock()
		for f := range c.subs {
			g.subs[f]--
			if g.subs[f] <= 0 {
				delete(g.subs, f)
				drop = append(drop, f)
			}
		}
		will, bye := c.will, c.bye
		c.mu.Unlock()
		g.mu.Unlock()
		for _, f := range drop {
			g.broker().Unsubscribe(f)
		}
		if will != nil && !bye {
			if err := g.broker().PublishRetained(will.Topic, []byte(will.Payload), will.Retain); err != nil {
				g.logger.Printf("gateway: %s: will not published: %v", c.label(), err)
			}
		}
		g.logger.Printf("gateway: %s disconnected", c.label())
	})
}
