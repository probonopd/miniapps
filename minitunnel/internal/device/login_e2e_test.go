// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package device_test

// A change of the broker login, the whole way on this machine: the PC's side (client.SetLogin) through a broker
// with logins and permissions (brokertest) and a real tunnel to the device's service, with an app on the device.
// Each test ends with the same question: can the device still be reached, and do its apps still work?

import (
	"bufio"
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/ecdh"
	"crypto/ecdsa"
	"crypto/ed25519"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
	"testing"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/broker"
	"github.com/probonopd/miniapps/minitunnel/internal/brokertest"
	"github.com/probonopd/miniapps/minitunnel/internal/client"
	"github.com/probonopd/miniapps/minitunnel/internal/device"
	"github.com/probonopd/miniapps/minitunnel/internal/keys"
	"github.com/probonopd/miniapps/minitunnel/internal/login"
)

type rig struct {
	t       *testing.T
	b       *brokertest.Broker
	dir     string
	gateway string
	owner   ed25519.PrivateKey
	dev     client.Device
	app     *device.TestApp
	admin   *broker.Client
	// The service in this process (nil: in a helper process).
	stop func()
	// The steps as SetLogin reported them.
	mu     sync.Mutex
	events []string
	// For the next setLogin, and what it is told at each step.
	ctx    context.Context
	onStep func(step, state string)
}

// helperSpec starts the service in a process of its own, which can be killed like a device that loses power.
type helperSpec struct {
	Dir     string
	Gateway string
	UID     int
	// The step of the change at which the process kills itself.
	Crash string
}

func newRig(t *testing.T, b *brokertest.Broker) *rig {
	t.Helper()
	// This PC's real devices and owner key are never touched: everything the client writes goes here.
	t.Setenv("XDG_CONFIG_HOME", t.TempDir())
	t.Setenv("HOME", t.TempDir())
	device.LoginsForTest(b)
	// Written only when another test left something else: the last moments of the service of the test before
	// (a tunnel that is closing) still read these.
	for limit, want := range map[*time.Duration]time.Duration{&device.Recheck: 200 * time.Millisecond,
		&client.ReplyLimit: 5 * time.Second, &client.ConfirmLimit: 3 * time.Second, &client.LiveLimit: 5 * time.Second,
		&device.CheckLimit: 3 * time.Second, &client.LocalLimit: 3 * time.Second} {
		if *limit != want {
			*limit = want
		}
	}
	r := &rig{t: t, b: b, dir: t.TempDir(), gateway: device.UniqueGateway()}
	os.Chmod(r.dir, 0o700)
	bc := device.ConfigForTest(b, "old", "old-password")
	cfg, _ := json.Marshal(device.Config{Broker: bc})
	os.WriteFile(filepath.Join(r.dir, device.ConfigFile), cfg, 0o600)
	r.owner, _ = keys.Generate()
	os.WriteFile(filepath.Join(r.dir, device.AuthorizedFile),
		[]byte("ed25519 "+keys.Encode(r.owner.Public().(ed25519.PublicKey))+" test\n"), 0o600)
	k, err := device.LoadOrCreateKey(r.dir)
	if err != nil {
		t.Fatal(err)
	}
	r.dev = client.Device{Name: "test", Broker: bc, Key: keys.Encode(k.Public().(ed25519.PublicKey))}
	if err := client.SaveDevice("test", r.dev); err != nil {
		t.Fatal(err)
	}
	r.admin, err = broker.ConnectWith(device.ConfigForTest(b, "admin", "admin"), "test-admin", broker.Options{Once: true})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(r.admin.Close)
	return r
}

// serve runs the service in this process and waits until it is ready.
func (r *rig) serve() {
	r.t.Helper()
	r.start()
	r.ready()
}

// start runs the service in this process.
func (r *rig) start() {
	r.t.Helper()
	device.GatewayAddress = r.gateway
	s, err := device.New(r.dir, logOut)
	if err != nil {
		r.t.Fatal(err)
	}
	s.SetAppUIDs(map[int]string{os.Getuid(): "testapp"})
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() {
		s.Run(ctx)
		close(done)
	}()
	r.stop = func() {
		cancel()
		<-done
	}
	r.t.Cleanup(func() { r.stop() })
}

// ready waits until the device listens for tunnel requests with the login of its configuration and its app is up.
func (r *rig) ready() {
	r.t.Helper()
	if r.app == nil {
		r.app = device.StartTestApp(r.t, r.gateway)
	}
	device.WaitFor(r.t, "the device listening with its configured login", func() bool {
		user, _ := device.DiskLogin(r.t, r.dir)
		return r.b.Subscribed(user, device.TestTopic+"/tunnel/req") && r.app.Up()
	})
}

func (r *rig) emit(step, state, detail string) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.events = append(r.events, step+" "+state)
	if r.onStep != nil {
		r.onStep(step, state)
	}
	r.t.Logf("step %s %s: %s", step, state, detail)
}

func (r *rig) trace() string {
	r.mu.Lock()
	defer r.mu.Unlock()
	return strings.Join(r.events, ", ")
}

func (r *rig) setLogin(user, password string, o client.LoginOptions) (client.LoginOutcome, string) {
	r.t.Helper()
	d, err := client.LoadDevice("test")
	if err != nil {
		r.t.Fatal(err)
	}
	r.mu.Lock()
	r.events = nil
	r.mu.Unlock()
	o.Emit = r.emit
	ctx := r.ctx
	if ctx == nil {
		ctx = context.Background()
	}
	out, text := client.SetLogin(ctx, r.owner, d,
		login.Candidate{Host: r.b.Host, Port: r.b.Port, TLS: r.b.TLS, User: user, Password: password}, o)
	r.t.Logf("result %d: %s", out, text)
	return out, text
}

// reachable is the question every test ends with: the PC's file and the device's configuration name the same
// login (want), a tunnel opens with it, nothing of a change is left on the device, and the app gets its commands
// once.
func (r *rig) reachable(want string) {
	r.t.Helper()
	r.ready()
	user, _ := device.DiskLogin(r.t, r.dir)
	if user != want {
		r.t.Fatalf("the device's configuration has the login %q, want %q", user, want)
	}
	d, err := client.LoadDevice("test")
	if err != nil {
		r.t.Fatal(err)
	}
	if d.Broker.User != want {
		r.t.Fatalf("the PC's device file has the login %q, the device %q", d.Broker.User, want)
	}
	d, err = client.ResolveLogin(context.Background(), r.owner, d)
	if err != nil {
		r.t.Fatalf("a change is left unfinished on the PC: %v", err)
	}
	t, err := client.OpenRetry(context.Background(), r.owner, d)
	if err != nil {
		r.t.Fatalf("no tunnel with the login %q: %v", want, err)
	}
	t.Close()
	for _, f := range []string{device.NextFile, device.NextFile + ".new", device.ConfigFile + ".new"} {
		if _, err := os.Stat(filepath.Join(r.dir, f)); !os.IsNotExist(err) {
			r.t.Errorf("%s is left on the device", f)
		}
	}
	other := "new"
	if want == "new" {
		other = "old"
	}
	device.WaitFor(r.t, "the other login's connections closed", func() bool { return r.b.Connections(other) == 0 })
	device.WaitFor(r.t, "one connection with the device's login", func() bool { return r.b.Connections(want) == 1 })
	r.app.ExactlyOnce(r.t, r.admin, "after")
	if got, ok := r.b.Retained(device.TestTopic + "/status"); !ok || got != "online" {
		r.t.Errorf("the device's status is %q, want online", got)
	}
}

func TestSetLoginChangesTheLogin(t *testing.T) {
	for _, withTLS := range []bool{false, true} {
		t.Run(fmt.Sprintf("tls=%v", withTLS), func(t *testing.T) {
			b := brokertest.Start(t)
			if withTLS {
				b = brokertest.StartTLS(t)
			}
			r := newRig(t, b)
			r.serve()
			r.app.ExactlyOnce(t, r.admin, "before")
			out, _ := r.setLogin("new", "new-password", client.LoginOptions{})
			if out != client.LoginDone {
				t.Fatalf("outcome %d after %s", out, r.trace())
			}
			want := "local run, local ok, connect run, connect ok, store run, store ok, probe run, probe ok, trial run, " +
				"trial ok, confirm run, confirm ok, live run, live ok, commit run, commit ok, record run, record ok, callapp skip"
			if r.trace() != want {
				t.Errorf("steps:\n%s\nwant:\n%s", r.trace(), want)
			}
			r.reachable("new")
			data, _ := os.ReadFile(filepath.Join(r.dir, device.ConfigFile))
			if strings.Contains(string(data), "old-password") {
				t.Error("the old password is still in the device's configuration")
			}
			// What a reboot finds.
			r.stop()
			r.serve()
			r.reachable("new")
			// And back, as the owner would after a mistake.
			if out, _ := r.setLogin("old", "old-password", client.LoginOptions{}); out != client.LoginDone {
				t.Fatalf("back: outcome %d after %s", out, r.trace())
			}
			r.reachable("old")
		})
	}
}

func TestSetLoginTestOnlyChangesNothing(t *testing.T) {
	r := newRig(t, brokertest.Start(t))
	r.serve()
	before, _ := os.ReadFile(filepath.Join(r.dir, device.ConfigFile))
	out, _ := r.setLogin("new", "new-password", client.LoginOptions{TestOnly: true})
	if out != client.LoginDone {
		t.Fatalf("outcome %d after %s", out, r.trace())
	}
	if !strings.HasSuffix(r.trace(), "live ok, commit skip, record skip, callapp skip") {
		t.Errorf("steps: %s", r.trace())
	}
	after, _ := os.ReadFile(filepath.Join(r.dir, device.ConfigFile))
	if string(before) != string(after) {
		t.Error("the device's configuration changed")
	}
	r.reachable("old")
}

// Each way a new login can be wrong ends at its step, with the device on its old login.
func TestSetLoginRefusesABadLogin(t *testing.T) {
	cases := []struct {
		name string
		// Changes the broker when the device reaches a step of the change ("": before it starts).
		at       string
		change   func(b *brokertest.Broker)
		password string
		failsAt  string
	}{
		{name: "wrong password", password: "wrong", failsAt: "local fail"},
		{name: "no permission for the topic", password: "new-password", failsAt: "local fail",
			change: func(b *brokertest.Broker) {
				b.SetLogin("new", brokertest.Login{Password: "new-password", Allow: []string{"tv/elsewhere"}})
			}},
		{name: "may subscribe but not publish", password: "new-password", failsAt: "local fail",
			change: func(b *brokertest.Broker) {
				b.SetLogin("new", brokertest.Login{Password: "new-password", NoPublish: true})
			}},
		{name: "password changed before the device tries it", password: "new-password", at: "stored", failsAt: "probe fail",
			change: func(b *brokertest.Broker) { b.SetLogin("new", brokertest.Login{Password: "changed"}) }},
		{name: "the apps' subscriptions are not allowed", password: "new-password", at: "probed", failsAt: "trial fail",
			change: func(b *brokertest.Broker) {
				b.SetLogin("new", brokertest.Login{Password: "new-password", Allow: []string{device.TestTopic + "/tunnel"}})
			}},
		{name: "publishing stops working in the trial", password: "new-password", at: "trial", failsAt: "confirm fail",
			change: func(b *brokertest.Broker) {
				b.SetLogin("new", brokertest.Login{Password: "new-password", NoPublish: true})
			}},
		{name: "the new login is deleted in the trial", password: "new-password", at: "trial", failsAt: "confirm fail",
			change: func(b *brokertest.Broker) { b.RemoveLogin("new") }},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			b := brokertest.Start(t)
			r := newRig(t, b)
			if c.change != nil && c.at == "" {
				c.change(b)
			}
			device.SetHook(func(step string) {
				if step == c.at {
					c.change(b)
				}
			})
			defer func() { device.SetHook(nil) }()
			r.serve()
			out, _ := r.setLogin("new", c.password, client.LoginOptions{})
			if out != client.LoginUnchanged {
				t.Fatalf("outcome %d after %s", out, r.trace())
			}
			if !strings.HasSuffix(r.trace(), c.failsAt) {
				t.Errorf("steps: %s; want the end %q", r.trace(), c.failsAt)
			}
			if c.failsAt == "local fail" && r.trace() != "local run, local fail" {
				t.Errorf("the PC went on to the device although the login failed here: %s", r.trace())
			}
			device.SetHook(nil)
			b.SetLogin("new", brokertest.Login{Password: "new-password"})
			r.reachable("old")
		})
	}
}

// The PC goes away in the middle of a trial: nobody commits, and the device goes back by itself.
func TestATrialWithoutCommitEnds(t *testing.T) {
	for _, how := range []string{"time runs out", "the new connection breaks"} {
		t.Run(how, func(t *testing.T) {
			r := newRig(t, brokertest.Start(t))
			old := device.TrialLimit
			device.TrialLimit = 6 * time.Second
			defer func() { device.TrialLimit = old }()
			if how == "the new connection breaks" {
				device.TrialLimit = time.Hour
			}
			r.serve()
			client.LoginHook = func(point string) bool { return point == "journaled" }
			defer func() { client.LoginHook = nil }()
			r.setLogin("new", "new-password", client.LoginOptions{})
			if !strings.HasSuffix(r.trace(), "commit run") {
				t.Fatalf("steps: %s", r.trace())
			}
			client.LoginHook = nil
			// In the trial: the apps are on the new login, and they work.
			// This computer's own connection with the new login is closed, but the broker may not have seen that yet.
			device.WaitFor(t, "only the device's trial connection with the new login", func() bool {
				return r.b.Connections("new") == 1
			})
			r.app.ExactlyOnce(t, r.admin, "in-trial")
			if how == "the new connection breaks" {
				r.b.Cut("new")
			}
			device.WaitFor(t, "the trial ended", func() bool { return r.b.Connections("new") == 0 })
			r.reachable("old")
		})
	}
}

// The old login is deleted at the broker during a trial and the PC goes away before the commit. When the trial's
// time is up the device has no old connection to go back to: it stays on the new one, where the owner's next
// command finds it and finishes the change.
func TestATrialDoesNotEndInADeadConnection(t *testing.T) {
	b := brokertest.Start(t)
	r := newRig(t, b)
	oldLimit, oldExt := device.TrialLimit, device.TrialExtension
	device.TrialLimit, device.TrialExtension = 2*time.Second, time.Second
	defer func() { device.TrialLimit, device.TrialExtension = oldLimit, oldExt }()
	r.serve()
	client.LoginHook = func(point string) bool { return point == "journaled" }
	defer func() { client.LoginHook = nil }()
	r.setLogin("new", "new-password", client.LoginOptions{})
	client.LoginHook = nil
	b.RemoveLogin("old")
	time.Sleep(device.TrialLimit + 3*device.TrialExtension)
	if n := b.Connections("new"); n != 1 {
		t.Fatalf("%d connections with the new login after the trial's time: the device gave up its only connection", n)
	}
	r.app.ExactlyOnce(t, r.admin, "extended")
	d, err := client.LoadDevice("test")
	if err != nil {
		t.Fatal(err)
	}
	if _, err := client.ResolveLogin(context.Background(), r.owner, d); err != nil {
		t.Fatal(err)
	}
	// reachable looks at the device's configuration, which the old login no longer needs to be in.
	b.SetLogin("old", brokertest.Login{Password: "old-password"})
	r.reachable("new")
}

// The old login is deleted at the broker while the device tries the new one: the commit still goes through,
// because everything it needs runs over the tunnel and the new login.
func TestTheOldLoginGoesAwayInTheTrial(t *testing.T) {
	b := brokertest.Start(t)
	r := newRig(t, b)
	device.SetHook(func(step string) {
		if step == "trial" {
			b.RemoveLogin("old")
		}
	})
	defer func() { device.SetHook(nil) }()
	r.serve()
	if out, _ := r.setLogin("new", "new-password", client.LoginOptions{}); out != client.LoginDone {
		t.Fatalf("outcome %d after %s", out, r.trace())
	}
	device.SetHook(nil)
	r.reachable("new")
}

// The PC is cut off at each point around the commit. Afterwards the PC's file must name the login the device has.
func TestThePCIsCutOffAroundTheCommit(t *testing.T) {
	// "journaled": the commit never left. The next command finds the trial still running and finishes the change.
	for point, want := range map[string]string{"journaled": "new", "commit-sent": "new", "committed": "new", "recorded": "new"} {
		t.Run(point, func(t *testing.T) {
			r := newRig(t, brokertest.Start(t))
			r.serve()
			client.LoginHook = func(p string) bool {
				if p == point && p == "commit-sent" {
					// The commit is on its way; the PC dies before the answer. (Dying before the request has left
					// is the point "journaled".)
					time.Sleep(time.Second)
				}
				return p == point
			}
			defer func() { client.LoginHook = nil }()
			if out, _ := r.setLogin("new", "new-password", client.LoginOptions{}); out != client.LoginUnknown {
				t.Fatalf("outcome %d after %s", out, r.trace())
			}
			client.LoginHook = nil
			// The next command for the device.
			d, err := client.LoadDevice("test")
			if err != nil {
				t.Fatal(err)
			}
			if _, err := client.ResolveLogin(context.Background(), r.owner, d); err != nil {
				t.Fatal(err)
			}
			r.reachable(want)
		})
	}
}

// TestHelperDevice is not a test of its own: it is the device of TestTheDeviceDiesAtEachStep, a process of its own so
// that it can die like a device whose power is cut.
func TestHelperDevice(t *testing.T) {
	raw := os.Getenv("MINITUNNEL_HELPER_DEVICE")
	if raw == "" {
		t.Skip("only as a helper process")
	}
	var spec helperSpec
	if err := json.Unmarshal([]byte(raw), &spec); err != nil {
		t.Fatal(err)
	}
	device.GatewayAddress = spec.Gateway
	device.CheckLimit = 3 * time.Second
	device.SetHook(func(step string) {
		if step == spec.Crash {
			syscall.Kill(os.Getpid(), syscall.SIGKILL)
			select {}
		}
	})
	s, err := device.New(spec.Dir, os.Stderr)
	if err != nil {
		fmt.Println("ERROR", err)
		os.Exit(1)
	}
	s.SetAppUIDs(map[int]string{spec.UID: "testapp"})
	fmt.Println("STARTED")
	s.Run(context.Background())
}

// power starts the device's process; the returned function waits for its end.
func (r *rig) power(crash string) (wait func()) {
	r.t.Helper()
	spec, _ := json.Marshal(helperSpec{Dir: r.dir, Gateway: r.gateway, UID: os.Getuid(), Crash: crash})
	cmd := exec.Command(os.Args[0], "-test.run=^TestHelperDevice$")
	cmd.Env = append(os.Environ(), "MINITUNNEL_HELPER_DEVICE="+string(spec))
	out, _ := cmd.StdoutPipe()
	if err := cmd.Start(); err != nil {
		r.t.Fatal(err)
	}
	line, _ := bufio.NewReader(out).ReadString('\n')
	if !strings.HasPrefix(line, "STARTED") {
		r.t.Fatalf("the device's process: %q", line)
	}
	done := make(chan struct{})
	go func() {
		cmd.Wait()
		close(done)
	}()
	r.t.Cleanup(func() {
		cmd.Process.Kill()
		<-done
	})
	r.ready()
	return func() { <-done }
}

// The device's process is killed at each step of a change, and started again as after a power cut. Whatever the
// step: its configuration is whole, it has the old login or (from the rename on) the new one, the PC ends up with
// the same one, and the device can be reached.
func TestTheDeviceDiesAtEachStep(t *testing.T) {
	if testing.Short() {
		t.Skip("starts a process per step")
	}
	steps := map[string]string{"stored": "old", "probed": "old", "trial": "old", "commit": "old", "written": "old",
		"renamed": "new", "committed": "new"}
	for step, want := range steps {
		t.Run(step, func(t *testing.T) {
			r := newRig(t, brokertest.Start(t))
			oldLimit := client.ResolveLimit
			client.ResolveLimit = 60 * time.Second
			defer func() { client.ResolveLimit = oldLimit }()
			died := r.power(step)
			go func() {
				// The power comes back.
				died()
				r.power("")
			}()
			out, _ := r.setLogin("new", "new-password", client.LoginOptions{})
			wantOut := client.LoginUnchanged
			if want == "new" {
				wantOut = client.LoginDone
			}
			if out != wantOut {
				t.Errorf("outcome %d, want %d, after %s", out, wantOut, r.trace())
			}
			r.reachable(want)
		})
	}
}

// fakeCallApp is the call app's receiver as "am broadcast" reaches it: it answers the three questions the way
// minicall's LoginReceiver does, with the same sealing (LoginBox.java).
type fakeCallApp struct {
	mu      sync.Mutex
	key     *ecdh.PrivateKey
	peer    []byte
	verdict string
	id      string
	login   string
	scripts []string
}

func (f *fakeCallApp) shell(_ context.Context, addr string, script string) (string, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.scripts = append(f.scripts, script)
	if strings.HasPrefix(script, "pm path") {
		if f.verdict == "" {
			return "", nil
		}
		return "package:/data/app/org.minicall/base.apk", nil
	}
	if !strings.HasPrefix(script, "am broadcast --include-stopped-packages -n org.minicall/.LoginReceiver ") {
		return "", fmt.Errorf("unexpected command: %s", script)
	}
	if f.verdict == "old app" {
		return "Broadcasting: Intent { cmp=org.minicall/.LoginReceiver (has extras) }\nBroadcast completed: result=0", nil
	}
	args := strings.Fields(script)
	extra := map[string]string{}
	for i := 0; i+2 < len(args); i++ {
		if args[i] == "--es" {
			extra[args[i+1]] = args[i+2]
		}
	}
	reply := "refused"
	switch extra["op"] {
	case "key":
		f.peer, _ = hex.DecodeString(extra["pub"])
		f.key, _ = ecdh.P256().GenerateKey(rand.Reader)
		pub, _ := x509.MarshalPKIXPublicKey(f.key.PublicKey())
		reply = "key " + hex.EncodeToString(pub)
	case "login":
		box, _ := hex.DecodeString(extra["box"])
		parsed, err := x509.ParsePKIXPublicKey(f.peer)
		if err != nil || len(box) < 12 {
			break
		}
		theirs, _ := parsed.(*ecdsa.PublicKey).ECDH()
		secret, _ := f.key.ECDH(theirs)
		sum := sha256.Sum256(append(secret, "minicall login 1"...))
		block, _ := aes.NewCipher(sum[:])
		gcm, _ := cipher.NewGCM(block)
		plain, err := gcm.Open(nil, box[:12], box[12:], nil)
		if err != nil {
			break
		}
		f.login = string(plain)
		for _, line := range strings.Split(f.login, "\n") {
			if v, ok := strings.CutPrefix(line, "id="); ok {
				f.id = v
			}
		}
		reply = "taken"
	case "result":
		reply = f.verdict + " " + extra["id"] + " the reason"
		if extra["id"] != f.id {
			reply = "none " + extra["id"]
		}
	}
	return "Broadcasting: Intent { cmp=org.minicall/.LoginReceiver (has extras) }\nBroadcast completed: result=1, data=\"" +
		hex.EncodeToString([]byte(reply)) + "\"", nil
}

// The call app gets the new login sealed, in a broadcast to its own receiver: no password in a command line, and
// nothing sent to anybody who is not that app.
func TestSetLoginTellsTheCallApp(t *testing.T) {
	type answer struct{ installed, verdict, wantState string }
	for name, a := range map[string]answer{
		"taken":                {"yes", "ok", "callapp ok"},
		"refused":              {"yes", "fail", "callapp fail"},
		"no broker in the app": {"yes", "skip", "callapp skip"},
		"silent":               {"yes", "wait", "callapp fail"},
		"lost":                 {"yes", "none", "callapp fail"},
		"an app from before":   {"yes", "old app", "callapp fail"},
		"the device cannot tell, adb finds the app": {"", "ok", "callapp ok"},
		"the device cannot tell, adb finds none":    {"", "", "callapp skip"},
	} {
		t.Run(name, func(t *testing.T) {
			r := newRig(t, brokertest.Start(t))
			old, oldPoll, oldApp := client.CallAppLimit, client.CallAppPoll, device.CallApp
			client.CallAppLimit, client.CallAppPoll = 2*time.Second, 50*time.Millisecond
			device.CallApp = func() string { return a.installed }
			defer func() { client.CallAppLimit, client.CallAppPoll, device.CallApp = old, oldPoll, oldApp }()
			r.serve()
			app := &fakeCallApp{verdict: a.verdict}
			out, _ := r.setLogin("new", "new-password", client.LoginOptions{CallApp: true, Shell: app.shell})
			if !strings.HasSuffix(r.trace(), a.wantState) {
				t.Errorf("steps: %s; want the end %q", r.trace(), a.wantState)
			}
			wantOut := client.LoginDone
			if strings.HasSuffix(a.wantState, "fail") {
				wantOut = client.LoginPartly
			}
			if out != wantOut {
				t.Errorf("outcome %d, want %d", out, wantOut)
			}
			app.mu.Lock()
			for _, s := range app.scripts {
				if strings.Contains(s, "new-password") || strings.Contains(s, hex.EncodeToString([]byte("new-password"))) ||
					strings.Contains(s, "sdcard") {
					t.Errorf("the password, or the card, is in a command line: %s", s)
				}
			}
			if a.installed == "yes" && strings.HasPrefix(app.scripts[0], "pm path") {
				t.Error("the device said it has the app, and adb was asked all the same")
			}
			if a.verdict == "old app" && len(app.scripts) != 1 {
				t.Errorf("an app that gave no key was sent more: %v", app.scripts)
			}
			if a.verdict == "ok" && !strings.Contains(app.login, "mqtt-password=new-password\n") {
				t.Errorf("the app got %q", app.login)
			}
			app.mu.Unlock()
			r.reachable("new")
		})
	}
}

var logOut = func() io.Writer {
	if os.Getenv("MINITUNNEL_TEST_LOG") != "" {
		return os.Stderr
	}
	return io.Discard
}()
