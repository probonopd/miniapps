// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package device

import (
	"os"
	"path/filepath"
	"testing"
)

// Without root the app writes the list: only the packages the gateway lets in get through, minitunnel itself not.
func TestAppUIDsFromTheAppsList(t *testing.T) {
	dir := t.TempDir()
	list := filepath.Join(dir, PackagesFile)
	if _, err := AppUIDs(dir, list); err == nil {
		t.Error("no configuration: no error")
	}
	if err := os.WriteFile(filepath.Join(dir, ConfigFile), []byte(`{}`), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := AppUIDs(dir, list); err == nil {
		t.Error("no list: no error")
	}
	if err := os.WriteFile(list, []byte("org.minitunnel 10136\norg.minitv 10137\norg.minicall 10141\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	got, err := AppUIDs(dir, list)
	if err != nil || len(got) != 1 || got[10137] != "org.minitv" {
		t.Errorf("got %v, %v", got, err)
	}
}
