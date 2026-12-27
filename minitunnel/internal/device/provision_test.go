// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package device

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"

	"github.com/probonopd/miniapps/minitunnel/internal/broker"
)

// A PC that did not change the device's login provisions the app again, with the login from before the change.
func TestProvisioningAgainKeepsALoginThatSetLoginGave(t *testing.T) {
	changed := broker.Config{Host: "new.example", Port: 8884, User: "new", Password: "new-pw", Topic: "tv/before", TLS: true}
	proposed := broker.Config{Host: "old.example", Port: 8883, User: "old", Password: "old-pw", Topic: "tv/now"}
	for _, c := range []struct {
		name            string
		have            *Config
		reset           bool
		wantUser, topic string
		wantID          string
	}{
		{"a changed login stays", &Config{Broker: changed, LoginID: "aa"}, false, "new", "tv/now", "aa"},
		{"unless it is reset", &Config{Broker: changed, LoginID: "aa"}, true, "old", "tv/now", ""},
		{"a login that was never changed is replaced", &Config{Broker: changed}, false, "old", "tv/now", ""},
		{"the first configuration is taken", nil, false, "old", "tv/now", ""},
	} {
		t.Run(c.name, func(t *testing.T) {
			dir := t.TempDir()
			if c.have != nil {
				data, _ := json.Marshal(c.have)
				os.WriteFile(filepath.Join(dir, ConfigFile), data, 0o600)
			}
			data, _ := json.Marshal(Proposal{Config: Config{Broker: proposed, STUN: []string{"stun.example:3478"}},
				Nonce: "n1", ResetLogin: c.reset})
			os.WriteFile(filepath.Join(dir, ProvisionFile), data, 0o600)
			TakeProvisioned(dir, t.Logf)
			var got Config
			data, _ = os.ReadFile(filepath.Join(dir, ConfigFile))
			if err := json.Unmarshal(data, &got); err != nil {
				t.Fatal(err)
			}
			if got.Broker.User != c.wantUser || got.Broker.Topic != c.topic || got.LoginID != c.wantID ||
				len(got.STUN) != 1 {
				t.Errorf("configuration %+v", got)
			}
			if c.wantUser == "new" && (got.Broker.Password != "new-pw" || got.Broker.Host != "new.example" || !got.Broker.TLS) {
				t.Errorf("the kept login is not whole: %+v", got.Broker)
			}
			done, _ := os.ReadFile(filepath.Join(dir, ProvisionDoneFile))
			if string(done) != "n1 "+c.wantID+"\n" {
				t.Errorf("answer %q", done)
			}
			if _, err := os.Stat(filepath.Join(dir, ProvisionFile)); !os.IsNotExist(err) {
				t.Error("the proposal is left behind")
			}
			// Nothing to take: nothing changes.
			TakeProvisioned(dir, t.Logf)
			again, _ := os.ReadFile(filepath.Join(dir, ConfigFile))
			if string(again) != string(data) {
				t.Error("a second start changed the configuration")
			}
		})
	}
}

// A proposal that is damaged (the app was killed while it wrote it) or cannot be a configuration: the device must
// run on with the configuration it has, and not find the same proposal again at every start.
func TestABadProposalIsDroppedAndTheConfigurationStays(t *testing.T) {
	good := Proposal{Config: Config{Broker: broker.Config{Host: "h.example", Port: 8883, User: "u", Topic: "tv/x"}}, Nonce: "n1"}
	bad := func(change func(*Proposal)) []byte {
		p := good
		change(&p)
		data, _ := json.Marshal(p)
		return data
	}
	whole, _ := json.Marshal(good)
	for name, proposal := range map[string][]byte{
		"cut short":    whole[:len(whole)/2],
		"empty":        nil,
		"no broker":    bad(func(p *Proposal) { p.Broker.Host = "" }),
		"no port":      bad(func(p *Proposal) { p.Broker.Port = 0 }),
		"no topic":     bad(func(p *Proposal) { p.Broker.Topic = "" }),
		"a wild topic": bad(func(p *Proposal) { p.Broker.Topic = "tv/#" }),
		"no nonce":     bad(func(p *Proposal) { p.Nonce = "" }),
	} {
		t.Run(name, func(t *testing.T) {
			dir := t.TempDir()
			have := []byte(`{"broker":{"host":"kept.example","port":1883,"user":"kept","topic":"tv/kept"}}`)
			os.WriteFile(filepath.Join(dir, ConfigFile), have, 0o600)
			os.WriteFile(filepath.Join(dir, ProvisionFile), proposal, 0o600)
			logged := 0
			TakeProvisioned(dir, func(string, ...any) { logged++ })
			if got, _ := os.ReadFile(filepath.Join(dir, ConfigFile)); string(got) != string(have) {
				t.Errorf("the configuration was changed to %s", got)
			}
			if _, err := os.Stat(filepath.Join(dir, ProvisionFile)); !os.IsNotExist(err) {
				t.Error("the proposal is still there")
			}
			if _, err := os.Stat(filepath.Join(dir, ProvisionDoneFile)); !os.IsNotExist(err) {
				t.Error("the PC is told that the proposal was taken")
			}
			if logged == 0 {
				t.Error("nothing was logged")
			}
		})
	}
}

// unsynced makes dir one whose files can be replaced but which cannot be flushed (opening it fails).
func unsynced(t *testing.T, dir string) {
	t.Helper()
	if os.Getuid() == 0 {
		t.Skip("root reads a directory whatever its mode")
	}
	os.Chmod(dir, 0o300)
	t.Cleanup(func() { os.Chmod(dir, 0o700) })
}

// Files that were replaced but could not be flushed are in place: the service starts with them.
func TestWhatCouldNotBeFlushedIsStillInPlace(t *testing.T) {
	dir := t.TempDir()
	data, _ := json.Marshal(Proposal{Config: Config{Broker: broker.Config{Host: "h.example", Port: 8883, User: "u", Topic: "tv/x"}},
		Nonce: "n1"})
	os.WriteFile(filepath.Join(dir, ProvisionFile), data, 0o600)
	unsynced(t, dir)
	TakeProvisioned(dir, t.Logf)
	if _, err := LoadOrCreateKey(dir); err != nil {
		t.Errorf("the device key: %v", err)
	}
	os.Chmod(dir, 0o700)
	var got Config
	cfg, _ := os.ReadFile(filepath.Join(dir, ConfigFile))
	if json.Unmarshal(cfg, &got) != nil || got.Broker.User != "u" {
		t.Errorf("configuration %q", cfg)
	}
	if done, _ := os.ReadFile(filepath.Join(dir, ProvisionDoneFile)); string(done) != "n1 \n" {
		t.Errorf("answer %q", done)
	}
	for _, f := range []string{ProvisionFile, PublicFile} {
		_, err := os.Stat(filepath.Join(dir, f))
		if (err == nil) != (f == PublicFile) {
			t.Errorf("%s: %v", f, err)
		}
	}
}
