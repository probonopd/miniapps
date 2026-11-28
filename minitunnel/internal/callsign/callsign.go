// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

// Package callsign signs and checks minicall's babyphone requests with minitunnel's signing (package signal, its
// own purpose CallDomain). minicall runs the minitunnel binary for it: the phone signs its offer (which carries its
// DTLS fingerprint, so that only the phone can complete the connection), the watched device checks it against the
// key it lists for that contact. The checking device keeps the nonces it has seen (each check runs in a new process).
package callsign

import (
	"crypto/ed25519"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/keys"
	"github.com/probonopd/miniapps/minitunnel/internal/signal"
)

// Kind of the signed body.
const Kind = "babyphone"

// Key returns the device's own key, creating it (mode 0600, no passphrase: it lives in the app's private storage)
// at the first call.
func Key(path string) (ed25519.PrivateKey, error) {
	k, err := keys.Load(path, "")
	if errors.Is(err, os.ErrNotExist) {
		if k, err = keys.Generate(); err == nil {
			err = keys.Save(path, k, "")
		}
	}
	return k, err
}

// Line is how the key appears in the watched device's minicall.conf (after babyphone-key=NAME).
func Line(k ed25519.PrivateKey) string {
	return keys.Encode(k.Public().(ed25519.PublicKey))
}

// Sign wraps payload (minicall's offer, JSON text) for the device whose MQTT topic is to.
func Sign(k ed25519.PrivateKey, to, payload string, now time.Time) ([]byte, error) {
	msg, _, err := signal.SealFor(signal.CallDomain, k, signal.Body{Kind: Kind, Session: signal.NewID(), To: to,
		Payload: payload}, now)
	return msg, err
}

// Checked is what Verify found.
type Checked struct {
	Payload string `json:"payload"`
	// For the caller's replay memory: a request is accepted once.
	Nonce string `json:"nonce"`
	From  string `json:"from"`
}

// Verify checks a signed request: from the one trusted key, for this device's topic (me), fresh. The nonce is
// returned, not remembered: the caller remembers it for 2 * signal.MaxSkew.
func Verify(msg []byte, me string, trusted ed25519.PublicKey, now time.Time) (Checked, error) {
	b, from, err := signal.OpenFor(signal.CallDomain, msg, me, signal.Only(trusted), &signal.ReplayGuard{}, now)
	if err != nil {
		return Checked{}, err
	}
	if b.Kind != Kind {
		return Checked{}, fmt.Errorf("not a babyphone request: %q", b.Kind)
	}
	if !json.Valid([]byte(b.Payload)) {
		return Checked{}, errors.New("the signed offer is not JSON")
	}
	return Checked{Payload: b.Payload, Nonce: b.Nonce, From: keys.Fingerprint(from)}, nil
}
