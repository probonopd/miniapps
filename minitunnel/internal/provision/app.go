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
	cfg, err := json.MarshalIndent(device.Config{Broker: bc, STUN: stun}, "", "  ")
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
	if err := a.put(device.ConfigFile, append(cfg, '\n')); err != nil {
		return d, err
	}
	if _, err := a.run(nil, "shell", "am start-foreground-service -n org.minitunnel/.TunnelService -a restart"); err != nil {
		return d, err
	}
	var pub string
	for i := 0; i < 20; i++ {
		time.Sleep(time.Second)
		if pub, err = a.get(device.PublicFile); err == nil && pub != "" {
			break
		}
	}
	if _, err := keys.Decode(pub); err != nil {
		return d, fmt.Errorf("%s: the service did not start (no %s): see logcat -s minitunnel", serial, device.PublicFile)
	}
	d = client.Device{Name: name, Broker: bc, Key: pub, STUN: stun}
	return d, client.SaveDevice(name, d)
}
