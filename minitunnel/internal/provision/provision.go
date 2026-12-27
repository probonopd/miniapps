// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

// Package provision sets a device up for minitunnel over a USB or home-LAN adb connection (never through a tunnel):
// the service's directory, its broker settings copied from the device's own minitv, this PC's owner key in
// authorized_keys, and the device's public key pinned on this PC. The binary and the init service are installed
// before, by the device's own install script (hardware/...).
package provision

import (
	"bytes"
	"crypto/ed25519"
	"encoding/json"
	"fmt"
	"net"
	"os/exec"
	"strings"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/broker"
	"github.com/probonopd/miniapps/minitunnel/internal/client"
	"github.com/probonopd/miniapps/minitunnel/internal/device"
	"github.com/probonopd/miniapps/minitunnel/internal/keys"
)

// On the device (also in the .rc file and the install scripts).
const (
	Dir        = "/data/minitunnel"
	ServiceUID = 2970
	Binary     = "/system/bin/minitunnel"
	minitvConf = "/data/data/org.minitv/files/mqtt.conf"
	// A device whose system is not ours to change (Android TV projectors) gets the service from a Magisk module
	// instead of init: its own copy of the binary, run by the module's loop (see magisk/ of minitunnel).
	ModuleDir = "/data/adb/modules/minitunnel"
)

// ResetLogin makes provisioning take the broker login from minitv's settings (or --broker-from) again, also for a
// device whose login was changed with set-login. Without it such a login is kept: minitv's file still holds the
// one from before the change, and provisioning again would silently put that back, a login that may no longer
// exist at the broker.
var ResetLogin bool

// DefaultSTUN are the STUN servers when none are given (minicall uses the first one too).
var DefaultSTUN = []string{"stun.l.google.com:19302", "stun.cloudflare.com:3478"}

// adb runs commands on the device as root: through adb directly where adbd runs as root, through Magisk's su where
// adbd is the shell user.
type adb struct {
	serial string
	su     bool
}

// asRoot is how script runs as root on this device.
func (a adb) asRoot(script string) string {
	if !a.su {
		return script
	}
	return "su -c '" + strings.ReplaceAll(script, "'", `'\''`) + "'"
}

func (a adb) run(stdin []byte, args ...string) ([]byte, error) {
	cmd := exec.Command("adb", append([]string{"-s", a.serial}, args...)...)
	if stdin != nil {
		cmd.Stdin = bytes.NewReader(stdin)
	}
	var stderr bytes.Buffer
	cmd.Stderr = &stderr
	out, err := cmd.Output()
	if err != nil {
		return out, fmt.Errorf("adb %s: %v %s", args[0], err, strings.TrimSpace(stderr.String()))
	}
	return out, nil
}

// sh runs a command in the device's shell; exit codes come back through the "ok" marker, which adb shell of
// Android 7 does not pass on.
func (a adb) sh(script string) (string, error) {
	out, err := a.run(nil, "shell", a.asRoot(script+" && echo __ok__"))
	s := strings.ReplaceAll(string(out), "\r", "")
	if err != nil {
		return s, err
	}
	if !strings.Contains(s, "__ok__") {
		return s, fmt.Errorf("on the device: %s", strings.TrimSpace(s))
	}
	return strings.TrimSpace(strings.Replace(s, "__ok__", "", 1)), nil
}

// write puts data into a file on the device through stdin, so that secrets never appear in a command line. The file
// stays root's, readable by the service (mode 0644) only because the service's directory (0700, the service's
// own uid) lets nobody else in: the service can read its config and authorized_keys but never change them.
func (a adb) write(path string, data []byte) error {
	if _, err := a.run(data, "shell", a.asRoot("cat > "+path+".new")); err != nil {
		return err
	}
	_, err := a.sh(fmt.Sprintf("chown root:root %s.new && chmod 644 %s.new && mv %s.new %s", path, path, path, path))
	return err
}

// read returns a file's content, empty when it does not exist; "adb exec-out cat" would return the error message
// of a missing file as if it were the content.
func (a adb) read(path string) (string, error) {
	return a.sh("if [ -f " + path + " ]; then cat " + path + "; fi")
}

// CheckLocal refuses any adb connection that is not USB or the home LAN: a tunnel shows up as 127.0.0.1:port, and
// keys must never be set up through the Internet.
func CheckLocal(serial string) error {
	host, _, err := net.SplitHostPort(serial)
	if err != nil {
		// No host:port: a USB serial number.
		return nil
	}
	ip := net.ParseIP(host)
	if ip == nil {
		return fmt.Errorf("%s: give the device's address, not a name", serial)
	}
	if ip.IsLoopback() {
		return fmt.Errorf("%s is a tunnel: provisioning only over USB or the home LAN", serial)
	}
	if !ip.IsPrivate() && !ip.IsLinkLocalUnicast() {
		return fmt.Errorf("%s is not in a private network: provisioning only over USB or the home LAN", serial)
	}
	return nil
}

// addKey puts the owner's key into the text of authorized_keys. The keys already there stay; a text that does not
// parse is not built upon.
func addKey(text string, owner ed25519.PublicKey, comment string) (string, error) {
	if text != "" {
		if _, err := keys.ParseAuthorized(text); err != nil {
			return "", fmt.Errorf("%s: %v (fix or remove it first)", device.AuthorizedFile, err)
		}
		text += "\n"
	}
	if !strings.Contains(text, keys.Encode(owner)) {
		text += "ed25519 " + keys.Encode(owner) + " " + strings.ReplaceAll(comment, "\n", " ") + "\n"
	}
	return text, nil
}

// Provision sets the device up and pins it as name.
func Provision(name, serial string, owner ed25519.PublicKey, comment string, stun []string) (client.Device, error) {
	var d client.Device
	if err := CheckLocal(serial); err != nil {
		return d, err
	}
	a := adb{serial: serial}
	if id, err := a.sh("id -u"); err != nil || id != "0" {
		a.su = true
		if id, err := a.sh("id -u"); err != nil || id != "0" {
			return d, fmt.Errorf("%s: needs a root adb shell or Magisk's su for the shell (got uid %q, %v)", serial, id, err)
		}
	}
	// init's service, or the Magisk module's loop, which restarts the process when it ends.
	restart := "stop minitunnel; start minitunnel"
	if _, err := a.sh("[ -x " + ModuleDir + "/minitunnel ] && [ ! -f " + ModuleDir + "/disable ]"); err == nil {
		restart = "kill $(pidof minitunnel)"
	} else if _, err := a.sh("[ -x " + Binary + " ] && [ -f /system/etc/init/minitunnel.rc ]"); err != nil {
		return d, fmt.Errorf("%s: the service is not installed yet (install-minitunnel.sh of the device, or minitunnel's magisk/install.sh)", serial)
	}
	conf, err := a.read(minitvConf)
	if err != nil || conf == "" {
		return d, fmt.Errorf("%s: no minitv MQTT settings at %s", serial, minitvConf)
	}
	bc, err := broker.ParseMinitv(conf)
	if err != nil {
		return d, err
	}
	if len(stun) == 0 {
		stun = DefaultSTUN
	}
	loginID := ""
	if !ResetLogin {
		// The device's own configuration is the only place that has a login set with set-login.
		old, err := a.read(Dir + "/" + device.ConfigFile)
		if err != nil {
			return d, err
		}
		var have device.Config
		if old != "" && json.Unmarshal([]byte(old), &have) == nil && have.LoginID != "" {
			bc, loginID = device.KeepLogin(bc, have.Broker), have.LoginID
		}
	}
	cfg, err := json.MarshalIndent(device.Config{Broker: bc, STUN: stun, LoginID: loginID}, "", "  ")
	if err != nil {
		return d, err
	}
	// The directory is init's (the .rc file): owned by the service's uid, closed to everyone else.
	if owner, err := a.sh("stat -c %u:%a " + Dir); err != nil || owner != fmt.Sprintf("%d:700", ServiceUID) {
		return d, fmt.Errorf("%s: %s must be mode 700 and owned by uid %d (got %q): reboot once after installing",
			serial, Dir, ServiceUID, owner)
	}
	if err := a.write(Dir+"/"+device.ConfigFile, append(cfg, '\n')); err != nil {
		return d, err
	}
	// authorized_keys: this PC's key added once, the keys already there kept.
	text, err := a.read(Dir + "/" + device.AuthorizedFile)
	if err != nil {
		return d, err
	}
	if text, err = addKey(text, owner, comment); err != nil {
		return d, fmt.Errorf("%s: %w", serial, err)
	}
	if err := a.write(Dir+"/"+device.AuthorizedFile, []byte(text)); err != nil {
		return d, err
	}
	if _, err := a.sh("rm -f " + Dir + "/" + device.DisabledFile + " && " + restart); err != nil {
		return d, err
	}
	var pub string
	for i := 0; i < 20 && pub == ""; i++ {
		time.Sleep(time.Second)
		pub, _ = a.read(Dir + "/" + device.PublicFile)
	}
	if _, err := keys.Decode(pub); err != nil {
		return d, fmt.Errorf("%s: the service did not start (no %s): see logcat -s minitunnel", serial, device.PublicFile)
	}
	d = client.Device{Name: name, Broker: bc, Key: pub, STUN: stun, LoginID: loginID}
	return d, client.SaveDevice(name, d)
}
