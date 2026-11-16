// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

// Package device is the service on the device: it waits on the broker for signed requests from the keys in
// authorized_keys and connects each tunnel to the device's own adb on loopback, nothing else. See DESIGN.md.
package device

import (
	"context"
	"crypto/ed25519"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"os"
	"path/filepath"
	"sync"
	"sync/atomic"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/broker"
	"github.com/probonopd/miniapps/minitunnel/internal/keys"
	"github.com/probonopd/miniapps/minitunnel/internal/link"
	"github.com/probonopd/miniapps/minitunnel/internal/signal"
)

// The only place a tunnel leads to (a variable for the tests only).
var ADBAddress = "127.0.0.1:5555"

// Limits of a tunnel (DESIGN.md, 5.).
var (
	IdleLimit    = 15 * time.Minute
	SessionLimit = 4 * time.Hour
	connectLimit = 30 * time.Second
	// How often a running tunnel rechecks authorized_keys, the off switch and the idle limit.
	Recheck = time.Minute
)

// Config is what provisioning writes to the service's directory.
type Config struct {
	Broker broker.Config `json:"broker"`
	STUN   []string      `json:"stun"`
}

// Files in the service's directory.
const (
	ConfigFile     = "config.json"
	KeyFile        = "device.key"
	PublicFile     = "device.pub"
	AuthorizedFile = "authorized_keys"
	DisabledFile   = "disabled"
	LogFile        = "tunnel.log"
	// Written when the broker connection is up, with the running binary's SHA-256: an update counts as done only
	// when the new binary has written it (minitunnel-update.sh rolls back otherwise).
	HealthyFile = "healthy"
)

// Service is the running device side.
type Service struct {
	dir    string
	cfg    Config
	key    ed25519.PrivateKey
	guard  signal.ReplayGuard
	logger *log.Logger
	// The one tunnel at a time; held only while renewed (lease.go).
	lease  *lease
	client *broker.Client
	// Refused requests are counted and logged at most once a minute, so that a flood does not fill the log.
	refusedMu   sync.Mutex
	refused     int
	refusedLast time.Time
}

// LoadOrCreateKey reads the device key, or creates it at the first start. The public half goes to device.pub,
// where provisioning reads it over USB or the LAN; the private key never leaves the device.
func LoadOrCreateKey(dir string) (ed25519.PrivateKey, error) {
	p := filepath.Join(dir, KeyFile)
	k, err := keys.Load(p, "")
	if errors.Is(err, os.ErrNotExist) {
		if k, err = keys.Generate(); err == nil {
			err = keys.Save(p, k, "")
		}
	}
	if err != nil {
		return nil, err
	}
	pub := keys.Encode(k.Public().(ed25519.PublicKey)) + "\n"
	if err := os.WriteFile(filepath.Join(dir, PublicFile), []byte(pub), 0o644); err != nil {
		return nil, err
	}
	return k, nil
}

// New prepares the service from its directory (mode 0700, owned by the service's own user).
func New(dir string, out io.Writer) (*Service, error) {
	info, err := os.Stat(dir)
	if err != nil {
		return nil, err
	}
	if info.Mode().Perm()&0o077 != 0 {
		return nil, fmt.Errorf("%s: readable by others (mode %o)", dir, info.Mode().Perm())
	}
	data, err := os.ReadFile(filepath.Join(dir, ConfigFile))
	if err != nil {
		return nil, err
	}
	var cfg Config
	if err := json.Unmarshal(data, &cfg); err != nil {
		return nil, fmt.Errorf("%s: %w", ConfigFile, err)
	}
	k, err := LoadOrCreateKey(dir)
	if err != nil {
		return nil, err
	}
	logFile, err := os.OpenFile(filepath.Join(dir, LogFile), os.O_WRONLY|os.O_CREATE|os.O_APPEND, 0o600)
	if err != nil {
		return nil, err
	}
	return &Service{dir: dir, cfg: cfg, key: k, logger: log.New(io.MultiWriter(out, logFile), "minitunnel: ", log.LstdFlags),
		lease: &lease{timeout: leaseTime()}}, nil
}

// leaseTime: a tunnel renews its lease at every recheck; three missed rechecks and it is taken over.
func leaseTime() time.Duration {
	return 3 * Recheck
}

// PublicKey is the device's key, for pinning on the PC.
func (s *Service) PublicKey() ed25519.PublicKey { return s.key.Public().(ed25519.PublicKey) }

// Run serves until ctx ends.
func (s *Service) Run(ctx context.Context) error {
	broker.Logger = s.logger
	s.logger.Printf("started, key %s, topic %s", keys.Fingerprint(s.PublicKey()), s.cfg.Broker.Requests())
	cl, err := broker.Connect(s.cfg.Broker, "minitunnel-device", func(cl *broker.Client) {
		if err := cl.Subscribe(s.cfg.Broker.Requests(), s.request); err != nil {
			s.logger.Printf("subscribe: %v", err)
			return
		}
		if sum, err := SelfSum(); err == nil {
			os.WriteFile(filepath.Join(s.dir, HealthyFile), []byte(sum+"\n"), 0o644)
		}
	})
	if err != nil {
		return err
	}
	s.client = cl
	<-ctx.Done()
	cl.Close()
	return nil
}

// SelfSum is the SHA-256 of the running binary (what an update compares).
func SelfSum() (string, error) {
	exe, err := os.Executable()
	if err != nil {
		return "", err
	}
	f, err := os.Open(exe)
	if err != nil {
		return "", err
	}
	defer f.Close()
	h := sha256.New()
	if _, err := io.Copy(h, f); err != nil {
		return "", err
	}
	return hex.EncodeToString(h.Sum(nil)), nil
}

func (s *Service) disabled() bool {
	_, err := os.Stat(filepath.Join(s.dir, DisabledFile))
	return err == nil
}

// authorized is reread for every request and every recheck, so that removing a key works at once.
func (s *Service) authorized() []ed25519.PublicKey {
	list, err := keys.Authorized(filepath.Join(s.dir, AuthorizedFile))
	if err != nil {
		s.logger.Printf("authorized_keys: %v (nobody is let in)", err)
		return nil
	}
	return list
}

func (s *Service) countRefused(err error, b signal.Body) {
	s.refusedMu.Lock()
	defer s.refusedMu.Unlock()
	s.refused++
	if time.Since(s.refusedLast) < time.Minute {
		return
	}
	s.logger.Printf("refused %d request(s), last: %s", s.refused, signal.Describe(err, b))
	s.refused = 0
	s.refusedLast = time.Now()
}

// request handles one message on the request topic. Nothing that fails the checks is answered.
func (s *Service) request(payload []byte) {
	if s.disabled() {
		return
	}
	b, from, err := signal.Open(payload, s.PublicKey(), signal.AnyOf(s.authorized()), &s.guard, time.Now())
	if err != nil {
		s.countRefused(err, b)
		return
	}
	if b.Kind != signal.KindRequest {
		s.countRefused(errors.New("not a request"), b)
		return
	}
	if b.Relay {
		s.refuse(b, from, "relay is not available on this device yet")
		return
	}
	var peer atomic.Pointer[link.Peer]
	t, ok := s.lease.acquire(time.Now(), func() {
		s.logger.Printf("tunnel %s: its handler stopped renewing; closed for a new request", b.Session[:8])
		if p := peer.Load(); p != nil {
			p.Close()
		}
	})
	if !ok {
		s.refuse(b, from, "another tunnel is open")
		return
	}
	go func() {
		defer s.lease.release(t)
		s.session(b, from, t, &peer)
	}()
}

func (s *Service) refuse(req signal.Body, to ed25519.PublicKey, reason string) {
	s.logger.Printf("refused %s from %s: %s", req.Session[:8], keys.Fingerprint(to), reason)
	s.reply(req, to, signal.Body{Kind: signal.KindRefuse, Reason: reason})
}

func (s *Service) reply(req signal.Body, to ed25519.PublicKey, b signal.Body) {
	b.Session = req.Session
	b.Re = req.Nonce
	b.To = keys.Encode(to)
	msg, _, err := signal.Seal(s.key, b, time.Now())
	if err == nil {
		err = s.client.Publish(s.cfg.Broker.Replies(req.Session), msg)
	}
	if err != nil {
		s.logger.Printf("reply %s: %v", req.Session[:8], err)
	}
}

func waitAtMost(wg *sync.WaitGroup, d time.Duration) {
	done := make(chan struct{})
	go func() {
		wg.Wait()
		close(done)
	}()
	select {
	case <-done:
	case <-time.After(d):
	}
}

// session runs one tunnel from answer to end. It renews the lease at every recheck: if this loop ever stops
// (whatever the reason), the lease runs out and the next request closes this tunnel and takes over.
func (s *Service) session(req signal.Body, owner ed25519.PublicKey, t *tenancy, holder *atomic.Pointer[link.Peer]) {
	who := keys.Fingerprint(owner)
	peer, answer, err := link.Answer(s.cfg.STUN, req.SDP)
	if err != nil {
		s.refuse(req, owner, "no connection possible: "+err.Error())
		return
	}
	holder.Store(peer)
	defer peer.Close()
	s.reply(req, owner, signal.Body{Kind: signal.KindAnswer, SDP: answer})
	ctx, cancel := context.WithTimeout(context.Background(), connectLimit)
	err = peer.WaitConnected(ctx)
	cancel()
	if err != nil {
		s.logger.Printf("tunnel %s from %s: %v", req.Session[:8], who, err)
		return
	}
	start := time.Now()
	s.logger.Printf("tunnel %s opened by %s (direct)", req.Session[:8], who)
	var last atomic.Int64
	last.Store(time.Now().UnixNano())
	var in, out atomic.Int64
	var wg sync.WaitGroup
	end := func(why string) {
		s.logger.Printf("tunnel %s of %s closed after %s: %s, %d bytes in, %d out", req.Session[:8], who,
			time.Since(start).Round(time.Second), why, in.Load(), out.Load())
	}
	tick := time.NewTicker(Recheck)
	defer tick.Stop()
	limit := time.NewTimer(SessionLimit)
	defer limit.Stop()
	for {
		select {
		case c := <-peer.Channels():
			if c.Label != link.LabelADB {
				// Only adb: a channel for anything else is closed unanswered.
				s.logger.Printf("tunnel %s: channel %q refused", req.Session[:8], c.Label)
				c.Close()
				continue
			}
			conn, err := net.DialTimeout("tcp", ADBAddress, 5*time.Second)
			if err != nil {
				s.logger.Printf("tunnel %s: adb: %v", req.Session[:8], err)
				c.Close()
				continue
			}
			wg.Add(1)
			go func() {
				defer wg.Done()
				toADB, fromADB := link.Bridge(c, conn, func() { last.Store(time.Now().UnixNano()) })
				in.Add(toADB)
				out.Add(fromADB)
			}()
		case <-peer.Done():
			// The copies end once the connection is closed; they are waited for briefly, never without limit.
			peer.Close()
			waitAtMost(&wg, 5*time.Second)
			end("the PC ended it or the connection was lost")
			return
		case <-limit.C:
			end("time limit")
			return
		case <-tick.C:
			if !s.lease.renew(t, time.Now()) {
				end("lease lost (taken over after this handler stopped renewing)")
				return
			}
			if s.disabled() {
				end("switched off on the device")
				return
			}
			if !signal.AnyOf(s.authorized())(owner) {
				end("key removed from authorized_keys")
				return
			}
			if time.Since(time.Unix(0, last.Load())) > IdleLimit {
				end("idle")
				return
			}
		}
	}
}
