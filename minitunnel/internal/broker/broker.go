// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

// Package broker is minitunnel's connection to the MQTT broker that a device's minitv already uses. Its own
// traffic is signed signaling (package signal), so it trusts nothing it receives; TLS protects the login, not the
// tunnel. On a device the same connection also carries the apps' MQTT (package gateway).
package broker

import (
	"crypto/tls"
	"crypto/x509"
	"errors"
	"fmt"
	"log"
	"net"
	"net/url"
	"os"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	mqtt "github.com/eclipse/paho.mqtt.golang"
	"github.com/eclipse/paho.mqtt.golang/packets"
	"github.com/probonopd/miniapps/minitunnel/internal/signal"
)

// Config is the broker part of minitv's mqtt.conf (host, port, user, password, topic, tls, cafile).
type Config struct {
	Host     string `json:"host"`
	Port     int    `json:"port"`
	User     string `json:"user"`
	Password string `json:"password"`
	Topic    string `json:"topic"`
	// False only for a broker in the local network, as minitv allows it.
	TLS    bool   `json:"tls"`
	CAFile string `json:"cafile,omitempty"`
}

// ParseMinitv reads minitv's mqtt.conf ("key=value" lines, # comments).
func ParseMinitv(text string) (Config, error) {
	c := Config{Port: 8883, TLS: true}
	for _, line := range strings.Split(text, "\n") {
		line = strings.TrimSpace(line)
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		k, v, ok := strings.Cut(line, "=")
		if !ok {
			continue
		}
		v = strings.TrimSpace(v)
		switch strings.TrimSpace(k) {
		case "host":
			c.Host = v
		case "port":
			if _, err := fmt.Sscanf(v, "%d", &c.Port); err != nil {
				return c, fmt.Errorf("port: %q", v)
			}
		case "user":
			c.User = v
		case "password":
			c.Password = v
		case "topic":
			c.Topic = v
		case "tls":
			c.TLS = v != "off"
		case "cafile":
			c.CAFile = v
		}
	}
	if c.Host == "" || c.Topic == "" || strings.ContainsAny(c.Topic, "+#") {
		return c, errors.New("mqtt.conf: host and a topic without wildcards are needed")
	}
	return c, nil
}

// Topics below the device's topic.
func (c Config) Requests() string              { return c.Topic + "/tunnel/req" }
func (c Config) Replies(session string) string { return c.Topic + "/tunnel/" + session + "/reply" }

// Confirms is where the PC asks a device that is trying the login of change id. Only the connection the device
// made with that login listens there: a request on the common topic would also arrive over the old login's
// connection, and whichever copy came first would use up the request.
func (c Config) Confirms(id string) string { return c.Topic + "/tunnel/" + id + "/confirm" }

// The logger for connection problems (their reasons would otherwise stay in this package).
var logger atomic.Pointer[log.Logger]

// SetLogger sets where connection problems are logged; nil: nowhere.
func SetLogger(l *log.Logger) {
	logger.Store(l)
}

func logf(format string, args ...any) {
	if l := logger.Load(); l != nil {
		l.Printf(format, args...)
	}
}

// Why a connection or a subscription failed, for errors.Is. The texts never hold the password.
var (
	// ErrLogin: the broker answered and refuses user name or password, or the login as such.
	ErrLogin = errors.New("the broker refuses the login")
	// ErrName: the broker's name was not found.
	ErrName = errors.New("the broker's name was not found")
	// ErrTLS: the encrypted connection was refused (certificate, or no TLS at that port).
	ErrTLS = errors.New("the secure connection to the broker failed")
	// ErrRefused: the broker answered a subscription with "not allowed". The library reports that as success.
	ErrRefused = errors.New("the broker refuses the subscription")
	// ErrSilent: a message published to a topic this client itself is subscribed to never came back: the login
	// may not publish there (brokers drop such a message without a word).
	ErrSilent = errors.New("a message published through the broker did not arrive")
)

// How long a connection that is down waits between attempts: RetryFirst after a loss, doubled up to RetryMax.
var (
	RetryFirst = time.Second
	RetryMax   = time.Minute
)

// One attempt: TCP, TLS and the broker's answer to the login.
const attemptLimit = 15 * time.Second

// Describe says which part of connecting failed (ErrLogin, ErrName, ErrTLS), keeping the library's text.
func Describe(err error) error {
	var dns *net.DNSError
	var cert *tls.CertificateVerificationError
	var record tls.RecordHeaderError
	switch {
	case err == nil:
		return nil
	case errors.Is(err, packets.ErrorRefusedBadUsernameOrPassword), errors.Is(err, packets.ErrorRefusedNotAuthorised):
		return fmt.Errorf("%w (%v)", ErrLogin, err)
	case errors.As(err, &dns):
		return fmt.Errorf("%w (%v)", ErrName, err)
	case errors.As(err, &cert), errors.As(err, &record), strings.Contains(err.Error(), "tls:"),
		strings.Contains(err.Error(), "x509:"):
		return fmt.Errorf("%w (%v)", ErrTLS, err)
	}
	return err
}

// Client is an MQTT client. It makes its connection again by itself whenever that is lost (unless Options.Once).
type Client struct {
	c    mqtt.Client
	once bool
	mu   sync.Mutex
	// Why the connection is down; nil while it is up.
	err    error
	logged string
	closed bool
	stop   chan struct{}
	// Holds one note that the connection is down, for reconnects.
	down chan struct{}
}

// Will is a last will: the broker publishes it when the connection breaks without a goodbye.
type Will struct {
	Topic   string `json:"topic"`
	Payload string `json:"payload"`
	Retain  bool   `json:"retain"`
}

// Options for ConnectWith.
type Options struct {
	// Runs after every (re)connect, in its own goroutine: the subscriptions belong there, because a clean session
	// forgets them.
	OnConnect func(*Client)
	// Runs when the connection is lost (the client then connects again by itself, unless Once).
	OnLost func(*Client)
	Will   *Will
	// Instance ends the client id. A side that leaves a last will sets it to something that is the same at every
	// start and its own (the device: from its key): the broker then drops that side's connection from before a
	// reboot when the new one logs in, and sends its will at once. With a new id at every start the broker keeps
	// the dead connection until its keep-alive runs out and only then sends its will, over the retained state
	// that the restarted side has published in the meantime. Empty: a random one, for sides of which several run
	// with the same configuration (PCs), which would otherwise throw each other out without end.
	Instance string
	// Once: one attempt, whose failure is returned, and no reconnect after a loss. For testing a login: there a
	// retry would hide the very answer that is asked for.
	Once bool
}

// Connect logs in; clientID tells the PC and the device apart in the broker's list. onConnect: see Options.
func Connect(cfg Config, clientID string, onConnect func(*Client)) (*Client, error) {
	return ConnectWith(cfg, clientID, Options{OnConnect: onConnect})
}

// ConnectWith is Connect with a last will and a callback for a lost connection. Without Options.Once it returns a
// client also when the broker cannot be reached or refuses the login: the client keeps trying (a device waits for
// its network that way) and Err tells why it is down.
func ConnectWith(cfg Config, clientID string, o Options) (*Client, error) {
	onConnect := o.OnConnect
	cl := &Client{once: o.Once, stop: make(chan struct{}), down: make(chan struct{}, 1)}
	scheme := "ssl"
	opts := mqtt.NewClientOptions()
	if !cfg.TLS {
		scheme = "tcp"
	} else {
		tc := &tls.Config{ServerName: cfg.Host, MinVersion: tls.VersionTLS12}
		if cfg.CAFile != "" {
			pem, err := os.ReadFile(cfg.CAFile)
			if err != nil {
				return nil, err
			}
			pool := x509.NewCertPool()
			if !pool.AppendCertsFromPEM(pem) {
				return nil, fmt.Errorf("%s: no certificates", cfg.CAFile)
			}
			tc.RootCAs = pool
		}
		opts.SetTLSConfig(tc)
	}
	opts.AddBroker(fmt.Sprintf("%s://%s:%d", scheme, cfg.Host, cfg.Port))
	instance := o.Instance
	if instance == "" {
		instance = signal.NewID()[:8]
	}
	opts.SetClientID(clientID + "-" + instance)
	opts.SetUsername(cfg.User)
	opts.SetPassword(cfg.Password)
	opts.SetCleanSession(true)
	// The library's own retries keep the reason of a failed attempt to themselves (a wrong password looked like a
	// network that is away, for ever), so the attempts are made here, one at a time, each with its error.
	opts.SetAutoReconnect(false)
	opts.SetConnectRetry(false)
	opts.SetConnectTimeout(attemptLimit)
	opts.SetKeepAlive(60 * time.Second)
	opts.SetOrderMatters(false)
	opts.SetConnectionAttemptHandler(func(_ *url.URL, tc *tls.Config) *tls.Config { return tc })
	if o.Will != nil {
		opts.SetBinaryWill(o.Will.Topic, []byte(o.Will.Payload), 1, o.Will.Retain)
	}
	opts.SetConnectionLostHandler(func(_ mqtt.Client, err error) {
		logf("broker connection lost: %v", err)
		cl.failed(fmt.Errorf("connection lost: %w", err))
		if o.OnLost != nil {
			o.OnLost(cl)
		}
		cl.wake()
	})
	opts.SetOnConnectHandler(func(mqtt.Client) {
		logf("broker connected")
		if onConnect != nil {
			go onConnect(cl)
		}
	})
	cl.c = mqtt.NewClient(opts)
	err := cl.attempt()
	if cl.once {
		if err != nil {
			return nil, err
		}
		return cl, nil
	}
	if err != nil {
		cl.wake()
	}
	go cl.reconnects()
	return cl, nil
}

// attempt tries to connect once and records the outcome.
func (cl *Client) attempt() error {
	t := cl.c.Connect()
	var err error
	if !t.WaitTimeout(attemptLimit + 5*time.Second) {
		err = errors.New("no answer from the broker")
	} else {
		err = Describe(t.Error())
	}
	cl.failed(err)
	return err
}

// failed records why the connection is down (nil: it is up) and logs each new reason once: a device that is
// offline for a week must not fill its log with the same line.
func (cl *Client) failed(err error) {
	cl.mu.Lock()
	defer cl.mu.Unlock()
	cl.err = err
	text := ""
	if err != nil {
		text = err.Error()
	}
	if text != "" && text != cl.logged {
		logf("broker: %v", err)
	}
	cl.logged = text
}

// afterAttempt, in the tests only, runs between a successful attempt and what follows it.
var afterAttempt func()

// wake tells reconnects that the connection is down. A loss that is reported while an attempt is still being
// finished is kept for the moment after it: the connection that attempt made may be the one that was lost.
func (cl *Client) wake() {
	select {
	case cl.down <- struct{}{}:
	default:
	}
}

// reconnects makes the connection again whenever it is down, until the client is closed. It is the only place
// that does, and it runs for the whole life of the client: a goroutine per loss could find the one before it
// still busy and leave, with nobody left to try.
func (cl *Client) reconnects() {
	for {
		select {
		case <-cl.stop:
			return
		case <-cl.down:
		}
		for wait := RetryFirst; !cl.c.IsConnectionOpen(); wait = min(2*wait, RetryMax) {
			select {
			case <-cl.stop:
				return
			case <-time.After(wait):
			}
			if cl.c.IsConnectionOpen() {
				break
			}
			if cl.attempt() != nil {
				continue
			}
			if afterAttempt != nil {
				afterAttempt()
			}
			// Closed while the attempt ran: the connection it made must not stay.
			if cl.Closed() {
				cl.c.Disconnect(500)
				return
			}
		}
	}
}

// Err tells why the connection is down (errors.Is: ErrLogin, ErrName, ErrTLS); nil while it is up.
func (cl *Client) Err() error {
	cl.mu.Lock()
	defer cl.mu.Unlock()
	return cl.err
}

// Connected tells whether the broker connection is up now.
func (cl *Client) Connected() bool {
	return cl.c.IsConnectionOpen()
}

// granted turns the broker's "not allowed" for a subscription into an error.
func granted(t mqtt.Token, filter string) error {
	if !t.WaitTimeout(20 * time.Second) {
		return errors.New("subscribe: no answer from the broker")
	}
	if err := t.Error(); err != nil {
		return err
	}
	if st, ok := t.(*mqtt.SubscribeToken); ok && st.Result()[filter] == 0x80 {
		return fmt.Errorf("%w to %s", ErrRefused, filter)
	}
	return nil
}

// Subscribe delivers every message on topic to handle (on the client's goroutine: handle must not block long).
func (cl *Client) Subscribe(topic string, handle func(payload []byte)) error {
	return granted(cl.c.Subscribe(topic, 1, func(_ mqtt.Client, m mqtt.Message) {
		// Retained messages are old by definition; signaling never retains, so one is ignored.
		if m.Retained() {
			return
		}
		handle(m.Payload())
	}), topic)
}

// SubscribeAll delivers every message on filter, retained ones too, with its topic (on the client's goroutine:
// handle must not block long).
func (cl *Client) SubscribeAll(filter string, handle func(topic string, payload []byte, retained bool)) error {
	return granted(cl.c.Subscribe(filter, 1, func(_ mqtt.Client, m mqtt.Message) {
		handle(m.Topic(), m.Payload(), m.Retained())
	}), filter)
}

// PublishRetained sends a message that the broker keeps (retain true) or not, and waits for its confirmation.
func (cl *Client) PublishRetained(topic string, payload []byte, retain bool) error {
	if !cl.c.IsConnectionOpen() {
		return errors.New("publish: not connected to the broker")
	}
	t := cl.c.Publish(topic, 1, retain, payload)
	if !t.WaitTimeout(20 * time.Second) {
		return errors.New("publish: no answer from the broker")
	}
	return t.Error()
}

// Unsubscribe stops a subscription.
func (cl *Client) Unsubscribe(topic string) {
	cl.c.Unsubscribe(topic).WaitTimeout(5 * time.Second)
}

// Publish sends a message, never retained.
func (cl *Client) Publish(topic string, payload []byte) error {
	return cl.PublishRetained(topic, payload, false)
}

// Check proves that this login can be used both ways on topic: it subscribes, publishes a random word there and
// waits for it to come back. A broker confirms a publish that it then drops for lack of permission, so only the
// message's return shows that publishing works.
func (cl *Client) Check(topic string, limit time.Duration) error {
	word := signal.NewID()
	back := make(chan struct{}, 1)
	if err := cl.Subscribe(topic, func(p []byte) {
		if string(p) == word {
			select {
			case back <- struct{}{}:
			default:
			}
		}
	}); err != nil {
		return err
	}
	defer cl.Unsubscribe(topic)
	if err := cl.Publish(topic, []byte(word)); err != nil {
		return err
	}
	select {
	case <-back:
		return nil
	case <-time.After(limit):
		return fmt.Errorf("%w (%s)", ErrSilent, topic)
	}
}

// Closed tells whether Close was called: a callback that comes late can tell that it is no longer wanted.
func (cl *Client) Closed() bool {
	cl.mu.Lock()
	defer cl.mu.Unlock()
	return cl.closed
}

// Close disconnects, for good.
func (cl *Client) Close() {
	cl.mu.Lock()
	if !cl.closed {
		cl.closed = true
		close(cl.stop)
	}
	cl.mu.Unlock()
	cl.c.Disconnect(500)
}
