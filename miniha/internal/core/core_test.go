/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package core

import (
	"context"
	"testing"
	"time"
)

func TestSlugify(t *testing.T) {
	cases := map[string]string{
		"Living Room Sensor Temperature": "living_room_sensor_temperature",
		"Wohnzimmer Füllstand":           "wohnzimmer_fullstand",
		"Straße 1":                       "strasse_1",
		"  trailing  ":                   "trailing",
		"Temp (°C)":                      "temp_degc",
		"0x00124b001234abcd":             "0x00124b001234abcd",
		"Café-Lüftung/2":                 "cafe_luftung_2",
		"ÅÄÖ":                            "aao",
		"a---b___c":                      "a_b_c",
	}
	for in, want := range cases {
		if got := Slugify(in); got != want {
			t.Errorf("Slugify(%q) = %q, want %q", in, got, want)
		}
	}
	if !ValidEntityID("sensor.a_1") || ValidEntityID("sensor.A") || ValidEntityID("sensor") {
		t.Error("ValidEntityID wrong")
	}
}

func TestEntityIDGeneration(t *testing.T) {
	c := New()
	dev, err := c.RegisterDevice(DeviceInfo{Identifiers: [][2]string{{"mqtt", "zigbee2mqtt_0x1"}}, Name: "Living room sensor", SuggestedArea: "Living Room"})
	if err != nil {
		t.Fatal(err)
	}
	if dev.AreaID != "living_room" {
		t.Fatalf("suggested area not created: %+v", dev)
	}
	// Name combined with the device name, as has_entity_name does in HA.
	e, _ := c.RegisterEntity(EntityRegistration{Domain: "sensor", Platform: "mqtt", UniqueID: "u1", OriginalName: "Temperature", HasEntityName: true, DeviceID: dev.ID})
	if e.EntityID != "sensor.living_room_sensor_temperature" {
		t.Errorf("got %s", e.EntityID)
	}
	if c.FriendlyName(e.EntityID) != "Living room sensor Temperature" {
		t.Errorf("friendly name %q", c.FriendlyName(e.EntityID))
	}
	// name: null -> entity is named after the device.
	e2, _ := c.RegisterEntity(EntityRegistration{Domain: "switch", Platform: "mqtt", UniqueID: "u2", HasEntityName: true, DeviceID: dev.ID})
	if e2.EntityID != "switch.living_room_sensor" || c.FriendlyName(e2.EntityID) != "Living room sensor" {
		t.Errorf("got %s / %q", e2.EntityID, c.FriendlyName(e2.EntityID))
	}
	// object_id wins over the name.
	e3, _ := c.RegisterEntity(EntityRegistration{Domain: "sensor", Platform: "mqtt", UniqueID: "u3", OriginalName: "Humidity", SuggestedObjectID: "custom_id", HasEntityName: true, DeviceID: dev.ID})
	if e3.EntityID != "sensor.custom_id" {
		t.Errorf("got %s", e3.EntityID)
	}
	// Collisions get a numeric suffix.
	e4, _ := c.RegisterEntity(EntityRegistration{Domain: "sensor", Platform: "mqtt", UniqueID: "u4", OriginalName: "Temperature", HasEntityName: true, DeviceID: dev.ID})
	if e4.EntityID != "sensor.living_room_sensor_temperature_2" {
		t.Errorf("got %s", e4.EntityID)
	}
	// Re-registration keeps the id and the user override.
	if _, err := c.UpdateEntity(e.EntityID, map[string]any{"name": "My Temp"}); err != nil {
		t.Fatal(err)
	}
	again, _ := c.RegisterEntity(EntityRegistration{Domain: "sensor", Platform: "mqtt", UniqueID: "u1", OriginalName: "Temp2", HasEntityName: true, DeviceID: dev.ID})
	if again.EntityID != e.EntityID || again.Name != "My Temp" || again.OriginalName != "Temp2" {
		t.Errorf("re-registration changed entry: %+v", again)
	}
	// Same identifiers -> same device.
	dev2, _ := c.RegisterDevice(DeviceInfo{Identifiers: [][2]string{{"mqtt", "zigbee2mqtt_0x1"}}, Name: "Renamed"})
	if dev2.ID != dev.ID || dev2.Name != "Renamed" || len(c.Devices()) != 1 {
		t.Errorf("device not matched: %+v", dev2)
	}
}

func TestStateMachine(t *testing.T) {
	c := New()
	now := time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)
	c.Now = func() time.Time { return now }
	var events []Event
	c.Subscribe("state_changed", func(e Event) { events = append(events, e) })
	if err := c.SetState("switch.a", "on", map[string]any{"x": 1}, Context{}); err != nil {
		t.Fatal(err)
	}
	now = now.Add(time.Second)
	c.SetState("switch.a", "on", map[string]any{"x": 1}, Context{})
	s := c.GetState("switch.a")
	if len(events) != 1 || !s.LastReported.Equal(now) || !s.LastUpdated.Equal(now.Add(-time.Second)) {
		t.Errorf("unchanged write must only bump last_reported: events=%d state=%+v", len(events), s)
	}
	now = now.Add(time.Second)
	c.SetState("switch.a", "on", map[string]any{"x": 2}, Context{})
	s = c.GetState("switch.a")
	if len(events) != 2 || !s.LastUpdated.Equal(now) || s.LastChanged.Equal(now) {
		t.Errorf("attribute change must bump last_updated only: %+v", s)
	}
	now = now.Add(time.Second)
	c.SetState("switch.a", "off", nil, Context{})
	s = c.GetState("switch.a")
	if len(events) != 3 || !s.LastChanged.Equal(now) {
		t.Errorf("state change must bump last_changed: %+v", s)
	}
	old := events[2].Data["old_state"].(*State)
	if old.State != "on" {
		t.Errorf("old_state wrong: %+v", old)
	}
	if err := c.SetState("bad id", "x", nil, Context{}); err == nil {
		t.Error("invalid entity id accepted")
	}
	if !c.RemoveState("switch.a", Context{}) || c.GetState("switch.a") != nil || len(events) != 4 {
		t.Error("remove failed")
	}
}

type fakeSwitch struct {
	c  *Core
	id string
}

func (f *fakeSwitch) TurnOn(ctx context.Context, _ map[string]any) error {
	return f.c.SetState(f.id, "on", nil, ContextFrom(ctx))
}
func (f *fakeSwitch) TurnOff(ctx context.Context, _ map[string]any) error {
	return f.c.SetState(f.id, "off", nil, ContextFrom(ctx))
}

func TestServices(t *testing.T) {
	c := New()
	c.SetState("switch.a", "off", nil, Context{})
	c.SetState("switch.b", "off", nil, Context{})
	c.RegisterController("switch.a", &fakeSwitch{c, "switch.a"})
	c.RegisterController("switch.b", &fakeSwitch{c, "switch.b"})
	changed, err := c.CallService(context.Background(), "switch", "turn_on", map[string]any{"entity_id": "switch.a"}, Context{})
	if err != nil || len(changed) != 1 || changed[0].State != "on" {
		t.Fatalf("turn_on: %v %+v", err, changed)
	}
	changed, _ = c.CallService(context.Background(), "homeassistant", "toggle", map[string]any{"entity_id": []any{"switch.a", "switch.b"}}, Context{})
	if len(changed) != 2 || c.GetState("switch.a").State != "off" || c.GetState("switch.b").State != "on" {
		t.Fatalf("toggle: %+v", changed)
	}
	changed, _ = c.CallService(context.Background(), "switch", "turn_off", map[string]any{"entity_id": "all"}, Context{})
	if len(changed) != 1 || c.GetState("switch.b").State != "off" {
		t.Fatalf("all: %+v", changed)
	}
	if _, err := c.CallService(context.Background(), "nope", "x", nil, Context{}); err == nil {
		t.Error("unknown service accepted")
	}
	if _, err := c.CallService(context.Background(), "light", "turn_on", map[string]any{"entity_id": "switch.a"}, Context{}); err == nil {
		t.Error("wrong domain accepted")
	}
}
