// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

// usbvolume turns the hardware volume of every USB sound card to its maximum and unmutes it. Android's USB audio
// HAL never touches these mixer controls, so a device that powers up quiet (the projector's USB speaker) stays
// quiet however high Android's volume is; Android's own volume then does the turning down. Runs as root, from
// audioroute.sh, after every change of the sound cards (a replugged device starts at its own default again).
// The ALSA control ioctls are called directly: the projector has no tinymix, and this stays one static binary.
// The struct layouts are those of 32-bit ARM, the projector's userspace.
package main

import (
	"bytes"
	"encoding/binary"
	"errors"
	"fmt"
	"os"
	"regexp"
	"strings"
	"syscall"
	"unsafe"
)

const (
	// _IOWR('U', nr, size) for 32-bit ARM: snd_ctl_elem_info is 272 bytes, snd_ctl_elem_value 712.
	ioctlElemInfo  = 0xc1105511
	ioctlElemRead  = 0xc2c85512
	ioctlElemWrite = 0xc2c85513

	idSize      = 64
	ifaceMixer  = 2
	typeBoolean = 1
	typeInteger = 2
)

func ioctl(fd uintptr, req uintptr, buf []byte) error {
	if _, _, e := syscall.Syscall(syscall.SYS_IOCTL, fd, req, uintptr(unsafe.Pointer(&buf[0]))); e != 0 {
		return e
	}
	return nil
}

// usbCards lists the card numbers that /proc/asound/cards names USB-Audio.
func usbCards() ([]string, error) {
	b, err := os.ReadFile("/proc/asound/cards")
	if err != nil {
		return nil, err
	}
	var cards []string
	for _, m := range regexp.MustCompile(`(?m)^\s*(\d+) \[[^]]*\]: USB-Audio`).FindAllSubmatch(b, -1) {
		cards = append(cards, string(m[1]))
	}
	return cards, nil
}

func maxCard(card string) error {
	f, err := os.OpenFile("/dev/snd/controlC"+card, os.O_RDWR, 0)
	if err != nil {
		return err
	}
	defer f.Close()
	fd := f.Fd()
	le := binary.LittleEndian
	for numid := uint32(1); ; numid++ {
		info := make([]byte, 272)
		le.PutUint32(info[0:], numid)
		if err := ioctl(fd, ioctlElemInfo, info); err != nil {
			if errors.Is(err, syscall.ENOENT) {
				return nil
			}
			return fmt.Errorf("control %d: %w", numid, err)
		}
		iface := le.Uint32(info[4:])
		name := string(bytes.TrimRight(info[16:60], "\x00"))
		typ := le.Uint32(info[idSize:])
		count := le.Uint32(info[idSize+8:])
		var want int32
		switch {
		// "Mic Playback" and "Line Playback" route an input straight to the speaker (monitoring): left as they are.
		case strings.HasPrefix(name, "Mic ") || strings.HasPrefix(name, "Line "):
			continue
		case iface == ifaceMixer && typ == typeInteger && strings.HasSuffix(name, "Playback Volume"):
			want = int32(le.Uint32(info[84:])) // value.integer.max
		case iface == ifaceMixer && typ == typeBoolean && strings.HasSuffix(name, "Playback Switch"):
			want = 1 // on, not muted
		default:
			continue
		}
		val := make([]byte, 712)
		copy(val[:idSize], info[:idSize])
		if err := ioctl(fd, ioctlElemRead, val); err != nil {
			return fmt.Errorf("%s: read: %w", name, err)
		}
		changed := false
		for ch := uint32(0); ch < count; ch++ {
			off := 72 + 4*ch // value.integer.value[ch], after the id and the 8-aligned union
			if int32(le.Uint32(val[off:])) != want {
				le.PutUint32(val[off:], uint32(want))
				changed = true
			}
		}
		if !changed {
			continue
		}
		if err := ioctl(fd, ioctlElemWrite, val); err != nil {
			return fmt.Errorf("%s: write: %w", name, err)
		}
		fmt.Printf("card %s: %s = %d\n", card, name, want)
	}
}

func main() {
	cards, err := usbCards()
	if err != nil {
		fmt.Fprintln(os.Stderr, "usbvolume:", err)
		os.Exit(1)
	}
	failed := false
	for _, c := range cards {
		if err := maxCard(c); err != nil {
			fmt.Fprintf(os.Stderr, "usbvolume: card %s: %v\n", c, err)
			failed = true
		}
	}
	if failed {
		os.Exit(1)
	}
}
