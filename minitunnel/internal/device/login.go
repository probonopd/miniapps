// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package device

// The device's side of a change of its broker login (package login has the protocol and the order of the steps).
// What keeps the device reachable, whatever happens:
//
//   - the connection with the old login stays up and listens for tunnel requests until the commit;
//   - the new login is tried on a second connection, by the device itself, before any app uses it;
//   - config.json changes in one rename, and only after the owner's PC has reached the device through the new
//     login; before that rename a crash, a restart or a power cut leaves the old login, after it the new one;
//   - a trial that is not committed within TrialLimit, or whose connection breaks, ends with the apps back on the
//     old connection.

import (
	"bytes"
	"crypto/ed25519"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sync/atomic"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/atomicfile"
	"github.com/probonopd/miniapps/minitunnel/internal/broker"
	"github.com/probonopd/miniapps/minitunnel/internal/keys"
	"github.com/probonopd/miniapps/minitunnel/internal/login"
	"github.com/probonopd/miniapps/minitunnel/internal/signal"
)

// NextFile holds the candidate login from store until commit or rollback. Never read back: it is there so that
// the password of a login that was only tried is found and deleted after a crash, and for whoever looks at the
// device over adb during a change.
const NextFile = "broker.next.json"

var (
	// TrialLimit is how long the apps stay on a new login that the PC has not committed.
	TrialLimit = 300 * time.Second
	// CheckLimit is how long the device waits for its own test message to come back through the new login.
	CheckLimit = 20 * time.Second
)

// SetHook, in the tests only, sets what runs at each step of a change ("stored", "probed", "trial", "commit",
// "written", "renamed", "committed"), to end the process there or to stage what happens at that moment; nil: nothing.
func SetHook(f func(step string)) {
	if f == nil {
		stepHook.Store(nil)
		return
	}
	stepHook.Store(&f)
}

var stepHook atomic.Pointer[func(step string)]

func hook(step string) {
	if f := stepHook.Load(); f != nil {
		(*f)(step)
	}
}

type change struct {
	id string
	// Only the owner key that started a change may confirm, commit or abort it.
	owner ed25519.PublicKey
	// The whole login: the candidate with the device's topic and certificate file.
	cand  broker.Config
	state string
	// The channel that started the change: when it goes before the trial, nobody is left to continue.
	from io.Closer
	// Set once the PC's request through the new login has arrived on the trial's connection.
	confirmed bool
	started   time.Time
	timer     *time.Timer
}

// discardUnfinished runs at the start of the service: a change that did not reach its commit is over, and the
// login it tried must not stay on the device.
func (s *Service) discardUnfinished() error {
	if err := atomicfile.Clean(filepath.Join(s.dir, ConfigFile)); err != nil {
		return err
	}
	if err := atomicfile.Clean(filepath.Join(s.dir, NextFile)); err != nil {
		return err
	}
	err := os.Remove(filepath.Join(s.dir, NextFile))
	if err == nil {
		s.logger.Printf("login change: one was unfinished at the last stop; discarded, the login is the one in %s", ConfigFile)
		return nil
	}
	if os.IsNotExist(err) {
		return nil
	}
	return err
}

// willNow is the device's last will as its app gave it.
func (s *Service) willNow() (broker.Will, bool) {
	var w broker.Will
	data, err := os.ReadFile(filepath.Join(s.dir, WillFile))
	if err != nil || json.Unmarshal(data, &w) != nil || !s.gw.Allowed(w.Topic) {
		return w, false
	}
	return w, true
}

// serveLogin answers the requests of one login channel until the PC closes it.
func (s *Service) serveLogin(c io.ReadWriteCloser, owner ed25519.PublicKey) {
	defer c.Close()
	defer s.channelGone(c)
	r := login.Reader(c)
	for {
		var req login.Request
		if err := login.Receive(r, &req); err != nil {
			if !errors.Is(err, io.EOF) {
				s.logger.Printf("login change: channel: %v", err)
			}
			return
		}
		reply := s.loginRequest(c, owner, req)
		if reply.Error != "" {
			s.logger.Printf("login change: %s refused: %s", req.Op, reply.Error)
		}
		if err := login.Send(c, reply); err != nil {
			s.logger.Printf("login change: channel: %v", err)
			return
		}
	}
}

func failed(format string, args ...any) login.Reply {
	return login.Reply{Error: fmt.Sprintf(format, args...)}
}

func (s *Service) loginRequest(c io.Closer, owner ed25519.PublicKey, req login.Request) login.Reply {
	s.loginMu.Lock()
	defer s.loginMu.Unlock()
	if req.Op == login.OpHello {
		return s.loginStatus()
	}
	if !login.ValidID(req.ID) {
		return failed("not a change id")
	}
	ch := s.change
	if ch != nil && !bytes.Equal(ch.owner, owner) {
		return failed("another owner key is changing the login")
	}
	mine := ch != nil && ch.id == req.ID
	switch req.Op {
	case login.OpStore:
		return s.loginStore(c, owner, req)
	case login.OpProbe:
		if !mine || ch.state != login.StateStaged {
			return failed("nothing stored to probe")
		}
		return s.loginProbe(ch)
	case login.OpTrial:
		if !mine || ch.state != login.StateProbed {
			return failed("nothing probed to try")
		}
		return s.loginTrial(ch)
	case login.OpLive:
		if !mine || ch.state != login.StateTrial {
			return failed("no trial is running")
		}
		return s.loginLive(ch, req.Again)
	case login.OpCommit:
		if !mine {
			if s.committedID() == req.ID {
				// The answer to the first commit was lost and the PC asks again.
				return login.Reply{OK: true, Committed: req.ID}
			}
			return failed("no such change: the device is back on its old login")
		}
		return s.loginCommit(ch)
	case login.OpAbort:
		if !mine {
			if s.committedID() == req.ID {
				return failed("the change is committed already")
			}
			return login.Reply{OK: true, State: login.StateIdle}
		}
		s.rollbackLocked("aborted by the owner")
		return login.Reply{OK: true, State: login.StateIdle}
	}
	return failed("unknown operation %q", req.Op)
}

func (s *Service) committedID() string {
	s.clientMu.Lock()
	defer s.clientMu.Unlock()
	return s.cfg.LoginID
}

func (s *Service) loginStatus() login.Reply {
	r := login.Reply{OK: true, Version: login.Version, State: login.StateIdle, Committed: s.committedID(),
		CallApp: CallApp()}
	if w, ok := s.willNow(); ok {
		r.StatusTopic, r.Will = w.Topic, w.Payload
	}
	if ch := s.change; ch != nil {
		r.State, r.ID = ch.state, ch.id
		if ch.state == login.StateTrial {
			r.Seconds = int(time.Until(ch.started.Add(TrialLimit)).Seconds())
		}
	}
	return r
}

func (s *Service) loginStore(c io.Closer, owner ed25519.PublicKey, req login.Request) login.Reply {
	if req.Broker == nil {
		return failed("no login given")
	}
	if err := req.Broker.Check(); err != nil {
		return failed("%v", err)
	}
	if ch := s.change; ch != nil {
		if ch.state == login.StateTrial {
			return failed("a trial is running; abort it first or wait %d s", int(time.Until(ch.started.Add(TrialLimit)).Seconds()))
		}
		s.rollbackLocked("replaced by a new change")
	}
	s.clientMu.Lock()
	cand := s.cfg.Broker
	pending := s.next != nil
	s.clientMu.Unlock()
	if pending {
		// Seconds at most: the connection with the login committed a moment ago is still coming up.
		return failed("the last change is still settling; try again in a moment")
	}
	cand.Host, cand.Port, cand.TLS, cand.User, cand.Password = req.Broker.Host, req.Broker.Port, req.Broker.TLS,
		req.Broker.User, req.Broker.Password
	data, err := json.Marshal(struct {
		ID     string        `json:"id"`
		Broker broker.Config `json:"broker"`
	}{req.ID, cand})
	if err != nil {
		return failed("%v", err)
	}
	if err := atomicfile.Write(filepath.Join(s.dir, NextFile), append(data, '\n'), 0o600); !inPlace(err) {
		return failed("cannot store the login: %v", err)
	}
	s.change = &change{id: req.ID, owner: owner, cand: cand, state: login.StateStaged, from: c}
	s.logger.Printf("login change %s by %s: stored (%s:%d, user %s)", req.ID[:8], keys.Fingerprint(owner), cand.Host,
		cand.Port, cand.User)
	hook("stored")
	return login.Reply{OK: true, State: login.StateStaged, ID: req.ID}
}

// loginProbe connects with the candidate, next to the working connection, and uses it both ways.
func (s *Service) loginProbe(ch *change) login.Reply {
	// Its own client id: with the device's, the broker would throw the working connection out. No last will: a
	// device that dies in a trial would leave a second "offline" behind, published when this connection's
	// keep-alive runs out, over the "online" of the restarted device.
	cl, err := broker.ConnectWith(ch.cand, "minitunnel-device", broker.Options{Once: true, Instance: s.instance() + "-next",
		OnLost: s.lost})
	if err != nil {
		s.rollbackLocked("probe: " + err.Error())
		return failed("cannot connect with the new login: %v", err)
	}
	s.clientMu.Lock()
	s.next = cl
	s.clientMu.Unlock()
	err = cl.Subscribe(s.topics.Requests(), func(p []byte) { s.request(cl, p) })
	if err == nil {
		err = cl.Subscribe(s.topics.Confirms(ch.id), func(p []byte) { s.loginConfirm(cl, p) })
	}
	if err == nil {
		err = cl.Check(s.topics.Topic+"/tunnel/"+ch.id+"/check", CheckLimit)
	}
	if err != nil {
		s.rollbackLocked("probe: " + err.Error())
		return failed("the new login cannot be used on %s: %v", s.topics.Topic, err)
	}
	ch.state = login.StateProbed
	s.logger.Printf("login change %s: the new login works (connect, subscribe, publish)", ch.id[:8])
	hook("probed")
	return login.Reply{OK: true, State: login.StateProbed, ID: ch.id}
}

// loginTrial moves the apps to the candidate's connection. The old one keeps listening for tunnel requests.
func (s *Service) loginTrial(ch *change) login.Reply {
	s.clientMu.Lock()
	cl, old := s.next, s.client
	s.clientMu.Unlock()
	if cl == nil || !cl.Connected() {
		s.rollbackLocked("trial: the connection with the new login is gone")
		return failed("the connection with the new login is gone")
	}
	to := appBroker{s, cl}
	// First while the apps are still on the old connection (what arrives here is not delivered yet): a login
	// that may not have one of their subscriptions is found out before anything changes for them.
	for _, f := range s.gw.Filters() {
		if err := to.SubscribeAll(f, s.gw.Deliver); err != nil {
			s.rollbackLocked("trial: " + err.Error())
			return failed("the new login may not subscribe to %s: %v", f, err)
		}
	}
	s.clientMu.Lock()
	s.active = cl
	s.clientMu.Unlock()
	// What an app was publishing with the old login in this moment is out before the trial is said to run: from
	// here on a state report of the device can only have come with the new one.
	s.publishing.Lock()
	s.publishing.Unlock()
	// Again, now delivered: the retained messages, and what an app subscribed to in the meantime.
	if err := s.gw.Resubscribe(); err != nil {
		s.rollbackLocked("trial: " + err.Error())
		return failed("the new login cannot carry the apps: %v", err)
	}
	from := appBroker{s, old}
	for _, f := range s.gw.Filters() {
		from.Unsubscribe(f)
	}
	ch.state, ch.started = login.StateTrial, time.Now()
	id := ch.id
	ch.timer = time.AfterFunc(TrialLimit, func() { s.trialOver(id) })
	r := login.Reply{OK: true, State: login.StateTrial, ID: id, Apps: s.gw.Clients(), Seconds: int(TrialLimit.Seconds())}
	if w, ok := s.willNow(); ok {
		r.StatusTopic, r.Will, r.Live = w.Topic, w.Payload, s.gw.HasWill(w.Topic)
		s.reportsMu.Lock()
		s.reports = &reports{via: cl, topic: w.Topic, will: w.Payload}
		s.reportsMu.Unlock()
	}
	s.gw.Notify(true)
	s.logger.Printf("login change %s: trial, %d app(s) on the new login for at most %s", id[:8], r.Apps, TrialLimit)
	hook("trial")
	return r
}

// reports are the state reports of the device's app that went out over a trial's connection: the PC counts a
// report that it sees through the new login only when it is one of these, so that neither a report from before
// the apps moved nor somebody else's message on that topic passes for the proof that the app works with the new
// login.
type reports struct {
	via *broker.Client
	// Where the app reports, and what the broker puts there when the device is gone (which is no report).
	topic, will string
	sums        []string
}

// reportsKept is how many of the last reports a live reply names.
const reportsKept = 32

// reported notes a message of an app that the broker has confirmed on connection cl.
func (s *Service) reported(cl *broker.Client, topic string, payload []byte) {
	s.reportsMu.Lock()
	defer s.reportsMu.Unlock()
	r := s.reports
	if r == nil || cl != r.via || topic != r.topic || string(payload) == r.will {
		return
	}
	sum := sha256.Sum256(payload)
	r.sums = append(r.sums, hex.EncodeToString(sum[:]))
}

func (s *Service) forgetReports() {
	s.reportsMu.Lock()
	s.reports = nil
	s.reportsMu.Unlock()
}

// loginLive tells which state reports went out over the trial's connection.
func (s *Service) loginLive(ch *change, again bool) login.Reply {
	r := login.Reply{OK: true, State: login.StateTrial, ID: ch.id}
	s.reportsMu.Lock()
	if s.reports != nil {
		r.Count = len(s.reports.sums)
		r.Reports = append(r.Reports, s.reports.sums[max(0, r.Count-reportsKept):]...)
	}
	s.reportsMu.Unlock()
	if again {
		// The apps answer this with their state, as after every reconnect.
		s.gw.Notify(true)
	}
	return r
}

// loginConfirm handles the PC's request through the new login: the proof that the device can be reached with it.
// It arrives on the trial's own connection (only that one is subscribed to the topic) and counts only from the
// owner key that runs the change.
func (s *Service) loginConfirm(via *broker.Client, payload []byte) {
	if s.disabled() {
		return
	}
	b, from, err := signal.Open(payload, s.PublicKey(), signal.AnyOf(s.authorized()), &s.guard, time.Now())
	if err != nil || b.Kind != signal.KindLoginConfirm {
		s.countRefused(errors.Join(err, errors.New("not a login confirmation")), b)
		return
	}
	s.loginMu.Lock()
	ch := s.change
	s.clientMu.Lock()
	onTrial := via == s.next
	s.clientMu.Unlock()
	ok := ch != nil && ch.state == login.StateTrial && ch.id == b.Session && onTrial && bytes.Equal(ch.owner, from)
	if ok {
		ch.confirmed = true
	}
	s.loginMu.Unlock()
	if !ok {
		s.countRefused(errors.New("a login confirmation that matches no trial"), b)
		return
	}
	s.logger.Printf("login change %s: reached by the owner through the new login", b.Session[:8])
	s.reply(via, b, from, signal.Body{Kind: signal.KindLoginConfirmed})
}

// loginCommit makes the candidate the device's login: one rename of config.json.
func (s *Service) loginCommit(ch *change) login.Reply {
	if ch.state != login.StateTrial {
		return failed("no trial is running")
	}
	if !ch.confirmed {
		return failed("the owner has not reached the device through the new login yet")
	}
	s.clientMu.Lock()
	cfg, cl := s.cfg, s.next
	s.clientMu.Unlock()
	if cl == nil || !cl.Connected() {
		s.rollbackLocked("commit: the connection with the new login is gone")
		return failed("the connection with the new login is gone; the device is back on its old login")
	}
	cfg.Broker, cfg.LoginID = ch.cand, ch.id
	data, err := json.MarshalIndent(cfg, "", "  ")
	if err != nil {
		s.rollbackLocked("commit: " + err.Error())
		return failed("%v", err)
	}
	hook("commit")
	err = atomicfile.WriteSteps(filepath.Join(s.dir, ConfigFile), append(data, '\n'), 0o600, hook)
	if err != nil && inPlace(err) {
		// The file has its new content, and the next start of the service reads it: going back to the old login
		// now would leave a device that says "old" and is "new" after its next reboot. What is not sure is only
		// whether the change outlasts a power cut in the next seconds; the PC finds a device that lost it with the
		// old login, as after any change that did not happen.
		s.logger.Printf("login change %s: %v", ch.id[:8], err)
	} else if err != nil {
		s.rollbackLocked("commit: " + err.Error())
		return failed("cannot write %s: %v; the device is back on its old login", ConfigFile, err)
	}
	// From here on the new login is the device's. The old one is in no file any more.
	ch.timer.Stop()
	s.change = nil
	s.forgetReports()
	if err := os.Remove(filepath.Join(s.dir, NextFile)); err != nil {
		s.logger.Printf("login change %s: %v", ch.id[:8], err)
	}
	s.clientMu.Lock()
	s.cfg, s.committed = cfg, true
	s.clientMu.Unlock()
	s.logger.Printf("login change %s: committed, the device's login is now user %s on %s:%d", ch.id[:8], cfg.Broker.User,
		cfg.Broker.Host, cfg.Broker.Port)
	hook("committed")
	// The old connection ends, and the device's own (its client id, its last will) is made again with the new
	// login. The trial's connection carries apps and tunnel requests until that one is up (connected).
	go func() {
		if err := s.reconnect(); err != nil {
			s.logger.Printf("login change %s: %v", ch.id[:8], err)
		}
	}()
	return login.Reply{OK: true, State: login.StateIdle, Committed: ch.id}
}

// TrialExtension is how long a trial goes on, each time, while there is no old connection to go back to.
var TrialExtension = time.Minute

// trialOver runs when a trial was not committed in time: back to the old login. Unless the old connection is down
// just now: then going back would trade a working connection for none (the network would have to be away for one
// login and not the other, so more likely the old login is gone from the broker). The trial goes on until the old
// connection is back, the owner commits or aborts, or the service restarts, which ends it as always.
func (s *Service) trialOver(id string) {
	s.loginMu.Lock()
	defer s.loginMu.Unlock()
	ch := s.change
	if ch == nil || ch.id != id {
		return
	}
	if s.onlyTheNewLoginWorks() {
		s.logger.Printf("login change %s: not committed within %s, but the old login's connection is down; the trial goes on",
			id[:8], TrialLimit)
		ch.timer = time.AfterFunc(TrialExtension, func() { s.trialOver(id) })
		return
	}
	s.rollbackLocked(fmt.Sprintf("not committed within %s", TrialLimit))
}

func (s *Service) onlyTheNewLoginWorks() bool {
	s.clientMu.Lock()
	defer s.clientMu.Unlock()
	return !s.client.Connected() && s.next != nil && s.next.Connected()
}

// rollback ends the change id (any: "") without a commit.
func (s *Service) rollback(id, why string) {
	s.loginMu.Lock()
	defer s.loginMu.Unlock()
	if s.change == nil || (id != "" && s.change.id != id) {
		return
	}
	s.rollbackLocked(why)
}

// rollbackLocked puts everything back as it was before store: the apps on the configuration's connection, the
// candidate's connection closed, its file deleted. config.json was never touched.
func (s *Service) rollbackLocked(why string) {
	ch := s.change
	if ch == nil {
		return
	}
	s.change = nil
	s.forgetReports()
	if ch.timer != nil {
		ch.timer.Stop()
	}
	s.clientMu.Lock()
	cl, main := s.next, s.client
	s.next = nil
	moved := cl != nil && s.active == cl
	if moved {
		s.active = main
	}
	s.clientMu.Unlock()
	if cl != nil {
		cl.Close()
	}
	if moved {
		// When the old connection is down right now (the network is away), its reconnect does this (connected).
		s.gw.SetConnected(main.Connected())
	}
	if err := os.Remove(filepath.Join(s.dir, NextFile)); err != nil && !os.IsNotExist(err) {
		s.logger.Printf("login change %s: %v", ch.id[:8], err)
	}
	s.logger.Printf("login change %s: rolled back (%s); the device keeps its login", ch.id[:8], why)
}

// channelGone ends a change when the channel that started it closes and nobody is left who could finish it: the
// PC is gone (stopped by its user, or its tunnel broke), and the device must take the next change at once
// instead of holding on to this one until its trial is over. That is every change up to the moment the PC has
// reached the device through the new login. From then on the trial goes on: the PC has all it needs to commit
// and may be about to (it notes that on its side first), through a new tunnel over either login.
func (s *Service) channelGone(c io.Closer) {
	s.loginMu.Lock()
	defer s.loginMu.Unlock()
	ch := s.change
	if ch == nil || ch.from != c {
		return
	}
	if ch.state != login.StateTrial {
		s.rollbackLocked("the PC went away before the trial")
		return
	}
	// With no old connection to go back to, the apps stay where they work until the trial's time is up
	// (trialOver).
	if !ch.confirmed && !s.onlyTheNewLoginWorks() {
		s.rollbackLocked("the PC went away before it reached the device through the new login")
	}
}

// stopLogin ends a change when the service stops, and the trial connection a commit has left to carry the apps.
func (s *Service) stopLogin() {
	s.rollback("", "the service stops")
	s.clientMu.Lock()
	cl := s.next
	s.next = nil
	s.clientMu.Unlock()
	if cl != nil {
		cl.Close()
	}
}
