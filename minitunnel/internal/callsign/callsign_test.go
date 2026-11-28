// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package callsign

import (
	"crypto/ed25519"
	"encoding/json"
	"errors"
	"path/filepath"
	"testing"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/signal"
)

var now = time.Unix(1_800_000_000, 0)

const offer = `{"id":"abc","type":"offer","sdp":"v=0 a=fingerprint:sha-256 AA:BB","babyphone":true}`

func phoneKey(t *testing.T) ed25519.PrivateKey {
	t.Helper()
	k, err := Key(filepath.Join(t.TempDir(), "k"))
	if err != nil {
		t.Fatal(err)
	}
	return k
}

func TestKeyIsCreatedOnceAndKept(t *testing.T) {
	p := filepath.Join(t.TempDir(), "k")
	a, _ := Key(p)
	b, _ := Key(p)
	if !a.Equal(b) {
		t.Fatal("a second call made another key")
	}
}

func TestTheWatchedDeviceAcceptsItsPhone(t *testing.T) {
	phone := phoneKey(t)
	msg, _ := Sign(phone, "tv/home/call", offer, now)
	c, err := Verify(msg, "tv/home/call", phone.Public().(ed25519.PublicKey), now)
	if err != nil || c.Payload != offer || c.Nonce == "" {
		t.Fatalf("%v %+v", err, c)
	}
}

func TestRefusals(t *testing.T) {
	phone, other := phoneKey(t), phoneKey(t)
	trusted := phone.Public().(ed25519.PublicKey)
	good, _ := Sign(phone, "tv/home/call", offer, now)
	stranger, _ := Sign(other, "tv/home/call", offer, now)
	elsewhere, _ := Sign(phone, "tv/other/call", offer, now)
	old, _ := Sign(phone, "tv/home/call", offer, now.Add(-2*signal.MaxSkew))
	// The broker swaps the offer (its own fingerprint) but keeps the signature.
	var e map[string]json.RawMessage
	json.Unmarshal(good, &e)
	var b signal.Body
	var raw []byte
	json.Unmarshal(e["body"], &raw)
	json.Unmarshal(raw, &b)
	b.Payload = `{"id":"abc","type":"offer","sdp":"v=0 a=fingerprint:sha-256 EV:IL","babyphone":true}`
	raw, _ = json.Marshal(b)
	e["body"], _ = json.Marshal(raw)
	swapped, _ := json.Marshal(e)
	for name, msg := range map[string][]byte{"another key": stranger, "for another device": elsewhere, "too old": old,
		"offer swapped": swapped, "garbage": []byte("{}")} {
		if _, err := Verify(msg, "tv/home/call", trusted, now); err == nil {
			t.Errorf("%s: accepted", name)
		}
	}
	// A minitunnel tunnel request signed by the same key is not a babyphone request.
	tunnel, _, _ := signal.Seal(phone, signal.Body{Kind: signal.KindRequest, Session: signal.NewID(), To: "tv/home/call"}, now)
	if _, err := Verify(tunnel, "tv/home/call", trusted, now); !errors.Is(err, signal.ErrSignature) {
		t.Errorf("a tunnel request passed: %v", err)
	}
}
