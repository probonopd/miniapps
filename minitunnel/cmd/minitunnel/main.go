// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

// minitunnel: adb to a device anywhere, through a direct encrypted connection found via the MQTT broker the
// device's minitv already uses. See DESIGN.md.
package main

import (
	"context"
	"crypto/ed25519"
	"crypto/sha256"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"log"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"time"

	mqtt "github.com/eclipse/paho.mqtt.golang"
	"golang.org/x/term"

	"github.com/probonopd/miniapps/minitunnel/internal/androiddns"
	"github.com/probonopd/miniapps/minitunnel/internal/callsign"
	"github.com/probonopd/miniapps/minitunnel/internal/client"
	"github.com/probonopd/miniapps/minitunnel/internal/device"
	"github.com/probonopd/miniapps/minitunnel/internal/gateway"
	"github.com/probonopd/miniapps/minitunnel/internal/keys"
	"github.com/probonopd/miniapps/minitunnel/internal/link"
	"github.com/probonopd/miniapps/minitunnel/internal/provision"
)

const usage = `minitunnel: adb to a device anywhere (see DESIGN.md)

On the PC:
  minitunnel keygen [--no-passphrase]        create this PC's owner key (asks for an optional passphrase)
  minitunnel provision NAME --serial S       set a device up over USB or the home LAN, pin it as NAME
  minitunnel provision NAME --serial S --app --broker-from OTHER --topic TOPIC
                                             the same for a device without root that runs the minitunnel app
  minitunnel list                            the pinned devices
  minitunnel NAME shell [command...]         root shell on the device
  minitunnel NAME run COMMAND...             run a command on the device without adb (works when adbd is down)
  minitunnel NAME install APK...             install or update apps (adb install -r)
  minitunnel NAME push LOCAL REMOTE          copy to the device
  minitunnel NAME pull REMOTE LOCAL          copy from the device
  minitunnel NAME adb ARGS...                any adb command
  minitunnel NAME forward                    keep a tunnel open and print its adb address
  minitunnel NAME self-update BINARY         replace minitunnel on the device (rolls back if it fails)
  minitunnel NAME set-login [--test-only]    change the device's broker login safely (LOGIN-CONTRACT.md)

On the device (started by init, or as root by a Magisk module with --uid and --gids):
  minitunnel serve [--dir /data/minitunnel] [--uid UID --gids GID,...]
On a device without root (started by the minitunnel app):
  minitunnel serve --dir DIR --app

On an Android TV, to work its power and volume without adb (the Android TV Remote v2 service it runs):
  minitunnel atv pair HOST CERTFILE         pair with the TV (reads the on-screen code from stdin, writes CERTFILE)
  minitunnel atv key HOST CERTFILE CODE...   send one or more key codes (e.g. 223 sleep, 224 wakeup, 24/25 volume)
`

func main() {
	if androiddns.OnAndroid() {
		androiddns.Install()
		// A static Linux build looks for CA certificates only where Linux keeps them; Android's are here. Set before
		// the first TLS connection, when Go reads them. User-added certificates are not trusted on purpose.
		os.Setenv("SSL_CERT_DIR", "/system/etc/security/cacerts")
	}
	if len(os.Args) < 2 {
		fmt.Fprint(os.Stderr, usage)
		os.Exit(2)
	}
	var err error
	switch os.Args[1] {
	case "serve":
		err = serve(os.Args[2:])
	case "keygen":
		err = keygen(os.Args[2:])
	case "provision":
		err = provisionCmd(os.Args[2:])
	case "list":
		err = list()
	case "call-key", "call-sign", "call-verify":
		err = callCmd(os.Args[1], os.Args[2:])
	case "sha256":
		// For the device's update script: Android 7 has no sha256sum, and the new binary must not vouch for itself.
		err = sha256File(os.Args[2:])
	case "atv":
		err = atvCmd(os.Args[2:])
	case "localadb":
		err = localAdbCmd(os.Args[2:])
	case "-h", "--help", "help":
		fmt.Print(usage)
	default:
		err = deviceCmd(os.Args[1], os.Args[2:])
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, "minitunnel:", err)
		os.Exit(1)
	}
}

func serve(args []string) error {
	fs := flag.NewFlagSet("serve", flag.ExitOnError)
	dir := fs.String("dir", provision.Dir, "the service's directory")
	uid := fs.Int("uid", -1, "run as this uid (when started as root by something other than init)")
	gids := fs.String("gids", "", "with --uid: the groups, the first one primary, comma separated")
	app := fs.Bool("app", false, "hosted by the Android app, without root: adb port, DNS servers and interfaces from its files")
	fs.Parse(args)
	packages := gateway.PackagesList
	if *app {
		// What "provision --app" left for this start; a login that set-login gave the device stays.
		device.TakeProvisioned(*dir, func(format string, args ...any) {
			fmt.Fprintf(androiddns.Logcat{}, "minitunnel: "+format, args...)
		})
		packages = filepath.Join(*dir, device.PackagesFile)
		androiddns.File = filepath.Join(*dir, device.DNSFile)
		link.InterfacesFile = filepath.Join(*dir, device.InterfacesFile)
		// The app holds the other end: when Android kills it, this must not stay behind as an orphan.
		go func() {
			io.Copy(io.Discard, os.Stdin)
			os.Exit(0)
		}()
	}
	// Installed but not provisioned yet: wait quietly instead of failing (init would restart it every few seconds).
	for logged := false; ; {
		if _, err := os.Stat(filepath.Join(*dir, device.ConfigFile)); err == nil {
			break
		}
		if !logged {
			msg := "minitunnel: not provisioned yet, waiting for " + filepath.Join(*dir, device.ConfigFile)
			if androiddns.OnAndroid() {
				androiddns.Logcat{}.Write([]byte(msg))
			} else {
				fmt.Fprintln(os.Stderr, msg)
			}
			logged = true
		}
		time.Sleep(30 * time.Second)
	}
	// The apps that may use the gateway: Android's package list is readable by root only, so before dropping it.
	appUIDs, uidErr := device.AppUIDs(*dir, packages)
	if *uid >= 0 {
		if err := dropRoot(*uid, *gids); err != nil {
			return err
		}
	}
	var out io.Writer = os.Stderr
	if androiddns.OnAndroid() {
		out = androiddns.Logcat{}
	}
	// The library's own errors (TLS, login) go to the device log too.
	mqtt.ERROR = log.New(out, "minitunnel mqtt: ", 0)
	mqtt.CRITICAL = mqtt.ERROR
	s, err := device.New(*dir, out)
	if err != nil {
		return err
	}
	if uidErr != nil {
		// Started without root (the package list is unreadable then): only root helpers get in.
		fmt.Fprintf(out, "minitunnel: gateway: no app may connect: %v\n", uidErr)
	}
	s.SetAppUIDs(appUIDs)
	if *app {
		s.AppHosted = true
		// The app reads this program's output and acts on this line.
		s.StartADB = func() { fmt.Println("@start-adb") }
	}
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGTERM, os.Interrupt)
	defer stop()
	return s.Run(ctx)
}

// dropRoot gives up root for uid and groups. Init does this itself from the .rc file; a Magisk module's service
// script has no such means (its busybox cannot set a uid without a user name, which the service's uid has not).
func dropRoot(uid int, gids string) error {
	var groups []int
	for _, g := range strings.Split(gids, ",") {
		n, err := strconv.Atoi(strings.TrimSpace(g))
		if err != nil {
			return fmt.Errorf("--gids %q: %v", gids, err)
		}
		groups = append(groups, n)
	}
	if err := syscall.Setgroups(groups); err != nil {
		return fmt.Errorf("setgroups: %v", err)
	}
	if err := syscall.Setgid(groups[0]); err != nil {
		return fmt.Errorf("setgid: %v", err)
	}
	if err := syscall.Setuid(uid); err != nil {
		return fmt.Errorf("setuid: %v", err)
	}
	if os.Getuid() != uid || os.Geteuid() != uid {
		return errors.New("still root after setuid")
	}
	return nil
}

func ownerPath() (string, error) {
	dir, err := client.Dir()
	if err != nil {
		return "", err
	}
	return filepath.Join(dir, "owner.key"), nil
}

func keygen(args []string) error {
	fs := flag.NewFlagSet("keygen", flag.ExitOnError)
	none := fs.Bool("no-passphrase", false, "do not ask for a passphrase (the key file is still mode 0600)")
	fs.Parse(args)
	p, err := ownerPath()
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(p), 0o700); err != nil {
		return err
	}
	var pass []byte
	if !*none {
		fmt.Fprint(os.Stderr, "Passphrase for the owner key (empty: none): ")
		if pass, err = term.ReadPassword(int(os.Stdin.Fd())); err != nil {
			return fmt.Errorf("reading the passphrase needs a terminal (or --no-passphrase): %w", err)
		}
		fmt.Fprintln(os.Stderr)
	}
	if len(pass) > 0 {
		fmt.Fprint(os.Stderr, "Again: ")
		again, err := term.ReadPassword(int(os.Stdin.Fd()))
		fmt.Fprintln(os.Stderr)
		if err != nil {
			return err
		}
		if string(again) != string(pass) {
			return errors.New("the passphrases differ")
		}
	}
	k, err := keys.Generate()
	if err != nil {
		return err
	}
	if err := keys.Save(p, k, string(pass)); err != nil {
		return err
	}
	fmt.Printf("owner key %s written to %s\n", keys.Fingerprint(k.Public().(ed25519.PublicKey)), p)
	return nil
}

func owner() (ed25519.PrivateKey, error) {
	p, err := ownerPath()
	if err != nil {
		return nil, err
	}
	enc, err := keys.Encrypted(p)
	if errors.Is(err, os.ErrNotExist) {
		return nil, errors.New("no owner key yet: minitunnel keygen")
	}
	if err != nil {
		return nil, err
	}
	pass := ""
	if enc {
		fmt.Fprint(os.Stderr, "Passphrase for the owner key: ")
		b, err := term.ReadPassword(int(os.Stdin.Fd()))
		fmt.Fprintln(os.Stderr)
		if err != nil {
			return nil, err
		}
		pass = string(b)
	}
	return keys.Load(p, pass)
}

func provisionCmd(args []string) error {
	if len(args) < 1 || strings.HasPrefix(args[0], "-") {
		return errors.New("usage: minitunnel provision NAME --serial SERIAL [--stun host:port,...]")
	}
	name := args[0]
	fs := flag.NewFlagSet("provision", flag.ExitOnError)
	serial := fs.String("serial", "", "the device's adb serial (USB, or its address in the home LAN)")
	stun := fs.String("stun", "", "STUN servers, comma separated (default: "+strings.Join(provision.DefaultSTUN, ",")+")")
	app := fs.Bool("app", false, "the device has no root and runs the minitunnel app")
	from := fs.String("broker-from", "", "with --app: the pinned device whose broker login to use")
	topic := fs.String("topic", "", "with --app: the device's own MQTT topic")
	fs.BoolVar(&provision.ResetLogin, "reset-login", false, "drop a login that set-login gave the device (take minitv's or --broker-from's again)")
	fs.Parse(args[1:])
	if *serial == "" {
		return errors.New("--serial is needed")
	}
	if *app != (*from != "") || *app != (*topic != "") {
		return errors.New("--app, --broker-from and --topic belong together")
	}
	k, err := owner()
	if err != nil {
		return err
	}
	var list []string
	if *stun != "" {
		list = strings.Split(*stun, ",")
	}
	host, _ := os.Hostname()
	pubKey, comment := k.Public().(ed25519.PublicKey), "owner@"+host
	var d client.Device
	if *app {
		other, lerr := client.LoadDevice(*from)
		if lerr != nil {
			return lerr
		}
		bc := other.Broker
		bc.Topic = *topic
		d, err = provision.App(name, *serial, pubKey, comment, list, bc)
	} else {
		d, err = provision.Provision(name, *serial, pubKey, comment, list)
	}
	if err != nil {
		return err
	}
	pub, _ := keys.Decode(d.Key)
	fmt.Printf("%s provisioned: device key %s pinned, topic %s\n", name, keys.Fingerprint(pub), d.Broker.Topic)
	return nil
}

// callCmd serves minicall, which runs this binary (bundled in its APK) for its babyphone requests:
//
//	call-key --key FILE                  the device's own key (created at the first call); prints its public half
//	call-sign --key FILE --to TOPIC      stdin: the offer (JSON); stdout: the signed request
//	call-verify --to TOPIC --trusted KEY stdin: a signed request; stdout: {"payload","nonce","from"}; exit 1 if refused
func callCmd(cmd string, args []string) error {
	fs := flag.NewFlagSet(cmd, flag.ExitOnError)
	keyFile := fs.String("key", "", "the device's own key file")
	to := fs.String("to", "", "the MQTT topic of the device the request is for")
	trusted := fs.String("trusted", "", "the public key the request must be signed with")
	fs.Parse(args)
	switch cmd {
	case "call-key":
		k, err := callsign.Key(*keyFile)
		if err != nil {
			return err
		}
		fmt.Println(callsign.Line(k))
		return nil
	case "call-sign":
		if *to == "" {
			return errors.New("--to is needed")
		}
		k, err := keys.Load(*keyFile, "")
		if err != nil {
			return err
		}
		payload, err := io.ReadAll(os.Stdin)
		if err != nil {
			return err
		}
		msg, err := callsign.Sign(k, *to, string(payload), time.Now())
		if err != nil {
			return err
		}
		fmt.Println(string(msg))
		return nil
	default:
		pub, err := keys.Decode(*trusted)
		if err != nil || *to == "" {
			return errors.New("--to and --trusted (a public key) are needed")
		}
		msg, err := io.ReadAll(os.Stdin)
		if err != nil {
			return err
		}
		c, err := callsign.Verify(msg, *to, pub, time.Now())
		if err != nil {
			return err
		}
		out, _ := json.Marshal(c)
		fmt.Println(string(out))
		return nil
	}
}

func sha256File(args []string) error {
	if len(args) != 1 {
		return errors.New("usage: minitunnel sha256 FILE")
	}
	data, err := os.ReadFile(args[0])
	if err != nil {
		return err
	}
	fmt.Printf("%x\n", sha256.Sum256(data))
	return nil
}

func list() error {
	dir, err := client.Dir()
	if err != nil {
		return err
	}
	files, _ := filepath.Glob(filepath.Join(dir, "devices", "*.json"))
	for _, f := range files {
		name := strings.TrimSuffix(filepath.Base(f), ".json")
		d, err := client.LoadDevice(name)
		if err != nil {
			fmt.Printf("%s: %v\n", name, err)
			continue
		}
		pub, _ := keys.Decode(d.Key)
		fmt.Printf("%-16s %s  %s\n", name, d.Broker.Topic, keys.Fingerprint(pub))
	}
	return nil
}

// tunnel is an open tunnel with the adb server connected to it.
type tunnel struct {
	*client.Tunnel
}

func connect(ctx context.Context, k ed25519.PrivateKey, d client.Device, relay bool) (*tunnel, error) {
	t, err := openTunnel(ctx, k, d, relay)
	if err != nil {
		return nil, err
	}
	if err := client.ConnectADB(ctx, client.RunADB, d, t.Addr); err != nil {
		t.Close()
		return nil, err
	}
	// The adb transport needs a moment to come up after connect.
	exec.Command("adb", "-s", t.Addr, "wait-for-device").Run()
	return &tunnel{t}, nil
}

// openTunnel opens a tunnel to the device and returns it with no adb set up on it (the caller decides). Opening
// crosses a flaky path: the MQTT broker, then a WebRTC peer connection that gathers addresses via public STUN
// servers. A first attempt can miss on a transient broker or address-gathering hiccup, and the device also needs
// about a second to forget a previous tunnel before it stops refusing a new one as busy. The whole handshake is
// retried for a bounded time so a momentary glitch does not abort the command; a permanent problem (device off or
// offline, this PC's key not on it) is not retried and fails at once.
func openTunnel(ctx context.Context, k ed25519.PrivateKey, d client.Device, relay bool) (*client.Tunnel, error) {
	fmt.Fprintf(os.Stderr, "minitunnel: connecting to %s ...\n", d.Name)
	deadline := time.Now().Add(45 * time.Second)
	for {
		t, err := client.Open(ctx, k, d, relay)
		if err == nil {
			return t, nil
		}
		transient := errors.Is(err, client.ErrBusy) || errors.Is(err, client.ErrBroker) || errors.Is(err, link.ErrGathering)
		if !transient || ctx.Err() != nil || time.Now().After(deadline) {
			return nil, err
		}
		fmt.Fprintf(os.Stderr, "minitunnel: %v; retrying\n", err)
		select {
		case <-ctx.Done():
			return nil, ctx.Err()
		case <-time.After(2 * time.Second):
		}
	}
}

// Close ends the tunnel; the adb server forgets the address, so that no later adb command uses a tunnel that is gone.
func (t *tunnel) Close() {
	exec.Command("adb", "disconnect", t.Addr).Run()
	t.Tunnel.Close()
}

func (t *tunnel) adb(args ...string) (string, error) {
	out, err := exec.Command("adb", append([]string{"-s", t.Addr}, args...)...).CombinedOutput()
	return strings.TrimSpace(strings.ReplaceAll(string(out), "\r", "")), err
}

// selfUpdate replaces minitunnel on the device with binary, through a tunnel. The device's update service (root,
// started by init) checks the checksum, keeps the old binary, swaps, restarts minitunnel and rolls back by itself if
// the new one does not come up; the tunnel ends with the restart, so the result is read through a new one.
func selfUpdate(ctx context.Context, k ed25519.PrivateKey, d client.Device, relay bool, binary string) error {
	data, err := os.ReadFile(binary)
	if err != nil {
		return err
	}
	sum := fmt.Sprintf("%x", sha256.Sum256(data))
	t, err := connect(ctx, k, d, relay)
	if err != nil {
		return err
	}
	old, _ := t.adb("shell", "cut -c1-64 /data/minitunnel/healthy")
	if old == sum {
		t.Close()
		fmt.Println("the device runs this binary already")
		return nil
	}
	if out, err := t.adb("push", binary, "/data/local/tmp/minitunnel.new"); err != nil {
		t.Close()
		return fmt.Errorf("push: %s", out)
	}
	if out, err := t.adb("shell", "echo "+sum+" > /data/local/tmp/minitunnel.new.sha256 && setprop ctl.start minitunnel_upd && echo started"); err != nil || !strings.HasSuffix(out, "started") {
		t.Close()
		return fmt.Errorf("starting the update: %s", out)
	}
	t.Close()
	fmt.Fprintf(os.Stderr, "minitunnel: %s is installing %s and restarting; waiting for it ...\n", d.Name, sum[:12])
	// The update takes a few seconds, a rollback up to 90 s more; then a new tunnel tells what happened.
	deadline := time.Now().Add(150 * time.Second)
	for time.Now().Before(deadline) {
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(20 * time.Second):
		}
		t, err = connect(ctx, k, d, relay)
		if err != nil {
			continue
		}
		running, _ := t.adb("shell", "cut -c1-64 /data/minitunnel/healthy")
		logLines, _ := t.adb("shell", "logcat -d -s minitunnel-update:* | tail -4")
		t.Close()
		fmt.Println(logLines)
		switch running {
		case sum:
			fmt.Printf("updated: %s runs %s\n", d.Name, sum[:12])
			return nil
		case old:
			if strings.Contains(logLines, "rolling back") || strings.Contains(logLines, "refused") || strings.Contains(logLines, "failed") {
				return fmt.Errorf("not updated: %s still runs %s", d.Name, old[:min(12, len(old))])
			}
			// The old binary answers and the update service has said nothing: it did not run at all. Asking again
			// would only cost broker traffic.
			if !strings.Contains(logLines, "installed") {
				return fmt.Errorf("not updated: the device's update service did not start (minitunnel_upd in its init file?)")
			}
		}
	}
	return fmt.Errorf("%s did not come back within %s", d.Name, 150*time.Second)
}

func deviceCmd(name string, args []string) error {
	relay := false
	if len(args) > 0 && args[0] == "--relay" {
		relay, args = true, args[1:]
	}
	if len(args) == 0 {
		return errors.New("what to do: shell, run, install, push, pull, adb or forward (minitunnel help)")
	}
	if args[0] == "set-login" {
		os.Exit(setLoginCmd(name, relay, args[1:], os.Stdin, os.Stdout, os.Stderr))
	}
	d, err := client.LoadDevice(name)
	if err != nil {
		return err
	}
	k, err := owner()
	if err != nil {
		return err
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	if d, err = client.ResolveLogin(ctx, k, d); err != nil {
		return err
	}
	if args[0] == "self-update" {
		if len(args) != 2 {
			return errors.New("usage: minitunnel NAME self-update BINARY (for the device, e.g. build/minitunnel-armv7)")
		}
		return selfUpdate(ctx, k, d, relay, args[1])
	}
	if args[0] == "run" {
		// Runs on the device straight through its minitunnel, not adb, so it still works when adbd is down. No adb
		// is set up on the tunnel, so this never waits on the device's adb transport.
		if len(args) < 2 {
			return errors.New("usage: minitunnel NAME run COMMAND... (runs on the device without adb)")
		}
		t, err := openTunnel(ctx, k, d, relay)
		if err != nil {
			return err
		}
		defer t.Close()
		code, err := t.Run(ctx, strings.Join(args[1:], " "), os.Stdout)
		if err != nil {
			return err
		}
		if code != 0 {
			return fmt.Errorf("the command exited %d", code)
		}
		return nil
	}
	t, err := connect(ctx, k, d, relay)
	if err != nil {
		return err
	}
	defer t.Close()
	var adbArgs []string
	switch args[0] {
	case "shell":
		adbArgs = append([]string{"shell"}, args[1:]...)
	case "install":
		adbArgs = append([]string{"install", "-r"}, args[1:]...)
	case "push", "pull":
		adbArgs = args
	case "adb":
		adbArgs = args[1:]
	case "forward":
		fmt.Printf("adb -s %s ...   (Ctrl-C ends the tunnel)\n", t.Addr)
		select {
		case <-ctx.Done():
		case <-t.Done():
			return errors.New("the device ended the tunnel")
		}
		return nil
	default:
		return fmt.Errorf("unknown command %q (minitunnel help)", args[0])
	}
	cmd := exec.CommandContext(ctx, "adb", append([]string{"-s", t.Addr}, adbArgs...)...)
	cmd.Stdin, cmd.Stdout, cmd.Stderr = os.Stdin, os.Stdout, os.Stderr
	start := time.Now()
	err = cmd.Run()
	if errors.Is(ctx.Err(), context.Canceled) {
		return nil
	}
	if err != nil {
		return fmt.Errorf("adb %s: %w (after %s)", args[0], err, time.Since(start).Round(time.Second))
	}
	return nil
}
