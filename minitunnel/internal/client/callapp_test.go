// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package client

import (
	"bufio"
	"encoding/hex"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
)

// What this computer seals, the call app's own code opens (minicall's LoginBox.java, run here on the JVM), and
// nothing else: the two sides are written in two languages and must agree on every byte.
func TestTheCallAppOpensWhatThisComputerSeals(t *testing.T) {
	javac, err := exec.LookPath("javac")
	if err != nil {
		t.Skip("no javac")
	}
	src, err := filepath.Abs("../../../minicall")
	if err != nil {
		t.Fatal(err)
	}
	out := t.TempDir()
	if msg, err := exec.Command(javac, "-Xlint:all", "-Werror", "-encoding", "UTF-8", "-cp", out, "-d", out,
		filepath.Join(src, "java/org/minicall/LoginBox.java"), filepath.Join(src, "tests/LoginBoxPeer.java")).CombinedOutput(); err != nil {
		t.Fatalf("javac: %v\n%s", err, msg)
	}
	key, pub, err := callAppKey()
	if err != nil {
		t.Fatal(err)
	}
	app := exec.Command("java", "-cp", out, "org.minicall.LoginBoxPeer", hex.EncodeToString(pub))
	app.Stderr = os.Stderr
	in, _ := app.StdinPipe()
	stdout, _ := app.StdoutPipe()
	if err := app.Start(); err != nil {
		t.Fatal(err)
	}
	defer app.Wait()
	defer in.Close()
	lines := bufio.NewReader(stdout)
	line := func() string {
		l, err := lines.ReadString('\n')
		if err != nil {
			t.Fatalf("the app's side: %v", err)
		}
		return strings.TrimSpace(l)
	}
	appPub, err := hex.DecodeString(line())
	if err != nil {
		t.Fatal(err)
	}
	plain := "id=0123456789abcdef0123456789abcdef\nmqtt-password=p\u00e4ss w#rd=\n"
	box, err := callAppSeal(key, appPub, []byte(plain))
	if err != nil {
		t.Fatal(err)
	}
	if strings.Contains(string(box), "mqtt-password") {
		t.Fatal("the box holds the login in the clear")
	}
	io.WriteString(in, hex.EncodeToString(box)+"\n")
	if got, _ := hex.DecodeString(line()); string(got) != plain {
		t.Errorf("the app opened %q, want %q", got, plain)
	}
	// One changed bit, and a box sealed for another key pair.
	box[len(box)-1] ^= 1
	io.WriteString(in, hex.EncodeToString(box)+"\n")
	if got := line(); got != "refused" {
		t.Errorf("a changed box was opened: %s", got)
	}
	other, _, _ := callAppKey()
	box, _ = callAppSeal(other, appPub, []byte(plain))
	io.WriteString(in, hex.EncodeToString(box)+"\n")
	if got := line(); got != "refused" {
		t.Errorf("a box from another sender was opened: %s", got)
	}
}
