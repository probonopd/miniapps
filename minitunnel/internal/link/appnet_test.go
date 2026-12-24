// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package link

import "testing"

func TestParseInterfaces(t *testing.T) {
	list, err := parseInterfaces("11 wlan0 192.0.2.7/24\n11 wlan0 2001:db8::7/64\n12 eth0 198.51.100.7/24\n")
	if err != nil || len(list) != 2 {
		t.Fatalf("%v, %v", list, err)
	}
	addrs, err := list[0].Addrs()
	if err != nil || list[0].Name != "wlan0" || len(addrs) != 2 || addrs[0].String() != "192.0.2.7/24" {
		t.Errorf("%s: %v, %v", list[0].Name, addrs, err)
	}
	for _, bad := range []string{"wlan0 192.0.2.7/24", "x wlan0 192.0.2.7/24", "1 wlan0 192.0.2.7"} {
		if _, err := parseInterfaces(bad); err == nil {
			t.Errorf("%q accepted", bad)
		}
	}
	if list, err := parseInterfaces(""); err != nil || len(list) != 0 {
		t.Errorf("no network: %v, %v", list, err)
	}
}
