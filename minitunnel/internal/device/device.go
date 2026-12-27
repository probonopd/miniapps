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

	"github.com/probonopd/miniapps/minitunnel/internal/atomicfile"
	"github.com/probonopd/miniapps/minitunnel/internal/broker"
	"github.com/probonopd/miniapps/minitunnel/internal/gateway"
	"github.com/probonopd/miniapps/minitunnel/internal/keys"
	"github.com/probonopd/miniapps/minitunnel/internal/link"
	"github.com/probonopd/miniapps/minitunnel/internal/login"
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
	// The id of the login change (set-login) that put Broker's login here; empty: it is the one provisioning
	// copied from minitv. Provisioning again keeps a login that was changed this way (see package provision).
	LoginID string `json:"login_id,omitempty"`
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
	// The device's topic and STUN servers, which never change while the service runs (cfg's login can: login.go).
	topics broker.Config
	stun   []string
	// The broker connection with the login of config.json; replaced when the device's last will changes (MQTT
	// fixes it at connect) and when a login change is committed. clientMu also guards cfg from Run on.
	clientMu sync.Mutex
	client   *broker.Client
	// Held while client is replaced (closed and made again): a new will and a committed login can come together.
	replaceMu sync.Mutex
	// A second connection, with the login a change is trying out (login.go); nil otherwise.
	next *broker.Client
	// The connection the apps use: client, or next during a trial and until the new client is up after a commit.
	active *broker.Client
	// next's login is in config.json: the client that is being made with it takes the apps over.
	committed bool
	// Held (shared) while an app's message is published.
	publishing sync.RWMutex
	// What the apps reported over a trial's connection (login.go).
	reportsMu sync.Mutex
	reports   *reports
	gw        *gateway.Gateway
	// The login change in progress, if any (login.go).
	loginMu sync.Mutex
	change  *change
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
	if err := atomicfile.Write(filepath.Join(dir, PublicFile), []byte(pub), 0o644); !inPlace(err) {
		return nil, err
	}
	return k, nil
}

// inPlace tells whether a write has put the new content where its readers find it: also when the directory could
// not be flushed afterwards (atomicfile.ErrNotSynced). Whoever then went on as if nothing was written would be out
// of step with the file, so every write of the service is judged by this.
func inPlace(err error) bool {
	return err == nil || errors.Is(err, atomicfile.ErrNotSynced)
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
	s := &Service{dir: dir, cfg: cfg, key: k, logger: log.New(io.MultiWriter(out, logFile), "minitunnel: ", log.LstdFlags),
		lease: &lease{timeout: leaseTime()}, topics: broker.Config{Topic: cfg.Broker.Topic}, stun: cfg.STUN}
	if err := s.discardUnfinished(); err != nil {
		return nil, err
	}
	return s, nil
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
	broker.SetLogger(s.logger)
	s.logger.Printf("started, key %s, topic %s", keys.Fingerprint(s.PublicKey()), s.topics.Requests())
	s.gw = gateway.New(s.topics.Topic, s.cfg.Gateway.discovery(), s.allowed, s.broker, s.deviceWill, s.logger)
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
	// Before the clients are sent away: one that connects again at once must not find the old socket.
	ln.Close()
	s.stopLogin()
	s.gw.Close()
	s.conn().Close()
	return nil
}

// connect makes the broker connection with the login of the configuration, and the device's last will when an app
// has given one. It replaces the one before, which the caller has closed.
func (s *Service) connect() error {
	var will *broker.Will
	if data, err := os.ReadFile(filepath.Join(s.dir, WillFile)); err == nil {
		var w broker.Will
		if json.Unmarshal(data, &w) == nil && s.gw.Allowed(w.Topic) {
			will = &w
		}
	}
	s.clientMu.Lock()
	cfg := s.cfg.Broker
	s.clientMu.Unlock()
	// The connection can be up, and its callback running, before it is noted below as the service's own. The
	// callback decides by that note whether the apps are on this connection, so it waits for it: on a loaded
	// device it otherwise found "not the apps' connection" now and then, and the apps were never told that the
	// broker is there.
	noted := make(chan struct{})
	defer close(noted)
	cl, err := broker.ConnectWith(cfg, "minitunnel-device", broker.Options{
		Will:     will,
		Instance: s.instance(),
		OnConnect: func(cl *broker.Client) {
			<-noted
			s.connected(cl, cfg)
		},
		OnLost: s.lost,
	})
	if err != nil {
		return err
	}
	if connectPause != nil {
		connectPause()
	}
	s.clientMu.Lock()
	// The apps follow, unless they are on a trial's connection.
	if s.active == s.client {
		s.active = cl
	}
	s.client = cl
	s.clientMu.Unlock()
	return nil
}

// connectPause, in the tests only, runs between making the configuration's connection and noting it.
var connectPause func()

// connected runs each time the configuration's connection comes up; with is the login that connection was made
// with.
func (s *Service) connected(cl *broker.Client, with broker.Config) {
	// Replaced while it was connecting (a new will, a committed login): the newer connection does all this.
	if cl.Closed() {
		return
	}
	// The apps first: they need nothing but the connection, and a login that may not have the device's tunnel
	// requests (or not yet) must not keep minitv off the broker as well.
	if s.isActive(cl) {
		s.gw.SetConnected(true)
	}
	// Without this subscription no tunnel request arrives, and nothing else would ever make it again while the
	// connection holds: a broker that was busy, or whose permissions were put right a minute later, must not
	// leave the device unreachable until its next reboot.
	logged := ""
	for wait := broker.RetryFirst; ; wait = min(2*wait, broker.RetryMax) {
		err := cl.Subscribe(s.topics.Requests(), func(p []byte) { s.request(cl, p) })
		if err == nil {
			break
		}
		if err.Error() != logged {
			logged = err.Error()
			s.logger.Printf("subscribe: %v; trying again", err)
		}
		time.Sleep(wait)
		// Lost in the meantime: when it is back this runs again, from its start.
		if cl.Closed() || !cl.Connected() {
			return
		}
	}
	if logged != "" && s.isActive(cl) {
		// What kept the device from its requests (permissions that were put right a moment later) may have kept
		// the apps from their subscriptions too: those are made again.
		s.gw.SetConnected(true)
	}
	if sum, err := SelfSum(); err == nil {
		// Whole or not at all: the update script reads it to decide about a rollback.
		if err := atomicfile.Write(filepath.Join(s.dir, HealthyFile), []byte(sum+"\n"), 0o644); err != nil {
			s.logger.Printf("%s: %v", HealthyFile, err)
		}
	}
	s.clientMu.Lock()
	var retire *broker.Client
	// Only now that this connection hears the tunnel requests: until then the trial's connection is the one that
	// does.
	// After a commit the apps stay on the trial's connection until this one, with the same login, the device's
	// own client id and its last will, is up: there is no moment without a connection.
	// Only that one: the connection with the login from before the commit can come back in the moment before it
	// is closed, and the apps must not go back to a login that is no longer the device's.
	if s.next != nil && s.committed && with == s.cfg.Broker {
		retire, s.next, s.committed = s.next, nil, false
		s.active = cl
	}
	s.clientMu.Unlock()
	if retire != nil {
		s.gw.SetConnected(true)
		retire.Close()
		s.logger.Printf("login change: the apps are on the device's own connection again")
	}
}

// lost runs when a connection breaks: the configuration's (which connects again by itself) or a trial's.
func (s *Service) lost(cl *broker.Client) {
	if s.isActive(cl) {
		s.gw.SetConnected(false)
	}
	s.clientMu.Lock()
	trial := cl == s.next && !s.committed
	s.clientMu.Unlock()
	if trial {
		// A new login whose connection does not hold is not one to move to; the old one is still there.
		go s.rollback("", "the connection with the new login was lost")
	}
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

func (s *Service) isActive(cl *broker.Client) bool {
	s.clientMu.Lock()
	defer s.clientMu.Unlock()
	return s.active == cl
}

// broker is the connection the apps use now, for the gateway.
func (s *Service) broker() gateway.Broker {
	s.clientMu.Lock()
	defer s.clientMu.Unlock()
	return appBroker{s, s.active}
}

// appBroker is one broker connection as the gateway sees it. During a login change two connections hold the
// apps' subscriptions for a moment; only the active one's messages reach the apps, so that none arrives twice (a
// command like "power" must not run twice).
type appBroker struct {
	s  *Service
	cl *broker.Client
}

// PublishRetained uses the connection the apps are on in this moment, which may no longer be the one the gateway
// asked for a moment ago: once a trial has moved the apps (loginTrial waits here for that), nothing of theirs
// goes out with the old login any more.
func (a appBroker) PublishRetained(topic string, payload []byte, retain bool) error {
	a.s.publishing.RLock()
	defer a.s.publishing.RUnlock()
	a.s.clientMu.Lock()
	cl := a.s.active
	a.s.clientMu.Unlock()
	if err := cl.PublishRetained(topic, payload, retain); err != nil {
		return err
	}
	a.s.reported(cl, topic, payload)
	return nil
}

func (a appBroker) SubscribeAll(filter string, handle func(topic string, payload []byte, retained bool)) error {
	return a.cl.SubscribeAll(filter, func(topic string, payload []byte, retained bool) {
		if a.s.isActive(a.cl) {
			handle(topic, payload, retained)
		}
	})
}

func (a appBroker) Unsubscribe(filter string) { a.cl.Unsubscribe(filter) }
func (a appBroker) Connected() bool           { return a.cl.Connected() }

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
	if err := atomicfile.Write(p, data, 0o600); err != nil {
		s.logger.Printf("gateway: %s: %v", WillFile, err)
		if !inPlace(err) {
			return
		}
	}
	s.logger.Printf("gateway: new device will on %s, connecting again", w.Topic)
	if err := s.reconnect(); err != nil {
		s.logger.Printf("gateway: reconnect: %v", err)
	}
}

// reconnect closes the configuration's connection and makes it again, with the will and the login of now.
func (s *Service) reconnect() error {
	s.replaceMu.Lock()
	defer s.replaceMu.Unlock()
	old := s.conn()
	wasActive := s.isActive(old)
	old.Close()
	if wasActive {
		s.gw.SetConnected(false)
	}
	return s.connect()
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

// request handles one message on the request topic, which came over the connection via. Nothing that fails the
// checks is answered.
func (s *Service) request(via *broker.Client, payload []byte) {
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
		s.refuse(via, b, from, "relay is not available on this device yet")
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
		s.refuse(via, b, from, signal.ReasonBusy)
		return
	}
	go func() {
		defer s.lease.release(t)
		s.session(via, b, from, t, &peer)
	}()
}

func (s *Service) refuse(via *broker.Client, req signal.Body, to ed25519.PublicKey, reason string) {
	s.logger.Printf("refused %s from %s: %s", req.Session[:8], keys.Fingerprint(to), reason)
	s.reply(via, req, to, signal.Body{Kind: signal.KindRefuse, Reason: reason})
}

// reply answers over the connection the request came on: during a login change the PC may be on either login, and
// the two can be on different brokers.
func (s *Service) reply(via *broker.Client, req signal.Body, to ed25519.PublicKey, b signal.Body) {
	b.Session = req.Session
	b.Re = req.Nonce
	b.To = keys.Encode(to)
	msg, _, err := signal.Seal(s.key, b, time.Now())
	if err == nil {
		err = via.Publish(s.topics.Replies(req.Session), msg)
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
func (s *Service) session(via *broker.Client, req signal.Body, owner ed25519.PublicKey, t *tenancy, holder *atomic.Pointer[link.Peer]) {
	who := keys.Fingerprint(owner)
	peer, answer, err := link.Answer(s.stun, req.SDP)
	if err != nil {
		s.refuse(via, req, owner, "no connection possible: "+err.Error())
		return
	}
	holder.Store(peer)
	defer peer.Close()
	s.reply(via, req, owner, signal.Body{Kind: signal.KindAnswer, SDP: answer})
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
			case login.Label:
				// A change of the broker login, which the device tries out before it takes it over (login.go).
				s.logger.Printf("tunnel %s: login channel", req.Session[:8])
				last.Store(time.Now().UnixNano())
				wg.Add(1)
				go func() {
					defer wg.Done()
					s.serveLogin(c, owner)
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
