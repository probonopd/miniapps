/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package core

import (
	"fmt"
	"sort"
	"strconv"
	"strings"
	"time"
)

// EntityEntry mirrors HA's entity registry entry. Fields prefixed
// "Original" come from the integration; the plain ones are user overrides.
type EntityEntry struct {
	EntityID       string         `json:"entity_id"`
	UniqueID       string         `json:"unique_id"`
	Platform       string         `json:"platform"`
	DeviceID       string         `json:"device_id,omitempty"`
	AreaID         string         `json:"area_id,omitempty"`
	Name           string         `json:"name,omitempty"`
	OriginalName   string         `json:"original_name,omitempty"`
	Icon           string         `json:"icon,omitempty"`
	OriginalIcon   string         `json:"original_icon,omitempty"`
	DisabledBy     string         `json:"disabled_by,omitempty"`
	HiddenBy       string         `json:"hidden_by,omitempty"`
	EntityCategory string         `json:"entity_category,omitempty"`
	DeviceClass    string         `json:"original_device_class,omitempty"`
	Unit           string         `json:"unit_of_measurement,omitempty"`
	HasEntityName  bool           `json:"has_entity_name"`
	SupportedFeats int            `json:"supported_features"`
	Capabilities   map[string]any `json:"capabilities,omitempty"`
	Options        map[string]any `json:"options,omitempty"`
	CreatedAt      time.Time      `json:"created_at"`
	ModifiedAt     time.Time      `json:"modified_at"`
}

func (e *EntityEntry) Domain() string {
	d, _ := SplitEntityID(e.EntityID)
	return d
}

// DisplayName is what HA shows: the override, else the original name
// combined with the device name when has_entity_name applies.
func (e *EntityEntry) displayName(device *Device) string {
	if e.Name != "" {
		return e.Name
	}
	if e.HasEntityName && device != nil {
		dn := device.DisplayName()
		// HA names the entity after the device when the entity has no
		// name of its own or repeats the device name.
		if e.OriginalName == "" || strings.EqualFold(e.OriginalName, dn) {
			return dn
		}
		if dn == "" {
			return e.OriginalName
		}
		return dn + " " + e.OriginalName
	}
	return e.OriginalName
}

// applyDisplayAttributes adds the attributes HA derives from the registry
// on every state write: friendly_name and icon.
func (e *EntityEntry) applyDisplayAttributes(attrs map[string]any, device *Device) {
	if n := e.displayName(device); n != "" {
		attrs["friendly_name"] = n
	}
	switch {
	case e.Icon != "":
		attrs["icon"] = e.Icon
	case e.OriginalIcon != "":
		attrs["icon"] = e.OriginalIcon
	}
}

// EntityRegistration is what a platform supplies for get-or-create.
type EntityRegistration struct {
	Domain            string
	Platform          string
	UniqueID          string
	SuggestedObjectID string
	OriginalName      string
	HasEntityName     bool
	DeviceID          string
	OriginalIcon      string
	EntityCategory    string
	DeviceClass       string
	Unit              string
	SupportedFeatures int
	Capabilities      map[string]any
	DisabledByDefault bool
}

func uniqueKey(platform, uniqueID string) string { return platform + "\x00" + uniqueID }

// RegisterEntity implements HA's async_get_or_create: an existing entry
// keeps its entity_id and user overrides, a new one gets an entity_id
// generated from the suggested object id or the display name.
func (c *Core) RegisterEntity(r EntityRegistration) (*EntityEntry, error) {
	if r.Domain == "" || r.Platform == "" || r.UniqueID == "" {
		return nil, fmt.Errorf("entity registration needs domain, platform and unique_id")
	}
	c.mu.Lock()
	now := c.Now()
	e := c.byUnique[uniqueKey(r.Platform, r.UniqueID)]
	created := e == nil
	if created {
		e = &EntityEntry{UniqueID: r.UniqueID, Platform: r.Platform, CreatedAt: now}
		if r.DisabledByDefault {
			e.DisabledBy = "integration"
		}
	}
	e.OriginalName = r.OriginalName
	e.HasEntityName = r.HasEntityName
	e.DeviceID = r.DeviceID
	e.OriginalIcon = r.OriginalIcon
	e.EntityCategory = r.EntityCategory
	e.DeviceClass = r.DeviceClass
	e.Unit = r.Unit
	e.SupportedFeats = r.SupportedFeatures
	e.Capabilities = r.Capabilities
	e.ModifiedAt = now
	if created {
		suggested := r.SuggestedObjectID
		if suggested == "" {
			suggested = e.displayName(c.devices[r.DeviceID])
		}
		if suggested == "" {
			suggested = r.Domain + "_" + r.UniqueID
		}
		e.EntityID = c.generateEntityIDLocked(r.Domain, suggested)
		c.entities[e.EntityID] = e
		c.byUnique[uniqueKey(r.Platform, r.UniqueID)] = e
	}
	out := *e
	c.mu.Unlock()
	c.notifyRegistry()
	return &out, nil
}

func (c *Core) generateEntityIDLocked(domain, suggested string) string {
	base := Slugify(suggested)
	if base == "" {
		base = domain
	}
	id := domain + "." + base
	for n := 2; c.entities[id] != nil || c.states[id] != nil; n++ {
		id = domain + "." + base + "_" + strconv.Itoa(n)
	}
	return id
}

// FriendlyName returns the attribute HA sets as friendly_name.
func (c *Core) FriendlyName(entityID string) string {
	c.mu.RLock()
	defer c.mu.RUnlock()
	e := c.entities[entityID]
	if e == nil {
		return ""
	}
	return e.displayName(c.devices[e.DeviceID])
}

func (c *Core) Entity(entityID string) *EntityEntry {
	c.mu.RLock()
	defer c.mu.RUnlock()
	if e := c.entities[entityID]; e != nil {
		out := *e
		return &out
	}
	return nil
}

func (c *Core) EntityByUniqueID(platform, uniqueID string) *EntityEntry {
	c.mu.RLock()
	defer c.mu.RUnlock()
	if e := c.byUnique[uniqueKey(platform, uniqueID)]; e != nil {
		out := *e
		return &out
	}
	return nil
}

func (c *Core) Entities() []*EntityEntry {
	c.mu.RLock()
	out := make([]*EntityEntry, 0, len(c.entities))
	for _, e := range c.entities {
		cp := *e
		out = append(out, &cp)
	}
	c.mu.RUnlock()
	sort.Slice(out, func(i, j int) bool { return out[i].EntityID < out[j].EntityID })
	return out
}

// UpdateEntity applies user overrides (name, icon, area, disabled). An
// empty string clears the override.
func (c *Core) UpdateEntity(entityID string, upd map[string]any) (*EntityEntry, error) {
	c.mu.Lock()
	e := c.entities[entityID]
	if e == nil {
		c.mu.Unlock()
		return nil, fmt.Errorf("entity %s not in registry", entityID)
	}
	for k, v := range upd {
		s, _ := v.(string)
		switch k {
		case "name":
			e.Name = s
		case "icon":
			e.Icon = s
		case "area_id":
			if s != "" && c.areas[s] == nil {
				c.mu.Unlock()
				return nil, fmt.Errorf("area %s does not exist", s)
			}
			e.AreaID = s
		case "disabled_by":
			e.DisabledBy = s
		case "hidden_by":
			e.HiddenBy = s
		case "new_entity_id":
			if !ValidEntityID(s) || c.entities[s] != nil {
				c.mu.Unlock()
				return nil, fmt.Errorf("invalid or taken entity id %q", s)
			}
			delete(c.entities, e.EntityID)
			if st := c.states[e.EntityID]; st != nil {
				delete(c.states, e.EntityID)
				st.EntityID = s
				c.states[s] = st
			}
			if ctl := c.ctrls[e.EntityID]; ctl != nil {
				delete(c.ctrls, e.EntityID)
				c.ctrls[s] = ctl
			}
			e.EntityID = s
			c.entities[s] = e
		default:
			c.mu.Unlock()
			return nil, fmt.Errorf("unknown entity field %q", k)
		}
	}
	e.ModifiedAt = c.Now()
	out := *e
	st := c.states[e.EntityID]
	c.mu.Unlock()
	if st != nil {
		// Re-derive friendly_name and icon on the live state.
		cp := st.clone()
		if err := c.SetState(cp.EntityID, cp.State, cp.Attributes, Context{}); err != nil {
			return nil, err
		}
	}
	c.notifyRegistry()
	return &out, nil
}

// RemoveEntity drops registry entry, state and controller.
func (c *Core) RemoveEntity(entityID string) {
	c.mu.Lock()
	e := c.entities[entityID]
	if e != nil {
		delete(c.entities, entityID)
		delete(c.byUnique, uniqueKey(e.Platform, e.UniqueID))
	}
	delete(c.ctrls, entityID)
	c.mu.Unlock()
	c.RemoveState(entityID, Context{})
	if e != nil {
		c.notifyRegistry()
	}
}

// --- devices ---

type Device struct {
	ID               string      `json:"id"`
	Identifiers      [][2]string `json:"identifiers"`
	Connections      [][2]string `json:"connections"`
	Manufacturer     string      `json:"manufacturer,omitempty"`
	Model            string      `json:"model,omitempty"`
	ModelID          string      `json:"model_id,omitempty"`
	Name             string      `json:"name,omitempty"`
	NameByUser       string      `json:"name_by_user,omitempty"`
	SWVersion        string      `json:"sw_version,omitempty"`
	HWVersion        string      `json:"hw_version,omitempty"`
	SerialNumber     string      `json:"serial_number,omitempty"`
	SuggestedArea    string      `json:"suggested_area,omitempty"`
	AreaID           string      `json:"area_id,omitempty"`
	ConfigurationURL string      `json:"configuration_url,omitempty"`
	ViaDeviceID      string      `json:"via_device_id,omitempty"`
	DisabledBy       string      `json:"disabled_by,omitempty"`
	CreatedAt        time.Time   `json:"created_at"`
	ModifiedAt       time.Time   `json:"modified_at"`
}

func (d *Device) DisplayName() string {
	if d.NameByUser != "" {
		return d.NameByUser
	}
	return d.Name
}

// DeviceInfo is the platform-supplied description (HA's DeviceInfo).
type DeviceInfo struct {
	Identifiers      [][2]string
	Connections      [][2]string
	Manufacturer     string
	Model            string
	ModelID          string
	Name             string
	SWVersion        string
	HWVersion        string
	SerialNumber     string
	SuggestedArea    string
	ConfigurationURL string
	ViaDevice        [2]string
}

// RegisterDevice is HA's device registry get-or-create keyed by
// identifiers and connections. A suggested area is created on first sight.
func (c *Core) RegisterDevice(info DeviceInfo) (*Device, error) {
	if len(info.Identifiers) == 0 && len(info.Connections) == 0 {
		return nil, fmt.Errorf("device needs identifiers or connections")
	}
	c.mu.Lock()
	now := c.Now()
	d := c.findDeviceLocked(info.Identifiers, info.Connections)
	created := d == nil
	if created {
		d = &Device{ID: randomID(), CreatedAt: now}
		c.devices[d.ID] = d
	}
	d.Identifiers = mergePairs(d.Identifiers, info.Identifiers)
	d.Connections = mergePairs(d.Connections, info.Connections)
	// A platform may describe the same device from several entities with
	// different levels of detail; absent fields never erase known ones.
	for dst, src := range map[*string]string{
		&d.Manufacturer: info.Manufacturer, &d.Model: info.Model, &d.ModelID: info.ModelID,
		&d.Name: info.Name, &d.SWVersion: info.SWVersion, &d.HWVersion: info.HWVersion,
		&d.SerialNumber: info.SerialNumber, &d.ConfigurationURL: info.ConfigurationURL,
		&d.SuggestedArea: info.SuggestedArea,
	} {
		if src != "" {
			*dst = src
		}
	}
	if info.ViaDevice[1] != "" {
		if via := c.findDeviceLocked([][2]string{info.ViaDevice}, nil); via != nil {
			d.ViaDeviceID = via.ID
		}
	}
	if created && info.SuggestedArea != "" {
		d.AreaID = c.getOrCreateAreaLocked(info.SuggestedArea).ID
	}
	d.ModifiedAt = now
	out := *d
	c.mu.Unlock()
	c.notifyRegistry()
	return &out, nil
}

func (c *Core) findDeviceLocked(ids, conns [][2]string) *Device {
	for _, d := range c.devices {
		for _, want := range ids {
			for _, have := range d.Identifiers {
				if have == want {
					return d
				}
			}
		}
		for _, want := range conns {
			for _, have := range d.Connections {
				if have == want {
					return d
				}
			}
		}
	}
	return nil
}

func mergePairs(have, add [][2]string) [][2]string {
	for _, a := range add {
		dup := false
		for _, h := range have {
			if h == a {
				dup = true
				break
			}
		}
		if !dup {
			have = append(have, a)
		}
	}
	return have
}

func (c *Core) Device(id string) *Device {
	c.mu.RLock()
	defer c.mu.RUnlock()
	if d := c.devices[id]; d != nil {
		out := *d
		return &out
	}
	return nil
}

func (c *Core) Devices() []*Device {
	c.mu.RLock()
	out := make([]*Device, 0, len(c.devices))
	for _, d := range c.devices {
		cp := *d
		out = append(out, &cp)
	}
	c.mu.RUnlock()
	sort.Slice(out, func(i, j int) bool { return out[i].ID < out[j].ID })
	return out
}

func (c *Core) UpdateDevice(id string, upd map[string]any) (*Device, error) {
	c.mu.Lock()
	d := c.devices[id]
	if d == nil {
		c.mu.Unlock()
		return nil, fmt.Errorf("device %s not found", id)
	}
	for k, v := range upd {
		s, _ := v.(string)
		switch k {
		case "name_by_user":
			d.NameByUser = s
		case "area_id":
			if s != "" && c.areas[s] == nil {
				c.mu.Unlock()
				return nil, fmt.Errorf("area %s does not exist", s)
			}
			d.AreaID = s
		case "disabled_by":
			d.DisabledBy = s
		default:
			c.mu.Unlock()
			return nil, fmt.Errorf("unknown device field %q", k)
		}
	}
	d.ModifiedAt = c.Now()
	out := *d
	c.mu.Unlock()
	c.notifyRegistry()
	return &out, nil
}

// RemoveDeviceIfOrphaned deletes a device that no entity references.
func (c *Core) RemoveDeviceIfOrphaned(id string) bool {
	c.mu.Lock()
	for _, e := range c.entities {
		if e.DeviceID == id {
			c.mu.Unlock()
			return false
		}
	}
	_, ok := c.devices[id]
	delete(c.devices, id)
	c.mu.Unlock()
	if ok {
		c.notifyRegistry()
	}
	return ok
}

// --- areas ---

type Area struct {
	ID         string    `json:"area_id"`
	Name       string    `json:"name"`
	Icon       string    `json:"icon,omitempty"`
	Picture    string    `json:"picture,omitempty"`
	CreatedAt  time.Time `json:"created_at"`
	ModifiedAt time.Time `json:"modified_at"`
}

func (c *Core) getOrCreateAreaLocked(name string) *Area {
	for _, a := range c.areas {
		if strings.EqualFold(a.Name, name) {
			return a
		}
	}
	id := Slugify(name)
	for n := 2; c.areas[id] != nil; n++ {
		id = Slugify(name) + "_" + strconv.Itoa(n)
	}
	now := c.Now()
	a := &Area{ID: id, Name: name, CreatedAt: now, ModifiedAt: now}
	c.areas[id] = a
	return a
}

func (c *Core) CreateArea(name string) (*Area, error) {
	if strings.TrimSpace(name) == "" {
		return nil, fmt.Errorf("area name must not be empty")
	}
	c.mu.Lock()
	for _, a := range c.areas {
		if strings.EqualFold(a.Name, name) {
			c.mu.Unlock()
			return nil, fmt.Errorf("area %q already exists", name)
		}
	}
	a := c.getOrCreateAreaLocked(name)
	out := *a
	c.mu.Unlock()
	c.notifyRegistry()
	return &out, nil
}

func (c *Core) Areas() []*Area {
	c.mu.RLock()
	out := make([]*Area, 0, len(c.areas))
	for _, a := range c.areas {
		cp := *a
		out = append(out, &cp)
	}
	c.mu.RUnlock()
	sort.Slice(out, func(i, j int) bool { return out[i].Name < out[j].Name })
	return out
}

func (c *Core) UpdateArea(id string, upd map[string]any) (*Area, error) {
	c.mu.Lock()
	a := c.areas[id]
	if a == nil {
		c.mu.Unlock()
		return nil, fmt.Errorf("area %s not found", id)
	}
	for k, v := range upd {
		s, _ := v.(string)
		switch k {
		case "name":
			if strings.TrimSpace(s) == "" {
				c.mu.Unlock()
				return nil, fmt.Errorf("area name must not be empty")
			}
			a.Name = s
		case "icon":
			a.Icon = s
		case "picture":
			a.Picture = s
		default:
			c.mu.Unlock()
			return nil, fmt.Errorf("unknown area field %q", k)
		}
	}
	a.ModifiedAt = c.Now()
	out := *a
	c.mu.Unlock()
	c.notifyRegistry()
	return &out, nil
}

func (c *Core) DeleteArea(id string) error {
	c.mu.Lock()
	if c.areas[id] == nil {
		c.mu.Unlock()
		return fmt.Errorf("area %s not found", id)
	}
	delete(c.areas, id)
	for _, e := range c.entities {
		if e.AreaID == id {
			e.AreaID = ""
		}
	}
	for _, d := range c.devices {
		if d.AreaID == id {
			d.AreaID = ""
		}
	}
	c.mu.Unlock()
	c.notifyRegistry()
	return nil
}

// --- snapshot for persistence ---

type RegistrySnapshot struct {
	Entities []*EntityEntry `json:"entities"`
	Devices  []*Device      `json:"devices"`
	Areas    []*Area        `json:"areas"`
}

func (c *Core) Snapshot() RegistrySnapshot {
	return RegistrySnapshot{Entities: c.Entities(), Devices: c.Devices(), Areas: c.Areas()}
}

// Restore loads a snapshot; it is meant to run once before platforms
// start, so existing entities keep their IDs and overrides.
func (c *Core) Restore(s RegistrySnapshot) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	for _, a := range s.Areas {
		if a.ID == "" {
			return fmt.Errorf("area without id in registry")
		}
		cp := *a
		c.areas[a.ID] = &cp
	}
	for _, d := range s.Devices {
		if d.ID == "" {
			return fmt.Errorf("device without id in registry")
		}
		cp := *d
		c.devices[d.ID] = &cp
	}
	for _, e := range s.Entities {
		if !ValidEntityID(e.EntityID) || e.UniqueID == "" || e.Platform == "" {
			return fmt.Errorf("invalid entity registry entry %q", e.EntityID)
		}
		cp := *e
		c.entities[e.EntityID] = &cp
		c.byUnique[uniqueKey(e.Platform, e.UniqueID)] = &cp
	}
	return nil
}
