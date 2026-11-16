// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package link

import (
	"bytes"
	"context"
	"crypto/rand"
	"crypto/sha256"
	"io"
	"net"
	"testing"
	"time"
)

// Two ends on this machine, a channel bridged to a TCP server on the "device" side, 8 MB each way.
func TestLargeTransferBothWays(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
	defer cancel()
	pc, offer, err := Offer(nil)
	if err != nil {
		t.Fatal(err)
	}
	defer pc.Close()
	dev, answer, err := Answer(nil, offer)
	if err != nil {
		t.Fatal(err)
	}
	defer dev.Close()
	if err := pc.Accept(answer); err != nil {
		t.Fatal(err)
	}
	if err := pc.WaitConnected(ctx); err != nil {
		t.Fatal(err)
	}

	// The "adbd": answers with the SHA-256 of what it got, then sends 8 MB of its own.
	ln, _ := net.Listen("tcp", "127.0.0.1:0")
	defer ln.Close()
	payload := make([]byte, 8<<20)
	rand.Read(payload)
	reply := make([]byte, 8<<20)
	rand.Read(reply)
	go func() {
		conn, err := ln.Accept()
		if err != nil {
			return
		}
		defer conn.Close()
		got := make([]byte, len(payload))
		io.ReadFull(conn, got)
		sum := sha256.Sum256(got)
		conn.Write(sum[:])
		conn.Write(reply)
	}()
	go func() {
		c := <-dev.Channels()
		conn, err := net.Dial("tcp", ln.Addr().String())
		if err != nil {
			c.Close()
			return
		}
		Bridge(c, conn, func() {})
	}()

	c, err := pc.Open(ctx, LabelADB)
	if err != nil {
		t.Fatal(err)
	}
	go c.Write(payload)
	sum := make([]byte, 32)
	if _, err := io.ReadFull(c, sum); err != nil {
		t.Fatal(err)
	}
	want := sha256.Sum256(payload)
	if !bytes.Equal(sum, want[:]) {
		t.Fatal("the far end got other bytes")
	}
	got := make([]byte, len(reply))
	if _, err := io.ReadFull(c, got); err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(got, reply) {
		t.Fatal("the reply came back changed")
	}
}
