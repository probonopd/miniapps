// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package main

// minitunnel NAME set-login [--test-only]: change a device's broker login without losing the device. What goes in
// and what comes out is LOGIN-CONTRACT.md; the work is client.SetLogin.

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"os/signal"
	"strings"
	"syscall"
	"time"

	"github.com/probonopd/miniapps/minitunnel/internal/client"
	"github.com/probonopd/miniapps/minitunnel/internal/keys"
	"github.com/probonopd/miniapps/minitunnel/internal/login"
)

// Exit codes of set-login.
const (
	exitDone      = 0
	exitUnchanged = 1
	exitUsage     = 2
	exitPartly    = 3
	// Not in the first version of the contract: the commit was sent and the device could not be asked what
	// became of it. Neither "old login" (1) nor "new login" (3) would be true.
	exitUnknown = 4
)

// loginInput is the one JSON object on stdin. Pointers: a key that is left out must not count as false or 0 (no
// TLS, by a typing mistake).
type loginInput struct {
	Server     *string `json:"server"`
	Port       *int    `json:"port"`
	TLS        *bool   `json:"tls"`
	User       *string `json:"user"`
	Password   *string `json:"password"`
	Passphrase *string `json:"passphrase"`
	// Optional (an addition to the contract): false leaves the call app on the device alone. Default true.
	CallApp *bool `json:"callapp"`
}

// eventWriter writes the lines of the contract. No line may hold a secret, whatever a library put in an error.
type eventWriter struct {
	out     io.Writer
	secrets []string
}

func (w *eventWriter) clean(s string) string {
	for _, secret := range w.secrets {
		if secret != "" {
			s = strings.ReplaceAll(s, secret, "***")
		}
	}
	return strings.Join(strings.FieldsFunc(s, func(r rune) bool { return r == '\t' || r == '\n' || r == '\r' }), " ")
}

func (w *eventWriter) step(id, state, detail string) {
	fmt.Fprintf(w.out, "step\t%s\t%s\t%s\n", id, state, w.clean(detail))
}

func (w *eventWriter) result(word, text string) {
	fmt.Fprintf(w.out, "result\t%s\t%s\n", word, w.clean(text))
}

// setLoginCmd runs set-login and returns the exit code.
func setLoginCmd(name string, relay bool, args []string, stdin io.Reader, stdout, stderr io.Writer) int {
	w := &eventWriter{out: stdout}
	// Input that is refused gets no result line: nothing was begun that could have a result. The reason goes
	// where every other minitunnel command puts its errors.
	usage := func(format string, a ...any) int {
		fmt.Fprintln(stderr, "minitunnel:", w.clean(fmt.Sprintf(format, a...)))
		return exitUsage
	}
	testOnly := false
	for _, a := range args {
		if a != "--test-only" {
			return usage("usage: minitunnel NAME set-login [--test-only], with the login as JSON on stdin")
		}
		testOnly = true
	}
	if relay {
		// The password must travel in a direct, end-to-end encrypted tunnel; there is no relay to fall back on.
		return usage("set-login needs a direct connection to the device (no --relay)")
	}
	var in loginInput
	dec := json.NewDecoder(stdin)
	dec.DisallowUnknownFields()
	if err := dec.Decode(&in); err != nil {
		return usage("stdin: not the login as one JSON object (%v)", err)
	}
	if in.Server == nil || in.Port == nil || in.TLS == nil || in.User == nil || in.Password == nil || in.Passphrase == nil {
		return usage("stdin: server, port, tls, user, password and passphrase are all needed")
	}
	w.secrets = []string{*in.Password, *in.Passphrase}
	cand := login.Candidate{Host: *in.Server, Port: *in.Port, TLS: *in.TLS, User: *in.User, Password: *in.Password}
	if err := cand.Check(); err != nil {
		return usage("%v", err)
	}
	d, err := client.LoadDevice(name)
	if err != nil {
		return usage("%v", err)
	}
	p, err := ownerPath()
	if err != nil {
		return usage("%v", err)
	}
	k, err := keys.Load(p, *in.Passphrase)
	if errors.Is(err, os.ErrNotExist) {
		return usage("no owner key on this computer: minitunnel keygen")
	}
	if err != nil {
		return usage("owner key: %v", err)
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	sh := &tunnelShell{d: d}
	defer sh.close()
	out, text := client.SetLogin(ctx, k, d, cand, client.LoginOptions{
		TestOnly: testOnly,
		CallApp:  in.CallApp == nil || *in.CallApp,
		Shell:    sh.run,
		Emit:     w.step,
	})
	switch out {
	case client.LoginDone:
		w.result("ok", text)
		return exitDone
	case client.LoginPartly:
		w.result("changed-partly", text)
		return exitPartly
	case client.LoginUnknown:
		w.result("unknown", text)
		return exitUnknown
	}
	w.result("unchanged", text)
	return exitUnchanged
}

// tunnelShell reaches the device's shell through adb on a tunnel. The adb server is connected
// to the tunnel only when that is needed: most changes need none.
type tunnelShell struct {
	d    client.Device
	addr string
}

func (s *tunnelShell) attach(ctx context.Context, addr string) error {
	if s.addr == addr {
		return nil
	}
	if err := client.ConnectADB(ctx, client.RunADB, s.d, addr); err != nil {
		return err
	}
	s.addr = addr
	// The adb transport needs a moment to come up after connect.
	wctx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	exec.CommandContext(wctx, "adb", "-s", addr, "wait-for-device").Run()
	return nil
}

func (s *tunnelShell) run(ctx context.Context, addr string, script string) (string, error) {
	if err := s.attach(ctx, addr); err != nil {
		return "", err
	}
	out, err := exec.CommandContext(ctx, "adb", "-s", addr, "shell", script).CombinedOutput()
	return strings.TrimSpace(strings.ReplaceAll(string(out), "\r", "")), err
}

// close makes the adb server forget the tunnel's address, so that no later adb command uses a tunnel that is gone.
func (s *tunnelShell) close() {
	if s.addr != "" {
		exec.Command("adb", "disconnect", s.addr).Run()
	}
}
