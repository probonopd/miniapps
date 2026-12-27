// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package device_test

import (
	"context"
	"os"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/broker"
	"github.com/probonopd/miniapps/minitunnel/internal/brokertest"
	"github.com/probonopd/miniapps/minitunnel/internal/client"
	"github.com/probonopd/miniapps/minitunnel/internal/device"
)

// The configuration has its new content, but the directory cannot be flushed: the device must not say "old login"
// while its file, and so its next start, says "new".
func TestACommitThatCannotBeFlushedIsStillACommit(t *testing.T) {
	if os.Getuid() == 0 {
		t.Skip("root reads a directory whatever its mode")
	}
	r := newRig(t, brokertest.Start(t))
	device.SetHook(func(step string) {
		switch step {
		case "renamed":
			// Opening the directory, which flushing it begins with, now fails; the files in it stay usable.
			os.Chmod(r.dir, 0o300)
		case "committed":
			os.Chmod(r.dir, 0o700)
		}
	})
	t.Cleanup(func() {
		device.SetHook(nil)
		os.Chmod(r.dir, 0o700)
	})
	r.serve()
	if out, _ := r.setLogin("new", "new-password", client.LoginOptions{}); out != client.LoginDone {
		t.Fatalf("outcome %d after %s", out, r.trace())
	}
	r.reachable("new")
}

// The broker refuses the device's subscription to its tunnel requests for a while (its permissions are put right a
// moment after the device connected): the device must get there without a restart.
func TestARefusedRequestSubscriptionIsTriedAgain(t *testing.T) {
	b := brokertest.Start(t)
	r := newRig(t, b)
	oldFirst, oldMax := broker.RetryFirst, broker.RetryMax
	broker.RetryFirst, broker.RetryMax = 100*time.Millisecond, 400*time.Millisecond
	t.Cleanup(func() { broker.RetryFirst, broker.RetryMax = oldFirst, oldMax })
	b.SetLogin("old", brokertest.Login{Password: "old-password", NoSubscribe: true})
	r.start()
	// The app first: its last will makes the device connect once more, which must not be what gets the
	// subscription through in the end.
	r.app = device.StartTestApp(t, r.gateway)
	device.WaitFor(t, "the device connected again with its app's will", func() bool { return b.Connects("old") >= 2 })
	time.Sleep(500 * time.Millisecond)
	connects := b.Connects("old")
	if b.Subscribed("old", device.TestTopic+"/tunnel/req") {
		t.Fatal("the test broker let the subscription through")
	}
	device.LoginsForTest(b)
	device.WaitFor(t, "the device listening for requests", func() bool { return b.Subscribed("old", device.TestTopic+"/tunnel/req") })
	if n := b.Connects("old"); n != connects {
		t.Errorf("the device connected %d more time(s) to get there", n-connects)
	}
	r.reachable("old")
}

// The connection with the old login breaks just before the commit and comes back just after it, before it is
// closed for good: the apps must stay on the new login's connection until the device's own with the new login is
// up, and not be handed to the old login for that moment.
func TestTheOldLoginComingBackAfterTheCommitDoesNotTakeTheApps(t *testing.T) {
	b := brokertest.Start(t)
	r := newRig(t, b)
	oldFirst, oldMax := broker.RetryFirst, broker.RetryMax
	broker.RetryFirst, broker.RetryMax = 50*time.Millisecond, 100*time.Millisecond
	t.Cleanup(func() { broker.RetryFirst, broker.RetryMax = oldFirst, oldMax })
	requests := device.TestTopic + "/tunnel/req"
	var atCommit atomic.Int32
	device.SetHook(func(step string) {
		switch step {
		case "commit":
			b.Cut("old")
			device.WaitFor(t, "the old login's connection cut", func() bool { return !b.Subscribed("old", requests) })
		case "committed":
			device.WaitFor(t, "the old login's connection back", func() bool { return b.Subscribed("old", requests) })
			// What the returned connection does with the apps, it has done by now.
			time.Sleep(300 * time.Millisecond)
			atCommit.Store(int32(b.Connections("new")))
		}
	})
	t.Cleanup(func() { device.SetHook(nil) })
	r.serve()
	if out, _ := r.setLogin("new", "new-password", client.LoginOptions{}); out != client.LoginDone {
		t.Fatalf("outcome %d after %s", out, r.trace())
	}
	// The device's trial connection and this computer's.
	if atCommit.Load() != 2 {
		t.Errorf("%d connections with the new login right after the commit, want 2: the trial's connection was given up for the old login's",
			atCommit.Load())
	}
	r.reachable("new")
}

// The new login may read the device's state topic but not publish there, and somebody else publishes on it during
// the trial: that is no proof that the device's app can report with the new login.
func TestLiveCountsOnlyTheAppsOwnReportsThroughTheNewLogin(t *testing.T) {
	b := brokertest.Start(t)
	r := newRig(t, b)
	b.SetLogin("new", brokertest.Login{Password: "new-password", Allow: []string{device.TestTopic, "homeassistant"},
		NoPublishTo: []string{device.TestTopic + "/status"}})
	r.serve()
	stop := make(chan struct{})
	done := make(chan struct{})
	go func() {
		defer close(done)
		for {
			select {
			case <-stop:
				return
			case <-time.After(50 * time.Millisecond):
				r.admin.Publish(device.TestTopic+"/status", []byte("somebody else's message"))
			}
		}
	}()
	out, _ := r.setLogin("new", "new-password", client.LoginOptions{})
	close(stop)
	<-done
	if out != client.LoginUnchanged || !strings.HasSuffix(r.trace(), "live fail") {
		t.Fatalf("outcome %d after %s; want unchanged after a failed live step", out, r.trace())
	}
	// The stranger's message is the last on the topic; the app says where the device is.
	r.admin.PublishRetained(device.TestTopic+"/status", []byte("online"), true)
	r.reachable("old")
}

// The user stops the command (SIGTERM from Fleet, Ctrl-C) while the device begins its trial: the device must be
// back on its old login at once and take the next change, not hold the trial for its whole time.
func TestAChangeStoppedInItsTrialIsOverOnTheDeviceAtOnce(t *testing.T) {
	for _, at := range []string{"trial run", "trial ok", "confirm ok"} {
		t.Run(at, func(t *testing.T) {
			r := newRig(t, brokertest.Start(t))
			r.serve()
			ctx, cancel := context.WithCancel(context.Background())
			defer cancel()
			r.ctx = ctx
			r.onStep = func(step, state string) {
				if step+" "+state == at {
					cancel()
				}
			}
			if out, _ := r.setLogin("new", "new-password", client.LoginOptions{}); out != client.LoginUnchanged {
				t.Fatalf("outcome %d after %s", out, r.trace())
			}
			if strings.Contains(r.trace(), "commit") {
				t.Fatalf("steps: %s", r.trace())
			}
			r.ctx, r.onStep = nil, nil
			began := time.Now()
			if out, _ := r.setLogin("new", "new-password", client.LoginOptions{TestOnly: true}); out != client.LoginDone {
				t.Fatalf("the next change, right after the stop: outcome %d after %s", out, r.trace())
			}
			if took := time.Since(began); took > 20*time.Second {
				t.Errorf("the next change took %s", took)
			}
			r.reachable("old")
		})
	}
}

// The PC is gone in the trial (its tunnel broke, or it was killed), before it has reached the device through the
// new login: nobody can finish this change, so the device ends it and takes the next one.
func TestATrialNobodyCanFinishEndsWithItsChannel(t *testing.T) {
	r := newRig(t, brokertest.Start(t))
	r.serve()
	client.LoginHook = func(point string) bool { return point == "trial" }
	defer func() { client.LoginHook = nil }()
	r.setLogin("new", "new-password", client.LoginOptions{})
	if !strings.HasSuffix(r.trace(), "trial ok") {
		t.Fatalf("steps: %s", r.trace())
	}
	client.LoginHook = nil
	if out, _ := r.setLogin("new", "new-password", client.LoginOptions{TestOnly: true}); out != client.LoginDone {
		t.Fatalf("the next change: outcome %d after %s", out, r.trace())
	}
	r.reachable("old")
}

// A device without a call app, asked the way Fleet asks (the call app included): nothing to do there, and no adb.
func TestADeviceWithoutACallAppSkipsThatStep(t *testing.T) {
	r := newRig(t, brokertest.Start(t))
	r.serve()
	began := time.Now()
	out, _ := r.setLogin("new", "new-password", client.LoginOptions{CallApp: true})
	if out != client.LoginDone || !strings.HasSuffix(r.trace(), "record ok, callapp skip") {
		t.Fatalf("outcome %d after %s", out, r.trace())
	}
	if took := time.Since(began); took > 15*time.Second {
		t.Errorf("took %s", took)
	}
	r.reachable("new")
}

// A password the call app's settings cannot hold is refused before anything is sent to the device, not after the
// device has taken it.
func TestALoginTheCallAppCannotHoldIsRefusedAtTheStart(t *testing.T) {
	b := brokertest.Start(t)
	r := newRig(t, b)
	b.SetLogin("odd", brokertest.Login{Password: "pass #word", Allow: []string{device.TestTopic, "homeassistant"}})
	r.serve()
	out, _ := r.setLogin("odd", "pass #word", client.LoginOptions{CallApp: true})
	if out != client.LoginUnchanged || r.trace() != "local run, local fail" {
		t.Fatalf("outcome %d after %s", out, r.trace())
	}
	if b.Connects("odd") != 0 {
		t.Error("the login was used all the same")
	}
	// Without the call app the same login is fine.
	if out, _ := r.setLogin("odd", "pass #word", client.LoginOptions{}); out != client.LoginDone {
		t.Fatalf("without the call app: outcome %d after %s", out, r.trace())
	}
}

// The candidate's file is written but cannot be flushed: the change goes on with it, and nothing of it is left
// behind afterwards.
func TestACandidateThatCannotBeFlushedIsStillStored(t *testing.T) {
	if os.Getuid() == 0 {
		t.Skip("root reads a directory whatever its mode")
	}
	r := newRig(t, brokertest.Start(t))
	device.SetHook(func(step string) {
		if step == "stored" {
			os.Chmod(r.dir, 0o700)
		}
	})
	t.Cleanup(func() {
		device.SetHook(nil)
		os.Chmod(r.dir, 0o700)
	})
	r.serve()
	r.onStep = func(step, state string) {
		if step == "store" && state == "run" {
			os.Chmod(r.dir, 0o300)
		}
	}
	if out, _ := r.setLogin("new", "new-password", client.LoginOptions{}); out != client.LoginDone {
		t.Fatalf("outcome %d after %s", out, r.trace())
	}
	r.reachable("new")
}

// The broker lets the device's login do everything but hear its tunnel requests: the apps must still get their
// connection (the TV stays usable from Home Assistant), while the device goes on asking for the requests.
func TestALoginWithoutTheTunnelRequestsStillCarriesTheApps(t *testing.T) {
	b := brokertest.Start(t)
	r := newRig(t, b)
	oldFirst, oldMax := broker.RetryFirst, broker.RetryMax
	broker.RetryFirst, broker.RetryMax = 100*time.Millisecond, 400*time.Millisecond
	t.Cleanup(func() { broker.RetryFirst, broker.RetryMax = oldFirst, oldMax })
	requests := device.TestTopic + "/tunnel/req"
	b.SetLogin("old", brokertest.Login{Password: "old-password", Allow: []string{device.TestTopic, "homeassistant"},
		NoSubscribeTo: []string{requests}})
	r.start()
	r.app = device.StartTestApp(t, r.gateway)
	device.WaitFor(t, "the app told that the broker is there", r.app.Up)
	r.app.ExactlyOnce(t, r.admin, "without-requests")
	if b.Subscribed("old", requests) {
		t.Fatal("the test broker let the subscription through")
	}
	device.LoginsForTest(b)
	r.reachable("old")
}

// The broker connection is up, and has its subscription, before the service has noted it as its own (a loaded
// device): the apps must be told all the same that the broker is there.
func TestAConnectionThatIsUpBeforeItIsNotedStillCarriesTheApps(t *testing.T) {
	r := newRig(t, brokertest.Start(t))
	b := r.b
	device.SetConnectPause(300 * time.Millisecond)
	t.Cleanup(func() { device.SetConnectPause(0) })
	r.start()
	r.app = device.StartTestApp(t, r.gateway)
	// The connection that counts is the second one, made for the app's last will; while it is being made (and
	// paused) the device hears no tunnel request, which is not what this test is about.
	device.WaitFor(t, "the device connected again with its app's will", func() bool { return b.Connects("old") >= 2 })
	time.Sleep(time.Second)
	if !r.app.Up() {
		t.Fatal("the app was not told that the broker is there")
	}
	r.reachable("old")
}
