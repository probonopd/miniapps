// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package gateway

import (
	"bufio"
	"io"
	"strconv"
	"strings"
)

// PackagesList is Android's list of installed packages and their uids (readable by root and system only).
const PackagesList = "/data/system/packages.list"

// UIDs finds the uids of the named packages in a packages.list ("name uid debuggable datadir ..." per line).
func UIDs(list io.Reader, names []string) map[int]string {
	want := map[string]bool{}
	for _, n := range names {
		want[n] = true
	}
	out := map[int]string{}
	sc := bufio.NewScanner(list)
	for sc.Scan() {
		f := strings.Fields(sc.Text())
		if len(f) < 2 || !want[f[0]] {
			continue
		}
		if uid, err := strconv.Atoi(f[1]); err == nil {
			out[uid] = f[0]
		}
	}
	return out
}
