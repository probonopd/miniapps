// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package device_test

// The whole path on this machine: device service and PC client through a real MQTT broker (minicall's test broker,
// started here) to a fake adbd. Skipped when python3 or the broker script is not there.

import (
	"bufio"
	"context"
	"crypto/ed25519"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"syscall"
	"testing"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/broker"
	"github.com/probonopd/miniapps/minitunnel/internal/client"
	"github.com/probonopd/miniapps/minitunnel/internal/device"
	"github.com/probonopd/miniapps/minitunnel/internal/keys"
)

const brokerScript = "../../../minicall/tests/minibroker.py"

func startBroker(t *testing.T) broker.Config {
	t.Helper()
	if _, err := os.Stat(brokerScript); err != nil {
		t.Skip("no test broker")
	}
	cmd := exec.Command("python3", brokerScript, "300")
	if err := cmd.Start(); err != nil {
		t.Skip("python3: ", err)
	}
	t.Cleanup(func() { cmd.Process.Kill(); cmd.Wait() })
	for i := 0; i < 50; i++ {
		if c, err := net.Dial("tcp", "127.0.0.1:1883"); err == nil {
			c.Close()
			return broker.Config{Host: "127.0.0.1", Port: 1883, Topic: "test/tv-" + fmt.Sprint(time.Now().UnixNano()), TLS: false}
		}
		time.Sleep(100 * time.Millisecond)
	}
	t.Fatal("test broker did not start")
	return broker.Config{}
}

// fakeADB echoes every line it gets back in upper case, like a tiny adbd.
func fakeADB(t *testing.T) {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { ln.Close() })
	device.ADBAddress = ln.Addr().String()
	// Not the real gateway's address: a device's service may be running on the machine of the test.
	device.GatewayAddress = fmt.Sprintf("@minitunnel-mqtt-test-%d", os.Getpid())
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go func() {
				defer c.Close()
				r := bufio.NewReader(c)
				for {
					line, err := r.ReadString('\n')
					if err != nil {
						return
					}
					io.WriteString(c, strings.ToUpper(line))
				}
			}()
		}
	}()
}

type setup struct {
	dir    string
	owner  ed25519.PrivateKey
	dev    client.Device
	cancel context.CancelFunc
}

func start(t *testing.T) *setup {
	t.Helper()
	bc := startBroker(t)
	fakeADB(t)
	device.Recheck = 200 * time.Millisecond
	client.ReplyLimit = 5 * time.Second
	dir := t.TempDir()
	os.Chmod(dir, 0o700)
	cfg, _ := json.Marshal(device.Config{Broker: bc})
	os.WriteFile(filepath.Join(dir, device.ConfigFile), cfg, 0o600)
	owner, _ := keys.Generate()
	os.WriteFile(filepath.Join(dir, device.AuthorizedFile),
		[]byte("ed25519 "+keys.Encode(owner.Public().(ed25519.PublicKey))+" test\n"), 0o600)
	s, err := device.New(dir, io.Discard)
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	go s.Run(ctx)
	t.Cleanup(cancel)
	// Let the service subscribe before the first request.
	time.Sleep(time.Second)
	return &setup{dir: dir, owner: owner, cancel: cancel,
		dev: client.Device{Name: "test", Broker: bc, Key: keys.Encode(s.PublicKey())}}
}

func roundTrip(t *testing.T, addr string) {
	t.Helper()
	c, err := net.Dial("tcp", addr)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	c.SetDeadline(time.Now().Add(10 * time.Second))
	io.WriteString(c, "hello adb\n")
	got, err := bufio.NewReader(c).ReadString('\n')
	if err != nil || got != "HELLO ADB\n" {
		t.Fatalf("got %q, %v", got, err)
	}
}

func TestEndToEnd(t *testing.T) {
	s := start(t)
	ctx := context.Background()

	t.Run("the owner gets through to adb", func(t *testing.T) {
		tun, err := client.Open(ctx, s.owner, s.dev, false)
		if err != nil {
			t.Fatal(err)
		}
		roundTrip(t, tun.Addr)
		roundTrip(t, tun.Addr)

		t.Run("a second tunnel at the same time is refused", func(t *testing.T) {
			_, err := client.Open(ctx, s.owner, s.dev, false)
			if err == nil || !strings.Contains(err.Error(), "another tunnel") {
				t.Fatalf("got %v", err)
			}
		})
		tun.Close()
		// The device notices the end and is free again.
		time.Sleep(2 * time.Second)
	})

	t.Run("a stranger gets no answer at all", func(t *testing.T) {
		stranger, _ := keys.Generate()
		_, err := client.Open(ctx, stranger, s.dev, false)
		if err == nil || !strings.Contains(err.Error(), "did not answer") {
			t.Fatalf("got %v", err)
		}
	})

	t.Run("a device answering with another key is not believed", func(t *testing.T) {
		other, _ := keys.Generate()
		d := s.dev
		d.Key = keys.Encode(other.Public().(ed25519.PublicKey))
		// The request is addressed to the other key, so the real device ignores it; no answer is accepted.
		_, err := client.Open(ctx, s.owner, d, false)
		if err == nil {
			t.Fatal("connected to a device whose key was not pinned")
		}
	})

	t.Run("the off switch", func(t *testing.T) {
		off := filepath.Join(s.dir, device.DisabledFile)
		os.WriteFile(off, nil, 0o600)
		_, err := client.Open(ctx, s.owner, s.dev, false)
		os.Remove(off)
		if err == nil || !strings.Contains(err.Error(), "did not answer") {
			t.Fatalf("got %v", err)
		}
	})

	t.Run("removing the key closes a running tunnel", func(t *testing.T) {
		tun, err := client.Open(ctx, s.owner, s.dev, false)
		if err != nil {
			t.Fatal(err)
		}
		defer tun.Close()
		roundTrip(t, tun.Addr)
		ak := filepath.Join(s.dir, device.AuthorizedFile)
		saved, _ := os.ReadFile(ak)
		os.WriteFile(ak, []byte("# nobody\n"), 0o600)
		defer os.WriteFile(ak, saved, 0o600)
		select {
		case <-tun.Done():
		case <-time.After(15 * time.Second):
			t.Fatal("the tunnel stayed open after the key was removed")
		}
	})

	t.Run("an idle tunnel is closed", func(t *testing.T) {
		time.Sleep(2 * time.Second)
		old := device.IdleLimit
		device.IdleLimit = time.Second
		defer func() { device.IdleLimit = old }()
		tun, err := client.Open(ctx, s.owner, s.dev, false)
		if err != nil {
			t.Fatal(err)
		}
		defer tun.Close()
		select {
		case <-tun.Done():
		case <-time.After(15 * time.Second):
			t.Fatal("the idle tunnel stayed open")
		}
	})
}

// TestHelperPC is not a test of its own: it is the PC side of TestAKilledPCFreesTheDevice, run as a separate process
// so that it can be killed without closing anything.
func TestHelperPC(t *testing.T) {
	spec := os.Getenv("MINITUNNEL_HELPER_PC")
	if spec == "" {
		t.Skip("only as a helper process")
	}
	var h struct {
		Dev   client.Device
		Owner []byte
	}
	json.Unmarshal([]byte(spec), &h)
	tun, err := client.Open(context.Background(), ed25519.NewKeyFromSeed(h.Owner), h.Dev, false)
	if err != nil {
		fmt.Println("ERROR", err)
		os.Exit(1)
	}
	roundTrip(t, tun.Addr)
	fmt.Println("OPEN")
	select {}
}

func TestAKilledPCFreesTheDevice(t *testing.T) {
	s := start(t)
	spec, _ := json.Marshal(struct {
		Dev   client.Device
		Owner []byte
	}{s.dev, s.owner.Seed()})
	cmd := exec.Command(os.Args[0], "-test.run=^TestHelperPC$")
	cmd.Env = append(os.Environ(), "MINITUNNEL_HELPER_PC="+string(spec))
	out, _ := cmd.StdoutPipe()
	if err := cmd.Start(); err != nil {
		t.Fatal(err)
	}
	r := bufio.NewReader(out)
	for {
		line, err := r.ReadString('\n')
		if err != nil {
			t.Fatal("helper ended without opening a tunnel")
		}
		if strings.HasPrefix(line, "ERROR") {
			t.Fatal(line)
		}
		if strings.HasPrefix(line, "OPEN") {
			break
		}
	}
	// While the helper holds it, the device is busy.
	if _, err := client.Open(context.Background(), s.owner, s.dev, false); err == nil || !strings.Contains(err.Error(), "another tunnel") {
		t.Fatalf("expected busy, got %v", err)
	}
	// The PC dies without a word.
	cmd.Process.Signal(syscall.SIGKILL)
	cmd.Wait()
	killed := time.Now()
	for {
		tun, err := client.Open(context.Background(), s.owner, s.dev, false)
		if err == nil {
			roundTrip(t, tun.Addr)
			tun.Close()
			t.Logf("free again %s after the PC was killed", time.Since(killed).Round(time.Second))
			return
		}
		if !strings.Contains(err.Error(), "another tunnel") {
			t.Fatal(err)
		}
		if time.Since(killed) > 60*time.Second {
			t.Fatal("still busy a minute after the PC was killed")
		}
		time.Sleep(3 * time.Second)
	}
}

// deadLink carries one connection to addr and can be cut without a goodbye, like the connection of a device that
// lost power: the broker still holds it, and nothing new comes through.
func deadLink(t *testing.T, addr string) (port int, cut func()) {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	conns := make(chan net.Conn, 2)
	go func() {
		in, err := ln.Accept()
		ln.Close()
		if err != nil {
			return
		}
		out, err := net.Dial("tcp", addr)
		if err != nil {
			in.Close()
			return
		}
		conns <- in
		conns <- out
		go io.Copy(out, in)
		io.Copy(in, out)
	}()
	return ln.Addr().(*net.TCPAddr).Port, func() {
		ln.Close()
		for i := 0; i < 2; i++ {
			select {
			case c := <-conns:
				c.Close()
			case <-time.After(5 * time.Second):
				t.Fatal("the first service never connected")
			}
		}
	}
}

func TestStatusStaysOnlineAfterAReboot(t *testing.T) {
	bc := startBroker(t)
	fakeADB(t)
	status := bc.Topic + "/status"
	dir := t.TempDir()
	os.Chmod(dir, 0o700)
	will, _ := json.Marshal(broker.Will{Topic: status, Payload: "offline", Retain: true})
	os.WriteFile(filepath.Join(dir, device.WillFile), will, 0o600)
	serve := func(bc broker.Config) {
		cfg, _ := json.Marshal(device.Config{Broker: bc})
		os.WriteFile(filepath.Join(dir, device.ConfigFile), cfg, 0o600)
		s, err := device.New(dir, io.Discard)
		if err != nil {
			t.Fatal(err)
		}
		ctx, cancel := context.WithCancel(context.Background())
		go s.Run(ctx)
		t.Cleanup(cancel)
		time.Sleep(time.Second)
	}

	// Before the reboot: the broker does not learn that this connection is gone until its keep-alive runs out.
	old := bc
	var cut func()
	old.Port, cut = deadLink(t, fmt.Sprintf("%s:%d", bc.Host, bc.Port))
	serve(old)

	// After the reboot: the same device connects again and its app reports the device online.
	device.GatewayAddress = fmt.Sprintf("@minitunnel-mqtt-test-%d-rebooted", os.Getpid())
	serve(bc)
	app, err := broker.Connect(bc, "test-app", nil)
	if err != nil {
		t.Fatal(err)
	}
	defer app.Close()
	if err := app.PublishRetained(status, []byte("online"), true); err != nil {
		t.Fatal(err)
	}

	// The keep-alive of the old connection runs out.
	cut()
	time.Sleep(time.Second)

	got := make(chan string, 4)
	if err := app.SubscribeAll(status, func(_ string, payload []byte, _ bool) { got <- string(payload) }); err != nil {
		t.Fatal(err)
	}
	select {
	case s := <-got:
		if s != "online" {
			t.Fatalf("status is %q: the will of the connection from before the reboot replaced it", s)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("no retained status")
	}
}
