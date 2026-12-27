// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package client

// The PC's side of a change of a device's broker login (minitunnel NAME set-login; package login has the protocol,
// LOGIN-CONTRACT.md what the caller sees). The order of the steps is what keeps the device reachable: nothing is
// sent to the device before the new login has worked from here, the device takes nothing over before it has used
// the new login itself, and it commits only after this PC has reached it through the new login.

import (
	"context"
	"crypto/ed25519"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"strings"
	"sync"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/atomicfile"
	"github.com/probonopd/miniapps/minitunnel/internal/broker"
	"github.com/probonopd/miniapps/minitunnel/internal/keys"
	"github.com/probonopd/miniapps/minitunnel/internal/link"
	"github.com/probonopd/miniapps/minitunnel/internal/login"
	"github.com/probonopd/miniapps/minitunnel/internal/signal"
)

// The steps, in the order they run and are reported.
const (
	StepLocal   = "local"
	StepConnect = "connect"
	StepStore   = "store"
	StepProbe   = "probe"
	StepTrial   = "trial"
	StepConfirm = "confirm"
	StepLive    = "live"
	StepCommit  = "commit"
	StepRecord  = "record"
	StepCallApp = "callapp"
)

// What a step reports.
const (
	StateRun  = "run"
	StateOK   = "ok"
	StateFail = "fail"
	StateSkip = "skip"
)

// LoginOutcome is how a change ended.
type LoginOutcome int

const (
	// LoginDone: everything asked for is done (test only: all checks passed and nothing is changed).
	LoginDone LoginOutcome = iota
	// LoginUnchanged: failed, and the device uses its old login.
	LoginUnchanged
	// LoginPartly: the device uses the new login, but a later step failed.
	LoginPartly
	// LoginUnknown: the commit was sent and the device could not be asked what became of it. It is reachable with
	// its old or with its new login; the next command for the device finds out (ResolveLogin).
	LoginUnknown
)

// Limits of the steps.
var (
	LocalLimit   = 15 * time.Second
	ConfirmLimit = 20 * time.Second
	LiveLimit    = 30 * time.Second
	// The device's probe: one connection attempt and its own test message.
	ProbeLimit = 70 * time.Second
	AskLimit   = 30 * time.Second
	// How long to look for a device whose answer to the commit was lost. Longer than the device's trial, so that a
	// device that did not get the commit is back on its old login before this gives up.
	ResolveLimit = 6 * time.Minute
	// The app tries the login in four steps of 15 s.
	CallAppLimit = 90 * time.Second
)

// LoginHook, in the tests only, runs at the points where the PC's part can be cut off ("trial", "journaled",
// "commit-sent", "committed", "recorded"); true ends SetLogin there as a crash would.
var LoginHook func(point string) bool

// LoginOptions for SetLogin.
type LoginOptions struct {
	// TestOnly: everything up to the commit, then back to the old login.
	TestOnly bool
	// CallApp: also give the new login to the call app on the device.
	CallApp bool
	// Shell runs a script in the device's shell, through adb on the tunnel whose local end is addr. Nothing
	// secret goes through it.
	Shell func(ctx context.Context, addr string, script string) (string, error)
	// Emit gets every step's progress.
	Emit func(step, state, detail string)
}

// OpenRetry is Open, tried again for a bounded time on what passes by itself: the device still ending a tunnel
// from before, the broker or the address gathering hiccuping.
func OpenRetry(ctx context.Context, owner ed25519.PrivateKey, d Device) (*Tunnel, error) {
	deadline := time.Now().Add(45 * time.Second)
	for {
		t, err := Open(ctx, owner, d, false)
		if err == nil {
			return t, nil
		}
		transient := errors.Is(err, ErrBusy) || errors.Is(err, ErrBroker) || errors.Is(err, link.ErrGathering)
		if !transient || ctx.Err() != nil || time.Now().After(deadline) {
			return nil, err
		}
		select {
		case <-ctx.Done():
			return nil, ctx.Err()
		case <-time.After(2 * time.Second):
		}
	}
}

// loginChannel is the login channel of a tunnel.
type loginChannel struct {
	c io.ReadWriteCloser
	// One reader for the life of the channel: it may hold the start of the next line.
	lines chan lineOrError
	// Closed when the tunnel is lost: no answer will come, and waiting out the limit would only cost the trial's time.
	gone <-chan struct{}
	// Requests whose answer has not been read: more than one after a request that was given up on (the user's
	// "stop"). The device answers in order, so its answer comes first and is not the next request's.
	owed int
}

type lineOrError struct {
	reply login.Reply
	err   error
}

// errLink: the request may or may not have reached the device; no answer came.
var errLink = errors.New("the connection to the device was lost")

// refusal is the device's "no".
type refusal struct{ text string }

func (r refusal) Error() string { return r.text }

func openLoginChannel(ctx context.Context, t *Tunnel) (*loginChannel, error) {
	cctx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	c, err := t.peer.Open(cctx, login.Label)
	if err != nil {
		return nil, err
	}
	lc := &loginChannel{c: c, lines: make(chan lineOrError, 1), gone: t.Done()}
	go func() {
		r := login.Reader(c)
		for {
			var l lineOrError
			l.err = login.Receive(r, &l.reply)
			lc.lines <- l
			if l.err != nil {
				return
			}
		}
	}()
	return lc, nil
}

// ask sends one request and waits for its reply. between, when given, runs after the request is sent.
func (lc *loginChannel) ask(ctx context.Context, req login.Request, limit time.Duration, between func() bool) (login.Reply, error) {
	if err := login.Send(lc.c, req); err != nil {
		return login.Reply{}, fmt.Errorf("%w (%v)", errLink, err)
	}
	if between != nil && between() {
		return login.Reply{}, errCut
	}
	lc.owed++
	timeout := time.After(limit)
	for {
		select {
		case l := <-lc.lines:
			if l.err != nil {
				return login.Reply{}, fmt.Errorf("%w (%v)", errLink, l.err)
			}
			lc.owed--
			if lc.owed > 0 {
				continue
			}
			if !l.reply.OK {
				return l.reply, refusal{l.reply.Error}
			}
			return l.reply, nil
		case <-lc.gone:
			return login.Reply{}, errLink
		case <-timeout:
			// A late answer would be taken for the next request's.
			lc.c.Close()
			return login.Reply{}, fmt.Errorf("%w (no answer within %s)", errLink, limit)
		case <-ctx.Done():
			// The channel stays: the device may be carrying the request out in this moment, and the "abort" that
			// has to follow it needs a way there.
			return login.Reply{}, ctx.Err()
		}
	}
}

var errCut = errors.New("cut off by the test")

func cutAt(point string) bool {
	return LoginHook != nil && LoginHook(point)
}

// journal is what the PC notes before it sends the commit: from then until the device file is rewritten, the login
// in the device file may be the wrong one, and only the device knows.
type journal struct {
	ID     string        `json:"id"`
	Broker broker.Config `json:"broker"`
	Time   int64         `json:"time"`
}

func journalPath(name string) (string, error) {
	p, err := devicePath(name)
	if err != nil {
		return "", err
	}
	// Not *.json: the devices are listed by that.
	return strings.TrimSuffix(p, ".json") + ".login-journal", nil
}

func loadJournal(name string) (*journal, error) {
	p, err := journalPath(name)
	if err != nil {
		return nil, err
	}
	if err := atomicfile.Clean(p); err != nil {
		return nil, err
	}
	data, err := os.ReadFile(p)
	if os.IsNotExist(err) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	var j journal
	if err := json.Unmarshal(data, &j); err != nil {
		return nil, fmt.Errorf("%s: %w", p, err)
	}
	return &j, nil
}

func saveJournal(name string, j journal) error {
	p, err := journalPath(name)
	if err != nil {
		return err
	}
	data, err := json.Marshal(j)
	if err != nil {
		return err
	}
	return atomicfile.Write(p, append(data, '\n'), 0o600)
}

func removeJournal(name string) error {
	p, err := journalPath(name)
	if err != nil {
		return err
	}
	err = os.Remove(p)
	if os.IsNotExist(err) {
		return nil
	}
	return err
}

// record makes the new login the one this PC uses for the device.
func record(d Device, j journal) (Device, error) {
	d.Broker, d.LoginID = j.Broker, j.ID
	if err := SaveDevice(d.Name, d); err != nil {
		return d, err
	}
	if cutAt("recorded") {
		return d, errCut
	}
	return d, removeJournal(d.Name)
}

// ResolveLogin finishes a login change of d that was cut off after its commit was sent (the PC crashed, or the
// connection broke at that moment): it asks the device, through the new login and then the old one, which of the
// two it has, and brings this PC's device file in line. Without such a change it returns d as it is.
func ResolveLogin(ctx context.Context, owner ed25519.PrivateKey, d Device) (Device, error) {
	j, err := loadJournal(d.Name)
	if err != nil || j == nil {
		return d, err
	}
	if d.LoginID == j.ID {
		// Cut off between rewriting the device file and removing the note.
		return d, removeJournal(d.Name)
	}
	var last error
	for _, cfg := range []broker.Config{j.Broker, d.Broker} {
		via := d
		via.Broker = cfg
		t, err := OpenRetry(ctx, owner, via)
		if err != nil {
			last = err
			continue
		}
		committed, err := askCommitted(ctx, t, j.ID)
		t.Close()
		if err != nil {
			last = err
			continue
		}
		if committed {
			return record(d, *j)
		}
		return d, removeJournal(d.Name)
	}
	return d, fmt.Errorf("%s: a login change begun %s is unfinished, and the device answers on neither its old nor its new login (%v)",
		d.Name, time.Unix(j.Time, 0).Format("2006-01-02 15:04"), last)
}

// askCommitted asks the device whether change id is its login now. A trial of that change that is still running
// is committed: the note that brought us here is written only after every check has passed and the owner has
// said "change", so this finishes what was asked for. (Ending the trial instead could leave the device on an old
// login that is already gone from the broker.)
func askCommitted(ctx context.Context, t *Tunnel, id string) (bool, error) {
	lc, err := openLoginChannel(ctx, t)
	if err != nil {
		return false, err
	}
	defer lc.c.Close()
	r, err := lc.ask(ctx, login.Request{Op: login.OpHello}, AskLimit, nil)
	if err != nil {
		return false, err
	}
	if r.Committed == id {
		return true, nil
	}
	if r.ID != id {
		return false, nil
	}
	_, err = lc.ask(ctx, login.Request{Op: login.OpCommit, ID: id}, AskLimit, nil)
	var no refusal
	if errors.As(err, &no) {
		// The device ended the trial in this very moment.
		return false, nil
	}
	return err == nil, err
}

// loginRun is one SetLogin.
type loginRun struct {
	ctx   context.Context
	owner ed25519.PrivateKey
	d     Device
	o     LoginOptions
	id    string
	next  broker.Config
	// This PC's connection with the new login.
	pc *broker.Client
	t  *Tunnel
	lc *loginChannel
	// Signed answers of the device that came through the new login.
	replies chan []byte
	// What arrived on the device's state topic through this computer's new-login connection since the device
	// answered through the new login (counting), by SHA-256.
	liveMu   sync.Mutex
	counting bool
	seen     map[string]bool
	// Why the app's reports cannot be seen through the new login at all.
	liveErr error
}

func (r *loginRun) emit(step, state, detail string) {
	if r.o.Emit != nil {
		r.o.Emit(step, state, detail)
	}
}

func (r *loginRun) close() {
	if r.lc != nil {
		r.lc.c.Close()
	}
	if r.t != nil {
		r.t.Close()
	}
	if r.pc != nil {
		r.pc.Close()
	}
}

// fail reports a failed step of a change that has not reached its commit, and tells the device to drop it now
// instead of at the end of its trial.
func (r *loginRun) fail(step string, err error) (LoginOutcome, string) {
	if r.lc != nil {
		actx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		r.lc.ask(actx, login.Request{Op: login.OpAbort, ID: r.id}, 10*time.Second, nil)
		cancel()
	}
	r.emit(step, StateFail, err.Error())
	return LoginUnchanged, "the device uses its old login"
}

// SetLogin changes the broker login of d to cand, or with TestOnly tries everything and changes nothing. It
// returns how it ended and a sentence about it.
func SetLogin(ctx context.Context, owner ed25519.PrivateKey, d Device, cand login.Candidate, o LoginOptions) (LoginOutcome, string) {
	r := &loginRun{ctx: ctx, owner: owner, o: o, id: signal.NewID(), replies: make(chan []byte, 8), seen: map[string]bool{}}
	defer r.close()
	if err := cand.Check(); err != nil {
		r.emit(StepLocal, StateFail, err.Error())
		return LoginUnchanged, "nothing was sent to the device"
	}
	// A change from before that was cut off at its commit: until it is settled, the login in d may be the wrong one.
	d, err := ResolveLogin(ctx, owner, d)
	if err != nil {
		r.emit(StepLocal, StateFail, err.Error())
		return LoginUnknown, "an earlier login change of this device is unfinished"
	}
	r.d = d
	r.next = d.Broker
	r.next.Host, r.next.Port, r.next.TLS, r.next.User, r.next.Password = cand.Host, cand.Port, cand.TLS, cand.User, cand.Password

	r.emit(StepLocal, StateRun, fmt.Sprintf("logging in to %s:%d as %s from this computer", cand.Host, cand.Port, cand.User))
	if o.CallApp {
		// Now, and not when the device has already moved: a login its call app cannot store would leave the
		// device half changed.
		if err := callAppCheck(cand); err != nil {
			r.emit(StepLocal, StateFail, err.Error())
			return LoginUnchanged, "nothing was sent to the device"
		}
	}
	if err := r.local(); err != nil {
		r.emit(StepLocal, StateFail, err.Error())
		return LoginUnchanged, "nothing was sent to the device"
	}
	r.emit(StepLocal, StateOK, "this computer can log in, subscribe and publish with the new login")

	r.emit(StepConnect, StateRun, "opening a tunnel to "+d.Name+" over its current login")
	hello, err := r.connect()
	if err != nil {
		r.emit(StepConnect, StateFail, err.Error())
		return LoginUnchanged, "nothing was changed on the device"
	}
	r.emit(StepConnect, StateOK, "direct tunnel open")

	r.emit(StepStore, StateRun, "sending the new login through the tunnel")
	if _, err := r.lc.ask(ctx, login.Request{Op: login.OpStore, ID: r.id, Broker: &cand}, AskLimit, nil); err != nil {
		return r.fail(StepStore, err)
	}
	r.emit(StepStore, StateOK, "the device holds the new login as a candidate")

	r.emit(StepProbe, StateRun, "the device connects with the new login, next to its working connection")
	if _, err := r.lc.ask(ctx, login.Request{Op: login.OpProbe, ID: r.id}, ProbeLimit, nil); err != nil {
		return r.fail(StepProbe, err)
	}
	r.emit(StepProbe, StateOK, "the device can log in, subscribe and publish with the new login")

	r.emit(StepTrial, StateRun, "the device's apps move to the new login; the old connection keeps listening")
	trial, err := r.lc.ask(ctx, login.Request{Op: login.OpTrial, ID: r.id}, AskLimit, nil)
	if err != nil {
		return r.fail(StepTrial, err)
	}
	r.emit(StepTrial, StateOK, fmt.Sprintf("%d app(s) on the new login; back to the old one in %d s without a commit", trial.Apps, trial.Seconds))

	if cutAt("trial") {
		return LoginUnchanged, errCut.Error()
	}
	r.emit(StepConfirm, StateRun, "asking the device through the new login")
	if err := r.confirm(); err != nil {
		return r.fail(StepConfirm, err)
	}
	r.emit(StepConfirm, StateOK, "request and answer went through the new login")
	// The broker passes messages on in the order it gets them, and it got every report the app sent with the old
	// login before the device's answer above: what arrives from here on was sent after the apps moved.
	r.liveMu.Lock()
	r.counting = true
	r.liveMu.Unlock()

	if !trial.Live {
		r.emit(StepLive, StateSkip, "no app on the device reports its state")
	} else {
		r.emit(StepLive, StateRun, "waiting for the device's app to report through the new login")
		if err := r.waitLive(hello.StatusTopic); err != nil {
			return r.fail(StepLive, err)
		}
		r.emit(StepLive, StateOK, "the device's app reported on "+hello.StatusTopic)
	}

	if o.TestOnly {
		if _, err := r.lc.ask(ctx, login.Request{Op: login.OpAbort, ID: r.id}, AskLimit, nil); err != nil {
			r.emit(StepCommit, StateFail, fmt.Sprintf("the device did not confirm going back (%v); it does so by itself when the trial ends", err))
			return LoginUnchanged, "the device uses its old login"
		}
		r.emit(StepCommit, StateSkip, "test only: the device is back on its old login")
		r.emit(StepRecord, StateSkip, "test only")
		r.emit(StepCallApp, StateSkip, "test only")
		return LoginDone, "all checks passed, nothing was changed"
	}

	r.emit(StepCommit, StateRun, "the device makes the new login its own")
	// From here to the end nothing may be cut short by Ctrl-C or the caller's "Cancel": half a commit is the one
	// state that must not be left behind on purpose.
	ctx = context.WithoutCancel(ctx)
	r.ctx = ctx
	j := journal{ID: r.id, Broker: r.next, Time: time.Now().Unix()}
	if err := saveJournal(d.Name, j); err != nil {
		return r.fail(StepCommit, fmt.Errorf("cannot note the change on this computer: %w", err))
	}
	if cutAt("journaled") {
		return LoginUnknown, errCut.Error()
	}
	_, err = r.lc.ask(ctx, login.Request{Op: login.OpCommit, ID: r.id}, AskLimit, func() bool { return cutAt("commit-sent") })
	var no refusal
	switch {
	case errors.Is(err, errCut):
		return LoginUnknown, errCut.Error()
	case errors.As(err, &no):
		// A plain no: the device has not committed and is, or will shortly be, on its old login.
		if rerr := removeJournal(d.Name); rerr != nil {
			err = fmt.Errorf("%w; and %v", err, rerr)
		}
		return r.fail(StepCommit, err)
	case err != nil:
		r.emit(StepCommit, StateRun, fmt.Sprintf("no answer to the commit (%v); asking the device again", err))
		committed, rerr := r.recommit()
		if rerr != nil {
			r.emit(StepCommit, StateFail, rerr.Error())
			return LoginUnknown, "the device has its old or its new login; the next minitunnel command for it finds out"
		}
		if !committed {
			if rerr := removeJournal(d.Name); rerr != nil {
				r.emit(StepCommit, StateFail, rerr.Error())
				return LoginUnchanged, "the device uses its old login"
			}
			r.emit(StepCommit, StateFail, "the commit did not reach the device")
			return LoginUnchanged, "the device uses its old login"
		}
	}
	if cutAt("committed") {
		return LoginUnknown, errCut.Error()
	}
	r.emit(StepCommit, StateOK, "the device uses the new login; the old one is deleted from it")

	r.emit(StepRecord, StateRun, "updating this computer's file for "+d.Name)
	if r.d, err = record(r.d, j); err != nil {
		if errors.Is(err, errCut) {
			return LoginUnknown, errCut.Error()
		}
		r.emit(StepRecord, StateFail, err.Error())
		return LoginPartly, "the device uses the new login, this computer's file for it does not have it yet"
	}
	r.emit(StepRecord, StateOK, "done")

	if !o.CallApp {
		r.emit(StepCallApp, StateSkip, "not asked for")
		return LoginDone, d.Name + " uses the new login"
	}
	if hello.CallApp == login.CallAppNo {
		r.emit(StepCallApp, StateSkip, "no call app on the device")
		return LoginDone, d.Name + " uses the new login"
	}
	r.emit(StepCallApp, StateRun, "giving the new login to the call app")
	skipped, detail, err := r.callApp(cand, hello.CallApp)
	if err != nil {
		r.emit(StepCallApp, StateFail, err.Error())
		return LoginPartly, "the device uses the new login, its call app does not"
	}
	if skipped {
		r.emit(StepCallApp, StateSkip, detail)
	} else {
		r.emit(StepCallApp, StateOK, detail)
	}
	return LoginDone, d.Name + " uses the new login"
}

// local proves the new login from this computer: log in, subscribe and publish on the device's topic.
func (r *loginRun) local() error {
	pc, err := broker.ConnectWith(r.next, "minitunnel-pc", broker.Options{Once: true})
	if err != nil {
		return err
	}
	r.pc = pc
	if err := pc.Check(r.next.Topic+"/tunnel/"+r.id+"/check", LocalLimit); err != nil {
		return fmt.Errorf("the new login cannot be used on %s: %w", r.next.Topic, err)
	}
	// Before anything is asked: the answer must not be faster than the subscription.
	if err := pc.Subscribe(r.next.Replies(r.id), func(p []byte) {
		select {
		case r.replies <- p:
		default:
		}
	}); err != nil {
		return err
	}
	return nil
}

// connect opens the tunnel over the device's current login, and the login channel on it.
func (r *loginRun) connect() (login.Reply, error) {
	var hello login.Reply
	t, err := OpenRetry(r.ctx, r.owner, r.d)
	if err != nil {
		return hello, err
	}
	r.t = t
	lc, err := openLoginChannel(r.ctx, t)
	if err == nil {
		hello, err = lc.ask(r.ctx, login.Request{Op: login.OpHello}, AskLimit, nil)
	}
	if err != nil {
		if lc != nil {
			lc.c.Close()
		}
		// An older minitunnel closes a channel it does not know.
		return hello, fmt.Errorf("the minitunnel on %s cannot change its login (%v): update it first", r.d.Name, err)
	}
	r.lc = lc
	if hello.Version != login.Version {
		return hello, fmt.Errorf("the minitunnel on %s speaks version %d of this, this computer %d: update the older one",
			r.d.Name, hello.Version, login.Version)
	}
	if hello.State == login.StateTrial {
		return hello, fmt.Errorf("%s is trying another login change for %d s more", r.d.Name, hello.Seconds)
	}
	if hello.StatusTopic != "" {
		will := hello.Will
		// Before the trial begins: only a message that arrives while subscribed is news, and not the broker's copy
		// of an old one. A refusal is the live step's to report, if the device has an app that it concerns.
		err := r.pc.SubscribeAll(hello.StatusTopic, func(_ string, payload []byte, retained bool) {
			if retained || string(payload) == will {
				return
			}
			sum := sha256.Sum256(payload)
			r.liveMu.Lock()
			if r.counting {
				r.seen[hex.EncodeToString(sum[:])] = true
			}
			r.liveMu.Unlock()
		})
		if err != nil {
			r.liveErr = err
		}
	}
	return hello, nil
}

// confirm reaches the device through the new login, there and back: a signed request published with this
// computer's new-login connection, answered by the device on the connection it made with the new login.
func (r *loginRun) confirm() error {
	devKey, err := keys.Decode(r.d.Key)
	if err != nil {
		return err
	}
	msg, req, err := signal.Seal(r.owner, signal.Body{Kind: signal.KindLoginConfirm, Session: r.id, To: r.d.Key}, time.Now())
	if err != nil {
		return err
	}
	if err := r.pc.Publish(r.next.Confirms(r.id), msg); err != nil {
		return err
	}
	me := r.owner.Public().(ed25519.PublicKey)
	guard := &signal.ReplayGuard{}
	wait := time.NewTimer(ConfirmLimit)
	defer wait.Stop()
	for {
		select {
		case p := <-r.replies:
			b, _, err := signal.Open(p, me, signal.Only(devKey), guard, time.Now())
			if err == nil && b.Kind == signal.KindLoginConfirmed && b.Session == r.id && b.Re == req.Nonce {
				return nil
			}
		case <-wait.C:
			return fmt.Errorf("the device did not answer through the new login within %s", ConfirmLimit)
		case <-r.ctx.Done():
			return r.ctx.Err()
		}
	}
}

// waitLive waits for a state report of the device's app that is proven to have come through the new login: the
// device names it as one that went out over its new-login connection after it was asked to report again, and
// this computer got it through its own new-login connection after the device had answered there. A report the app
// sent with the old login, or anybody else's message on that topic, is neither. (What cannot be told apart is
// somebody else publishing the very same report in the same seconds: MQTT does not say who sent a message.)
func (r *loginRun) waitLive(topic string) error {
	if r.liveErr != nil {
		return fmt.Errorf("the new login cannot see the device's state on %s: %w", topic, r.liveErr)
	}
	first, err := r.lc.ask(r.ctx, login.Request{Op: login.OpLive, ID: r.id, Again: true}, AskLimit, nil)
	if err != nil {
		return err
	}
	for end := time.Now().Add(LiveLimit); ; {
		r.liveMu.Lock()
		any := len(r.seen) > 0
		r.liveMu.Unlock()
		if any {
			now, err := r.lc.ask(r.ctx, login.Request{Op: login.OpLive, ID: r.id}, AskLimit, nil)
			if err != nil {
				return err
			}
			// Only the reports after the first question; the reply holds the last ones of now.Count.
			fresh := max(min(now.Count-first.Count, len(now.Reports)), 0)
			r.liveMu.Lock()
			found := false
			for _, sum := range now.Reports[len(now.Reports)-fresh:] {
				found = found || r.seen[sum]
			}
			r.liveMu.Unlock()
			if found {
				return nil
			}
		}
		if time.Now().After(end) {
			return fmt.Errorf("no report of the device's app came through the new login on %s within %s", topic, LiveLimit)
		}
		select {
		case <-r.ctx.Done():
			return r.ctx.Err()
		case <-time.After(200 * time.Millisecond):
		}
	}
}

// recommit asks a device whose answer to the commit was lost, through a new tunnel over either login: during a
// trial it listens on both, afterwards on the one it has. Committing a committed change again is not an error on
// the device, so the question and the commit are one request.
func (r *loginRun) recommit() (bool, error) {
	r.lc.c.Close()
	r.t.Close()
	r.lc, r.t = nil, nil
	var last error
	for end := time.Now().Add(ResolveLimit); time.Now().Before(end) && r.ctx.Err() == nil; {
		for _, cfg := range []broker.Config{r.next, r.d.Broker} {
			via := r.d
			via.Broker = cfg
			t, err := OpenRetry(r.ctx, r.owner, via)
			if err != nil {
				last = err
				continue
			}
			lc, err := openLoginChannel(r.ctx, t)
			if err != nil {
				t.Close()
				last = err
				continue
			}
			_, err = lc.ask(r.ctx, login.Request{Op: login.OpCommit, ID: r.id}, AskLimit, nil)
			var no refusal
			if err == nil || errors.As(err, &no) {
				r.t, r.lc = t, lc
				return err == nil, nil
			}
			lc.c.Close()
			t.Close()
			last = err
		}
	}
	return false, fmt.Errorf("%s answers on neither its old nor its new login (%v)", r.d.Name, last)
}
