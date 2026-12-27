// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

// Package remote runs one shell command on the device over its own tunnel channel, without going through adb. The PC
// sends a command, the device runs it through its shell and streams the combined output back, ending with the exit
// code. The tunnel is already authenticated by the owner's key before any channel opens, so this grants the owner
// the same reach adb does, over a second channel that keeps working when the device's adbd does not, for example to
// restart a wedged adbd.
package remote

import (
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os/exec"
	"sync"
)

// Label is the channel label the device accepts for a command. A channel with any other unknown label is refused.
const Label = "exec"

// adb runs its shell commands through this same shell; matching it keeps "run" and "shell" behaving alike. A var so
// a test can point it at the host's shell.
var deviceShell = "/system/bin/sh"

const (
	// A command line only; large enough for anything sensible and a cap against a misbehaving peer.
	maxRequest = 1 << 16
	kindOutput = 'o'
	kindExit   = 'x'
)

type request struct {
	Cmd string `json:"cmd"`
}

func writeFrame(w io.Writer, kind byte, payload []byte) error {
	var hdr [5]byte
	hdr[0] = kind
	binary.BigEndian.PutUint32(hdr[1:], uint32(len(payload)))
	if _, err := w.Write(hdr[:]); err != nil {
		return err
	}
	if len(payload) > 0 {
		_, err := w.Write(payload)
		return err
	}
	return nil
}

// frameWriter turns each Write into one output frame. os/exec may give stdout and stderr to it from two goroutines,
// so it is locked.
type frameWriter struct {
	mu sync.Mutex
	w  io.Writer
}

func (f *frameWriter) Write(b []byte) (int, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if err := writeFrame(f.w, kindOutput, b); err != nil {
		return 0, err
	}
	return len(b), nil
}

// Serve, on the device, reads one command from rw, runs it through the device shell, streams its combined output
// back and ends with the exit code. It closes rw when done.
func Serve(rw io.ReadWriteCloser) error {
	defer rw.Close()
	var n uint32
	if err := binary.Read(rw, binary.BigEndian, &n); err != nil {
		return fmt.Errorf("read request length: %w", err)
	}
	if n == 0 || n > maxRequest {
		return fmt.Errorf("request length %d out of range", n)
	}
	raw := make([]byte, n)
	if _, err := io.ReadFull(rw, raw); err != nil {
		return fmt.Errorf("read request: %w", err)
	}
	var req request
	if err := json.Unmarshal(raw, &req); err != nil {
		return fmt.Errorf("bad request: %w", err)
	}
	if req.Cmd == "" {
		return errors.New("empty command")
	}
	fw := &frameWriter{w: rw}
	cmd := exec.Command(deviceShell, "-c", req.Cmd)
	cmd.Stdout = fw
	cmd.Stderr = fw
	code := 0
	if err := cmd.Run(); err != nil {
		var ee *exec.ExitError
		if errors.As(err, &ee) {
			code = ee.ExitCode()
		} else {
			// The shell could not be started at all; report why as output so the owner sees it, with a nonzero code.
			fw.Write([]byte(fmt.Sprintf("minitunnel: %v\n", err)))
			code = 127
		}
	}
	var buf [4]byte
	binary.BigEndian.PutUint32(buf[:], uint32(code))
	return writeFrame(rw, kindExit, buf[:])
}

// Do, on the PC, sends cmd, copies the device's combined output to out and returns the command's exit code.
func Do(rw io.ReadWriteCloser, cmd string, out io.Writer) (int, error) {
	raw, err := json.Marshal(request{Cmd: cmd})
	if err != nil {
		return 0, err
	}
	if len(raw) > maxRequest {
		return 0, errors.New("command too long")
	}
	if err := binary.Write(rw, binary.BigEndian, uint32(len(raw))); err != nil {
		return 0, err
	}
	if _, err := rw.Write(raw); err != nil {
		return 0, err
	}
	for {
		var hdr [5]byte
		if _, err := io.ReadFull(rw, hdr[:]); err != nil {
			if errors.Is(err, io.EOF) || errors.Is(err, io.ErrUnexpectedEOF) {
				return 0, errors.New("the command channel closed before the command finished")
			}
			return 0, err
		}
		length := binary.BigEndian.Uint32(hdr[1:])
		payload := make([]byte, length)
		if _, err := io.ReadFull(rw, payload); err != nil {
			return 0, err
		}
		switch hdr[0] {
		case kindOutput:
			if _, err := out.Write(payload); err != nil {
				return 0, err
			}
		case kindExit:
			if length != 4 {
				return 0, errors.New("bad exit frame")
			}
			return int(binary.BigEndian.Uint32(payload)), nil
		default:
			return 0, fmt.Errorf("unknown frame %q", hdr[0])
		}
	}
}
