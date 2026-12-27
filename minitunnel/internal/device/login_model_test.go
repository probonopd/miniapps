// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package device

// Random events against a device in the middle of login changes: requests in and out of order, logins that do not
// work, connections cut, the broker gone for a moment, the service restarted, trials left to run out. The test does
// not predict what the device does; after every event it checks what must always hold:
//
//   - config.json is whole and names a login that works;
//   - it changes only by a commit the device said yes to, of a login the owner reached the device through;
//   - a login that does not work never gets as far as a trial;
//   - the device listens for tunnel requests with the login of config.json, and its app gets each command once;
//   - with no change in progress nothing of one is left: no file, no second connection.

import (
	"context"
	"crypto/ed25519"
	"encoding/json"
	"fmt"
	"io"
	"math/rand"
	"os"
	"path/filepath"
	"strconv"
	"testing"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/broker"
	"github.com/probonopd/miniapps/minitunnel/internal/brokertest"
	"github.com/probonopd/miniapps/minitunnel/internal/keys"
	"github.com/probonopd/miniapps/minitunnel/internal/login"
	"github.com/probonopd/miniapps/minitunnel/internal/signal"
)

type nopCloser struct{ n int }

func (*nopCloser) Close() error { return nil }

type model struct {
	t     *testing.T
	b     *brokertest.Broker
	dir   string
	owner ed25519.PrivateKey
	s     *Service
	stop  func()
	app   *TestApp
	admin *broker.Client
	rng   *rand.Rand
	// The channel the requests seem to come from.
	channel *nopCloser

	// What the test knows without asking the device.
	diskUser string
	id       string
	user     string
	password string
	good     bool
	// The owner got the device's answer through the candidate login, for this id.
	confirmed map[string]bool
	commits   int
	rollbacks int
}

// The logins that work, and candidates that do not.
var goodLogins = map[string]string{"old": "old-password", "new": "new-password", "third": "third-password"}

type candidate struct {
	user, password string
	good           bool
}

var badCandidates = []candidate{
	{"new", "not-the-password", false},
	{"nobody", "x", false},
	{"elsewhere", "elsewhere-password", false},
	{"mute", "mute-password", false},
}

func (m *model) start() {
	m.t.Helper()
	s, err := New(m.dir, io.Discard)
	if err != nil {
		m.t.Fatal(err)
	}
	s.SetAppUIDs(map[int]string{os.Getuid(): "testapp"})
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() {
		s.Run(ctx)
		close(done)
	}()
	m.s = s
	m.stop = func() {
		cancel()
		<-done
	}
	// Requests reach a real service through a tunnel, which there is none of before it listens.
	WaitFor(m.t, "the service listening", func() bool { return m.b.Subscribed(m.diskUser, TestTopic+"/tunnel/req") })
}

func (m *model) ask(req login.Request) login.Reply {
	return m.s.loginRequest(m.channel, m.owner.Public().(ed25519.PublicKey), req)
}

func (m *model) pick() candidate {
	if m.rng.Intn(3) == 0 {
		return badCandidates[m.rng.Intn(len(badCandidates))]
	}
	for {
		for user, password := range goodLogins {
			if user != m.diskUser && m.rng.Intn(2) == 0 {
				return candidate{user, password, true}
			}
		}
	}
}

// someID is the change's id, or now and then one the device has never heard of.
func (m *model) someID() string {
	if m.id == "" || m.rng.Intn(8) == 0 {
		return signal.NewID()
	}
	return m.id
}

// confirm is the owner's PC asking the device through the candidate login.
func (m *model) confirm(id string) bool {
	if m.user == "" {
		return false
	}
	pc, err := broker.ConnectWith(ConfigForTest(m.b, m.user, m.password), "model-pc", broker.Options{Once: true})
	if err != nil {
		return false
	}
	defer pc.Close()
	cfg := broker.Config{Topic: TestTopic}
	got := make(chan []byte, 4)
	if err := pc.Subscribe(cfg.Replies(id), func(p []byte) { got <- p }); err != nil {
		return false
	}
	msg, req, err := signal.Seal(m.owner, signal.Body{Kind: signal.KindLoginConfirm, Session: id, To: keys.Encode(m.s.PublicKey())}, time.Now())
	if err != nil {
		m.t.Fatal(err)
	}
	if err := pc.Publish(cfg.Confirms(id), msg); err != nil {
		return false
	}
	select {
	case p := <-got:
		b, _, err := signal.Open(p, m.owner.Public().(ed25519.PublicKey), signal.Only(m.s.PublicKey()), &signal.ReplayGuard{}, time.Now())
		return err == nil && b.Kind == signal.KindLoginConfirmed && b.Re == req.Nonce
	case <-time.After(time.Second):
		return false
	}
}

// event runs one random event and returns its name and, for a commit, whether the device said yes.
func (m *model) event(n int) (name string, committed bool) {
	switch n {
	case 0:
		c := m.pick()
		id := signal.NewID()
		r := m.ask(login.Request{Op: login.OpStore, ID: id, Broker: &login.Candidate{Host: m.b.Host, Port: m.b.Port,
			User: c.user, Password: c.password}})
		if r.OK {
			m.id, m.user, m.password, m.good = id, c.user, c.password, c.good
		}
		return fmt.Sprintf("store %s/%v: %v", c.user, c.good, r.OK), false
	case 1:
		r := m.ask(login.Request{Op: login.OpProbe, ID: m.someID()})
		if r.OK && !m.good {
			m.t.Fatalf("the device accepted the login %s, which does not work", m.user)
		}
		return fmt.Sprintf("probe: %v %s", r.OK, r.Error), false
	case 2:
		r := m.ask(login.Request{Op: login.OpTrial, ID: m.someID()})
		if r.OK && !m.good {
			m.t.Fatalf("the device moved its apps to the login %s, which does not work", m.user)
		}
		return fmt.Sprintf("trial: %v %s", r.OK, r.Error), false
	case 3:
		id := m.someID()
		ok := m.confirm(id)
		if ok {
			m.confirmed[id] = true
		}
		return fmt.Sprintf("confirm: %v", ok), false
	case 4:
		id := m.someID()
		r := m.ask(login.Request{Op: login.OpCommit, ID: id})
		if r.OK {
			if id != m.id || !m.good || !m.confirmed[id] {
				m.t.Fatalf("the device committed %s (the change is %s, login works: %v, owner got through: %v)", id, m.id,
					m.good, m.confirmed[id])
			}
			return "commit: yes", true
		}
		return "commit: " + r.Error, false
	case 5:
		r := m.ask(login.Request{Op: login.OpAbort, ID: m.someID()})
		return fmt.Sprintf("abort: %v %s", r.OK, r.Error), false
	case 6:
		m.b.Cut(m.diskUser)
		return "the connection with the device's login is cut", false
	case 7:
		if m.user != "" {
			m.b.Cut(m.user)
		}
		return "the connection with the candidate login is cut", false
	case 8:
		m.b.Stop()
		time.Sleep(200 * time.Millisecond)
		if err := m.b.Resume(); err != nil {
			m.t.Fatal(err)
		}
		// The test's own connection went with the broker.
		m.admin.Close()
		var err error
		if m.admin, err = broker.ConnectWith(ConfigForTest(m.b, "admin", "admin"), "model-admin", broker.Options{Once: true}); err != nil {
			m.t.Fatal(err)
		}
		return "the broker was away", false
	case 9:
		user := m.diskUser
		m.stop()
		// A device that restarts has lost its connections before it makes new ones.
		WaitFor(m.t, "the stopped service's connections gone", func() bool { return m.b.Connections(user) == 0 })
		m.start()
		return "the service was restarted", false
	case 10:
		time.Sleep(TrialLimit + 300*time.Millisecond)
		return "time passed", false
	}
	// The device forgets nothing by being asked.
	r := m.ask(login.Request{Op: login.OpHello})
	return "hello: " + r.State, false
}

func (m *model) check(name string, committed bool) {
	m.t.Helper()
	user, loginID := DiskLogin(m.t, m.dir)
	switch {
	case committed:
		if user != m.user || loginID != m.id {
			m.t.Fatalf("after a commit of %s (%s) the configuration has %s (%s)", m.user, m.id, user, loginID)
		}
		m.diskUser = user
		m.commits++
	case user != m.diskUser:
		m.t.Fatalf("the configuration's login changed from %s to %s without a commit (%s)", m.diskUser, user, name)
	}
	if _, ok := goodLogins[user]; !ok {
		m.t.Fatalf("the configuration has the login %s, which does not work", user)
	}
	status := m.ask(login.Request{Op: login.OpHello})
	if !status.OK {
		m.t.Fatalf("hello: %s", status.Error)
	}
	if (status.State == login.StateProbed || status.State == login.StateTrial) && !m.good {
		m.t.Fatalf("the device is in state %s with the login %s, which does not work", status.State, m.user)
	}
	WaitFor(m.t, "the device listening with the login of its configuration, after: "+name, func() bool {
		return m.b.Subscribed(user, TestTopic+"/tunnel/req") && m.app.Up()
	})
	m.app.ExactlyOnce(m.t, m.admin, "model")
	// Asked again: a trial may have run out while the command was on its way.
	if status = m.ask(login.Request{Op: login.OpHello}); status.State == login.StateIdle {
		if m.id != "" && status.Committed != m.id {
			m.rollbacks++
		}
		m.id, m.user, m.password, m.good = "", "", "", false
		if _, err := os.Stat(filepath.Join(m.dir, NextFile)); !os.IsNotExist(err) {
			m.t.Fatalf("no change in progress, but %s is there (after: %s)", NextFile, name)
		}
		WaitFor(m.t, "only the device's own connection left, after: "+name, func() bool {
			for other := range goodLogins {
				if other != user && m.b.Connections(other) != 0 {
					return false
				}
			}
			return m.b.Connections(user) == 1
		})
	}
}

func TestLoginModel(t *testing.T) {
	seeds, steps := []int64{1, 2, 3, time.Now().UnixNano()}, 45
	if testing.Short() {
		seeds, steps = seeds[:1], 15
	}
	// To run a seed that failed again.
	if v := os.Getenv("MINITUNNEL_MODEL_SEED"); v != "" {
		seed, err := strconv.ParseInt(v, 10, 64)
		if err != nil {
			t.Fatal(err)
		}
		seeds = []int64{seed}
	}
	oldTrial, oldCheck := TrialLimit, CheckLimit
	TrialLimit, CheckLimit = 2500*time.Millisecond, time.Second
	oldFirst, oldMax := broker.RetryFirst, broker.RetryMax
	broker.RetryFirst, broker.RetryMax = 50*time.Millisecond, 200*time.Millisecond
	defer func() {
		TrialLimit, CheckLimit, broker.RetryFirst, broker.RetryMax = oldTrial, oldCheck, oldFirst, oldMax
	}()
	commits := 0
	for _, seed := range seeds {
		t.Run(fmt.Sprintf("seed=%d", seed), func(t *testing.T) {
			b := brokertest.Start(t)
			LoginsForTest(b)
			b.SetLogin("third", brokertest.Login{Password: "third-password", Allow: []string{TestTopic}})
			b.SetLogin("elsewhere", brokertest.Login{Password: "elsewhere-password", Allow: []string{"tv/elsewhere"}})
			b.SetLogin("mute", brokertest.Login{Password: "mute-password", NoPublish: true})
			GatewayAddress = UniqueGateway()
			m := &model{t: t, b: b, dir: t.TempDir(), rng: rand.New(rand.NewSource(seed)), channel: &nopCloser{},
				diskUser: "old", confirmed: map[string]bool{}}
			os.Chmod(m.dir, 0o700)
			cfg, _ := json.Marshal(Config{Broker: ConfigForTest(b, "old", "old-password")})
			os.WriteFile(filepath.Join(m.dir, ConfigFile), cfg, 0o600)
			m.owner, _ = keys.Generate()
			os.WriteFile(filepath.Join(m.dir, AuthorizedFile),
				[]byte("ed25519 "+keys.Encode(m.owner.Public().(ed25519.PublicKey))+" test\n"), 0o600)
			m.start()
			defer func() { m.stop() }()
			m.app = StartTestApp(t, GatewayAddress)
			var err error
			if m.admin, err = broker.ConnectWith(ConfigForTest(b, "admin", "admin"), "model-admin", broker.Options{Once: true}); err != nil {
				t.Fatal(err)
			}
			defer func() { m.admin.Close() }()
			m.check("start", false)
			next := 0
			for i := 0; i < steps; i++ {
				// Mostly the step a change would take next, so that changes get somewhere; otherwise anything.
				n := m.rng.Intn(12)
				if m.rng.Intn(10) < 7 {
					n = next
				}
				name, committed := m.event(n)
				t.Logf("%2d: %s", i, name)
				m.check(name, committed)
				if n == next {
					next = (next + 1) % 5
				}
			}
			t.Logf("%d commits, %d changes that ended without one", m.commits, m.rollbacks)
			commits += m.commits
		})
	}
	if commits == 0 && !t.Failed() {
		t.Error("no change was ever committed: the test did not test the commit")
	}
}
