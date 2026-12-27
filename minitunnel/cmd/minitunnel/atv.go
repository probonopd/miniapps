// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package main

// A small client for the Android TV Remote v2 protocol (the "_androidtvremote2._tcp" service a Google TV
// publishes). It lets minitv, an ordinary app that may not inject key events itself, work the TV's power and
// volume: minitv runs this against the TV's own address, the service injects the key with system rights, and so
// the app-uid wall is never touched. Pairing (port 6467) trusts this client's self-signed certificate once; the
// remote channel (port 6466) then sends key codes. Standby, wake and volume are key codes; deep standby, a full
// power off and a reboot have no equivalent here and still need adb.
//
// The two protobuf schemas (polo.proto for pairing, remotemessage.proto for the remote channel) are encoded by
// hand: the handful of messages used need only varints and length-delimited fields, and both streams delimit each
// message with a protobuf varint of its length. Field numbers and the pairing-secret hash follow the schemas and
// Home Assistant's androidtvremote2 library.

import (
	"bufio"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/binary"
	"encoding/hex"
	"encoding/pem"
	"errors"
	"fmt"
	"io"
	"math/big"
	"net"
	"os"
	"strconv"
	"strings"
	"time"
)

const (
	atvPairPort   = "6467"
	atvRemotePort = "6466"
	// The remote features this client offers: PING | KEY | POWER | VOLUME | APP_LINK.
	atvFeatures = 1 | 2 | 32 | 64 | 512
)

func atvCmd(args []string) error {
	if len(args) < 1 {
		return errors.New("usage: minitunnel atv pair|key ...")
	}
	switch args[0] {
	case "pair":
		switch len(args) {
		case 3:
			return atvPair(args[1], args[2], "")
		case 4:
			return atvPair(args[1], args[2], args[3])
		default:
			return errors.New("usage: minitunnel atv pair HOST CERTFILE [CODEFILE]")
		}
	case "key":
		if len(args) < 4 {
			return errors.New("usage: minitunnel atv key HOST CERTFILE CODE...")
		}
		return atvKey(args[1], args[2], args[3:])
	default:
		return fmt.Errorf("unknown atv command %q", args[0])
	}
}

// --- minimal protobuf wire encoding (only the field types these messages use) ---

func pbUvarint(dst []byte, v uint64) []byte {
	for v >= 0x80 {
		dst = append(dst, byte(v)|0x80)
		v >>= 7
	}
	return append(dst, byte(v))
}

func pbVarint(dst []byte, field int, v uint64) []byte {
	dst = pbUvarint(dst, uint64(field)<<3) // wire type 0
	return pbUvarint(dst, v)
}

func pbLen(dst []byte, field int, b []byte) []byte {
	dst = pbUvarint(dst, uint64(field)<<3|2) // wire type 2
	dst = pbUvarint(dst, uint64(len(b)))
	return append(dst, b...)
}

func pbString(dst []byte, field int, s string) []byte {
	return pbLen(dst, field, []byte(s))
}

type pbField struct {
	num  int
	wire int
	v    uint64
	data []byte
}

func pbFields(b []byte) ([]pbField, error) {
	var out []pbField
	i := 0
	for i < len(b) {
		tag, n := binary.Uvarint(b[i:])
		if n <= 0 {
			return nil, errors.New("bad field tag")
		}
		i += n
		f := pbField{num: int(tag >> 3), wire: int(tag & 7)}
		switch f.wire {
		case 0:
			v, n := binary.Uvarint(b[i:])
			if n <= 0 {
				return nil, errors.New("bad varint")
			}
			f.v = v
			i += n
		case 2:
			l, n := binary.Uvarint(b[i:])
			if n <= 0 {
				return nil, errors.New("bad length")
			}
			i += n
			if l > uint64(len(b)-i) {
				return nil, errors.New("truncated length-delimited field")
			}
			f.data = b[i : i+int(l)]
			i += int(l)
		case 5:
			if i+4 > len(b) {
				return nil, errors.New("truncated 32-bit field")
			}
			f.data = b[i : i+4]
			i += 4
		case 1:
			if i+8 > len(b) {
				return nil, errors.New("truncated 64-bit field")
			}
			f.data = b[i : i+8]
			i += 8
		default:
			return nil, fmt.Errorf("unknown wire type %d", f.wire)
		}
		out = append(out, f)
	}
	return out, nil
}

func pbGet(fields []pbField, num int) (pbField, bool) {
	for _, f := range fields {
		if f.num == num {
			return f, true
		}
	}
	return pbField{}, false
}

func pbHas(fields []pbField, num int) bool {
	_, ok := pbGet(fields, num)
	return ok
}

// --- message framing (a varint length prefix, then the serialized message) ---

func atvWrite(conn net.Conn, body []byte) error {
	var hdr [binary.MaxVarintLen64]byte
	n := binary.PutUvarint(hdr[:], uint64(len(body)))
	if _, err := conn.Write(append(hdr[:n], body...)); err != nil {
		return err
	}
	return nil
}

func atvRead(r *bufio.Reader) ([]byte, error) {
	l, err := binary.ReadUvarint(r)
	if err != nil {
		return nil, err
	}
	body := make([]byte, int(l))
	if _, err := io.ReadFull(r, body); err != nil {
		return nil, err
	}
	return body, nil
}

// --- TLS with a self-signed client certificate ---

func atvTLSConfig(cert tls.Certificate) *tls.Config {
	// The TV presents a self-signed certificate that pairing pins, not a CA chain, so the chain is not verified.
	return &tls.Config{
		Certificates:       []tls.Certificate{cert},
		InsecureSkipVerify: true,
		MinVersion:         tls.VersionTLS12,
	}
}

func atvGenerateCert() (tls.Certificate, *rsa.PrivateKey, []byte, error) {
	key, err := rsa.GenerateKey(rand.Reader, 2048)
	if err != nil {
		return tls.Certificate{}, nil, nil, err
	}
	serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 128))
	if err != nil {
		return tls.Certificate{}, nil, nil, err
	}
	// The remote service (port 6466) validates the client certificate as a self-signed trust anchor, so it must be
	// marked a CA and carry no restrictive key-usage; a plain client-auth leaf is refused there (the handshake just
	// ends in EOF), even though pairing on 6467 accepts it. This matches the reference androidtvremote2 client.
	tmpl := x509.Certificate{
		SerialNumber:          serial,
		Subject:               pkix.Name{CommonName: "atvremote"},
		DNSNames:              []string{"atvremote"},
		NotBefore:             time.Now().Add(-time.Hour),
		NotAfter:              time.Now().AddDate(20, 0, 0),
		IsCA:                  true,
		MaxPathLen:            0,
		MaxPathLenZero:        true,
		BasicConstraintsValid: true,
	}
	der, err := x509.CreateCertificate(rand.Reader, &tmpl, &tmpl, &key.PublicKey, key)
	if err != nil {
		return tls.Certificate{}, nil, nil, err
	}
	certPEM := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})
	keyPEM := pem.EncodeToMemory(&pem.Block{Type: "RSA PRIVATE KEY", Bytes: x509.MarshalPKCS1PrivateKey(key)})
	both := append(append([]byte{}, certPEM...), keyPEM...)
	tc, err := tls.X509KeyPair(certPEM, keyPEM)
	if err != nil {
		return tls.Certificate{}, nil, nil, err
	}
	return tc, key, both, nil
}

func atvLoadCert(path string) (tls.Certificate, error) {
	both, err := os.ReadFile(path)
	if err != nil {
		return tls.Certificate{}, err
	}
	// Certificate and key are in the one file; X509KeyPair finds the right block in each argument.
	return tls.X509KeyPair(both, both)
}

// atvHost resolves "self" (or "") to this device's own address on the route out, where its remote service listens
// (the service does not answer on loopback). net.InterfaceAddrs reads this from netlink, which an Android app uid
// may not; connecting a UDP socket needs no netlink and sends nothing, yet its local address is that same address.
func atvHost(h string) (string, error) {
	if h != "self" && h != "" {
		return h, nil
	}
	c, err := net.Dial("udp", "8.8.8.8:80")
	if err != nil {
		return "", err
	}
	defer c.Close()
	addr, ok := c.LocalAddr().(*net.UDPAddr)
	if !ok || addr.IP.IsLoopback() {
		return "", errors.New("no route to find this device's own address")
	}
	return addr.IP.String(), nil
}

// atvOuter wraps a pairing payload in an OuterMessage with the required protocol_version (field 1) and the OK
// status (field 2); field is the payload's number in OuterMessage.
func atvOuter(field int, sub []byte) []byte {
	b := pbVarint(nil, 1, 2) // protocol_version = 2
	b = pbVarint(b, 2, 200)  // status = STATUS_OK
	b = pbLen(b, field, sub)
	return b
}

func atvExpect(r *bufio.Reader, field int) error {
	body, err := atvRead(r)
	if err != nil {
		return err
	}
	fields, err := pbFields(body)
	if err != nil {
		return err
	}
	if st, ok := pbGet(fields, 2); ok && st.v != 200 {
		return fmt.Errorf("pairing refused with status %d", st.v)
	}
	if !pbHas(fields, field) {
		return fmt.Errorf("unexpected pairing message, wanted field %d", field)
	}
	return nil
}

// atvReadCode gets the 6-character code the TV shows. With no code file it reads a line from stdin (for a person at
// a shell); with one it polls that file, which lets a caller that cannot hold the process (an Android app across two
// messages) hand the code over by writing the file.
func atvReadCode(codefile string) (string, error) {
	if codefile == "" {
		line, err := bufio.NewReader(os.Stdin).ReadString('\n')
		if err != nil {
			return "", fmt.Errorf("reading the code: %w", err)
		}
		return strings.TrimSpace(line), nil
	}
	deadline := time.Now().Add(110 * time.Second)
	for time.Now().Before(deadline) {
		if b, err := os.ReadFile(codefile); err == nil {
			if s := strings.TrimSpace(string(b)); s != "" {
				os.Remove(codefile)
				return s, nil
			}
		}
		time.Sleep(300 * time.Millisecond)
	}
	return "", errors.New("timed out waiting for the code")
}

func atvPair(host, certfile, codefile string) error {
	h, err := atvHost(host)
	if err != nil {
		return err
	}
	cert, key, both, err := atvGenerateCert()
	if err != nil {
		return err
	}
	conn, err := tls.Dial("tcp", net.JoinHostPort(h, atvPairPort), atvTLSConfig(cert))
	if err != nil {
		return fmt.Errorf("connecting to %s: %w", h, err)
	}
	defer conn.Close()
	conn.SetDeadline(time.Now().Add(3 * time.Minute))
	r := bufio.NewReader(conn)

	// PairingRequest: service_name (1), client_name (2).
	req := pbString(nil, 1, "androidtv-remote")
	req = pbString(req, 2, "minitv")
	if err := atvWrite(conn, atvOuter(10, req)); err != nil {
		return err
	}
	if err := atvExpect(r, 11); err != nil { // PairingRequestAck
		return err
	}

	// Options: input_encodings (1) = [{type (1) = HEXADECIMAL (3), symbol_length (2) = 6}], preferred_role (3) = INPUT (1).
	enc := pbVarint(nil, 1, 3)
	enc = pbVarint(enc, 2, 6)
	opts := pbLen(nil, 1, enc)
	opts = pbVarint(opts, 3, 1)
	if err := atvWrite(conn, atvOuter(20, opts)); err != nil {
		return err
	}
	if err := atvExpect(r, 20); err != nil { // Options (the server's)
		return err
	}

	// Configuration: encoding (1) = {HEXADECIMAL, 6}, client_role (2) = INPUT (1).
	cfgEnc := pbVarint(nil, 1, 3)
	cfgEnc = pbVarint(cfgEnc, 2, 6)
	cfg := pbLen(nil, 1, cfgEnc)
	cfg = pbVarint(cfg, 2, 1)
	if err := atvWrite(conn, atvOuter(30, cfg)); err != nil {
		return err
	}
	if err := atvExpect(r, 31); err != nil { // ConfigurationAck; the TV now shows the code
		return err
	}

	// The code is shown on the TV. "CODE?" on stdout asks the caller (minitv) for it; progress goes to stderr.
	fmt.Fprintln(os.Stderr, "minitunnel: the TV is showing a 6-character code")
	fmt.Println("CODE?")
	code, err := atvReadCode(codefile)
	if err != nil {
		return err
	}
	secret, err := atvSecret(code, &key.PublicKey, conn)
	if err != nil {
		return err
	}
	if err := atvWrite(conn, atvOuter(40, pbLen(nil, 1, secret))); err != nil { // Secret.secret (1)
		return err
	}
	if err := atvExpect(r, 41); err != nil { // SecretAck
		return err
	}

	if err := os.WriteFile(certfile, both, 0o600); err != nil {
		return err
	}
	fmt.Println("PAIRED")
	return nil
}

// atvSecret builds the pairing secret: SHA-256 of the client and server RSA public keys (modulus then exponent,
// each as minimal big-endian bytes) followed by the code's last two bytes. The code's first byte is a checksum of
// that hash's first byte, which guards against a mistyped code.
func atvSecret(code string, clientPub *rsa.PublicKey, conn *tls.Conn) ([]byte, error) {
	if len(code) != 6 {
		return nil, fmt.Errorf("the code must be 6 characters, got %d", len(code))
	}
	raw, err := hex.DecodeString(code)
	if err != nil {
		return nil, fmt.Errorf("the code must be hexadecimal: %w", err)
	}
	state := conn.ConnectionState()
	if len(state.PeerCertificates) == 0 {
		return nil, errors.New("the TV sent no certificate")
	}
	serverPub, ok := state.PeerCertificates[0].PublicKey.(*rsa.PublicKey)
	if !ok {
		return nil, errors.New("the TV's key is not RSA")
	}
	h := sha256.New()
	h.Write(clientPub.N.Bytes())
	h.Write(big.NewInt(int64(clientPub.E)).Bytes())
	h.Write(serverPub.N.Bytes())
	h.Write(big.NewInt(int64(serverPub.E)).Bytes())
	h.Write(raw[1:])
	sum := h.Sum(nil)
	if sum[0] != raw[0] {
		return nil, errors.New("the code does not match (mistyped?)")
	}
	return sum, nil
}

func atvKey(host, certfile string, codes []string) error {
	keyCodes := make([]uint64, 0, len(codes))
	for _, c := range codes {
		n, err := strconv.Atoi(c)
		if err != nil {
			return fmt.Errorf("key code %q is not a number", c)
		}
		keyCodes = append(keyCodes, uint64(n))
	}
	h, err := atvHost(host)
	if err != nil {
		return err
	}
	cert, err := atvLoadCert(certfile)
	if err != nil {
		return fmt.Errorf("reading %s (pair first?): %w", certfile, err)
	}
	conn, err := tls.Dial("tcp", net.JoinHostPort(h, atvRemotePort), atvTLSConfig(cert))
	if err != nil {
		return fmt.Errorf("connecting to %s: %w", h, err)
	}
	defer conn.Close()
	conn.SetDeadline(time.Now().Add(15 * time.Second))
	r := bufio.NewReader(conn)

	for {
		body, err := atvRead(r)
		if err != nil {
			return err
		}
		fields, err := pbFields(body)
		if err != nil {
			return err
		}
		switch {
		case pbHas(fields, 1): // RemoteConfigure: reply with our features and a device description
			code1 := uint64(atvFeatures)
			if cf, ok := pbGet(fields, 1); ok {
				if sub, err := pbFields(cf.data); err == nil {
					if c1, ok := pbGet(sub, 1); ok && c1.v != 0 {
						code1 &= c1.v
					}
				}
			}
			di := pbString(nil, 1, "minitv") // model
			di = pbString(di, 2, "miniapps") // vendor
			di = pbVarint(di, 3, 1)          // unknown1
			di = pbString(di, 4, "1")        // unknown2
			di = pbString(di, 5, "minitv")   // package_name
			di = pbString(di, 6, "1.0")      // app_version
			rc := pbVarint(nil, 1, code1)    // RemoteConfigure.code1
			rc = pbLen(rc, 2, di)            // RemoteConfigure.device_info
			if err := atvWrite(conn, pbLen(nil, 1, rc)); err != nil {
				return err
			}
		case pbHas(fields, 2): // RemoteSetActive: confirm the active features
			sa := pbVarint(nil, 1, uint64(atvFeatures))
			if err := atvWrite(conn, pbLen(nil, 2, sa)); err != nil {
				return err
			}
		case pbHas(fields, 8): // RemotePingRequest: pong with the same val1
			var val1 uint64
			if pr, ok := pbGet(fields, 8); ok {
				if sub, err := pbFields(pr.data); err == nil {
					if v, ok := pbGet(sub, 1); ok {
						val1 = v.v
					}
				}
			}
			if err := atvWrite(conn, pbLen(nil, 9, pbVarint(nil, 1, val1))); err != nil {
				return err
			}
		case pbHas(fields, 40): // RemoteStart: the TV is ready, so send the keys and finish
			for _, kc := range keyCodes {
				ki := pbVarint(nil, 1, kc) // RemoteKeyInject.key_code
				ki = pbVarint(ki, 2, 3)    // RemoteKeyInject.direction = SHORT
				if err := atvWrite(conn, pbLen(nil, 10, ki)); err != nil {
					return err
				}
			}
			// A moment for the TV to act on the keys before the connection closes.
			time.Sleep(500 * time.Millisecond)
			return nil
		}
	}
}
