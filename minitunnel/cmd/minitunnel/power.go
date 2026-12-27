/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
package main

import (
	"context"
	"crypto/ed25519"
	"fmt"
	"os"

	"github.com/probonopd/miniapps/minitunnel/internal/broker"
	"github.com/probonopd/miniapps/minitunnel/internal/client"
)

// powerCommands maps a Home Assistant power button (its MQTT command topic's last segment) to the device shell
// command that carries it out. These run over the tunnel's adb shell, which is the shell uid and holds
// INJECT_EVENTS and DEVICE_POWER; the app-uid exec channel ("run") cannot do any of this, and neither can the TV
// app itself, which is why this host-side agent exists.
//
// Standby is a plain display-off (KEYCODE_SLEEP): the system stays up and on the network, so Wake (KEYCODE_WAKEUP)
// can bring it back over the tunnel. Deep standby is a true low-power suspend that drops the network, so only the
// remote or HDMI-CEC can wake the set again. Power off and reboot speak for themselves; after power off the set is
// unreachable until a physical or CEC power-on.
var powerCommands = map[string]string{
	"standby":      "input keyevent 223",
	"wake":         "input keyevent 224",
	"deep-standby": "svc power forcesuspend",
	"power-off":    "svc power shutdown",
	"reboot":       "svc power reboot",
}

// powerAgent subscribes to the device's MQTT power-command topics and carries each out over an adb-shell tunnel.
// minitv on the device publishes the Home Assistant entities whose command topics these are; this agent is the
// only part with the shell privilege to act on them, so it must keep running for the buttons to work.
//
// Commands run one at a time: a power command often tears the tunnel down (the device sleeps, powers off or
// reboots), so a fresh tunnel is opened for each rather than kept alive. Extra presses that arrive while one is
// running are dropped, not queued, because repeating a power action makes no sense.
func powerAgent(ctx context.Context, k ed25519.PrivateKey, d client.Device, relay bool) error {
	base := d.Broker.Topic
	jobs := make(chan string, 1)
	cl, err := broker.Connect(d.Broker, "minitunnel-power", func(c *broker.Client) {
		// On every (re)connect, because a clean session forgets the subscriptions.
		for name := range powerCommands {
			action := name
			if err := c.Subscribe(base+"/cmd/"+action, func([]byte) {
				select {
				case jobs <- action:
				default: // a command is already running; ignore the extra press
				}
			}); err != nil {
				fmt.Fprintf(os.Stderr, "minitunnel: power-agent cannot subscribe %s: %v\n", action, err)
			}
		}
	})
	if err != nil {
		return err
	}
	defer cl.Close()
	fmt.Fprintf(os.Stderr, "minitunnel: power-agent for %s is listening (standby, wake, deep-standby, power-off, reboot)\n", d.Name)
	for {
		select {
		case <-ctx.Done():
			return ctx.Err()
		case action := <-jobs:
			runPowerCommand(ctx, k, d, relay, action)
		}
	}
}

// runPowerCommand opens an adb-shell tunnel and runs the one shell command for action. For deep standby, power off
// and reboot the device goes away as the command runs, so adb reporting an error is expected and not a failure.
func runPowerCommand(ctx context.Context, k ed25519.PrivateKey, d client.Device, relay bool, action string) {
	shellCmd, ok := powerCommands[action]
	if !ok {
		return
	}
	fmt.Fprintf(os.Stderr, "minitunnel: power %s: %s\n", action, shellCmd)
	t, err := connect(ctx, k, d, relay)
	if err != nil {
		fmt.Fprintf(os.Stderr, "minitunnel: power %s failed to connect: %v\n", action, err)
		return
	}
	defer t.Close()
	out, err := t.adb("shell", shellCmd)
	if err != nil {
		fmt.Fprintf(os.Stderr, "minitunnel: power %s sent; the device went away (%v) %s\n", action, err, out)
		return
	}
	fmt.Fprintf(os.Stderr, "minitunnel: power %s done %s\n", action, out)
}
