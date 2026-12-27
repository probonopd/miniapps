// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

// Package brokertest is an MQTT broker for the tests, on loopback only: logins, per-login topic permissions, TLS
// with its own certificate authority, retained messages, last wills, and switches to take a login away, cut
// connections or stop the whole broker, as the real ones do to a device. It refuses the way EMQX does: a wrong
// login at CONNECT, a forbidden subscription in the SUBACK, a forbidden publish by dropping it without a word.
package brokertest

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/pem"
	"fmt"
	"math/big"
	"net"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/eclipse/paho.mqtt.golang/packets"
)

// Login is one account of the broker.
type Login struct {
	Password string
	// Topic prefixes the login may subscribe and publish below; none: everything.
	Allow []string
	// Subscriptions below Allow that are refused all the same, and publishes that are dropped.
	NoSubscribe bool
	NoPublish   bool
	// Topics (and what is below them) to which this login's publishes are dropped, though it may subscribe there.
	NoPublishTo []string
	// Topic filters that are refused to this login, though they are below Allow.
	NoSubscribeTo []string
}

// Broker is a running test broker.
type Broker struct {
	Host string
	Port int
	// With TLS: the file with the authority that signed the broker's certificate.
	CAFile string
	TLS    bool

	tlsConfig *tls.Config
	mu        sync.Mutex
	ln        net.Listener
	logins    map[string]Login
	conns     map[*conn]bool
	retained  map[string][]byte
	// Counted for the tests: every accepted CONNECT per login.
	connects map[string]int
	// How many of the next connections are cut right after their CONNACK.
	dropNext int
}

type conn struct {
	b     *Broker
	c     net.Conn
	wmu   sync.Mutex
	id    string
	user  string
	subs  map[string]bool
	will  *packets.PublishPacket
	clean bool
	next  uint16
}

// Start runs a broker without TLS until the test ends.
func Start(t testing.TB) *Broker {
	t.Helper()
	return start(t, false)
}

// StartTLS runs a broker with TLS; clients need CAFile.
func StartTLS(t testing.TB) *Broker {
	t.Helper()
	return start(t, true)
}

func start(t testing.TB, withTLS bool) *Broker {
	b := &Broker{Host: "127.0.0.1", TLS: withTLS, logins: map[string]Login{}, conns: map[*conn]bool{},
		retained: map[string][]byte{}, connects: map[string]int{}}
	if withTLS {
		b.tlsConfig, b.CAFile = authority(t)
	}
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	b.Port = ln.Addr().(*net.TCPAddr).Port
	b.listen(ln)
	t.Cleanup(b.Stop)
	return b
}

// authority makes a certificate authority and a certificate of it for 127.0.0.1.
func authority(t testing.TB) (*tls.Config, string) {
	caKey, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	caTmpl := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "brokertest authority"},
		NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(24 * time.Hour), IsCA: true,
		KeyUsage: x509.KeyUsageCertSign, BasicConstraintsValid: true}
	caDER, err := x509.CreateCertificate(rand.Reader, caTmpl, caTmpl, &caKey.PublicKey, caKey)
	if err != nil {
		t.Fatal(err)
	}
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	tmpl := &x509.Certificate{SerialNumber: big.NewInt(2), Subject: pkix.Name{CommonName: "127.0.0.1"},
		NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(24 * time.Hour),
		KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		IPAddresses: []net.IP{net.ParseIP("127.0.0.1")}}
	der, err := x509.CreateCertificate(rand.Reader, tmpl, caTmpl, &key.PublicKey, caKey)
	if err != nil {
		t.Fatal(err)
	}
	file := filepath.Join(t.TempDir(), "ca.pem")
	if err := os.WriteFile(file, pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: caDER}), 0o600); err != nil {
		t.Fatal(err)
	}
	return &tls.Config{Certificates: []tls.Certificate{{Certificate: [][]byte{der}, PrivateKey: key}}}, file
}

func (b *Broker) listen(ln net.Listener) {
	b.mu.Lock()
	b.ln = ln
	b.mu.Unlock()
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			if b.tlsConfig != nil {
				c = tls.Server(c, b.tlsConfig)
			}
			go b.serve(c)
		}
	}()
}

// Stop takes the broker away: nothing listens, every connection is cut without a goodbye.
func (b *Broker) Stop() {
	b.mu.Lock()
	ln := b.ln
	b.ln = nil
	b.mu.Unlock()
	if ln != nil {
		ln.Close()
	}
	b.Cut("")
}

// Resume brings a stopped broker back at the same port.
func (b *Broker) Resume() error {
	ln, err := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", b.Port))
	if err != nil {
		return err
	}
	b.listen(ln)
	return nil
}

// SetLogin adds or changes a login. Connections that already use it stay, as with the real brokers.
func (b *Broker) SetLogin(user string, l Login) {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.logins[user] = l
}

// RemoveLogin deletes a login and cuts its connections.
func (b *Broker) RemoveLogin(user string) {
	b.mu.Lock()
	delete(b.logins, user)
	b.mu.Unlock()
	b.Cut(user)
}

// Cut breaks the connections of a login (all logins: "") without a goodbye; their last wills are published.
func (b *Broker) Cut(user string) {
	b.mu.Lock()
	var list []*conn
	for c := range b.conns {
		if user == "" || c.user == user {
			list = append(list, c)
		}
	}
	b.mu.Unlock()
	for _, c := range list {
		c.c.Close()
	}
}

// Connections is how many connections a login has now.
func (b *Broker) Connections(user string) int {
	b.mu.Lock()
	defer b.mu.Unlock()
	n := 0
	for c := range b.conns {
		if c.user == user {
			n++
		}
	}
	return n
}

// Connects is how often a login has logged in so far.
func (b *Broker) Connects(user string) int {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.connects[user]
}

// Subscribed tells whether a connection of the login holds the filter.
func (b *Broker) Subscribed(user, filter string) bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	for c := range b.conns {
		if c.user == user && c.subs[filter] {
			return true
		}
	}
	return false
}

// Retained is the retained message of a topic.
func (b *Broker) Retained(topic string) (string, bool) {
	b.mu.Lock()
	defer b.mu.Unlock()
	p, ok := b.retained[topic]
	return string(p), ok
}

// DropAfterConnect makes the broker cut each of the next n connections right after it has accepted it: a broker
// that restarts, or a load balancer in front of one, does that.
func (b *Broker) DropAfterConnect(n int) {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.dropNext = n
}

// Dropping tells how many connections DropAfterConnect still has to cut.
func (b *Broker) Dropping() int {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.dropNext
}

func (l Login) dropped(topic string) bool {
	for _, p := range l.NoPublishTo {
		if topic == p || strings.HasPrefix(topic, p+"/") {
			return true
		}
	}
	return false
}

func (l Login) allows(topic string) bool {
	if len(l.Allow) == 0 {
		return true
	}
	for _, p := range l.Allow {
		if topic == p || strings.HasPrefix(topic, p+"/") {
			return true
		}
	}
	return false
}

func (b *Broker) serve(nc net.Conn) {
	defer nc.Close()
	nc.SetReadDeadline(time.Now().Add(10 * time.Second))
	first, err := packets.ReadPacket(nc)
	if err != nil {
		return
	}
	cp, ok := first.(*packets.ConnectPacket)
	if !ok {
		return
	}
	ack := packets.NewControlPacket(packets.Connack).(*packets.ConnackPacket)
	b.mu.Lock()
	login, known := b.logins[cp.Username]
	if !known || login.Password != string(cp.Password) {
		b.mu.Unlock()
		ack.ReturnCode = packets.ErrRefusedBadUsernameOrPassword
		ack.Write(nc)
		return
	}
	c := &conn{b: b, c: nc, id: cp.ClientIdentifier, user: cp.Username, subs: map[string]bool{}}
	if cp.WillFlag {
		w := packets.NewControlPacket(packets.Publish).(*packets.PublishPacket)
		w.TopicName, w.Payload, w.Retain = cp.WillTopic, cp.WillMessage, cp.WillRetain
		c.will = w
	}
	// One connection per client id: the newer one wins, and the older one's will is published, as MQTT has it.
	var old *conn
	for o := range b.conns {
		if o.id == c.id {
			old = o
		}
	}
	b.conns[c] = true
	b.connects[c.user]++
	b.mu.Unlock()
	if old != nil {
		old.c.Close()
	}
	if err := ack.Write(nc); err != nil {
		b.drop(c)
		return
	}
	b.mu.Lock()
	cut := b.dropNext > 0
	if cut {
		b.dropNext--
	}
	b.mu.Unlock()
	if cut {
		b.drop(c)
		return
	}
	keep := time.Duration(cp.Keepalive) * time.Second * 3 / 2
	for {
		if keep > 0 {
			nc.SetReadDeadline(time.Now().Add(keep))
		} else {
			nc.SetReadDeadline(time.Time{})
		}
		p, err := packets.ReadPacket(nc)
		if err != nil {
			b.drop(c)
			return
		}
		switch p := p.(type) {
		case *packets.DisconnectPacket:
			c.clean = true
			b.drop(c)
			return
		case *packets.PingreqPacket:
			c.write(packets.NewControlPacket(packets.Pingresp))
		case *packets.SubscribePacket:
			b.subscribe(c, p)
		case *packets.UnsubscribePacket:
			b.mu.Lock()
			for _, f := range p.Topics {
				delete(c.subs, f)
			}
			b.mu.Unlock()
			ua := packets.NewControlPacket(packets.Unsuback).(*packets.UnsubackPacket)
			ua.MessageID = p.MessageID
			c.write(ua)
		case *packets.PublishPacket:
			if p.Qos > 0 {
				pa := packets.NewControlPacket(packets.Puback).(*packets.PubackPacket)
				pa.MessageID = p.MessageID
				c.write(pa)
			}
			b.mu.Lock()
			l := b.logins[c.user]
			b.mu.Unlock()
			if l.allows(p.TopicName) && !l.NoPublish && !l.dropped(p.TopicName) {
				b.publish(p.TopicName, p.Payload, p.Retain)
			}
		}
	}
}

func (c *conn) write(p packets.ControlPacket) {
	c.wmu.Lock()
	defer c.wmu.Unlock()
	c.c.SetWriteDeadline(time.Now().Add(5 * time.Second))
	if err := p.Write(c.c); err != nil {
		c.c.Close()
	}
}

// drop forgets a connection; one that went without a goodbye leaves its will.
func (b *Broker) drop(c *conn) {
	b.mu.Lock()
	_, had := b.conns[c]
	delete(b.conns, c)
	b.mu.Unlock()
	c.c.Close()
	if had && !c.clean && c.will != nil {
		b.publish(c.will.TopicName, c.will.Payload, c.will.Retain)
	}
}

func (b *Broker) subscribe(c *conn, p *packets.SubscribePacket) {
	sa := packets.NewControlPacket(packets.Suback).(*packets.SubackPacket)
	sa.MessageID = p.MessageID
	type kept struct {
		topic   string
		payload []byte
	}
	var send []kept
	b.mu.Lock()
	l := b.logins[c.user]
	for _, f := range p.Topics {
		if !l.allows(f) || l.NoSubscribe || slices.Contains(l.NoSubscribeTo, f) {
			sa.ReturnCodes = append(sa.ReturnCodes, 0x80)
			continue
		}
		c.subs[f] = true
		sa.ReturnCodes = append(sa.ReturnCodes, 1)
		for t, payload := range b.retained {
			if matches(f, t) {
				send = append(send, kept{t, payload})
			}
		}
	}
	b.mu.Unlock()
	c.write(sa)
	for _, k := range send {
		c.deliver(k.topic, k.payload, true)
	}
}

func (c *conn) deliver(topic string, payload []byte, retained bool) {
	pp := packets.NewControlPacket(packets.Publish).(*packets.PublishPacket)
	pp.TopicName, pp.Payload, pp.Retain, pp.Qos = topic, payload, retained, 1
	c.wmu.Lock()
	c.next++
	if c.next == 0 {
		c.next = 1
	}
	pp.MessageID = c.next
	c.wmu.Unlock()
	c.write(pp)
}

func (b *Broker) publish(topic string, payload []byte, retain bool) {
	b.mu.Lock()
	if retain {
		if len(payload) == 0 {
			delete(b.retained, topic)
		} else {
			b.retained[topic] = append([]byte{}, payload...)
		}
	}
	var to []*conn
	for c := range b.conns {
		for f := range c.subs {
			if matches(f, topic) {
				to = append(to, c)
				break
			}
		}
	}
	b.mu.Unlock()
	for _, c := range to {
		// To a subscription that exists already the retain flag is not set: it marks stored messages only.
		c.deliver(topic, payload, false)
	}
}

// matches is MQTT's topic filter match.
func matches(filter, topic string) bool {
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
