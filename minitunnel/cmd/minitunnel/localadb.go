// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package main

// A tiny adb client, just enough to run one shell command against an adbd that is reachable as a plain TCP address
// and that has already authorized a key. It exists so the device can drive its own adbd (127.0.0.1:5555) and run
// commands as the shell user (uid 2000, in group input), which, unlike an ordinary app uid, may inject key events
// and use svc power. That is the only way an app on this device can work the TV's power: the app uid is blocked by
// SELinux, and the Android TV Remote service refuses a connection from the same device.
//
// Only the handshake, key authentication and a single shell stream are implemented. Authentication signs adbd's
// 20-byte token the way adb does: RSA PKCS#1 v1.5 with the token taken as a SHA-1 digest. The key must already be
// in the device's adb_keys (ro.adb.secure=1); an unknown key is refused with no prompt over TCP.

import (
	"crypto"
	"crypto/rand"
	"crypto/rsa"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/binary"
	"encoding/pem"
	"errors"
	"fmt"
	"io"
	"math/big"
	"net"
	"os"
	"strings"
	"time"
)

const (
	adbCNXN = 0x4e584e43
	adbAUTH = 0x48545541
	adbOPEN = 0x4e45504f
	adbOKAY = 0x59414b4f
	adbCLSE = 0x45534c43
	adbWRTE = 0x45545257
	adbSTLS = 0x534c5453

	adbAuthToken     = 1
	adbAuthSignature = 2
	adbVersion       = 0x01000001
	adbSTLSVersion   = 0x01000000
	adbMaxData       = 256 * 1024
)

// adbTLSCert wraps the adb key in a self-signed certificate for the start-TLS handshake Android 11 wireless
// debugging uses: the device trusts the key itself (from pairing), so a plain leaf certificate is enough.
func adbTLSCert(key *rsa.PrivateKey) (tls.Certificate, error) {
	tmpl := x509.Certificate{
		SerialNumber: big.NewInt(1),
		Subject:      pkix.Name{CommonName: "adb"},
		NotBefore:    time.Now().Add(-time.Hour),
		NotAfter:     time.Now().AddDate(10, 0, 0),
	}
	der, err := x509.CreateCertificate(rand.Reader, &tmpl, &tmpl, &key.PublicKey, key)
	if err != nil {
		return tls.Certificate{}, err
	}
	return tls.Certificate{Certificate: [][]byte{der}, PrivateKey: key}, nil
}

type adbMsg struct {
	cmd, arg0, arg1 uint32
	data            []byte
}

// adbChecksum is adb's payload check: the sum of the bytes (newer adbd ignores it, but it costs nothing to send).
func adbChecksum(b []byte) uint32 {
	var s uint32
	for _, c := range b {
		s += uint32(c)
	}
	return s
}

func adbSend(w io.Writer, cmd, arg0, arg1 uint32, data []byte) error {
	var h [24]byte
	binary.LittleEndian.PutUint32(h[0:], cmd)
	binary.LittleEndian.PutUint32(h[4:], arg0)
	binary.LittleEndian.PutUint32(h[8:], arg1)
	binary.LittleEndian.PutUint32(h[12:], uint32(len(data)))
	binary.LittleEndian.PutUint32(h[16:], adbChecksum(data))
	binary.LittleEndian.PutUint32(h[20:], cmd^0xffffffff)
	if _, err := w.Write(h[:]); err != nil {
		return err
	}
	if len(data) > 0 {
		_, err := w.Write(data)
		return err
	}
	return nil
}

func adbRecv(r io.Reader) (adbMsg, error) {
	var h [24]byte
	if _, err := io.ReadFull(r, h[:]); err != nil {
		return adbMsg{}, err
	}
	m := adbMsg{
		cmd:  binary.LittleEndian.Uint32(h[0:]),
		arg0: binary.LittleEndian.Uint32(h[4:]),
		arg1: binary.LittleEndian.Uint32(h[8:]),
	}
	n := binary.LittleEndian.Uint32(h[12:])
	if n > 0 {
		m.data = make([]byte, n)
		if _, err := io.ReadFull(r, m.data); err != nil {
			return adbMsg{}, err
		}
	}
	return m, nil
}

func loadAdbKey(path string) (*rsa.PrivateKey, error) {
	b, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	blk, _ := pem.Decode(b)
	if blk == nil {
		return nil, errors.New("the adb key is not PEM")
	}
	if k, err := x509.ParsePKCS8PrivateKey(blk.Bytes); err == nil {
		rk, ok := k.(*rsa.PrivateKey)
		if !ok {
			return nil, errors.New("the adb key is not RSA")
		}
		return rk, nil
	}
	return x509.ParsePKCS1PrivateKey(blk.Bytes)
}

func localAdbCmd(args []string) error {
	if len(args) < 3 {
		return errors.New("usage: minitunnel localadb ADDR KEYFILE CMD...")
	}
	addr, keyfile := args[0], args[1]
	shellCmd := strings.Join(args[2:], " ")
	key, err := loadAdbKey(keyfile)
	if err != nil {
		return err
	}
	conn, err := net.DialTimeout("tcp", addr, 10*time.Second)
	if err != nil {
		return err
	}
	defer conn.Close()
	conn.SetDeadline(time.Now().Add(20 * time.Second))
	banner := []byte("host::features=cmd,shell_v2\x00")

	// The connection starts in plaintext and may switch to TLS (wireless debugging) or use the RSA token challenge
	// (classic adb over TCP); rw is whichever transport is current.
	var rw io.ReadWriter = conn
	if err := adbSend(rw, adbCNXN, adbVersion, adbMaxData, banner); err != nil {
		return err
	}
	signed := false
	for {
		m, err := adbRecv(rw)
		if err != nil {
			return err
		}
		if m.cmd == adbCNXN {
			break
		}
		switch {
		case m.cmd == adbSTLS:
			if err := adbSend(rw, adbSTLS, adbSTLSVersion, 0, nil); err != nil {
				return err
			}
			cert, err := adbTLSCert(key)
			if err != nil {
				return err
			}
			// GetClientCertificate presents our certificate unconditionally; the default selection would withhold
			// it when the server's certificate request names CAs that do not match our self-signed issuer.
			tc := tls.Client(conn, &tls.Config{
				GetClientCertificate: func(*tls.CertificateRequestInfo) (*tls.Certificate, error) { return &cert, nil },
				InsecureSkipVerify:   true,
			})
			if err := tc.Handshake(); err != nil {
				return fmt.Errorf("adb TLS handshake: %w", err)
			}
			rw = tc
			// The device authenticates by the certificate key over TLS; it now sends its own CNXN.
		case m.cmd == adbAUTH && m.arg0 == adbAuthToken:
			if signed {
				return errors.New("the device did not authorize this adb key")
			}
			sig, err := rsa.SignPKCS1v15(rand.Reader, key, crypto.SHA1, m.data)
			if err != nil {
				return err
			}
			if err := adbSend(rw, adbAUTH, adbAuthSignature, 0, sig); err != nil {
				return err
			}
			signed = true
		}
	}

	const localID = 1
	if err := adbSend(rw, adbOPEN, localID, 0, []byte("shell:"+shellCmd+"\x00")); err != nil {
		return err
	}
	var remoteID uint32
	for {
		m, err := adbRecv(rw)
		if err != nil {
			if err == io.EOF {
				return nil
			}
			return err
		}
		switch m.cmd {
		case adbOKAY:
			remoteID = m.arg0
		case adbWRTE:
			os.Stdout.Write(m.data)
			// Acknowledge each write so adbd keeps sending.
			if err := adbSend(rw, adbOKAY, localID, remoteID, nil); err != nil {
				return err
			}
		case adbCLSE:
			adbSend(rw, adbCLSE, localID, m.arg0, nil)
			return nil
		}
	}
}
