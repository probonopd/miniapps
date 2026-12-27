// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package client

import (
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/ecdh"
	"crypto/ecdsa"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"encoding/hex"
	"errors"
	"fmt"
	"regexp"
	"strings"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/login"
)

// The call app (minicall) holds its own copy of the broker login in its private settings, which nobody but the app
// can write. It takes a new one in a broadcast that adb sends to the app's own receiver, by its component name:
// such a broadcast reaches that app and no other, whatever else is installed on the device, and its result comes
// back from the system. (A socket or a content provider's name can be taken by another app before the call app
// has it; a component of the package org.minicall cannot.) A broadcast is a command line, which other programs
// may see, so the login travels sealed: the PC and the app each make a key pair for this one login and exchange
// the public halves, and only the two can open what the PC then sends (LoginBox.java in minicall). The app tries
// the login by itself (log in, subscribe and publish on its own topic) and keeps its old one when that fails.
const (
	callPackage  = "org.minicall"
	callReceiver = callPackage + "/.LoginReceiver"
	callBoxLabel = "minicall login 1"
)

// CallAppPoll is how often the app is asked whether it has tried the login.
var CallAppPoll = 3 * time.Second

// callAppCheck refuses a login that the call app's settings cannot hold.
func callAppCheck(c login.Candidate) error {
	for _, v := range []string{c.User, c.Password} {
		// The app's settings format: a value ends at white space before a #, and is trimmed.
		if v != strings.TrimSpace(v) || strings.Contains(v, " #") || strings.Contains(v, "\t#") {
			return errors.New(`the call app's settings cannot hold a user name or password with a space at its ends or before a # (leave the call app alone with "callapp": false, or choose another)`)
		}
	}
	return nil
}

// callAppLines is what the app is sent: minicall.conf's own keys, and the id its answer names.
func callAppLines(id string, c login.Candidate) []byte {
	tls := "on"
	if !c.TLS {
		tls = "off"
	}
	return []byte(fmt.Sprintf("id=%s\nmqtt-host=%s\nmqtt-port=%d\nmqtt-user=%s\nmqtt-password=%s\nmqtt-tls=%s\n",
		id, c.Host, c.Port, c.User, c.Password, tls))
}

// callAppKey is this computer's key pair for one login, and its public half as the app reads it.
func callAppKey() (*ecdh.PrivateKey, []byte, error) {
	key, err := ecdh.P256().GenerateKey(rand.Reader)
	if err != nil {
		return nil, nil, err
	}
	pub, err := x509.MarshalPKIXPublicKey(key.PublicKey())
	return key, pub, err
}

// callAppSeal seals plain so that only the holder of the key pair behind appPub can open it.
func callAppSeal(key *ecdh.PrivateKey, appPub, plain []byte) ([]byte, error) {
	parsed, err := x509.ParsePKIXPublicKey(appPub)
	if err != nil {
		return nil, err
	}
	ec, ok := parsed.(*ecdsa.PublicKey)
	if !ok {
		return nil, errors.New("not an elliptic curve key")
	}
	theirs, err := ec.ECDH()
	if err != nil {
		return nil, err
	}
	secret, err := key.ECDH(theirs)
	if err != nil {
		return nil, err
	}
	sum := sha256.Sum256(append(secret, callBoxLabel...))
	block, err := aes.NewCipher(sum[:])
	if err != nil {
		return nil, err
	}
	gcm, err := cipher.NewGCM(block)
	if err != nil {
		return nil, err
	}
	nonce := make([]byte, gcm.NonceSize())
	if _, err := rand.Read(nonce); err != nil {
		return nil, err
	}
	return gcm.Seal(nonce, nonce, plain, nil), nil
}

var broadcastData = regexp.MustCompile(`Broadcast completed: result=1, data="([0-9a-f]*)"`)

// callAppAsk sends one broadcast to the app's receiver and returns its answer. Everything in the command line is
// hex and none of it is a secret.
func (r *loginRun) callAppAsk(ctx context.Context, op, name, value string) (string, error) {
	// Also when the app was never started since it was installed or stopped: Android keeps broadcasts from such
	// an app otherwise.
	out, err := r.o.Shell(ctx, r.t.Addr, "am broadcast --include-stopped-packages -n "+callReceiver+" --es op "+op+
		" --es "+name+" "+value)
	if err != nil {
		return "", fmt.Errorf("adb: %s: %w", out, err)
	}
	m := broadcastData.FindStringSubmatch(out)
	if m == nil {
		return "", errors.New("the call app does not answer (too old for this); its login is unchanged")
	}
	data, err := hex.DecodeString(m[1])
	if err != nil {
		return "", err
	}
	return string(data), nil
}

// callApp gives the new login to the call app on the device. skipped: the device has none, or it uses no broker.
// installed is what the device said about having one (login.CallAppYes, or empty when it could not tell).
func (r *loginRun) callApp(c login.Candidate, installed string) (skipped bool, detail string, err error) {
	if r.o.Shell == nil || r.t == nil {
		return false, "", errors.New("no adb connection through the tunnel")
	}
	if err := callAppCheck(c); err != nil {
		return false, "", err
	}
	ctx, cancel := context.WithTimeout(r.ctx, CallAppLimit)
	defer cancel()
	if installed != login.CallAppYes {
		out, err := r.o.Shell(ctx, r.t.Addr, "pm path "+callPackage)
		if err != nil {
			return false, "", fmt.Errorf("adb: %s: %w", out, err)
		}
		if !strings.Contains(out, "package:") {
			return true, "no call app on the device", nil
		}
	}
	key, pub, err := callAppKey()
	if err != nil {
		return false, "", err
	}
	answer, err := r.callAppAsk(ctx, "key", "pub", hex.EncodeToString(pub))
	if err != nil {
		return false, "", err
	}
	appPub, err := hex.DecodeString(strings.TrimPrefix(answer, "key "))
	if err != nil || !strings.HasPrefix(answer, "key ") {
		return false, "", fmt.Errorf("the call app gave no key (%s); its login is unchanged", answer)
	}
	box, err := callAppSeal(key, appPub, callAppLines(r.id, c))
	if err != nil {
		return false, "", fmt.Errorf("the call app's key: %w", err)
	}
	if answer, err = r.callAppAsk(ctx, "login", "box", hex.EncodeToString(box)); err != nil {
		return false, "", err
	}
	if answer != "taken" {
		return false, "", fmt.Errorf("the call app did not take the login (%s); its login is unchanged", answer)
	}
	for {
		select {
		case <-ctx.Done():
			if r.ctx.Err() != nil {
				return false, "", r.ctx.Err()
			}
			return false, "", fmt.Errorf("the call app did not say within %s what became of the new login", CallAppLimit)
		case <-time.After(CallAppPoll):
		}
		answer, err := r.callAppAsk(ctx, "result", "id", r.id)
		if err != nil {
			return false, "", err
		}
		verdict, rest, _ := strings.Cut(answer, " ")
		id, reason, _ := strings.Cut(rest, " ")
		if id != r.id {
			return false, "", fmt.Errorf("the call app answers something else (%s)", answer)
		}
		switch verdict {
		case "wait":
		case "ok":
			return false, "the call app uses the new login", nil
		case "skip":
			return true, "the call app: " + reason, nil
		case "fail":
			return false, "", fmt.Errorf("the call app keeps its old login: %s", reason)
		default:
			return false, "", fmt.Errorf("the call app lost the login before it had tried it (%s); its login is unchanged", answer)
		}
	}
}
