// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package androiddns

import (
	"reflect"
	"testing"
)

func TestParse(t *testing.T) {
	got := parse("192.0.2.1\n2001:db8::1\nnonsense\n\n")
	want := []string{"192.0.2.1:53", "[2001:db8::1]:53"}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("got %v, want %v", got, want)
	}
}
