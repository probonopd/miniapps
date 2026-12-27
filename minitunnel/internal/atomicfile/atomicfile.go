// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

// Package atomicfile replaces a file so that a reader, a crash or a power cut at any moment finds either the whole
// old content or the whole new one, never a part and never nothing.
package atomicfile

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
)

// Suffix of the file the new content is written to first. One fixed name: what a crash leaves behind is overwritten
// by the next write, and Clean finds it.
const Suffix = ".new"

// ErrNotSynced: the file has its new content, but the directory could not be flushed to the disk, so a power cut
// in the next seconds may bring the old content back. Not the same as a write that failed: every reader finds the
// new content from now on, and a caller that undid its own part would be out of step with the file.
var ErrNotSynced = errors.New("replaced, but not yet safe from a power cut")

// Write replaces path with data.
func Write(path string, data []byte, perm os.FileMode) error {
	return WriteSteps(path, data, perm, func(string) {})
}

// WriteSteps is Write that calls between after each step ("written": the new content is on disk under its other
// name; "renamed": it has the file's name), for the tests that cut the power there.
func WriteSteps(path string, data []byte, perm os.FileMode, between func(step string)) error {
	next := path + Suffix
	f, err := os.OpenFile(next, os.O_WRONLY|os.O_CREATE|os.O_TRUNC, perm)
	if err != nil {
		return err
	}
	if _, err = f.Write(data); err == nil {
		// Without this the rename can reach the disk before the content: an empty file after a power cut.
		err = f.Sync()
	}
	if cerr := f.Close(); err == nil {
		err = cerr
	}
	if err == nil {
		// An older file's mode would otherwise stay (O_CREATE sets it for a new file only).
		err = os.Chmod(next, perm)
	}
	if err != nil {
		os.Remove(next)
		return err
	}
	between("written")
	if err := os.Rename(next, path); err != nil {
		os.Remove(next)
		return err
	}
	between("renamed")
	if err := syncDir(filepath.Dir(path)); err != nil {
		return fmt.Errorf("%w: %v", ErrNotSynced, err)
	}
	return nil
}

// Clean removes what a Write of path left behind when it was cut short.
func Clean(path string) error {
	err := os.Remove(path + Suffix)
	if os.IsNotExist(err) {
		return nil
	}
	return err
}

// syncDir makes the rename itself last through a power cut.
func syncDir(dir string) error {
	d, err := os.Open(dir)
	if err != nil {
		return err
	}
	defer d.Close()
	return d.Sync()
}
