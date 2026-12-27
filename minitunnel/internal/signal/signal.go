// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

// Package signal is the signed signaling of minitunnel. Everything that goes through the MQTT broker is a Body,
// signed by its sender's Ed25519 key. A receiver accepts it only from a key it trusts, only addressed to its own key,
// only fresh (within MaxSkew of its clock) and only once (ReplayGuard). The WebRTC offer and answer travel inside,
// with their DTLS certificate fingerprints: whoever can change MQTT messages (the broker, anyone with its login)
// can therefore not put himself in the middle of the encrypted channel, only drop messages.
package signal

import (
	"crypto/ed25519"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"sync"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/keys"
)

// Version of the message format; a receiver refuses any other.
const Version = 1

// MaxSkew is how far a message's time may be from the receiver's clock (both ways).
const MaxSkew = 60 * time.Second

// What a message is.
const (
	KindRequest = "request" // PC to device: open a tunnel, with the WebRTC offer
	KindAnswer  = "answer"  // device to PC: accepted, with the WebRTC answer
	KindRefuse  = "refuse"  // device to PC: a trusted key, but not now (busy, switched off), with a reason
	// A change of the device's broker login (package login): the PC, logged in with the new login, asks through
	// the broker; the device answers on the connection it made with that login. Session is the change's id.
	KindLoginConfirm   = "login-confirm"
	KindLoginConfirmed = "login-confirmed"
)

// ReasonBusy is the refusal while another tunnel is open; the PC may ask again shortly.
const ReasonBusy = "another tunnel is open"

// Prefixed to the body before signing: a signature made for anything else is never valid here. Each use has its
// own (minitunnel's tunnels, minicall's babyphone requests), so that a signature for one is never valid for the other.
var (
	domain     = []byte("minitunnel signal v1\n")
	CallDomain = []byte("minicall babyphone v1\n")
)

// Body is what is signed. Every field is covered by the signature.
type Body struct {
	V       int    `json:"v"`
	Kind    string `json:"kind"`
	Session string `json:"session"`
	Time    int64  `json:"time"`
	Nonce   string `json:"nonce"`
	From    string `json:"from"`
	To      string `json:"to"`
	// The nonce of the request this answers (answer, refuse).
	Re  string `json:"re,omitempty"`
	SDP string `json:"sdp,omitempty"`
	// What minicall signs: its whole offer, as JSON text.
	Payload string `json:"payload,omitempty"`
	Relay   bool   `json:"relay,omitempty"`
	Reason  string `json:"reason,omitempty"`
}

type envelope struct {
	Body []byte `json:"body"`
	Sig  []byte `json:"sig"`
}

// NewID is 128 random bits in hex: session ids and nonces.
func NewID() string {
	b := make([]byte, 16)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	return hex.EncodeToString(b)
}

// Seal fills in version, time, nonce and sender, and signs. The result is what goes on MQTT.
func Seal(priv ed25519.PrivateKey, b Body, now time.Time) ([]byte, Body, error) {
	return SealFor(domain, priv, b, now)
}

// SealFor is Seal for another use (CallDomain).
func SealFor(dom []byte, priv ed25519.PrivateKey, b Body, now time.Time) ([]byte, Body, error) {
	b.V = Version
	b.Time = now.Unix()
	b.Nonce = NewID()
	b.From = keys.Encode(priv.Public().(ed25519.PublicKey))
	body, err := json.Marshal(b)
	if err != nil {
		return nil, b, err
	}
	out, err := json.Marshal(envelope{Body: body, Sig: ed25519.Sign(priv, append(append([]byte{}, dom...), body...))})
	return out, b, err
}

// Errors of Open; none of them is answered on MQTT.
var (
	ErrFormat    = errors.New("not a minitunnel message")
	ErrVersion   = errors.New("other version")
	ErrUntrusted = errors.New("sender not trusted")
	ErrSignature = errors.New("bad signature")
	ErrRecipient = errors.New("addressed to another recipient")
	ErrStale     = errors.New("too old or from the future")
	ErrReplay    = errors.New("seen before")
)

// Open checks a message and returns its body and its sender's key. trusted decides which senders are accepted; the
// signature is checked before any field of the body is used for anything else.
func Open(data []byte, me ed25519.PublicKey, trusted func(ed25519.PublicKey) bool, guard *ReplayGuard,
	now time.Time) (Body, ed25519.PublicKey, error) {
	return OpenFor(domain, data, keys.Encode(me), trusted, guard, now)
}

// OpenFor is Open for another use: dom as given to SealFor, to the recipient's name (minicall: its MQTT topic).
func OpenFor(dom []byte, data []byte, to string, trusted func(ed25519.PublicKey) bool, guard *ReplayGuard,
	now time.Time) (Body, ed25519.PublicKey, error) {
	var e envelope
	var b Body
	if err := json.Unmarshal(data, &e); err != nil || len(e.Body) == 0 || len(e.Sig) != ed25519.SignatureSize {
		return b, nil, ErrFormat
	}
	if err := json.Unmarshal(e.Body, &b); err != nil {
		return b, nil, ErrFormat
	}
	if b.V != Version {
		return b, nil, ErrVersion
	}
	from, err := keys.Decode(b.From)
	if err != nil {
		return b, nil, ErrFormat
	}
	if !trusted(from) {
		return b, nil, ErrUntrusted
	}
	if !ed25519.Verify(from, append(append([]byte{}, dom...), e.Body...), e.Sig) {
		return b, nil, ErrSignature
	}
	if b.To != to {
		return b, nil, ErrRecipient
	}
	if d := now.Sub(time.Unix(b.Time, 0)); d > MaxSkew || d < -MaxSkew {
		return b, nil, ErrStale
	}
	// The session id becomes part of an MQTT topic: 128 bits in hex and nothing else (no "/", "+" or "#").
	if !isID(b.Session) || !isID(b.Nonce) || (b.Re != "" && !isID(b.Re)) {
		return b, nil, ErrFormat
	}
	if !guard.First(b.From, b.Nonce, now) {
		return b, nil, ErrReplay
	}
	return b, from, nil
}

func isID(s string) bool {
	if len(s) != 32 {
		return false
	}
	_, err := hex.DecodeString(s)
	return err == nil
}

// ReplayGuard remembers the nonces of the last 2 * MaxSkew; only signed, trusted messages reach it, so it cannot be
// filled by strangers.
type ReplayGuard struct {
	mu   sync.Mutex
	seen map[string]time.Time
}

// First is true the first time a sender's nonce is seen within the window.
func (g *ReplayGuard) First(from, nonce string, now time.Time) bool {
	g.mu.Lock()
	defer g.mu.Unlock()
	if g.seen == nil {
		g.seen = map[string]time.Time{}
	}
	for k, t := range g.seen {
		if now.Sub(t) > 2*MaxSkew {
			delete(g.seen, k)
		}
	}
	k := from + "/" + nonce
	if _, ok := g.seen[k]; ok {
		return false
	}
	g.seen[k] = now
	return true
}

// Only accepts exactly one key (the PC's view of a device).
func Only(want ed25519.PublicKey) func(ed25519.PublicKey) bool {
	return func(k ed25519.PublicKey) bool { return k.Equal(want) }
}

// AnyOf accepts the keys of a list (the device's authorized_keys).
func AnyOf(list []ed25519.PublicKey) func(ed25519.PublicKey) bool {
	return func(k ed25519.PublicKey) bool {
		for _, a := range list {
			if a.Equal(k) {
				return true
			}
		}
		return false
	}
}

// Describe names a refused message for the device log without trusting its content.
func Describe(err error, b Body) string {
	return fmt.Sprintf("%v (claims from %.12s, session %.8s)", err, b.From, b.Session)
}
