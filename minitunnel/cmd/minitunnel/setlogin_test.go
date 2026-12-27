// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package main

// set-login as its caller sees it (LOGIN-CONTRACT.md): what goes in on stdin, the lines on stdout, the exit code.

import (
	"bytes"
	"context"
	"crypto/ed25519"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/broker"
	"github.com/probonopd/miniapps/minitunnel/internal/brokertest"
	"github.com/probonopd/miniapps/minitunnel/internal/client"
	"github.com/probonopd/miniapps/minitunnel/internal/device"
	"github.com/probonopd/miniapps/minitunnel/internal/keys"
)

const testTopic = "tv/cli"

// home gives the test its own configuration directory, with an owner key (passphrase "owner-secret") and the
// device "tv" pinned; this computer's real ones are never read.
func home(t *testing.T, b *brokertest.Broker, devKey ed25519.PublicKey) ed25519.PrivateKey {
	t.Helper()
	t.Setenv("XDG_CONFIG_HOME", t.TempDir())
	t.Setenv("HOME", t.TempDir())
	p, err := ownerPath()
	if err != nil {
		t.Fatal(err)
	}
	os.MkdirAll(filepath.Dir(p), 0o700)
	owner, _ := keys.Generate()
	if err := keys.Save(p, owner, "owner-secret"); err != nil {
		t.Fatal(err)
	}
	d := client.Device{Broker: broker.Config{Host: b.Host, Port: b.Port, User: "old", Password: "old-password", Topic: testTopic},
		Key: keys.Encode(devKey)}
	if err := client.SaveDevice("tv", d); err != nil {
		t.Fatal(err)
	}
	return owner
}

func run(args []string, stdin string) (code int, lines []string, problem string) {
	var out, errOut bytes.Buffer
	code = setLoginCmd("tv", false, args, strings.NewReader(stdin), &out, &errOut)
	return code, strings.Split(strings.TrimSuffix(out.String(), "\n"), "\n"), errOut.String()
}

func TestSetLoginRefusesBadInput(t *testing.T) {
	b := brokertest.Start(t)
	other, _ := keys.Generate()
	home(t, b, other.Public().(ed25519.PublicKey))
	good := `{"server":"127.0.0.1","port":8883,"tls":true,"user":"u","password":"new-secret","passphrase":"owner-secret"}`
	cases := map[string]struct {
		args  []string
		stdin string
	}{
		"not JSON":             {nil, "server=x"},
		"a key left out":       {nil, `{"server":"127.0.0.1","port":8883,"user":"u","password":"p","passphrase":""}`},
		"an unknown key":       {nil, strings.Replace(good, `"tls"`, `"tsl"`, 1)},
		"no server":            {nil, strings.Replace(good, `127.0.0.1`, ``, 1)},
		"a port that is none":  {nil, strings.Replace(good, `8883`, `0`, 1)},
		"an unknown option":    {[]string{"--force"}, good},
		"the wrong passphrase": {nil, strings.Replace(good, `owner-secret`, `guess`, 1)},
	}
	for name, c := range cases {
		code, lines, problem := run(c.args, c.stdin)
		if code != exitUsage || strings.Join(lines, "") != "" || !strings.HasPrefix(problem, "minitunnel: ") ||
			strings.Count(problem, "\n") != 1 {
			t.Errorf("%s: exit %d, stdout %q, stderr %q", name, code, lines, problem)
		}
		if strings.Contains(problem, "new-secret") || strings.Contains(problem, "owner-secret") {
			t.Errorf("%s: a secret in the output: %q", name, problem)
		}
	}
	if code := setLoginCmd("tv", true, nil, strings.NewReader(good), io.Discard, io.Discard); code != exitUsage {
		t.Errorf("--relay: exit %d", code)
	}
	if code := setLoginCmd("nosuch", false, nil, strings.NewReader(good), io.Discard, io.Discard); code != exitUsage {
		t.Errorf("an unknown device: exit %d", code)
	}
}

func TestEventWriterKeepsSecretsAndLinesClean(t *testing.T) {
	var out bytes.Buffer
	w := &eventWriter{out: &out, secrets: []string{"hunter2", ""}}
	w.step("probe", "fail", "login hunter2 refused\n\tby the broker")
	w.result("unchanged", "tab\there")
	want := "step\tprobe\tfail\tlogin *** refused by the broker\nresult\tunchanged\ttab here\n"
	if out.String() != want {
		t.Errorf("got %q, want %q", out.String(), want)
	}
}

// The whole command against a device on this machine: a rehearsal, then the change.
func TestSetLoginCommand(t *testing.T) {
	b := brokertest.Start(t)
	b.SetLogin("old", brokertest.Login{Password: "old-password", Allow: []string{testTopic}})
	b.SetLogin("new", brokertest.Login{Password: "new-secret", Allow: []string{testTopic}})
	dir := t.TempDir()
	os.Chmod(dir, 0o700)
	devKey, err := device.LoadOrCreateKey(dir)
	if err != nil {
		t.Fatal(err)
	}
	owner := home(t, b, devKey.Public().(ed25519.PublicKey))
	cfg, _ := json.Marshal(device.Config{Broker: broker.Config{Host: b.Host, Port: b.Port, User: "old",
		Password: "old-password", Topic: testTopic}})
	os.WriteFile(filepath.Join(dir, device.ConfigFile), cfg, 0o600)
	os.WriteFile(filepath.Join(dir, device.AuthorizedFile),
		[]byte("ed25519 "+keys.Encode(owner.Public().(ed25519.PublicKey))+" test\n"), 0o600)
	device.GatewayAddress = fmt.Sprintf("@minitunnel-mqtt-cli-test-%d", os.Getpid())
	client.ReplyLimit = 5 * time.Second
	s, err := device.New(dir, io.Discard)
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() {
		s.Run(ctx)
		close(done)
	}()
	defer func() {
		cancel()
		<-done
	}()
	for end := time.Now().Add(10 * time.Second); !b.Subscribed("old", testTopic+"/tunnel/req"); time.Sleep(20 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatal("the device did not come up")
		}
	}
	stdin := fmt.Sprintf(`{"server":"%s","port":%d,"tls":false,"user":"new","password":"new-secret",`+
		`"passphrase":"owner-secret","callapp":false}`, b.Host, b.Port)
	steps := func(lines []string) string {
		var ids []string
		for _, l := range lines[:len(lines)-1] {
			f := strings.Split(l, "\t")
			if len(f) != 4 || f[0] != "step" {
				t.Fatalf("not a step line: %q", l)
			}
			if f[2] != "run" {
				ids = append(ids, f[1]+"="+f[2])
			}
		}
		return strings.Join(ids, " ")
	}
	check := func(what string, code int, lines []string, wantSteps, wantUser string) {
		t.Helper()
		for _, l := range lines {
			if strings.Contains(l, "new-secret") || strings.Contains(l, "owner-secret") || strings.Contains(l, "old-password") {
				t.Errorf("%s: a secret in the output: %q", what, l)
			}
		}
		if code != exitDone || !strings.HasPrefix(lines[len(lines)-1], "result\tok\t") {
			t.Fatalf("%s: exit %d, output:\n%s", what, code, strings.Join(lines, "\n"))
		}
		if got := steps(lines); got != wantSteps {
			t.Errorf("%s: steps %q, want %q", what, got, wantSteps)
		}
		d, err := client.LoadDevice("tv")
		if err != nil {
			t.Fatal(err)
		}
		if d.Broker.User != wantUser {
			t.Errorf("%s: this computer's file has the login %q, want %q", what, d.Broker.User, wantUser)
		}
		var onDevice device.Config
		data, _ := os.ReadFile(filepath.Join(dir, device.ConfigFile))
		if err := json.Unmarshal(data, &onDevice); err != nil || onDevice.Broker.User != wantUser {
			t.Errorf("%s: the device has the login %q (%v), want %q", what, onDevice.Broker.User, err, wantUser)
		}
	}
	// No app on this device reports its state, so that step is skipped.
	code, lines, _ := run([]string{"--test-only"}, stdin)
	check("test only", code, lines, "local=ok connect=ok store=ok probe=ok trial=ok confirm=ok live=skip commit=skip record=skip callapp=skip", "old")
	code, lines, _ = run(nil, stdin)
	check("change", code, lines, "local=ok connect=ok store=ok probe=ok trial=ok confirm=ok live=skip commit=ok record=ok callapp=skip", "new")
}
