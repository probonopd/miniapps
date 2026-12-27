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
	"net/url"
	"os"
	"strings"
	"time"

	mqtt "github.com/eclipse/paho.mqtt.golang"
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

// Logger receives connection problems (the library retries by itself and would otherwise keep them to itself).
var Logger *log.Logger

func logf(format string, args ...any) {
	if Logger != nil {
		Logger.Printf(format, args...)
	}
}

// Client is a connected MQTT client.
type Client struct {
	c mqtt.Client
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
	// Runs when the connection is lost (the library then reconnects by itself).
	OnLost func()
	Will   *Will
	// Instance ends the client id. A side that leaves a last will sets it to something that is the same at every
	// start and its own (the device: from its key): the broker then drops that side's connection from before a
	// reboot when the new one logs in, and sends its will at once. With a new id at every start the broker keeps
	// the dead connection until its keep-alive runs out and only then sends its will, over the retained state
	// that the restarted side has published in the meantime. Empty: a random one, for sides of which several run
	// with the same configuration (PCs), which would otherwise throw each other out without end.
	Instance string
}

// Connect logs in; clientID tells the PC and the device apart in the broker's list. onConnect: see Options.
func Connect(cfg Config, clientID string, onConnect func(*Client)) (*Client, error) {
	return ConnectWith(cfg, clientID, Options{OnConnect: onConnect})
}

// ConnectWith is Connect with a last will and a callback for a lost connection.
func ConnectWith(cfg Config, clientID string, o Options) (*Client, error) {
	onConnect := o.OnConnect
	cl := &Client{}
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
	opts.SetAutoReconnect(true)
	opts.SetConnectRetry(true)
	opts.SetConnectRetryInterval(10 * time.Second)
	opts.SetMaxReconnectInterval(time.Minute)
	opts.SetKeepAlive(60 * time.Second)
	opts.SetOrderMatters(false)
	opts.SetConnectionAttemptHandler(func(_ *url.URL, tc *tls.Config) *tls.Config { return tc })
	if o.Will != nil {
		opts.SetBinaryWill(o.Will.Topic, []byte(o.Will.Payload), 1, o.Will.Retain)
	}
	opts.SetConnectionLostHandler(func(_ mqtt.Client, err error) {
		logf("broker connection lost: %v", err)
		if o.OnLost != nil {
			o.OnLost()
		}
	})
	opts.SetReconnectingHandler(func(mqtt.Client, *mqtt.ClientOptions) { logf("broker: reconnecting") })
	opts.SetOnConnectHandler(func(mqtt.Client) {
		logf("broker connected")
		if onConnect != nil {
			go onConnect(cl)
		}
	})
	cl.c = mqtt.NewClient(opts)
	t := cl.c.Connect()
	if !t.WaitTimeout(20 * time.Second) {
		// ConnectRetry keeps trying in the background (the device's service just waits for the network).
		logf("broker: not connected yet, retrying in the background")
		return cl, nil
	}
	if err := t.Error(); err != nil {
		return nil, err
	}
	return cl, nil
}

// Connected tells whether the broker connection is up now.
func (cl *Client) Connected() bool {
	return cl.c.IsConnectionOpen()
}

// Subscribe delivers every message on topic to handle (on the client's goroutine: handle must not block long).
func (cl *Client) Subscribe(topic string, handle func(payload []byte)) error {
	t := cl.c.Subscribe(topic, 1, func(_ mqtt.Client, m mqtt.Message) {
		// Retained messages are old by definition; signaling never retains, so one is ignored.
		if m.Retained() {
			return
		}
		handle(m.Payload())
	})
	if !t.WaitTimeout(20 * time.Second) {
		return errors.New("subscribe: no answer from the broker")
	}
	return t.Error()
}

// SubscribeAll delivers every message on filter, retained ones too, with its topic (on the client's goroutine:
// handle must not block long).
func (cl *Client) SubscribeAll(filter string, handle func(topic string, payload []byte, retained bool)) error {
	t := cl.c.Subscribe(filter, 1, func(_ mqtt.Client, m mqtt.Message) {
		handle(m.Topic(), m.Payload(), m.Retained())
	})
	if !t.WaitTimeout(20 * time.Second) {
		return errors.New("subscribe: no answer from the broker")
	}
	return t.Error()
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
	t := cl.c.Publish(topic, 1, false, payload)
	if !t.WaitTimeout(20 * time.Second) {
		return errors.New("publish: no answer from the broker")
	}
	return t.Error()
}

// Close disconnects.
func (cl *Client) Close() {
	cl.c.Disconnect(500)
}
