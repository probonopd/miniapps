// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

// Package client is the PC's side: the pinned devices, and a tunnel to one of them offered as a local TCP port that
// the ordinary adb client connects to.
package client

import (
	"context"
	"crypto/ed25519"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"regexp"
	"sync"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/broker"
	"github.com/probonopd/miniapps/minitunnel/internal/keys"
	"github.com/probonopd/miniapps/minitunnel/internal/link"
	"github.com/probonopd/miniapps/minitunnel/internal/signal"
)

// Device is one pinned device, as provisioning wrote it (~/.config/minitunnel/devices/<name>.json, mode 0600).
type Device struct {
	Name   string        `json:"-"`
	Broker broker.Config `json:"broker"`
	// The device's public key, read over USB or the LAN at provisioning: answers signed by any other key are dropped.
	Key  string   `json:"key"`
	STUN []string `json:"stun"`
}

// Dir is ~/.config/minitunnel.
func Dir() (string, error) {
	base, err := os.UserConfigDir()
	if err != nil {
		return "", err
	}
	return filepath.Join(base, "minitunnel"), nil
}

var nameRE = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9_-]{0,31}$`)

func devicePath(name string) (string, error) {
	if !nameRE.MatchString(name) {
		return "", fmt.Errorf("device name %q: letters, digits, - and _ only", name)
	}
	dir, err := Dir()
	if err != nil {
		return "", err
	}
	return filepath.Join(dir, "devices", name+".json"), nil
}

// LoadDevice reads a pinned device.
func LoadDevice(name string) (Device, error) {
	var d Device
	p, err := devicePath(name)
	if err != nil {
		return d, err
	}
	data, err := os.ReadFile(p)
	if errors.Is(err, os.ErrNotExist) {
		return d, fmt.Errorf("no device %q: provision it first (minitunnel provision %s --serial ...)", name, name)
	}
	if err != nil {
		return d, err
	}
	if err := json.Unmarshal(data, &d); err != nil {
		return d, fmt.Errorf("%s: %w", p, err)
	}
	d.Name = name
	return d, nil
}

// SaveDevice pins a device (provisioning only).
func SaveDevice(name string, d Device) error {
	p, err := devicePath(name)
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(p), 0o700); err != nil {
		return err
	}
	data, err := json.MarshalIndent(d, "", "  ")
	if err != nil {
		return err
	}
	return os.WriteFile(p, append(data, '\n'), 0o600)
}

// Tunnel is an open tunnel: Addr ("127.0.0.1:port") leads to the device's adb.
type Tunnel struct {
	Addr     string
	peer     *link.Peer
	listener net.Listener
	client   *broker.Client
	wg       sync.WaitGroup
}

// ErrBusy: the device has another tunnel open.
var ErrBusy = errors.New(signal.ReasonBusy)

// Timeouts of opening a tunnel.
var (
	ReplyLimit   = 30 * time.Second
	ConnectLimit = 30 * time.Second
)

// Open asks the device for a tunnel and waits until it is connected.
func Open(ctx context.Context, owner ed25519.PrivateKey, d Device, relay bool) (*Tunnel, error) {
	devKey, err := keys.Decode(d.Key)
	if err != nil {
		return nil, fmt.Errorf("device %s: %w", d.Name, err)
	}
	if relay {
		return nil, errors.New("relay through the broker is not built yet")
	}
	cl, err := broker.Connect(d.Broker, "minitunnel-pc", nil)
	if err != nil {
		return nil, fmt.Errorf("broker: %w", err)
	}
	if !cl.Connected() {
		// Connect goes on trying in the background, for the device's service; here someone waits for an answer.
		cl.Close()
		return nil, fmt.Errorf("this PC cannot reach the broker %s: check its network and name resolution", d.Broker.Host)
	}
	t := &Tunnel{client: cl}
	ok := false
	defer func() {
		if !ok {
			t.Close()
		}
	}()
	peer, offer, err := link.Offer(d.STUN)
	if err != nil {
		return nil, err
	}
	t.peer = peer
	session := signal.NewID()
	replies := make(chan []byte, 8)
	// Subscribed before the request goes out: the answer can come back faster than a late subscription.
	if err := cl.Subscribe(d.Broker.Replies(session), func(p []byte) {
		select {
		case replies <- p:
		default:
		}
	}); err != nil {
		return nil, fmt.Errorf("broker: %w", err)
	}
	msg, req, err := signal.Seal(owner, signal.Body{Kind: signal.KindRequest, Session: session, To: d.Key, SDP: offer}, time.Now())
	if err != nil {
		return nil, err
	}
	if err := cl.Publish(d.Broker.Requests(), msg); err != nil {
		return nil, fmt.Errorf("broker: %w", err)
	}
	me := owner.Public().(ed25519.PublicKey)
	guard := &signal.ReplayGuard{}
	wait := time.NewTimer(ReplyLimit)
	defer wait.Stop()
	for answered := false; !answered; {
		select {
		case p := <-replies:
			b, _, err := signal.Open(p, me, signal.Only(devKey), guard, time.Now())
			if err != nil || b.Session != session || b.Re != req.Nonce {
				// Anything not signed by the pinned device for this very request is ignored.
				continue
			}
			switch b.Kind {
			case signal.KindRefuse:
				if b.Reason == signal.ReasonBusy {
					return nil, fmt.Errorf("%s refused: %w", d.Name, ErrBusy)
				}
				return nil, fmt.Errorf("%s refused: %s", d.Name, b.Reason)
			case signal.KindAnswer:
				if err := peer.Accept(b.SDP); err != nil {
					return nil, err
				}
				answered = true
			}
		case <-wait.C:
			return nil, fmt.Errorf("%s did not answer (off, offline, or this PC's key is not on it)", d.Name)
		case <-ctx.Done():
			return nil, ctx.Err()
		}
	}
	cctx, cancel := context.WithTimeout(ctx, ConnectLimit)
	err = peer.WaitConnected(cctx)
	cancel()
	if err != nil {
		return nil, fmt.Errorf("%w (both routers block direct connections; --relay goes through the broker)", err)
	}
	// Signaling is done: the broker is not needed while the tunnel runs.
	cl.Close()
	t.client = nil
	// Only this PC itself can use the port.
	if t.listener, err = net.Listen("tcp", "127.0.0.1:0"); err != nil {
		return nil, err
	}
	t.Addr = t.listener.Addr().String()
	t.wg.Add(1)
	go t.serve()
	ok = true
	return t, nil
}

func (t *Tunnel) serve() {
	defer t.wg.Done()
	for {
		conn, err := t.listener.Accept()
		if err != nil {
			return
		}
		go func() {
			ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
			c, err := t.peer.Open(ctx, link.LabelADB)
			cancel()
			if err != nil {
				conn.Close()
				return
			}
			link.Bridge(c, conn, func() {})
		}()
	}
}

// Done is closed when the device ended the tunnel or the connection was lost.
func (t *Tunnel) Done() <-chan struct{} { return t.peer.Done() }

// Close ends the tunnel.
func (t *Tunnel) Close() {
	if t.listener != nil {
		t.listener.Close()
	}
	if t.peer != nil {
		t.peer.Close()
	}
	if t.client != nil {
		t.client.Close()
	}
}
