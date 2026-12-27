// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package atomicfile

import (
	"errors"
	"os"
	"path/filepath"
	"testing"
)

type cut struct{}

// A power cut at either step leaves the whole old or the whole new content.
func TestWriteIsAllOrNothing(t *testing.T) {
	for _, step := range []string{"written", "renamed", ""} {
		p := filepath.Join(t.TempDir(), "f")
		if err := Write(p, []byte("old"), 0o600); err != nil {
			t.Fatal(err)
		}
		func() {
			defer func() {
				if r := recover(); r != nil {
					if _, ok := r.(cut); !ok {
						panic(r)
					}
				}
			}()
			err := WriteSteps(p, []byte("new content"), 0o600, func(s string) {
				if s == step {
					panic(cut{})
				}
			})
			if err != nil {
				t.Fatal(err)
			}
		}()
		got, err := os.ReadFile(p)
		if err != nil {
			t.Fatal(err)
		}
		want := "new content"
		if step == "written" {
			want = "old"
		}
		if string(got) != want {
			t.Errorf("cut at %q: %q, want %q", step, got, want)
		}
		if err := Clean(p); err != nil {
			t.Fatal(err)
		}
		if _, err := os.Stat(p + Suffix); !os.IsNotExist(err) {
			t.Errorf("cut at %q: %s left behind", step, Suffix)
		}
	}
}

func TestWriteSetsTheMode(t *testing.T) {
	p := filepath.Join(t.TempDir(), "f")
	os.WriteFile(p+Suffix, []byte("left behind"), 0o644)
	if err := Write(p, []byte("x"), 0o600); err != nil {
		t.Fatal(err)
	}
	info, _ := os.Stat(p)
	if info.Mode().Perm() != 0o600 {
		t.Errorf("mode %o", info.Mode().Perm())
	}
}

// After the rename the file is the new one, whatever becomes of flushing the directory: that failure has its own
// error, so that a caller does not take it for "nothing was written".
func TestAFailureAfterTheRenameIsNotAFailedWrite(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "d")
	os.Mkdir(dir, 0o700)
	p := filepath.Join(dir, "f")
	if err := Write(p, []byte("old"), 0o600); err != nil {
		t.Fatal(err)
	}
	moved := dir + ".moved"
	err := WriteSteps(p, []byte("new"), 0o600, func(step string) {
		if step == "renamed" {
			// The directory is gone from where flushing looks for it.
			os.Rename(dir, moved)
		}
	})
	if !errors.Is(err, ErrNotSynced) {
		t.Fatalf("error %v, want ErrNotSynced", err)
	}
	if got, _ := os.ReadFile(filepath.Join(moved, "f")); string(got) != "new" {
		t.Errorf("content %q, want the new one", got)
	}
	// A write that fails before the rename is not that error.
	err = Write(filepath.Join(dir, "missing", "f"), []byte("x"), 0o600)
	if err == nil || errors.Is(err, ErrNotSynced) {
		t.Errorf("a write into a directory that does not exist: %v", err)
	}
}
