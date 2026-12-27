// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package device

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"

	"github.com/probonopd/miniapps/minitunnel/internal/atomicfile"
	"github.com/probonopd/miniapps/minitunnel/internal/broker"
)

const (
	// ProvisionFile is the configuration as "provision --app" proposes it. The app gives its configuration to
	// nobody, so the PC cannot know whether the device's login was changed with set-login in the meantime, maybe
	// from another PC: the device decides, here, what of the proposal it takes.
	ProvisionFile = "provision.json"
	// ProvisionDoneFile tells the PC what became of its proposal: its nonce and the id of the login change whose
	// login the device has (empty: the login is the proposal's). Nothing secret.
	ProvisionDoneFile = "provision.done"
)

// Proposal is the content of ProvisionFile.
type Proposal struct {
	Config
	// Names this proposal in ProvisionDoneFile, so that the answer to an earlier one is not taken for this one's.
	Nonce string `json:"nonce"`
	// ResetLogin: the proposal's login replaces also one that set-login gave the device.
	ResetLogin bool `json:"reset_login,omitempty"`
}

// KeepLogin is fresh (the topic and what else provisioning found) with the login of kept.
func KeepLogin(fresh, kept broker.Config) broker.Config {
	fresh.Host, fresh.Port, fresh.TLS, fresh.User, fresh.Password, fresh.CAFile = kept.Host, kept.Port, kept.TLS,
		kept.User, kept.Password, kept.CAFile
	return fresh
}

// check refuses a proposal that cannot be a configuration.
func (p Proposal) check() error {
	b := p.Broker
	switch {
	case p.Nonce == "":
		return errors.New("no nonce")
	case b.Host == "" || strings.ContainsAny(b.Host, " \t\r\n/"):
		return errors.New("the broker must be a host name or an address")
	case b.Port < 1 || b.Port > 65535:
		return fmt.Errorf("broker port %d: 1 to 65535", b.Port)
	case b.Topic == "" || strings.ContainsAny(b.Topic, "+#"):
		return fmt.Errorf("topic %q: needed, and without wildcards", b.Topic)
	}
	return nil
}

// TakeProvisioned makes the proposal in dir, if there is one, the configuration. A login that set-login gave the
// device stays unless the proposal says otherwise: the PC that provisions has, at best, the login from before
// that change, which may no longer exist at the broker, and the device would be cut off by taking it.
//
// Nothing here stops the service: a proposal that is damaged (the app was killed while it wrote it) or cannot be a
// configuration is logged and dropped, and the configuration stays as it is. The device then runs on as before,
// and the PC, which finds no answer to its proposal, says so.
func TakeProvisioned(dir string, logf func(format string, args ...any)) {
	p := filepath.Join(dir, ProvisionFile)
	data, err := os.ReadFile(p)
	if os.IsNotExist(err) {
		return
	}
	drop := func(why error) {
		logf("%s: %v; dropped, the configuration stays as it is", ProvisionFile, why)
		if err := os.Remove(p); err != nil && !os.IsNotExist(err) {
			logf("%s: %v", ProvisionFile, err)
		}
	}
	if err != nil {
		drop(err)
		return
	}
	var prop Proposal
	if err := json.Unmarshal(data, &prop); err != nil {
		drop(err)
		return
	}
	if err := prop.check(); err != nil {
		drop(err)
		return
	}
	cfg := prop.Config
	cfg.LoginID = ""
	old, err := os.ReadFile(filepath.Join(dir, ConfigFile))
	if err != nil && !os.IsNotExist(err) {
		drop(err)
		return
	}
	if err == nil && !prop.ResetLogin {
		var have Config
		// A configuration that cannot be read holds no login that could be kept.
		if json.Unmarshal(old, &have) == nil && have.LoginID != "" {
			cfg.Broker, cfg.LoginID = KeepLogin(cfg.Broker, have.Broker), have.LoginID
		}
	}
	out, err := json.MarshalIndent(cfg, "", "  ")
	if err != nil {
		drop(err)
		return
	}
	if err := atomicfile.Write(filepath.Join(dir, ConfigFile), append(out, '\n'), 0o600); !inPlace(err) {
		drop(err)
		return
	}
	done := prop.Nonce + " " + cfg.LoginID + "\n"
	if err := atomicfile.Write(filepath.Join(dir, ProvisionDoneFile), []byte(done), 0o600); !inPlace(err) {
		logf("%s: %v", ProvisionDoneFile, err)
	}
	// Last: a stop before this point takes the proposal again at the next start, with the same result.
	if err := os.Remove(p); err != nil {
		logf("%s: %v", ProvisionFile, err)
	}
}
