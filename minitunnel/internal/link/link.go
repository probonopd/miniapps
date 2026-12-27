// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

// Package link is the direct, encrypted connection between the PC and a device: WebRTC (pion) with ICE through both
// routers (STUN only, no relay server) and DTLS, carrying one data channel per adb connection. The offer and the
// answer are exchanged by the caller through signed signaling (package signal); that is what binds the DTLS
// certificates of both ends, so this package trusts the SDP it is given.
package link

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"sync"
	"time"

	"github.com/pion/datachannel"
	"github.com/pion/webrtc/v4"
)

// Label of the data channels that carry adb; a device opens nothing else.
const LabelADB = "adb"

// The channel that is created with the offer, so that SCTP is part of it; it carries nothing.
const labelControl = "control"

// Writes are split into chunks of this size, and wait while this much is buffered: an adb push of a large file
// must not pile up in memory faster than the link sends it.
const (
	chunk       = 16 * 1024
	maxMessage  = 64 * 1024
	bufferHigh  = 1 << 20
	bufferLow   = 256 * 1024
	gatherLimit = 25 * time.Second
)

// ErrGathering: ICE address gathering did not finish in time. Usually a slow or briefly unreachable public STUN
// server; a fresh attempt commonly succeeds, so it is worth a retry.
var ErrGathering = errors.New("gathering addresses took too long")

// Peer is one end of a link.
type Peer struct {
	pc        *webrtc.PeerConnection
	connected chan struct{}
	failed    chan struct{}
	once      sync.Once
	failOnce  sync.Once
	channels  chan *Channel
}

func api() (*webrtc.API, error) {
	s := webrtc.SettingEngine{}
	// The channels are used as byte streams, without pion's message callbacks.
	s.DetachDataChannels()
	s.SetNetworkTypes([]webrtc.NetworkType{webrtc.NetworkTypeUDP4, webrtc.NetworkTypeUDP6})
	if InterfacesFile != "" {
		n, err := newAppNet(InterfacesFile)
		if err != nil {
			return nil, err
		}
		s.SetNet(n)
	}
	return webrtc.NewAPI(webrtc.WithSettingEngine(s)), nil
}

func newPeer(stun []string) (*Peer, error) {
	var servers []webrtc.ICEServer
	for _, s := range stun {
		servers = append(servers, webrtc.ICEServer{URLs: []string{"stun:" + s}})
	}
	a, err := api()
	if err != nil {
		return nil, err
	}
	pc, err := a.NewPeerConnection(webrtc.Configuration{ICEServers: servers})
	if err != nil {
		return nil, err
	}
	p := &Peer{pc: pc, connected: make(chan struct{}), failed: make(chan struct{}), channels: make(chan *Channel, 4)}
	pc.OnConnectionStateChange(func(s webrtc.PeerConnectionState) {
		switch s {
		case webrtc.PeerConnectionStateConnected:
			p.once.Do(func() { close(p.connected) })
		case webrtc.PeerConnectionStateFailed, webrtc.PeerConnectionStateClosed, webrtc.PeerConnectionStateDisconnected:
			p.failOnce.Do(func() { close(p.failed) })
		}
	})
	return p, nil
}

// complete waits until all candidates are gathered and returns the full local description (no trickle ICE: one
// signed message each way is all the signaling there is).
func (p *Peer) complete() (string, error) {
	done := webrtc.GatheringCompletePromise(p.pc)
	select {
	case <-done:
	case <-time.After(gatherLimit):
		return "", ErrGathering
	}
	return p.pc.LocalDescription().SDP, nil
}

// Offer starts the PC's end: the SDP to send to the device.
func Offer(stun []string) (*Peer, string, error) {
	p, err := newPeer(stun)
	if err != nil {
		return nil, "", err
	}
	if _, err := p.pc.CreateDataChannel(labelControl, nil); err != nil {
		p.Close()
		return nil, "", err
	}
	offer, err := p.pc.CreateOffer(nil)
	if err == nil {
		err = p.pc.SetLocalDescription(offer)
	}
	if err != nil {
		p.Close()
		return nil, "", err
	}
	sdp, err := p.complete()
	if err != nil {
		p.Close()
		return nil, "", err
	}
	return p, sdp, nil
}

// Accept gives the PC's end the device's answer.
func (p *Peer) Accept(answer string) error {
	return p.pc.SetRemoteDescription(webrtc.SessionDescription{Type: webrtc.SDPTypeAnswer, SDP: answer})
}

// Answer starts the device's end from the PC's offer: the SDP to send back. Channels the PC opens come out of
// Channels(), all of them, whatever their label: the caller decides which to use.
func Answer(stun []string, offer string) (*Peer, string, error) {
	p, err := newPeer(stun)
	if err != nil {
		return nil, "", err
	}
	p.pc.OnDataChannel(func(dc *webrtc.DataChannel) {
		// The PC's control channel only made the offer negotiate data channels: it is not for the caller.
		if dc.Label() == labelControl {
			return
		}
		dc.OnOpen(func() {
			c, err := wrap(dc)
			if err != nil {
				dc.Close()
				return
			}
			select {
			case p.channels <- c:
			default:
				// Nobody takes it: more channels at once than the device serves.
				c.Close()
			}
		})
	})
	err = p.pc.SetRemoteDescription(webrtc.SessionDescription{Type: webrtc.SDPTypeOffer, SDP: offer})
	var answer webrtc.SessionDescription
	if err == nil {
		answer, err = p.pc.CreateAnswer(nil)
	}
	if err == nil {
		err = p.pc.SetLocalDescription(answer)
	}
	if err != nil {
		p.Close()
		return nil, "", err
	}
	sdp, err := p.complete()
	if err != nil {
		p.Close()
		return nil, "", err
	}
	return p, sdp, nil
}

// WaitConnected waits for the encrypted connection (ICE and DTLS done).
func (p *Peer) WaitConnected(ctx context.Context) error {
	select {
	case <-p.connected:
		return nil
	case <-p.failed:
		return errors.New("no direct connection could be made")
	case <-ctx.Done():
		return fmt.Errorf("no direct connection: %w", ctx.Err())
	}
}

// Done is closed when the connection has failed or was closed.
func (p *Peer) Done() <-chan struct{} { return p.failed }

// Channels are the channels the other end opened.
func (p *Peer) Channels() <-chan *Channel { return p.channels }

// Open opens a channel to the other end (the PC, one per adb connection).
func (p *Peer) Open(ctx context.Context, label string) (*Channel, error) {
	dc, err := p.pc.CreateDataChannel(label, nil)
	if err != nil {
		return nil, err
	}
	opened := make(chan struct{})
	dc.OnOpen(func() { close(opened) })
	select {
	case <-opened:
	case <-p.failed:
		return nil, errors.New("connection lost")
	case <-ctx.Done():
		dc.Close()
		return nil, ctx.Err()
	}
	return wrap(dc)
}

// Close ends the connection and all its channels.
func (p *Peer) Close() error {
	return p.pc.Close()
}

// Channel is one data channel as a byte stream, with flow control on writing.
type Channel struct {
	Label string
	dc    *webrtc.DataChannel
	rwc   datachannel.ReadWriteCloser
	low   chan struct{}
	// A data channel delivers whole messages; what a Read could not take yet waits here, so the channel behaves as
	// a byte stream like TCP (adb, io.ReadFull with small buffers).
	pending []byte
	buf     []byte
}

func wrap(dc *webrtc.DataChannel) (*Channel, error) {
	rwc, err := dc.Detach()
	if err != nil {
		return nil, err
	}
	c := &Channel{Label: dc.Label(), dc: dc, rwc: rwc, low: make(chan struct{}, 1)}
	dc.SetBufferedAmountLowThreshold(bufferLow)
	dc.OnBufferedAmountLow(func() {
		select {
		case c.low <- struct{}{}:
		default:
		}
	})
	return c, nil
}

func (c *Channel) Read(b []byte) (int, error) {
	if len(c.pending) == 0 {
		if c.buf == nil {
			c.buf = make([]byte, maxMessage)
		}
		n, err := c.rwc.Read(c.buf)
		if n == 0 {
			return 0, err
		}
		c.pending = c.buf[:n]
	}
	n := copy(b, c.pending)
	c.pending = c.pending[n:]
	return n, nil
}

func (c *Channel) Write(b []byte) (int, error) {
	written := 0
	for len(b) > 0 {
		for c.dc.BufferedAmount() > bufferHigh {
			select {
			case <-c.low:
			case <-time.After(time.Second):
				// Recheck: the signal may have come before this write started waiting.
			}
		}
		n := min(len(b), chunk)
		if _, err := c.rwc.Write(b[:n]); err != nil {
			return written, err
		}
		written += n
		b = b[n:]
	}
	return written, nil
}

func (c *Channel) Close() error {
	return c.rwc.Close()
}

// Bridge copies both ways between a channel and a TCP connection until either side ends, then closes both. activity
// is called for every piece of data (for the idle timer); it returns the bytes copied each way.
func Bridge(c *Channel, conn net.Conn, activity func()) (toConn, toChannel int64) {
	var wg sync.WaitGroup
	wg.Add(2)
	copyCounting := func(dst io.Writer, src io.Reader, n *int64) {
		defer wg.Done()
		buf := make([]byte, 64*1024)
		for {
			r, err := src.Read(buf)
			if r > 0 {
				activity()
				if _, werr := dst.Write(buf[:r]); werr != nil {
					break
				}
				*n += int64(r)
			}
			if err != nil {
				break
			}
		}
		// One direction ended: end both, so that the other copy returns too.
		c.Close()
		conn.Close()
	}
	go copyCounting(conn, c, &toConn)
	go copyCounting(c, conn, &toChannel)
	wg.Wait()
	return toConn, toChannel
}
