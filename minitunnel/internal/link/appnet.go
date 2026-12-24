// Copyright (c) 2026 Simon Peter
//
// SPDX-License-Identifier: MIT

package link

import (
	"fmt"
	"net"
	"os"
	"strconv"
	"strings"

	"github.com/pion/transport/v5"
	"github.com/pion/transport/v5/stdnet"
)

// InterfacesFile, when set, lists this device's network interfaces, one "index name address/prefix" per line. The
// Android app that hosts minitunnel writes it: Android does not let an app's processes ask the kernel for them.
var InterfacesFile string

// appNet is the standard network, except that the interfaces come from the file.
type appNet struct {
	*stdnet.Net
	interfaces []*transport.Interface
}

func newAppNet(file string) (*appNet, error) {
	data, err := os.ReadFile(file)
	if err != nil {
		return nil, err
	}
	list, err := parseInterfaces(string(data))
	// Not stdnet.NewNet: it asks the kernel for the interfaces and fails.
	return &appNet{Net: &stdnet.Net{}, interfaces: list}, err
}

func parseInterfaces(text string) ([]*transport.Interface, error) {
	var list []*transport.Interface
	byIndex := map[int]*transport.Interface{}
	for _, line := range strings.Split(strings.TrimSpace(text), "\n") {
		if line == "" {
			continue
		}
		f := strings.Fields(line)
		if len(f) != 3 {
			return nil, fmt.Errorf("interfaces: %q", line)
		}
		index, err := strconv.Atoi(f[0])
		if err != nil {
			return nil, fmt.Errorf("interfaces: %q", line)
		}
		ip, ipnet, err := net.ParseCIDR(f[2])
		if err != nil {
			return nil, fmt.Errorf("interfaces: %w", err)
		}
		ifc := byIndex[index]
		if ifc == nil {
			ifc = transport.NewInterface(net.Interface{Index: index, Name: f[1], MTU: 1500,
				Flags: net.FlagUp | net.FlagRunning | net.FlagBroadcast | net.FlagMulticast})
			byIndex[index] = ifc
			list = append(list, ifc)
		}
		ifc.AddAddress(&net.IPNet{IP: ip, Mask: ipnet.Mask})
	}
	return list, nil
}

func (n *appNet) Interfaces() ([]*transport.Interface, error) { return n.interfaces, nil }

func (n *appNet) InterfaceByIndex(index int) (*transport.Interface, error) {
	for _, i := range n.interfaces {
		if i.Index == index {
			return i, nil
		}
	}
	return nil, fmt.Errorf("%w: index=%d", transport.ErrInterfaceNotFound, index)
}

func (n *appNet) InterfaceByName(name string) (*transport.Interface, error) {
	for _, i := range n.interfaces {
		if i.Name == name {
			return i, nil
		}
	}
	return nil, fmt.Errorf("%w: %s", transport.ErrInterfaceNotFound, name)
}
