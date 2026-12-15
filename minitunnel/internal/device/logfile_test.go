// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package device

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestLogRotates(t *testing.T) {
	p := filepath.Join(t.TempDir(), LogFile)
	r, err := openRotating(p, 100)
	if err != nil {
		t.Fatal(err)
	}
	line := strings.Repeat("x", 39) + "\n"
	for i := 0; i < 7; i++ {
		if _, err := r.Write([]byte(line)); err != nil {
			t.Fatal(err)
		}
	}
	cur, _ := os.Stat(p)
	old, err := os.Stat(p + ".1")
	if err != nil {
		t.Fatalf("no old file: %v", err)
	}
	if cur.Size() > 100 || old.Size() > 100 {
		t.Fatalf("over the limit: %d and %d bytes", cur.Size(), old.Size())
	}
	if cur.Size()+old.Size() != 3*40 {
		t.Fatalf("kept %d + %d bytes, want the newest 120 in the two files", cur.Size(), old.Size())
	}
	// Reopened after a restart, it goes on counting from the file's size.
	r2, err := openRotating(p, 100)
	if err != nil {
		t.Fatal(err)
	}
	r2.Write([]byte(line))
	r2.Write([]byte(line))
	if cur, _ := os.Stat(p); cur.Size() > 100 {
		t.Fatalf("not counted from the existing size: %d bytes", cur.Size())
	}
}
