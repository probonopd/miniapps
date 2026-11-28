// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package signal

import (
	"crypto/ed25519"
	"encoding/json"
	"errors"
	"strings"
	"testing"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/keys"
)

func key(t *testing.T) ed25519.PrivateKey {
	t.Helper()
	k, err := keys.Generate()
	if err != nil {
		t.Fatal(err)
	}
	return k
}

func pub(k ed25519.PrivateKey) ed25519.PublicKey { return k.Public().(ed25519.PublicKey) }

var now = time.Unix(1_800_000_000, 0)

func request(t *testing.T, owner, device ed25519.PrivateKey, at time.Time) []byte {
	t.Helper()
	msg, _, err := Seal(owner, Body{Kind: KindRequest, Session: NewID(), To: keys.Encode(pub(device)), SDP: "v=0 offer"}, at)
	if err != nil {
		t.Fatal(err)
	}
	return msg
}

func TestAcceptsAGoodRequest(t *testing.T) {
	owner, device := key(t), key(t)
	b, from, err := Open(request(t, owner, device, now), pub(device), AnyOf([]ed25519.PublicKey{pub(owner)}), &ReplayGuard{}, now)
	if err != nil {
		t.Fatal(err)
	}
	if !from.Equal(pub(owner)) || b.Kind != KindRequest || b.SDP != "v=0 offer" {
		t.Fatalf("got %+v", b)
	}
}

func TestRefusesAnUntrustedKey(t *testing.T) {
	owner, stranger, device := key(t), key(t), key(t)
	_, _, err := Open(request(t, stranger, device, now), pub(device), AnyOf([]ed25519.PublicKey{pub(owner)}), &ReplayGuard{}, now)
	if !errors.Is(err, ErrUntrusted) {
		t.Fatalf("got %v", err)
	}
}

func TestRefusesAStrangerClaimingToBeTheOwner(t *testing.T) {
	// The body says "from: owner" but the stranger signed it.
	owner, stranger, device := key(t), key(t), key(t)
	msg := request(t, stranger, device, now)
	var e envelope
	json.Unmarshal(msg, &e)
	var b Body
	json.Unmarshal(e.Body, &b)
	b.From = keys.Encode(pub(owner))
	e.Body, _ = json.Marshal(b)
	msg, _ = json.Marshal(e)
	_, _, err := Open(msg, pub(device), AnyOf([]ed25519.PublicKey{pub(owner)}), &ReplayGuard{}, now)
	if !errors.Is(err, ErrSignature) {
		t.Fatalf("got %v", err)
	}
}

func TestRefusesATamperedOffer(t *testing.T) {
	// The broker swaps the SDP (its DTLS fingerprint, its candidates) for its own.
	owner, device := key(t), key(t)
	msg := request(t, owner, device, now)
	var e envelope
	json.Unmarshal(msg, &e)
	var b Body
	json.Unmarshal(e.Body, &b)
	b.SDP = "v=0 the broker's own offer"
	e.Body, _ = json.Marshal(b)
	msg, _ = json.Marshal(e)
	_, _, err := Open(msg, pub(device), AnyOf([]ed25519.PublicKey{pub(owner)}), &ReplayGuard{}, now)
	if !errors.Is(err, ErrSignature) {
		t.Fatalf("got %v", err)
	}
}

func TestRefusesAReplay(t *testing.T) {
	owner, device := key(t), key(t)
	msg := request(t, owner, device, now)
	g := &ReplayGuard{}
	trusted := AnyOf([]ed25519.PublicKey{pub(owner)})
	if _, _, err := Open(msg, pub(device), trusted, g, now); err != nil {
		t.Fatal(err)
	}
	if _, _, err := Open(msg, pub(device), trusted, g, now.Add(10*time.Second)); !errors.Is(err, ErrReplay) {
		t.Fatalf("got %v", err)
	}
}

func TestRefusesStaleAndFutureMessages(t *testing.T) {
	owner, device := key(t), key(t)
	trusted := AnyOf([]ed25519.PublicKey{pub(owner)})
	for _, at := range []time.Time{now.Add(-MaxSkew - time.Second), now.Add(MaxSkew + time.Second)} {
		if _, _, err := Open(request(t, owner, device, at), pub(device), trusted, &ReplayGuard{}, now); !errors.Is(err, ErrStale) {
			t.Fatalf("%v: got %v", at, err)
		}
	}
	// A replay just after the guard forgot it is stale by then.
	msg := request(t, owner, device, now)
	g := &ReplayGuard{}
	Open(msg, pub(device), trusted, g, now)
	if _, _, err := Open(msg, pub(device), trusted, g, now.Add(3*MaxSkew)); !errors.Is(err, ErrStale) {
		t.Fatalf("late replay: got %v", err)
	}
}

func TestRefusesARequestForAnotherDevice(t *testing.T) {
	owner, device, other := key(t), key(t), key(t)
	_, _, err := Open(request(t, owner, other, now), pub(device), AnyOf([]ed25519.PublicKey{pub(owner)}), &ReplayGuard{}, now)
	if !errors.Is(err, ErrRecipient) {
		t.Fatalf("got %v", err)
	}
}

func TestRefusesGarbageAndOtherVersions(t *testing.T) {
	owner, device := key(t), key(t)
	trusted := AnyOf([]ed25519.PublicKey{pub(owner)})
	for _, msg := range [][]byte{nil, []byte("{}"), []byte("hello"), []byte(`{"body":"e30=","sig":"AA=="}`)} {
		if _, _, err := Open(msg, pub(device), trusted, &ReplayGuard{}, now); !errors.Is(err, ErrFormat) {
			t.Fatalf("%q: got %v", msg, err)
		}
	}
	b := Body{V: 2, Kind: KindRequest, Session: NewID(), Nonce: NewID(), Time: now.Unix(), From: keys.Encode(pub(owner)),
		To: keys.Encode(pub(device))}
	body, _ := json.Marshal(b)
	msg, _ := json.Marshal(envelope{Body: body, Sig: ed25519.Sign(owner, append(append([]byte{}, domain...), body...))})
	if _, _, err := Open(msg, pub(device), trusted, &ReplayGuard{}, now); !errors.Is(err, ErrVersion) {
		t.Fatalf("version 2: got %v", err)
	}
}

func TestASignatureFromElsewhereIsNotValid(t *testing.T) {
	// The same bytes signed without the domain prefix (as some other protocol would) are refused.
	owner, device := key(t), key(t)
	b := Body{V: Version, Kind: KindRequest, Session: NewID(), Nonce: NewID(), Time: now.Unix(),
		From: keys.Encode(pub(owner)), To: keys.Encode(pub(device))}
	body, _ := json.Marshal(b)
	msg, _ := json.Marshal(envelope{Body: body, Sig: ed25519.Sign(owner, body)})
	if _, _, err := Open(msg, pub(device), AnyOf([]ed25519.PublicKey{pub(owner)}), &ReplayGuard{}, now); !errors.Is(err, ErrSignature) {
		t.Fatalf("got %v", err)
	}
}

func TestRefusesASessionThatCouldSteerTopics(t *testing.T) {
	owner, device := key(t), key(t)
	trusted := AnyOf([]ed25519.PublicKey{pub(owner)})
	for _, session := range []string{"", "abc", "../../cmd/shell", "0123456789abcdef0123456789abcde#", strings.Repeat("a", 64)} {
		msg, _, _ := Seal(owner, Body{Kind: KindRequest, Session: session, To: keys.Encode(pub(device))}, now)
		if _, _, err := Open(msg, pub(device), trusted, &ReplayGuard{}, now); !errors.Is(err, ErrFormat) {
			t.Fatalf("%q: got %v", session, err)
		}
	}
}

func TestASignatureForMinicallIsNotATunnelRequestAndBackwards(t *testing.T) {
	owner, device := key(t), key(t)
	trusted := AnyOf([]ed25519.PublicKey{pub(owner)})
	call, _, _ := SealFor(CallDomain, owner, Body{Kind: KindRequest, Session: NewID(), To: keys.Encode(pub(device))}, now)
	if _, _, err := Open(call, pub(device), trusted, &ReplayGuard{}, now); !errors.Is(err, ErrSignature) {
		t.Fatalf("a minicall signature opened a tunnel request: %v", err)
	}
	tunnel := request(t, owner, device, now)
	if _, _, err := OpenFor(CallDomain, tunnel, keys.Encode(pub(device)), trusted, &ReplayGuard{}, now); !errors.Is(err, ErrSignature) {
		t.Fatalf("a tunnel signature passed as a minicall request: %v", err)
	}
}

func TestACallRequestIsBoundToItsRecipientTopic(t *testing.T) {
	phone := key(t)
	trusted := AnyOf([]ed25519.PublicKey{pub(phone)})
	msg, _, _ := SealFor(CallDomain, phone, Body{Kind: "babyphone", Session: NewID(), To: "tv/a/call", Payload: "{}"}, now)
	if _, _, err := OpenFor(CallDomain, msg, "tv/b/call", trusted, &ReplayGuard{}, now); !errors.Is(err, ErrRecipient) {
		t.Fatalf("a request for one device was accepted by another: %v", err)
	}
	if b, _, err := OpenFor(CallDomain, msg, "tv/a/call", trusted, &ReplayGuard{}, now); err != nil || b.Payload != "{}" {
		t.Fatalf("%v %+v", err, b)
	}
}
