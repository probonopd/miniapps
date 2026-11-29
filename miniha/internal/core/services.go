/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package core

import (
	"context"
	"errors"
	"fmt"
)

// OnOff is implemented by controllers of entities that can be switched.
// Data carries the service data (brightness for lights, for example).
type OnOff interface {
	TurnOn(ctx context.Context, data map[string]any) error
	TurnOff(ctx context.Context, data map[string]any) error
}

// ValueSetter is implemented by number and text controllers.
type ValueSetter interface {
	SetValue(ctx context.Context, value any) error
}

// OptionSelector is implemented by select controllers.
type OptionSelector interface {
	SelectOption(ctx context.Context, option string) error
}

// Presser is implemented by button controllers.
type Presser interface {
	Press(ctx context.Context) error
}

var onOffDomains = []string{"switch", "light", "fan", "input_boolean", "automation", "script", "cover", "lock", "climate", "humidifier", "siren", "valve"}

var turnOnFields = map[string]any{
	"brightness":        map[string]any{"description": "Brightness 0..255"},
	"brightness_pct":    map[string]any{"description": "Brightness in percent"},
	"color_temp_kelvin": map[string]any{"description": "Color temperature in Kelvin"},
	"color_temp":        map[string]any{"description": "Color temperature in mireds"},
	"rgb_color":         map[string]any{"description": "[r, g, b]"},
	"hs_color":          map[string]any{"description": "[hue, saturation]"},
	"xy_color":          map[string]any{"description": "[x, y]"},
	"effect":            map[string]any{"description": "Effect name"},
	"transition":        map[string]any{"description": "Transition time in seconds"},
}

func (c *Core) registerBuiltinServices() {
	target := map[string]any{"entity": map[string]any{}}
	for _, domain := range []string{"switch", "light", "homeassistant"} {
		fields := map[string]any{}
		if domain == "light" {
			fields = turnOnFields
		}
		c.RegisterService(domain, "turn_on", c.onOffService(domain, "on"), ServiceDesc{Name: "Turn on", Description: "Turns on one or more entities", Fields: fields, Target: target})
		c.RegisterService(domain, "turn_off", c.onOffService(domain, "off"), ServiceDesc{Name: "Turn off", Description: "Turns off one or more entities", Target: target})
		c.RegisterService(domain, "toggle", c.onOffService(domain, "toggle"), ServiceDesc{Name: "Toggle", Description: "Toggles one or more entities", Target: target})
	}
	value := map[string]any{"value": map[string]any{"description": "The value to set", "required": true}}
	c.RegisterService("number", "set_value", c.perEntity("number", func(ctx context.Context, ctl any, data map[string]any) error {
		v, ok := data["value"]
		if !ok {
			return fmt.Errorf("value is required")
		}
		setter, ok := ctl.(ValueSetter)
		if !ok {
			return fmt.Errorf("entity does not accept values")
		}
		return setter.SetValue(ctx, v)
	}), ServiceDesc{Name: "Set", Description: "Sets the value of a number entity", Fields: value, Target: target})
	c.RegisterService("text", "set_value", c.perEntity("text", func(ctx context.Context, ctl any, data map[string]any) error {
		v, ok := data["value"].(string)
		if !ok {
			return fmt.Errorf("value must be a string")
		}
		setter, ok := ctl.(ValueSetter)
		if !ok {
			return fmt.Errorf("entity does not accept values")
		}
		return setter.SetValue(ctx, v)
	}), ServiceDesc{Name: "Set value", Description: "Sets the value of a text entity", Fields: value, Target: target})
	c.RegisterService("select", "select_option", c.perEntity("select", func(ctx context.Context, ctl any, data map[string]any) error {
		o, ok := data["option"].(string)
		if !ok {
			return fmt.Errorf("option must be a string")
		}
		sel, ok := ctl.(OptionSelector)
		if !ok {
			return fmt.Errorf("entity is not selectable")
		}
		return sel.SelectOption(ctx, o)
	}), ServiceDesc{Name: "Select", Description: "Selects an option of a select entity", Fields: map[string]any{"option": map[string]any{"description": "Option to select", "required": true}}, Target: target})
	c.RegisterService("button", "press", c.perEntity("button", func(ctx context.Context, ctl any, _ map[string]any) error {
		p, ok := ctl.(Presser)
		if !ok {
			return fmt.Errorf("entity is not a button")
		}
		return p.Press(ctx)
	}), ServiceDesc{Name: "Press", Description: "Presses a button entity", Target: target})
}

// perEntity runs fn for every targeted entity of the domain.
func (c *Core) perEntity(domain string, fn func(ctx context.Context, ctl any, data map[string]any) error) ServiceHandler {
	return func(ctx context.Context, call ServiceCall) error {
		if len(call.EntityIDs) == 0 {
			return fmt.Errorf("%s.%s: no entity_id given", call.Domain, call.Service)
		}
		var errs []error
		for _, id := range call.EntityIDs {
			if d, _ := SplitEntityID(id); d != domain {
				errs = append(errs, fmt.Errorf("%s is not a %s entity", id, domain))
				continue
			}
			ctl := c.Controller(id)
			if ctl == nil {
				errs = append(errs, fmt.Errorf("%s has no controller", id))
				continue
			}
			if err := fn(ctx, ctl, call.Data); err != nil {
				errs = append(errs, fmt.Errorf("%s: %w", id, err))
			}
		}
		return errors.Join(errs...)
	}
}

// onOffService dispatches turn_on/turn_off/toggle to each target's
// controller. homeassistant.* accepts any domain that supports it.
func (c *Core) onOffService(domain, action string) ServiceHandler {
	return func(ctx context.Context, call ServiceCall) error {
		if len(call.EntityIDs) == 0 {
			return fmt.Errorf("%s.%s: no entity_id given", call.Domain, call.Service)
		}
		var errs []error
		for _, id := range call.EntityIDs {
			d, _ := SplitEntityID(id)
			if domain != "homeassistant" && d != domain {
				errs = append(errs, fmt.Errorf("%s is not a %s entity", id, domain))
				continue
			}
			ctl, ok := c.Controller(id).(OnOff)
			if !ok {
				errs = append(errs, fmt.Errorf("%s cannot be turned on or off", id))
				continue
			}
			act := action
			if act == "toggle" {
				// Climate and water heaters report a mode, so anything
				// but "off"/unknown/unavailable counts as on.
				st := c.GetState(id)
				switch {
				case st == nil, st.State == StateOff, st.State == StateUnknown, st.State == StateUnavailable:
					act = "on"
				default:
					act = "off"
				}
			}
			var err error
			if act == "on" {
				err = ctl.TurnOn(ctx, call.Data)
			} else {
				err = ctl.TurnOff(ctx, call.Data)
			}
			if err != nil {
				errs = append(errs, fmt.Errorf("%s: %w", id, err))
			}
		}
		return errors.Join(errs...)
	}
}

// RegisterOnOffDomain adds turn_on/turn_off/toggle for a domain whose
// controllers implement OnOff (automation, script, fan, ...).
func (c *Core) RegisterOnOffDomain(domain string) {
	target := map[string]any{"entity": map[string]any{}}
	c.RegisterService(domain, "turn_on", c.onOffService(domain, "on"), ServiceDesc{Name: "Turn on", Target: target})
	c.RegisterService(domain, "turn_off", c.onOffService(domain, "off"), ServiceDesc{Name: "Turn off", Target: target})
	c.RegisterService(domain, "toggle", c.onOffService(domain, "toggle"), ServiceDesc{Name: "Toggle", Target: target})
}
