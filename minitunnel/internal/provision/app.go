// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package provision

import (
	"crypto/ed25519"
	"encoding/json"
	"errors"
	"fmt"
	"strings"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/broker"
	"github.com/probonopd/miniapps/minitunnel/internal/client"
	"github.com/probonopd/miniapps/minitunnel/internal/device"
	"github.com/probonopd/miniapps/minitunnel/internal/keys"
	"github.com/probonopd/miniapps/minitunnel/internal/signal"
)

// The minitunnel app's content provider. Only holders of WRITE_SECURE_SETTINGS may use it, which adb's shell user is
// and an ordinary app is not.
const appURI = "content://org.minitunnel/"

// put sends data through stdin, so that the broker password never appears in a command line.
func (a adb) put(file string, data []byte) error {
	out, err := a.run(data, "shell", "content write --uri "+appURI+file)
	if err != nil {
		return err
	}
	// "content" reports a failure as text and still exits with 0.
	if s := strings.TrimSpace(string(out)); s != "" {
		return fmt.Errorf("%s: %s", file, s)
	}
	return nil
}

func (a adb) get(file string) (string, error) {
	out, err := a.run(nil, "shell", "content read --uri "+appURI+file)
	return strings.TrimSpace(strings.ReplaceAll(string(out), "\r", "")), err
}

// App sets up a device without root that runs the minitunnel app, and pins it as name. There is no minitv to take
// the broker settings from, so the caller gives them.
func App(name, serial string, owner ed25519.PublicKey, comment string, stun []string, bc broker.Config) (client.Device, error) {
	var d client.Device
	if err := CheckLocal(serial); err != nil {
		return d, err
	}
	if bc.CAFile != "" {
		return d, errors.New("a broker with its own CA file is not supported by the app")
	}
	if strings.ContainsAny(bc.Topic, "+#") {
		return d, fmt.Errorf("topic %q: no wildcards", bc.Topic)
	}
	if len(stun) == 0 {
		stun = DefaultSTUN
	}
	loginID := ""
	if !ResetLogin {
		// The app gives its configuration to nobody. What this PC noted when set-login changed the device's login is
		// the only copy this PC can have, and its file for the device must go on holding it.
		have, known, err := client.KnownDevice(name)
		if err != nil {
			return d, err
		}
		if known && have.LoginID != "" {
			bc, loginID = device.KeepLogin(bc, have.Broker), have.LoginID
		}
	}
	// A proposal: the device keeps a login that set-login gave it, also one this PC knows nothing of (the change
	// was made from another PC), unless it is told to reset it (device.TakeProvisioned).
	nonce := signal.NewID()
	cfg, err := json.MarshalIndent(device.Proposal{Config: device.Config{Broker: bc, STUN: stun, LoginID: loginID},
		Nonce: nonce, ResetLogin: ResetLogin}, "", "  ")
	if err != nil {
		return d, err
	}
	a := adb{serial: serial}
	text, err := a.get(device.AuthorizedFile)
	if err != nil {
		return d, fmt.Errorf("%w (is the minitunnel app installed?)", err)
	}
	if text, err = addKey(text, owner, comment); err != nil {
		return d, fmt.Errorf("%s: %w", serial, err)
	}
	if err := a.put(device.AuthorizedFile, []byte(text)); err != nil {
		return d, err
	}
	if err := a.put(device.ProvisionFile, append(cfg, '\n')); err != nil {
		return d, fmt.Errorf("%w (a minitunnel app from before the login change? update it first)", err)
	}
	if _, err := a.run(nil, "shell", "am start-foreground-service -n org.minitunnel/.TunnelService -a restart"); err != nil {
		return d, err
	}
	// The service's answer to this proposal (not the one to an earlier proposal, which is there until the service
	// has started again), and its key.
	var pub, done string
	for i := 0; i < 20; i++ {
		time.Sleep(time.Second)
		if done, err = a.get(device.ProvisionDoneFile); err != nil || strings.Fields(done + " -")[0] != nonce {
			continue
		}
		if pub, err = a.get(device.PublicFile); err == nil && pub != "" {
			break
		}
	}
	if _, err := keys.Decode(pub); err != nil {
		return d, fmt.Errorf("%s: the service did not start with the new configuration (no %s): see logcat -s minitunnel",
			serial, device.PublicFile)
	}
	if err := checkTaken(name, done, nonce, loginID); err != nil {
		return d, err
	}
	d = client.Device{Name: name, Broker: bc, Key: pub, STUN: stun, LoginID: loginID}
	return d, client.SaveDevice(name, d)
}

// checkTaken reads the device's answer to a proposal (device.ProvisionDoneFile): the device must have taken this
// proposal, and its login must be the one this PC is about to note for it (the login of change wantID; empty: the
// proposal's). A device that kept a login this PC does not have cannot be reached from here, and a file that says
// otherwise would only hide that.
func checkTaken(name, done, nonce, wantID string) error {
	gotNonce, gotID, _ := strings.Cut(strings.TrimSpace(done), " ")
	if gotNonce != nonce {
		return fmt.Errorf("%s: the service did not take the new configuration: see logcat -s minitunnel", name)
	}
	if gotID != wantID {
		return fmt.Errorf("%s keeps the broker login that set-login gave it (change %s), which this computer does not have: "+
			"copy the file devices/%s.json from the computer that changed the login into this computer's minitunnel "+
			"configuration, or give the device the login from here with --reset-login", name, gotID, name)
	}
	return nil
}
