/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

// Package core holds the HA-shaped data model: entity states, the entity,
// device and area registries, the event bus and the service registry.
// It does no I/O; persistence and transports live in other packages.
package core

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"fmt"
	"reflect"
	"sort"
	"strings"
	"sync"
	"time"
)

const (
	StateUnknown     = "unknown"
	StateUnavailable = "unavailable"
	StateOn          = "on"
	StateOff         = "off"
)

// MaxStateLength is HA's limit; longer states are rejected.
const MaxStateLength = 255

type Context struct {
	ID       string  `json:"id"`
	ParentID *string `json:"parent_id"`
	UserID   *string `json:"user_id"`
}

func NewContext() Context { return Context{ID: randomID()} }

type State struct {
	EntityID     string         `json:"entity_id"`
	State        string         `json:"state"`
	Attributes   map[string]any `json:"attributes"`
	LastChanged  time.Time      `json:"last_changed"`
	LastUpdated  time.Time      `json:"last_updated"`
	LastReported time.Time      `json:"last_reported"`
	Context      Context        `json:"context"`
}

func (s *State) Domain() string {
	d, _ := SplitEntityID(s.EntityID)
	return d
}

func (s *State) clone() *State {
	c := *s
	c.Attributes = make(map[string]any, len(s.Attributes))
	for k, v := range s.Attributes {
		c.Attributes[k] = v
	}
	return &c
}

type Event struct {
	Type      string         `json:"event_type"`
	Data      map[string]any `json:"data"`
	Origin    string         `json:"origin"`
	TimeFired time.Time      `json:"time_fired"`
	Context   Context        `json:"context"`
}

type EventHandler func(Event)

type ServiceCall struct {
	Domain    string
	Service   string
	Data      map[string]any
	EntityIDs []string
	Context   Context
}

type ServiceHandler func(ctx context.Context, call ServiceCall) error

// ServiceDesc is what GET /api/services reports.
type ServiceDesc struct {
	Name        string         `json:"name"`
	Description string         `json:"description"`
	Fields      map[string]any `json:"fields"`
	Target      map[string]any `json:"target,omitempty"`
}

type service struct {
	handler ServiceHandler
	desc    ServiceDesc
}

type subscriber struct {
	id      int
	typ     string
	handler EventHandler
}

type Core struct {
	mu       sync.RWMutex
	states   map[string]*State
	entities map[string]*EntityEntry // by entity_id
	byUnique map[string]*EntityEntry // by platform + "\x00" + unique_id
	devices  map[string]*Device
	areas    map[string]*Area
	ctrls    map[string]any

	svcMu    sync.RWMutex
	services map[string]map[string]*service

	subMu  sync.RWMutex
	subs   []subscriber
	nextID int

	registryChanged func()
	Now             func() time.Time

	notes   notifications
	locator Locator
}

func New() *Core {
	c := &Core{
		states:   map[string]*State{},
		entities: map[string]*EntityEntry{},
		byUnique: map[string]*EntityEntry{},
		devices:  map[string]*Device{},
		areas:    map[string]*Area{},
		ctrls:    map[string]any{},
		services: map[string]map[string]*service{},
		Now:      func() time.Time { return time.Now().UTC() },
		notes:    notifications{list: map[string]*Notification{}},
	}
	c.registerBuiltinServices()
	c.registerDomainServices()
	c.registerNotificationServices()
	return c
}

func randomID() string {
	b := make([]byte, 16)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	return hex.EncodeToString(b)
}

// OnRegistryChange installs the callback the store uses to persist
// registries. Called outside the core lock.
func (c *Core) OnRegistryChange(fn func()) { c.registryChanged = fn }

func (c *Core) notifyRegistry() {
	if c.registryChanged != nil {
		c.registryChanged()
	}
	c.Fire("registry_updated", nil, NewContext())
}

// --- events ---

// Subscribe registers a handler for one event type, or every event when
// typ is "". Handlers run synchronously on the firing goroutine, so they
// must be quick and must not call back into the firing path.
func (c *Core) Subscribe(typ string, h EventHandler) (unsubscribe func()) {
	c.subMu.Lock()
	c.nextID++
	id := c.nextID
	c.subs = append(c.subs, subscriber{id, typ, h})
	c.subMu.Unlock()
	return func() {
		c.subMu.Lock()
		defer c.subMu.Unlock()
		for i, s := range c.subs {
			if s.id == id {
				c.subs = append(c.subs[:i:i], c.subs[i+1:]...)
				return
			}
		}
	}
}

func (c *Core) Fire(typ string, data map[string]any, ctx Context) {
	ev := Event{Type: typ, Data: data, Origin: "LOCAL", TimeFired: c.Now(), Context: ctx}
	c.subMu.RLock()
	subs := c.subs
	c.subMu.RUnlock()
	for _, s := range subs {
		if s.typ == "" || s.typ == typ {
			s.handler(ev)
		}
	}
}

// EventTypes returns the listener count per event type for GET /api/events.
func (c *Core) EventTypes() map[string]int {
	c.subMu.RLock()
	defer c.subMu.RUnlock()
	out := map[string]int{"state_changed": 0, "call_service": 0}
	for _, s := range c.subs {
		if s.typ != "" {
			out[s.typ]++
		}
	}
	return out
}

// --- states ---

func (c *Core) GetState(entityID string) *State {
	c.mu.RLock()
	defer c.mu.RUnlock()
	if s, ok := c.states[entityID]; ok {
		return s.clone()
	}
	return nil
}

func (c *Core) States() []*State {
	c.mu.RLock()
	out := make([]*State, 0, len(c.states))
	for _, s := range c.states {
		out = append(out, s.clone())
	}
	c.mu.RUnlock()
	sort.Slice(out, func(i, j int) bool { return out[i].EntityID < out[j].EntityID })
	return out
}

// SetState writes a state the way HA's StateMachine.async_set does: the
// registry's display attributes are merged in, last_changed moves only
// when the state string changes, and a state_changed event fires.
func (c *Core) SetState(entityID, state string, attrs map[string]any, ctx Context) error {
	return c.setState(entityID, state, attrs, ctx, false)
}

// SetStateForce also fires when nothing changed (force_update sensors).
func (c *Core) SetStateForce(entityID, state string, attrs map[string]any, ctx Context) error {
	return c.setState(entityID, state, attrs, ctx, true)
}

func (c *Core) setState(entityID, state string, attrs map[string]any, ctx Context, force bool) error {
	if !ValidEntityID(entityID) {
		return fmt.Errorf("invalid entity id %q", entityID)
	}
	if len(state) > MaxStateLength {
		return fmt.Errorf("state of %s is longer than %d characters", entityID, MaxStateLength)
	}
	if ctx.ID == "" {
		ctx = NewContext()
	}
	now := c.Now()
	merged := make(map[string]any, len(attrs)+4)
	for k, v := range attrs {
		merged[k] = v
	}
	c.mu.Lock()
	if e := c.entities[entityID]; e != nil {
		e.applyDisplayAttributes(merged, c.devices[e.DeviceID])
	}
	old := c.states[entityID]
	var oldCopy *State
	if old != nil {
		oldCopy = old.clone()
	}
	sameState := old != nil && old.State == state
	sameAttrs := old != nil && attrsEqual(old.Attributes, merged)
	if sameState && sameAttrs && !force {
		old.LastReported = now
		c.mu.Unlock()
		return nil
	}
	ns := &State{EntityID: entityID, State: state, Attributes: merged, LastUpdated: now, LastReported: now, LastChanged: now, Context: ctx}
	if sameState && !force {
		ns.LastChanged = old.LastChanged
	}
	c.states[entityID] = ns
	newCopy := ns.clone()
	c.mu.Unlock()
	c.Fire("state_changed", map[string]any{"entity_id": entityID, "old_state": oldCopy, "new_state": newCopy}, ctx)
	return nil
}

// RemoveState drops a state and fires state_changed with new_state nil.
func (c *Core) RemoveState(entityID string, ctx Context) bool {
	c.mu.Lock()
	old, ok := c.states[entityID]
	if ok {
		delete(c.states, entityID)
	}
	c.mu.Unlock()
	if !ok {
		return false
	}
	if ctx.ID == "" {
		ctx = NewContext()
	}
	c.Fire("state_changed", map[string]any{"entity_id": entityID, "old_state": old, "new_state": (*State)(nil)}, ctx)
	return true
}

func attrsEqual(a, b map[string]any) bool {
	if len(a) != len(b) {
		return false
	}
	for k, av := range a {
		bv, ok := b[k]
		if !ok || !reflect.DeepEqual(av, bv) {
			return false
		}
	}
	return true
}

// --- controllers ---

// RegisterController binds the object that executes services for an
// entity (an MQTT switch, for example).
func (c *Core) RegisterController(entityID string, ctl any) {
	c.mu.Lock()
	c.ctrls[entityID] = ctl
	c.mu.Unlock()
}

func (c *Core) UnregisterController(entityID string) {
	c.mu.Lock()
	delete(c.ctrls, entityID)
	c.mu.Unlock()
}

func (c *Core) Controller(entityID string) any {
	c.mu.RLock()
	defer c.mu.RUnlock()
	return c.ctrls[entityID]
}

// --- services ---

func (c *Core) RegisterService(domain, name string, h ServiceHandler, desc ServiceDesc) {
	c.svcMu.Lock()
	defer c.svcMu.Unlock()
	if c.services[domain] == nil {
		c.services[domain] = map[string]*service{}
	}
	if desc.Fields == nil {
		desc.Fields = map[string]any{}
	}
	c.services[domain][name] = &service{h, desc}
}

func (c *Core) HasService(domain, name string) bool {
	c.svcMu.RLock()
	defer c.svcMu.RUnlock()
	_, ok := c.services[domain][name]
	return ok
}

// Services lists descriptions in the shape of GET /api/services.
func (c *Core) Services() []map[string]any {
	c.svcMu.RLock()
	defer c.svcMu.RUnlock()
	domains := make([]string, 0, len(c.services))
	for d := range c.services {
		domains = append(domains, d)
	}
	sort.Strings(domains)
	out := make([]map[string]any, 0, len(domains))
	for _, d := range domains {
		svcs := map[string]ServiceDesc{}
		for n, s := range c.services[d] {
			svcs[n] = s.desc
		}
		out = append(out, map[string]any{"domain": d, "services": svcs})
	}
	return out
}

// CallService resolves targets, fires call_service, runs the handler and
// returns the states that changed while it ran, as POST /api/services does.
func (c *Core) CallService(ctx context.Context, domain, name string, data map[string]any, cctx Context) ([]*State, error) {
	c.svcMu.RLock()
	svc := c.services[domain][name]
	c.svcMu.RUnlock()
	if svc == nil {
		return nil, &ServiceNotFound{domain, name}
	}
	if cctx.ID == "" {
		cctx = NewContext()
	}
	if data == nil {
		data = map[string]any{}
	}
	call := ServiceCall{Domain: domain, Service: name, Data: data, Context: cctx}
	ids, err := c.resolveTargets(domain, data)
	if err != nil {
		return nil, err
	}
	call.EntityIDs = ids
	var changed []*State
	var cmu sync.Mutex
	unsub := c.Subscribe("state_changed", func(ev Event) {
		if ev.Context.ID != cctx.ID {
			return
		}
		if ns, ok := ev.Data["new_state"].(*State); ok && ns != nil {
			cmu.Lock()
			changed = append(changed, ns)
			cmu.Unlock()
		}
	})
	defer unsub()
	c.Fire("call_service", map[string]any{"domain": domain, "service": name, "service_data": data}, cctx)
	if err := svc.handler(WithContext(ctx, cctx), call); err != nil {
		return nil, err
	}
	cmu.Lock()
	defer cmu.Unlock()
	return changed, nil
}

type ServiceNotFound struct{ Domain, Service string }

func (e *ServiceNotFound) Error() string {
	return fmt.Sprintf("service %s.%s not found", e.Domain, e.Service)
}

// resolveTargets reads entity_id, device_id and area_id from the service
// data (top level or under "target") and expands them to entity IDs.
func (c *Core) resolveTargets(domain string, data map[string]any) ([]string, error) {
	var ids []string
	seen := map[string]bool{}
	add := func(id string) {
		if !seen[id] {
			seen[id] = true
			ids = append(ids, id)
		}
	}
	sources := []map[string]any{data}
	if t, ok := data["target"].(map[string]any); ok {
		sources = append(sources, t)
	}
	c.mu.RLock()
	defer c.mu.RUnlock()
	for _, src := range sources {
		for _, id := range stringList(src["entity_id"]) {
			if id == "all" {
				for eid := range c.states {
					if d, _ := SplitEntityID(eid); d == domain || domain == "homeassistant" {
						add(eid)
					}
				}
				continue
			}
			if !ValidEntityID(id) {
				return nil, fmt.Errorf("invalid entity id %q", id)
			}
			add(id)
		}
		for _, did := range stringList(src["device_id"]) {
			for _, e := range c.entities {
				if e.DeviceID == did {
					add(e.EntityID)
				}
			}
		}
		for _, aid := range stringList(src["area_id"]) {
			for _, e := range c.entities {
				area := e.AreaID
				if area == "" && e.DeviceID != "" {
					if d := c.devices[e.DeviceID]; d != nil {
						area = d.AreaID
					}
				}
				if area == aid {
					add(e.EntityID)
				}
			}
		}
	}
	sort.Strings(ids)
	return ids, nil
}

func stringList(v any) []string {
	switch x := v.(type) {
	case string:
		if x == "" {
			return nil
		}
		return strings.Split(x, ",")
	case []string:
		return x
	case []any:
		out := make([]string, 0, len(x))
		for _, e := range x {
			if s, ok := e.(string); ok {
				out = append(out, s)
			}
		}
		return out
	}
	return nil
}

type ctxKey struct{}

// WithContext attaches the HA context of a service call to a Go context
// so that state writes made by the handler carry the same context id.
func WithContext(ctx context.Context, c Context) context.Context {
	return context.WithValue(ctx, ctxKey{}, c)
}

// ContextFrom returns the attached HA context, or a fresh one.
func ContextFrom(ctx context.Context) Context {
	if c, ok := ctx.Value(ctxKey{}).(Context); ok {
		return c
	}
	return NewContext()
}
