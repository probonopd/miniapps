/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package core

import (
	"context"
	"fmt"
)

// Controller interfaces for the HA domains beyond on/off. A platform
// implements the ones its entity supports; the domain services below
// dispatch to them and report a clear error otherwise.

type Cover interface {
	OpenCover(ctx context.Context) error
	CloseCover(ctx context.Context) error
	StopCover(ctx context.Context) error
}

type CoverPosition interface {
	SetCoverPosition(ctx context.Context, position int) error
}

type CoverTilt interface {
	OpenCoverTilt(ctx context.Context) error
	CloseCoverTilt(ctx context.Context) error
	StopCoverTilt(ctx context.Context) error
	SetCoverTiltPosition(ctx context.Context, position int) error
}

// Climate: data carries the service data (temperature, target_temp_high,
// target_temp_low, hvac_mode for set_temperature).
type Climate interface {
	SetTemperature(ctx context.Context, data map[string]any) error
	SetHVACMode(ctx context.Context, mode string) error
}

type ClimateFanMode interface {
	SetFanMode(ctx context.Context, mode string) error
}

type ClimatePresetMode interface {
	SetPresetMode(ctx context.Context, mode string) error
}

type ClimateSwingMode interface {
	SetSwingMode(ctx context.Context, mode string) error
}

type ClimateHumidity interface {
	SetHumidity(ctx context.Context, humidity int) error
}

type FanSpeed interface {
	SetPercentage(ctx context.Context, percentage int) error
}

type FanOscillation interface {
	Oscillate(ctx context.Context, on bool) error
}

type FanDirection interface {
	SetDirection(ctx context.Context, direction string) error
}

type PresetMode interface {
	SetPresetMode(ctx context.Context, mode string) error
}

type Lock interface {
	Lock(ctx context.Context, code string) error
	Unlock(ctx context.Context, code string) error
}

type LockOpen interface {
	Open(ctx context.Context, code string) error
}

type Humidifier interface {
	SetHumidity(ctx context.Context, humidity int) error
}

type HumidifierMode interface {
	SetMode(ctx context.Context, mode string) error
}

type Valve interface {
	OpenValve(ctx context.Context) error
	CloseValve(ctx context.Context) error
}

type ValveStop interface {
	StopValve(ctx context.Context) error
}

type ValvePosition interface {
	SetValvePosition(ctx context.Context, position int) error
}

type Vacuum interface {
	Start(ctx context.Context) error
	Pause(ctx context.Context) error
	Stop(ctx context.Context) error
	ReturnToBase(ctx context.Context) error
}

type VacuumExtras interface {
	CleanSpot(ctx context.Context) error
	Locate(ctx context.Context) error
	SetFanSpeed(ctx context.Context, speed string) error
	SendCommand(ctx context.Context, command string, params any) error
}

type AlarmPanel interface {
	AlarmDisarm(ctx context.Context, code string) error
	AlarmArmHome(ctx context.Context, code string) error
	AlarmArmAway(ctx context.Context, code string) error
	AlarmArmNight(ctx context.Context, code string) error
	AlarmArmVacation(ctx context.Context, code string) error
	AlarmArmCustomBypass(ctx context.Context, code string) error
	AlarmTrigger(ctx context.Context, code string) error
}

type Update interface {
	Install(ctx context.Context, version string, backup bool) error
}

type WaterHeater interface {
	SetTemperature(ctx context.Context, data map[string]any) error
	SetOperationMode(ctx context.Context, mode string) error
}

type WaterHeaterAway interface {
	SetAwayMode(ctx context.Context, away bool) error
}

type LawnMower interface {
	StartMowing(ctx context.Context) error
	Pause(ctx context.Context) error
	Dock(ctx context.Context) error
}

// ImageSource is implemented by camera and image entities; the API
// serves it under /api/camera_proxy/<entity_id>.
type ImageSource interface {
	Image() (data []byte, contentType string)
}

type Notifier interface {
	SendMessage(ctx context.Context, message, title string) error
}

func intArg(data map[string]any, key string) (int, bool, error) {
	v, ok := data[key]
	if !ok {
		return 0, false, nil
	}
	switch x := v.(type) {
	case int:
		return x, true, nil
	case int64:
		return int(x), true, nil
	case uint64:
		return int(x), true, nil
	case float64:
		return int(x), true, nil
	case string:
		var n int
		if _, err := fmt.Sscan(x, &n); err == nil {
			return n, true, nil
		}
	}
	return 0, true, fmt.Errorf("%s must be a number", key)
}

func strArg(data map[string]any, key string) string {
	if v, ok := data[key]; ok && v != nil {
		return fmt.Sprint(v)
	}
	return ""
}

func boolArg(data map[string]any, key string) bool {
	switch x := data[key].(type) {
	case bool:
		return x
	case string:
		return x == "true" || x == "on" || x == "yes" || x == "1"
	}
	return false
}

// dispatch registers a service that calls fn on every targeted entity
// whose controller has the right interface; T is that interface.
func dispatch[T any](c *Core, domain, name string, desc ServiceDesc, fn func(ctx context.Context, ctl T, data map[string]any) error) {
	if desc.Target == nil {
		desc.Target = map[string]any{"entity": map[string]any{}}
	}
	c.RegisterService(domain, name, c.perEntity(domain, func(ctx context.Context, ctl any, data map[string]any) error {
		t, ok := ctl.(T)
		if !ok {
			return fmt.Errorf("entity does not support %s.%s", domain, name)
		}
		return fn(ctx, t, data)
	}), desc)
}

func field(desc string, required bool) map[string]any {
	return map[string]any{"description": desc, "required": required}
}

func (c *Core) registerDomainServices() {
	pos := map[string]any{"position": field("Position 0..100", true)}
	dispatch(c, "cover", "open_cover", ServiceDesc{Name: "Open"}, func(ctx context.Context, t Cover, _ map[string]any) error { return t.OpenCover(ctx) })
	dispatch(c, "cover", "close_cover", ServiceDesc{Name: "Close"}, func(ctx context.Context, t Cover, _ map[string]any) error { return t.CloseCover(ctx) })
	dispatch(c, "cover", "stop_cover", ServiceDesc{Name: "Stop"}, func(ctx context.Context, t Cover, _ map[string]any) error { return t.StopCover(ctx) })
	dispatch(c, "cover", "toggle", ServiceDesc{Name: "Toggle"}, func(ctx context.Context, t Cover, _ map[string]any) error {
		// Closed or closing opens, anything else closes, as in HA.
		if ce, ok := t.(interface{ CoverState() string }); ok {
			switch ce.CoverState() {
			case "closed", "closing":
				return t.OpenCover(ctx)
			}
		}
		return t.CloseCover(ctx)
	})
	dispatch(c, "cover", "set_cover_position", ServiceDesc{Name: "Set position", Fields: pos}, func(ctx context.Context, t CoverPosition, d map[string]any) error {
		p, ok, err := intArg(d, "position")
		if err != nil || !ok {
			return fmt.Errorf("position is required")
		}
		return t.SetCoverPosition(ctx, p)
	})
	dispatch(c, "cover", "open_cover_tilt", ServiceDesc{Name: "Open tilt"}, func(ctx context.Context, t CoverTilt, _ map[string]any) error { return t.OpenCoverTilt(ctx) })
	dispatch(c, "cover", "close_cover_tilt", ServiceDesc{Name: "Close tilt"}, func(ctx context.Context, t CoverTilt, _ map[string]any) error { return t.CloseCoverTilt(ctx) })
	dispatch(c, "cover", "stop_cover_tilt", ServiceDesc{Name: "Stop tilt"}, func(ctx context.Context, t CoverTilt, _ map[string]any) error { return t.StopCoverTilt(ctx) })
	dispatch(c, "cover", "set_cover_tilt_position", ServiceDesc{Name: "Set tilt position", Fields: map[string]any{"tilt_position": field("Tilt 0..100", true)}}, func(ctx context.Context, t CoverTilt, d map[string]any) error {
		p, ok, err := intArg(d, "tilt_position")
		if err != nil || !ok {
			return fmt.Errorf("tilt_position is required")
		}
		return t.SetCoverTiltPosition(ctx, p)
	})

	c.RegisterOnOffDomain("climate")
	dispatch(c, "climate", "set_temperature", ServiceDesc{Name: "Set temperature", Fields: map[string]any{"temperature": field("Target", false), "target_temp_high": field("Upper target", false), "target_temp_low": field("Lower target", false), "hvac_mode": field("HVAC mode", false)}}, func(ctx context.Context, t Climate, d map[string]any) error { return t.SetTemperature(ctx, d) })
	dispatch(c, "climate", "set_hvac_mode", ServiceDesc{Name: "Set HVAC mode", Fields: map[string]any{"hvac_mode": field("Mode", true)}}, func(ctx context.Context, t Climate, d map[string]any) error {
		return t.SetHVACMode(ctx, strArg(d, "hvac_mode"))
	})
	dispatch(c, "climate", "set_fan_mode", ServiceDesc{Name: "Set fan mode", Fields: map[string]any{"fan_mode": field("Mode", true)}}, func(ctx context.Context, t ClimateFanMode, d map[string]any) error {
		return t.SetFanMode(ctx, strArg(d, "fan_mode"))
	})
	dispatch(c, "climate", "set_preset_mode", ServiceDesc{Name: "Set preset mode", Fields: map[string]any{"preset_mode": field("Mode", true)}}, func(ctx context.Context, t ClimatePresetMode, d map[string]any) error {
		return t.SetPresetMode(ctx, strArg(d, "preset_mode"))
	})
	dispatch(c, "climate", "set_swing_mode", ServiceDesc{Name: "Set swing mode", Fields: map[string]any{"swing_mode": field("Mode", true)}}, func(ctx context.Context, t ClimateSwingMode, d map[string]any) error {
		return t.SetSwingMode(ctx, strArg(d, "swing_mode"))
	})
	dispatch(c, "climate", "set_humidity", ServiceDesc{Name: "Set humidity", Fields: map[string]any{"humidity": field("Target humidity", true)}}, func(ctx context.Context, t ClimateHumidity, d map[string]any) error {
		h, ok, err := intArg(d, "humidity")
		if err != nil || !ok {
			return fmt.Errorf("humidity is required")
		}
		return t.SetHumidity(ctx, h)
	})

	c.RegisterOnOffDomain("fan")
	dispatch(c, "fan", "set_percentage", ServiceDesc{Name: "Set speed", Fields: map[string]any{"percentage": field("0..100", true)}}, func(ctx context.Context, t FanSpeed, d map[string]any) error {
		p, ok, err := intArg(d, "percentage")
		if err != nil || !ok {
			return fmt.Errorf("percentage is required")
		}
		return t.SetPercentage(ctx, p)
	})
	dispatch(c, "fan", "increase_speed", ServiceDesc{Name: "Increase speed"}, func(ctx context.Context, t FanSpeed, d map[string]any) error {
		step, _, _ := intArg(d, "percentage_step")
		if step == 0 {
			step = 25
		}
		cur := 0
		if g, ok := t.(interface{ Percentage() int }); ok {
			cur = g.Percentage()
		}
		return t.SetPercentage(ctx, min(100, cur+step))
	})
	dispatch(c, "fan", "decrease_speed", ServiceDesc{Name: "Decrease speed"}, func(ctx context.Context, t FanSpeed, d map[string]any) error {
		step, _, _ := intArg(d, "percentage_step")
		if step == 0 {
			step = 25
		}
		cur := 0
		if g, ok := t.(interface{ Percentage() int }); ok {
			cur = g.Percentage()
		}
		return t.SetPercentage(ctx, max(0, cur-step))
	})
	dispatch(c, "fan", "oscillate", ServiceDesc{Name: "Oscillate", Fields: map[string]any{"oscillating": field("true/false", true)}}, func(ctx context.Context, t FanOscillation, d map[string]any) error {
		return t.Oscillate(ctx, boolArg(d, "oscillating"))
	})
	dispatch(c, "fan", "set_direction", ServiceDesc{Name: "Set direction", Fields: map[string]any{"direction": field("forward/reverse", true)}}, func(ctx context.Context, t FanDirection, d map[string]any) error {
		return t.SetDirection(ctx, strArg(d, "direction"))
	})
	dispatch(c, "fan", "set_preset_mode", ServiceDesc{Name: "Set preset mode", Fields: map[string]any{"preset_mode": field("Mode", true)}}, func(ctx context.Context, t PresetMode, d map[string]any) error {
		return t.SetPresetMode(ctx, strArg(d, "preset_mode"))
	})

	code := map[string]any{"code": field("Code", false)}
	dispatch(c, "lock", "lock", ServiceDesc{Name: "Lock", Fields: code}, func(ctx context.Context, t Lock, d map[string]any) error { return t.Lock(ctx, strArg(d, "code")) })
	dispatch(c, "lock", "unlock", ServiceDesc{Name: "Unlock", Fields: code}, func(ctx context.Context, t Lock, d map[string]any) error { return t.Unlock(ctx, strArg(d, "code")) })
	dispatch(c, "lock", "open", ServiceDesc{Name: "Open", Fields: code}, func(ctx context.Context, t LockOpen, d map[string]any) error { return t.Open(ctx, strArg(d, "code")) })

	c.RegisterOnOffDomain("humidifier")
	dispatch(c, "humidifier", "set_humidity", ServiceDesc{Name: "Set humidity", Fields: map[string]any{"humidity": field("Target", true)}}, func(ctx context.Context, t Humidifier, d map[string]any) error {
		h, ok, err := intArg(d, "humidity")
		if err != nil || !ok {
			return fmt.Errorf("humidity is required")
		}
		return t.SetHumidity(ctx, h)
	})
	dispatch(c, "humidifier", "set_mode", ServiceDesc{Name: "Set mode", Fields: map[string]any{"mode": field("Mode", true)}}, func(ctx context.Context, t HumidifierMode, d map[string]any) error {
		return t.SetMode(ctx, strArg(d, "mode"))
	})

	c.RegisterOnOffDomain("siren")

	dispatch(c, "valve", "open_valve", ServiceDesc{Name: "Open"}, func(ctx context.Context, t Valve, _ map[string]any) error { return t.OpenValve(ctx) })
	dispatch(c, "valve", "close_valve", ServiceDesc{Name: "Close"}, func(ctx context.Context, t Valve, _ map[string]any) error { return t.CloseValve(ctx) })
	dispatch(c, "valve", "stop_valve", ServiceDesc{Name: "Stop"}, func(ctx context.Context, t ValveStop, _ map[string]any) error { return t.StopValve(ctx) })
	dispatch(c, "valve", "toggle", ServiceDesc{Name: "Toggle"}, func(ctx context.Context, t Valve, _ map[string]any) error {
		if ce, ok := t.(interface{ ValveState() string }); ok {
			switch ce.ValveState() {
			case "closed", "closing":
				return t.OpenValve(ctx)
			}
		}
		return t.CloseValve(ctx)
	})
	dispatch(c, "valve", "set_valve_position", ServiceDesc{Name: "Set position", Fields: pos}, func(ctx context.Context, t ValvePosition, d map[string]any) error {
		p, ok, err := intArg(d, "position")
		if err != nil || !ok {
			return fmt.Errorf("position is required")
		}
		return t.SetValvePosition(ctx, p)
	})

	dispatch(c, "vacuum", "start", ServiceDesc{Name: "Start"}, func(ctx context.Context, t Vacuum, _ map[string]any) error { return t.Start(ctx) })
	dispatch(c, "vacuum", "pause", ServiceDesc{Name: "Pause"}, func(ctx context.Context, t Vacuum, _ map[string]any) error { return t.Pause(ctx) })
	dispatch(c, "vacuum", "stop", ServiceDesc{Name: "Stop"}, func(ctx context.Context, t Vacuum, _ map[string]any) error { return t.Stop(ctx) })
	dispatch(c, "vacuum", "return_to_base", ServiceDesc{Name: "Return to base"}, func(ctx context.Context, t Vacuum, _ map[string]any) error { return t.ReturnToBase(ctx) })
	dispatch(c, "vacuum", "clean_spot", ServiceDesc{Name: "Clean spot"}, func(ctx context.Context, t VacuumExtras, _ map[string]any) error { return t.CleanSpot(ctx) })
	dispatch(c, "vacuum", "locate", ServiceDesc{Name: "Locate"}, func(ctx context.Context, t VacuumExtras, _ map[string]any) error { return t.Locate(ctx) })
	dispatch(c, "vacuum", "set_fan_speed", ServiceDesc{Name: "Set fan speed", Fields: map[string]any{"fan_speed": field("Speed", true)}}, func(ctx context.Context, t VacuumExtras, d map[string]any) error {
		return t.SetFanSpeed(ctx, strArg(d, "fan_speed"))
	})
	dispatch(c, "vacuum", "send_command", ServiceDesc{Name: "Send command", Fields: map[string]any{"command": field("Command", true), "params": field("Parameters", false)}}, func(ctx context.Context, t VacuumExtras, d map[string]any) error {
		return t.SendCommand(ctx, strArg(d, "command"), d["params"])
	})

	arm := func(name string, fn func(AlarmPanel, context.Context, string) error) {
		dispatch(c, "alarm_control_panel", name, ServiceDesc{Name: name, Fields: code}, func(ctx context.Context, t AlarmPanel, d map[string]any) error { return fn(t, ctx, strArg(d, "code")) })
	}
	arm("alarm_disarm", func(t AlarmPanel, ctx context.Context, c string) error { return t.AlarmDisarm(ctx, c) })
	arm("alarm_arm_home", func(t AlarmPanel, ctx context.Context, c string) error { return t.AlarmArmHome(ctx, c) })
	arm("alarm_arm_away", func(t AlarmPanel, ctx context.Context, c string) error { return t.AlarmArmAway(ctx, c) })
	arm("alarm_arm_night", func(t AlarmPanel, ctx context.Context, c string) error { return t.AlarmArmNight(ctx, c) })
	arm("alarm_arm_vacation", func(t AlarmPanel, ctx context.Context, c string) error { return t.AlarmArmVacation(ctx, c) })
	arm("alarm_arm_custom_bypass", func(t AlarmPanel, ctx context.Context, c string) error { return t.AlarmArmCustomBypass(ctx, c) })
	arm("alarm_trigger", func(t AlarmPanel, ctx context.Context, c string) error { return t.AlarmTrigger(ctx, c) })

	dispatch(c, "update", "install", ServiceDesc{Name: "Install", Fields: map[string]any{"version": field("Version", false), "backup": field("Backup first", false)}}, func(ctx context.Context, t Update, d map[string]any) error {
		return t.Install(ctx, strArg(d, "version"), boolArg(d, "backup"))
	})

	c.RegisterOnOffDomain("water_heater")
	dispatch(c, "water_heater", "set_temperature", ServiceDesc{Name: "Set temperature", Fields: map[string]any{"temperature": field("Target", true), "operation_mode": field("Mode", false)}}, func(ctx context.Context, t WaterHeater, d map[string]any) error { return t.SetTemperature(ctx, d) })
	dispatch(c, "water_heater", "set_operation_mode", ServiceDesc{Name: "Set mode", Fields: map[string]any{"operation_mode": field("Mode", true)}}, func(ctx context.Context, t WaterHeater, d map[string]any) error {
		return t.SetOperationMode(ctx, strArg(d, "operation_mode"))
	})
	dispatch(c, "water_heater", "set_away_mode", ServiceDesc{Name: "Set away mode", Fields: map[string]any{"away_mode": field("true/false", true)}}, func(ctx context.Context, t WaterHeaterAway, d map[string]any) error {
		return t.SetAwayMode(ctx, boolArg(d, "away_mode"))
	})

	dispatch(c, "lawn_mower", "start_mowing", ServiceDesc{Name: "Start mowing"}, func(ctx context.Context, t LawnMower, _ map[string]any) error { return t.StartMowing(ctx) })
	dispatch(c, "lawn_mower", "pause", ServiceDesc{Name: "Pause"}, func(ctx context.Context, t LawnMower, _ map[string]any) error { return t.Pause(ctx) })
	dispatch(c, "lawn_mower", "dock", ServiceDesc{Name: "Dock"}, func(ctx context.Context, t LawnMower, _ map[string]any) error { return t.Dock(ctx) })

	dispatch(c, "notify", "send_message", ServiceDesc{Name: "Send message", Fields: map[string]any{"message": field("Message", true), "title": field("Title", false)}}, func(ctx context.Context, t Notifier, d map[string]any) error {
		msg := strArg(d, "message")
		if msg == "" {
			return fmt.Errorf("message is required")
		}
		return t.SendMessage(ctx, msg, strArg(d, "title"))
	})
}
