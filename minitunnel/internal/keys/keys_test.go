// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package keys

import (
	"crypto/ed25519"
	"errors"
	"os"
	"path/filepath"
	"testing"
)

func TestPlainAndEncryptedKeysComeBack(t *testing.T) {
	dir := t.TempDir()
	k, _ := Generate()
	for _, pass := range []string{"", "correct horse"} {
		p := filepath.Join(dir, "k"+pass)
		if err := Save(p, k, pass); err != nil {
			t.Fatal(err)
		}
		got, err := Load(p, pass)
		if err != nil || !got.Equal(k) {
			t.Fatalf("pass %q: %v", pass, err)
		}
		if enc, _ := Encrypted(p); enc != (pass != "") {
			t.Fatalf("pass %q: encrypted=%v", pass, enc)
		}
	}
}

func TestWrongOrMissingPassphraseIsRefused(t *testing.T) {
	p := filepath.Join(t.TempDir(), "k")
	k, _ := Generate()
	Save(p, k, "right")
	for _, pass := range []string{"", "wrong"} {
		if _, err := Load(p, pass); !errors.Is(err, ErrPassphrase) {
			t.Fatalf("%q: got %v", pass, err)
		}
	}
}

func TestAKeyOthersCanReadIsRefused(t *testing.T) {
	p := filepath.Join(t.TempDir(), "k")
	k, _ := Generate()
	Save(p, k, "")
	os.Chmod(p, 0o644)
	if _, err := Load(p, ""); err == nil {
		t.Fatal("loaded a world-readable key")
	}
}

func TestSaveDoesNotOverwrite(t *testing.T) {
	p := filepath.Join(t.TempDir(), "k")
	k, _ := Generate()
	Save(p, k, "")
	if err := Save(p, k, ""); err == nil {
		t.Fatal("overwrote an existing key")
	}
}

func TestAuthorizedKeys(t *testing.T) {
	dir := t.TempDir()
	k, _ := Generate()
	good := filepath.Join(dir, "good")
	os.WriteFile(good, []byte("# owner\n\ned25519 "+Encode(k.Public().(ed25519.PublicKey))+" laptop\n"), 0o600)
	list, err := Authorized(good)
	if err != nil || len(list) != 1 {
		t.Fatalf("%v %v", list, err)
	}
	for _, bad := range []string{"ssh-ed25519 AAAA laptop\n", "ed25519 not-base64\n", "ed25519\n"} {
		p := filepath.Join(dir, "bad")
		os.WriteFile(p, []byte(bad), 0o600)
		if _, err := Authorized(p); err == nil {
			t.Fatalf("accepted %q", bad)
		}
	}
}
