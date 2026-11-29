// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

// Package keys holds the Ed25519 identities of minitunnel: the owner key on the PC (optionally encrypted with a
// passphrase) and the device key on the device, and the list of owner keys a device lets in.
package keys

import (
	"bufio"
	"crypto/cipher"
	"crypto/ed25519"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"strings"

	"golang.org/x/crypto/chacha20poly1305"
	"golang.org/x/crypto/scrypt"
)

// Scrypt cost of a passphrase: about a second on a PC, so that guessing a stolen file's passphrase is slow.
const scryptN, scryptR, scryptP = 1 << 18, 8, 1

// ErrPassphrase means the file is encrypted and the passphrase was missing or wrong.
var ErrPassphrase = errors.New("wrong or missing passphrase")

type file struct {
	// Plain: the seed in base64. Encrypted: scrypt parameters, salt, nonce and the sealed seed.
	Seed   string `json:"seed,omitempty"`
	KDF    string `json:"kdf,omitempty"`
	N      int    `json:"n,omitempty"`
	R      int    `json:"r,omitempty"`
	P      int    `json:"p,omitempty"`
	Salt   string `json:"salt,omitempty"`
	Nonce  string `json:"nonce,omitempty"`
	Sealed string `json:"sealed,omitempty"`
}

// Generate makes a new key pair.
func Generate() (ed25519.PrivateKey, error) {
	_, priv, err := ed25519.GenerateKey(rand.Reader)
	return priv, err
}

// Save writes the key to path with mode 0600, encrypted when passphrase is not empty. It refuses to overwrite.
func Save(path string, key ed25519.PrivateKey, passphrase string) error {
	f := file{}
	seed := key.Seed()
	if passphrase == "" {
		f.Seed = base64.StdEncoding.EncodeToString(seed)
	} else {
		salt := make([]byte, 16)
		if _, err := rand.Read(salt); err != nil {
			return err
		}
		aead, err := passphraseCipher(passphrase, salt, scryptN, scryptR, scryptP)
		if err != nil {
			return err
		}
		nonce := make([]byte, aead.NonceSize())
		if _, err := rand.Read(nonce); err != nil {
			return err
		}
		f.KDF, f.N, f.R, f.P = "scrypt", scryptN, scryptR, scryptP
		f.Salt = base64.StdEncoding.EncodeToString(salt)
		f.Nonce = base64.StdEncoding.EncodeToString(nonce)
		f.Sealed = base64.StdEncoding.EncodeToString(aead.Seal(nil, nonce, seed, []byte("minitunnel owner key")))
	}
	data, err := json.MarshalIndent(f, "", "  ")
	if err != nil {
		return err
	}
	out, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600)
	if err != nil {
		return err
	}
	if _, err := out.Write(append(data, '\n')); err != nil {
		out.Close()
		return err
	}
	return out.Close()
}

// Encrypted tells whether the key file at path needs a passphrase.
func Encrypted(path string) (bool, error) {
	f, err := read(path)
	if err != nil {
		return false, err
	}
	return f.KDF != "", nil
}

// Load reads a key written by Save. The file must not be readable by others: a key that anyone could have copied
// is refused rather than used.
func Load(path, passphrase string) (ed25519.PrivateKey, error) {
	info, err := os.Stat(path)
	if err != nil {
		return nil, err
	}
	if info.Mode().Perm()&0o077 != 0 {
		return nil, fmt.Errorf("%s: readable by others (mode %o), refusing to use it", path, info.Mode().Perm())
	}
	f, err := read(path)
	if err != nil {
		return nil, err
	}
	var seed []byte
	if f.KDF == "" {
		if seed, err = base64.StdEncoding.DecodeString(f.Seed); err != nil {
			return nil, fmt.Errorf("%s: %w", path, err)
		}
	} else {
		if f.KDF != "scrypt" {
			return nil, fmt.Errorf("%s: unknown kdf %q", path, f.KDF)
		}
		if passphrase == "" {
			return nil, ErrPassphrase
		}
		salt, err1 := base64.StdEncoding.DecodeString(f.Salt)
		nonce, err2 := base64.StdEncoding.DecodeString(f.Nonce)
		sealed, err3 := base64.StdEncoding.DecodeString(f.Sealed)
		if err := errors.Join(err1, err2, err3); err != nil {
			return nil, fmt.Errorf("%s: %w", path, err)
		}
		aead, err := passphraseCipher(passphrase, salt, f.N, f.R, f.P)
		if err != nil {
			return nil, err
		}
		if seed, err = aead.Open(nil, nonce, sealed, []byte("minitunnel owner key")); err != nil {
			return nil, ErrPassphrase
		}
	}
	if len(seed) != ed25519.SeedSize {
		return nil, fmt.Errorf("%s: not an Ed25519 key", path)
	}
	return ed25519.NewKeyFromSeed(seed), nil
}

func read(path string) (file, error) {
	var f file
	data, err := os.ReadFile(path)
	if err != nil {
		return f, err
	}
	if err := json.Unmarshal(data, &f); err != nil {
		return f, fmt.Errorf("%s: %w", path, err)
	}
	return f, nil
}

func passphraseCipher(passphrase string, salt []byte, n, r, p int) (cipher.AEAD, error) {
	k, err := scrypt.Key([]byte(passphrase), salt, n, r, p, chacha20poly1305.KeySize)
	if err != nil {
		return nil, err
	}
	return chacha20poly1305.NewX(k)
}

// Encode is the text form of a public key, as in authorized_keys and the devices file.
func Encode(pub ed25519.PublicKey) string {
	return base64.StdEncoding.EncodeToString(pub)
}

// Decode reads the text form of a public key.
func Decode(s string) (ed25519.PublicKey, error) {
	b, err := base64.StdEncoding.DecodeString(strings.TrimSpace(s))
	if err != nil || len(b) != ed25519.PublicKeySize {
		return nil, fmt.Errorf("not an Ed25519 public key: %q", s)
	}
	return ed25519.PublicKey(b), nil
}

// Fingerprint is a short, stable name of a public key for logs: SHA-256, first 12 bytes, base64.
func Fingerprint(pub ed25519.PublicKey) string {
	sum := sha256.Sum256(pub)
	return "SHA256:" + base64.RawStdEncoding.EncodeToString(sum[:12])
}

// Authorized reads an authorized_keys file: one "ed25519 <base64> [comment]" per line, # comments. A line that
// cannot be read is an error, not skipped: a typo must not silently leave a key out (or in).
func Authorized(path string) ([]ed25519.PublicKey, error) {
	data, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	list, err := ParseAuthorized(string(data))
	if err != nil {
		return nil, fmt.Errorf("%s:%w", path, err)
	}
	return list, nil
}

// ParseAuthorized reads the text of an authorized_keys file (see Authorized).
func ParseAuthorized(text string) ([]ed25519.PublicKey, error) {
	var out []ed25519.PublicKey
	s := bufio.NewScanner(strings.NewReader(text))
	for n := 1; s.Scan(); n++ {
		line := strings.TrimSpace(s.Text())
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		fields := strings.Fields(line)
		if len(fields) < 2 || fields[0] != "ed25519" {
			return nil, fmt.Errorf("%d: expected \"ed25519 <key> [comment]\"", n)
		}
		pub, err := Decode(fields[1])
		if err != nil {
			return nil, fmt.Errorf("%d: %w", n, err)
		}
		out = append(out, pub)
	}
	return out, s.Err()
}
