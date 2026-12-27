// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

// Package login is what the PC and the device say to each other to change the device's broker login without ever
// leaving it unreachable (minitunnel NAME set-login). It travels on its own channel of an open tunnel, never
// through the broker: the tunnel is end-to-end encrypted and opened with the owner's key, and the broker (or anyone
// with the old login) must not see the new password.
//
// One request, one reply, as JSON lines. The device keeps its working connection throughout:
//
//	hello   what the device knows: protocol version, a change in progress, the id of the last committed change
//	store   the candidate login; the device keeps it in a file of its own, not in its configuration
//	probe   the device connects with the candidate on a second connection: name, TLS, login, subscribe, publish
//	trial   the device's apps move to the second connection; without a commit within Seconds they move back
//	live    during a trial: which state reports of the device's app went out over the second connection (Reports);
//	        with Again the apps are first asked to report once more
//	commit  the candidate becomes the configuration (one rename); only after the PC has reached the device
//	        through the new login (signal.KindLoginConfirm). Repeating it for a committed change is not an error
//	abort   back to the old login at once
package login

import (
	"bufio"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"regexp"
	"strings"
)

// Label of the tunnel channel. A device with an older minitunnel closes a channel of this label unanswered.
const Label = "login"

// Version of this protocol.
const Version = 1

// Operations.
const (
	OpHello  = "hello"
	OpStore  = "store"
	OpProbe  = "probe"
	OpTrial  = "trial"
	OpLive   = "live"
	OpCommit = "commit"
	OpAbort  = "abort"
)

// States of a device, in a Reply.
const (
	StateIdle   = "idle"
	StateStaged = "staged"
	StateProbed = "probed"
	StateTrial  = "trial"
)

// Candidate is the login to change to. The topic is not part of it: it cannot be changed this way.
type Candidate struct {
	Host     string `json:"host"`
	Port     int    `json:"port"`
	TLS      bool   `json:"tls"`
	User     string `json:"user"`
	Password string `json:"password"`
}

// Check refuses what cannot be a login.
func (c Candidate) Check() error {
	if c.Host == "" || strings.ContainsAny(c.Host, " \t\r\n/") {
		return errors.New("the server must be a host name or an address")
	}
	if c.Port < 1 || c.Port > 65535 {
		return fmt.Errorf("port %d: 1 to 65535", c.Port)
	}
	if strings.ContainsAny(c.User+c.Password, "\r\n") {
		return errors.New("user name and password must be one line each")
	}
	return nil
}

// Request is one line from the PC.
type Request struct {
	Op string `json:"op"`
	// The change this is about: 128 random bits in hex, chosen by the PC (all but hello).
	ID     string     `json:"id,omitempty"`
	Broker *Candidate `json:"broker,omitempty"`
	// live: ask the apps to report their state again.
	Again bool `json:"again,omitempty"`
}

// Reply is the device's answer.
type Reply struct {
	OK    bool   `json:"ok"`
	Error string `json:"error,omitempty"`
	// hello:
	Version int    `json:"version,omitempty"`
	State   string `json:"state,omitempty"`
	// The change in progress, if any.
	ID string `json:"id,omitempty"`
	// The id of the change whose login the device's configuration holds; empty: never changed this way.
	Committed string `json:"committed,omitempty"`
	// Where the device's app reports that the device is up, and what the broker puts there when it is not.
	StatusTopic string `json:"status_topic,omitempty"`
	Will        string `json:"will,omitempty"`
	// Whether the call app is installed on the device: CallAppYes, CallAppNo, or empty when the device cannot tell.
	CallApp string `json:"call_app,omitempty"`
	// trial: how many apps moved, whether the one that reports on StatusTopic is among them, and how long the
	// trial lasts without a commit.
	Apps    int  `json:"apps,omitempty"`
	Live    bool `json:"live,omitempty"`
	Seconds int  `json:"seconds,omitempty"`
	// live: how many state reports of the device's app went out over the trial's connection so far, and the
	// SHA-256 (hex) of the last of them, oldest first.
	Count   int      `json:"count,omitempty"`
	Reports []string `json:"reports,omitempty"`
}

// Values of Reply.CallApp.
const (
	CallAppYes = "yes"
	CallAppNo  = "no"
)

var idRE = regexp.MustCompile(`^[0-9a-f]{32}$`)

// ValidID tells whether id is a change id (it becomes part of a topic and of a file).
func ValidID(id string) bool { return idRE.MatchString(id) }

// A line holds a login at most.
const maxLine = 16 << 10

// Send writes one line.
func Send(w io.Writer, v any) error {
	data, err := json.Marshal(v)
	if err != nil {
		return err
	}
	_, err = w.Write(append(data, '\n'))
	return err
}

// Receive reads one line into v.
func Receive(r *bufio.Reader, v any) error {
	line, err := r.ReadSlice('\n')
	if err != nil {
		if errors.Is(err, bufio.ErrBufferFull) {
			return errors.New("line too long")
		}
		return err
	}
	return json.Unmarshal(line, v)
}

// Reader is the reader for Receive on a channel.
func Reader(r io.Reader) *bufio.Reader { return bufio.NewReaderSize(r, maxLine) }
