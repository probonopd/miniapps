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
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/broker"
	"github.com/probonopd/miniapps/minitunnel/internal/gateway"
	"github.com/probonopd/miniapps/minitunnel/internal/keys"
	"github.com/probonopd/miniapps/minitunnel/internal/link"
	"github.com/probonopd/miniapps/minitunnel/internal/remote"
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
	Broker  broker.Config `json:"broker"`
	STUN    []string      `json:"stun"`
	Gateway GatewayConfig `json:"gateway"`
}

// GatewayConfig: which apps may use the broker connection (root may always), and the discovery prefix they may
// publish below (DESIGN.md, "MQTT gateway").
type GatewayConfig struct {
	Packages  []string `json:"packages,omitempty"`
	Discovery string   `json:"discovery,omitempty"`
}

// GatewayAddress is where the apps connect (a variable for the tests only).
var GatewayAddress = gateway.Address

func (g GatewayConfig) packages() []string {
	if len(g.Packages) == 0 {
		return []string{"org.minitv"}
	}
	return g.Packages
}

func (g GatewayConfig) discovery() string {
	if g.Discovery == "" {
		return "homeassistant"
	}
	return g.Discovery
}

// Files in the service's directory.
const (
	// Written by the Android app that hosts the service without root (serve --app): the port adbd listens on, a new
	// one each time Wireless debugging is turned on, the network's DNS servers, and the network interfaces.
	PortFile       = "adb.port"
	PackagesFile   = "packages.list"
	DNSFile        = "dns"
	InterfacesFile = "interfaces"
	ConfigFile     = "config.json"
	KeyFile        = "device.key"
	PublicFile     = "device.pub"
	AuthorizedFile = "authorized_keys"
	DisabledFile   = "disabled"
	LogFile        = "tunnel.log"
	// Written when the broker connection is up, with the running binary's SHA-256: an update counts as done only
	// when the new binary has written it (minitunnel-update.sh rolls back otherwise).
	HealthyFile = "healthy"
	// The device's last will, as an app (minitv) gave it, for the broker connection from its start on.
	WillFile = "will.json"
)

// Service is the running device side.
type Service struct {
	// AppHosted: adb is at the port in PortFile, not at ADBAddress.
	AppHosted bool
	// StartADB asks the app to turn Wireless debugging on, when a tunnel finds adb not running.
	StartADB func()
	dir      string
	cfg      Config
	key      ed25519.PrivateKey
	guard    signal.ReplayGuard
	logger   *log.Logger
	// The one tunnel at a time; held only while renewed (lease.go).
	lease *lease
	// The broker connection; replaced when the device's last will changes (MQTT fixes it at connect).
	clientMu sync.Mutex
	client   *broker.Client
	gw       *gateway.Gateway
	// The apps that may use the gateway, by uid (read while the service was still root; see AppUIDs).
	appUIDs map[int]string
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
	logFile, err := openRotating(filepath.Join(dir, LogFile), LogLimit)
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

// AppUIDs finds the uids of the packages the gateway lets in, from a package list: Android's own, which only root (and
// system) can read, so serve calls this before it drops root; or, without root, the one the app wrote.
func AppUIDs(dir, list string) (map[int]string, error) {
	data, err := os.ReadFile(filepath.Join(dir, ConfigFile))
	if err != nil {
		return nil, err
	}
	var cfg Config
	if err := json.Unmarshal(data, &cfg); err != nil {
		return nil, fmt.Errorf("%s: %w", ConfigFile, err)
	}
	f, err := os.Open(list)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	return gateway.UIDs(f, cfg.Gateway.packages()), nil
}

// SetAppUIDs tells the service which uids AppUIDs found.
func (s *Service) SetAppUIDs(uids map[int]string) { s.appUIDs = uids }

// adbAddress is where the tunnels lead. The app's file can only choose a port: the host is always loopback.
func (s *Service) adbAddress() (string, error) {
	if !s.AppHosted {
		return ADBAddress, nil
	}
	data, err := os.ReadFile(filepath.Join(s.dir, PortFile))
	if err != nil {
		return "", err
	}
	port, err := strconv.ParseUint(strings.TrimSpace(string(data)), 10, 16)
	if err != nil || port == 0 {
		return "", fmt.Errorf("%s: not a port: %q", PortFile, data)
	}
	return fmt.Sprintf("127.0.0.1:%d", port), nil
}

// How long a tunnel waits for the app to start adb: less than the PC's adb waits for an answer.
var startLimit = 8 * time.Second

func (s *Service) dialADB() (net.Conn, error) {
	try := func() (net.Conn, error) {
		addr, err := s.adbAddress()
		if err != nil {
			return nil, err
		}
		return net.DialTimeout("tcp", addr, 5*time.Second)
	}
	conn, err := try()
	if err == nil || s.StartADB == nil {
		return conn, err
	}
	s.StartADB()
	// adb comes up at a new port, which the app writes to PortFile once it has found it.
	for end := time.Now().Add(startLimit); time.Now().Before(end); {
		time.Sleep(250 * time.Millisecond)
		if conn, err = try(); err == nil {
			return conn, nil
		}
	}
	return nil, err
}

// PublicKey is the device's key, for pinning on the PC.
func (s *Service) PublicKey() ed25519.PublicKey { return s.key.Public().(ed25519.PublicKey) }

// Run serves until ctx ends.
func (s *Service) Run(ctx context.Context) error {
	broker.Logger = s.logger
	s.logger.Printf("started, key %s, topic %s", keys.Fingerprint(s.PublicKey()), s.cfg.Broker.Requests())
	s.gw = gateway.New(s.cfg.Broker.Topic, s.cfg.Gateway.discovery(), s.allowed, s.broker, s.deviceWill, s.logger)
	for uid, name := range s.appUIDs {
		s.logger.Printf("gateway: %s (uid %d) may connect", name, uid)
	}
	// Before the broker connection: a second service started by mistake fails here. With the device's client id it
	// would otherwise throw the running service's connection out first.
	ln, err := net.Listen("unix", GatewayAddress)
	if err != nil {
		return fmt.Errorf("gateway: %w", err)
	}
	if err := s.connect(); err != nil {
		ln.Close()
		return err
	}
	go func() {
		<-ctx.Done()
		ln.Close()
	}()
	go s.gw.Serve(ln)
	<-ctx.Done()
	s.conn().Close()
	return nil
}

// connect makes the broker connection, with the device's last will when an app has given one.
func (s *Service) connect() error {
	var will *broker.Will
	if data, err := os.ReadFile(filepath.Join(s.dir, WillFile)); err == nil {
		var w broker.Will
		if json.Unmarshal(data, &w) == nil && s.gw.Allowed(w.Topic) {
			will = &w
		}
	}
	cl, err := broker.ConnectWith(s.cfg.Broker, "minitunnel-device", broker.Options{
		Will:     will,
		Instance: s.instance(),
		OnConnect: func(cl *broker.Client) {
			if err := cl.Subscribe(s.cfg.Broker.Requests(), s.request); err != nil {
				s.logger.Printf("subscribe: %v", err)
				return
			}
			if sum, err := SelfSum(); err == nil {
				os.WriteFile(filepath.Join(s.dir, HealthyFile), []byte(sum+"\n"), 0o644)
			}
			s.gw.SetConnected(true)
		},
		OnLost: func() { s.gw.SetConnected(false) },
	})
	if err != nil {
		return err
	}
	s.clientMu.Lock()
	s.client = cl
	s.clientMu.Unlock()
	return nil
}

// instance names this device in its broker client id (broker.Options.Instance): from its key, which no other
// device has and which stays over reboots and updates.
func (s *Service) instance() string {
	sum := sha256.Sum256(s.PublicKey())
	return hex.EncodeToString(sum[:4])
}

func (s *Service) conn() *broker.Client {
	s.clientMu.Lock()
	defer s.clientMu.Unlock()
	return s.client
}

func (s *Service) broker() gateway.Broker { return s.conn() }

func (s *Service) allowed(uid int) bool {
	_, ok := s.appUIDs[uid]
	return uid == 0 || ok
}

// deviceWill keeps an app's device will and, when it is new, connects again so that the broker has it: MQTT takes
// the will only at connect. An app gives the same will at every start, so this happens once.
func (s *Service) deviceWill(w broker.Will) {
	data, err := json.Marshal(w)
	if err != nil {
		return
	}
	p := filepath.Join(s.dir, WillFile)
	if old, err := os.ReadFile(p); err == nil && string(old) == string(data) {
		return
	}
	if err := os.WriteFile(p, data, 0o600); err != nil {
		s.logger.Printf("gateway: %s: %v", WillFile, err)
		return
	}
	s.logger.Printf("gateway: new device will on %s, connecting again", w.Topic)
	s.conn().Close()
	s.gw.SetConnected(false)
	if err := s.connect(); err != nil {
		s.logger.Printf("gateway: reconnect: %v", err)
	}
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
		s.refuse(b, from, signal.ReasonBusy)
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
		err = s.conn().Publish(s.cfg.Broker.Replies(req.Session), msg)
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
			switch c.Label {
			case link.LabelADB:
				conn, err := s.dialADB()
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
			case remote.Label:
				// A command run straight through this process, not adbd, so the owner can still reach the device
				// (to restart a wedged adbd, say) when adb itself is down.
				s.logger.Printf("tunnel %s: command channel", req.Session[:8])
				last.Store(time.Now().UnixNano())
				wg.Add(1)
				go func() {
					defer wg.Done()
					if err := remote.Serve(c); err != nil {
						s.logger.Printf("tunnel %s: command: %v", req.Session[:8], err)
					}
				}()
			default:
				// A channel for anything else is closed unanswered.
				s.logger.Printf("tunnel %s: channel %q refused", req.Session[:8], c.Label)
				c.Close()
			}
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
