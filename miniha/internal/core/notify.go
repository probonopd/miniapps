/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package core

import (
	"context"
	"fmt"
	"sort"
	"sync"
	"time"
)

// Notification is a persistent notification as HA shows them in the
// sidebar: created by automations or the system, dismissed by the user.
type Notification struct {
	ID        string    `json:"notification_id"`
	Title     string    `json:"title"`
	Message   string    `json:"message"`
	CreatedAt time.Time `json:"created_at"`
}

type notifications struct {
	mu   sync.Mutex
	list map[string]*Notification
	seq  int
}

// Notify creates or replaces a notification and fires
// persistent_notifications_updated.
func (c *Core) Notify(id, title, message string) *Notification {
	c.notes.mu.Lock()
	if id == "" {
		c.notes.seq++
		id = fmt.Sprintf("n%d", c.notes.seq)
	}
	n := &Notification{ID: id, Title: title, Message: message, CreatedAt: c.Now()}
	c.notes.list[id] = n
	cp := *n
	c.notes.mu.Unlock()
	c.Fire("persistent_notifications_updated", map[string]any{"type": "added", "notification_id": id}, NewContext())
	return &cp
}

func (c *Core) Dismiss(id string) bool {
	c.notes.mu.Lock()
	_, ok := c.notes.list[id]
	delete(c.notes.list, id)
	c.notes.mu.Unlock()
	if ok {
		c.Fire("persistent_notifications_updated", map[string]any{"type": "removed", "notification_id": id}, NewContext())
	}
	return ok
}

func (c *Core) DismissAll() {
	c.notes.mu.Lock()
	c.notes.list = map[string]*Notification{}
	c.notes.mu.Unlock()
	c.Fire("persistent_notifications_updated", map[string]any{"type": "removed"}, NewContext())
}

func (c *Core) Notifications() []Notification {
	c.notes.mu.Lock()
	out := make([]Notification, 0, len(c.notes.list))
	for _, n := range c.notes.list {
		out = append(out, *n)
	}
	c.notes.mu.Unlock()
	sort.Slice(out, func(i, j int) bool { return out[i].CreatedAt.Before(out[j].CreatedAt) })
	return out
}

func (c *Core) registerNotificationServices() {
	c.RegisterService("persistent_notification", "create", func(_ context.Context, call ServiceCall) error {
		msg := strArg(call.Data, "message")
		if msg == "" {
			return fmt.Errorf("message is required")
		}
		c.Notify(strArg(call.Data, "notification_id"), strArg(call.Data, "title"), msg)
		return nil
	}, ServiceDesc{Name: "Create", Fields: map[string]any{"message": field("Message", true), "title": field("Title", false), "notification_id": field("Id to replace", false)}})
	c.RegisterService("persistent_notification", "dismiss", func(_ context.Context, call ServiceCall) error {
		id := strArg(call.Data, "notification_id")
		if id == "" {
			return fmt.Errorf("notification_id is required")
		}
		c.Dismiss(id)
		return nil
	}, ServiceDesc{Name: "Dismiss", Fields: map[string]any{"notification_id": field("Id", true)}})
	c.RegisterService("persistent_notification", "dismiss_all", func(_ context.Context, _ ServiceCall) error {
		c.DismissAll()
		return nil
	}, ServiceDesc{Name: "Dismiss all"})
}

// Locator resolves GPS coordinates to a zone name ("home", a zone's
// name, or "not_home"); installed by the zones package, used by GPS
// device trackers.
type Locator func(lat, lon float64, accuracy float64) string

func (c *Core) SetLocator(l Locator) {
	c.mu.Lock()
	c.locator = l
	c.mu.Unlock()
}

// Locate returns the zone for a position; without zones every position
// is not_home, which is what HA reports with no zone configured.
func (c *Core) Locate(lat, lon, accuracy float64) string {
	c.mu.RLock()
	l := c.locator
	c.mu.RUnlock()
	if l == nil {
		return "not_home"
	}
	return l(lat, lon, accuracy)
}
