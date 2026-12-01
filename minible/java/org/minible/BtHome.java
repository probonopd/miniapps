/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * BTHome v2 (bthome.io), the open format of many DIY and Shelly sensors: a device info byte, then objects of an id
 * and a value whose size the id fixes. An unknown id ends the reading, as the size of what follows is unknown.
 */
final class BtHome {
	private static final class Field {
		final String name;
		final int size;
		final boolean signed;
		final double factor;
		final String unit;

		Field(String name, int size, boolean signed, double factor, String unit) {
			this.name = name;
			this.size = size;
			this.signed = signed;
			this.factor = factor;
			this.unit = unit;
		}
	}

	private static final Map<Integer, Field> FIELDS = new HashMap<>();

	private static void put(int id, String name, int size, boolean signed, double factor, String unit) {
		FIELDS.put(id, new Field(name, size, signed, factor, unit));
	}

	static {
		put(0x00, "packet", 1, false, 1, "");
		put(0x01, "battery", 1, false, 1, "%");
		put(0x02, "temperature", 2, true, 0.01, "°C");
		put(0x03, "humidity", 2, false, 0.01, "%");
		put(0x04, "pressure", 3, false, 0.01, "hPa");
		put(0x05, "illuminance", 3, false, 0.01, "lx");
		put(0x06, "mass", 2, false, 0.01, "kg");
		put(0x07, "mass", 2, false, 0.01, "lb");
		put(0x08, "dew point", 2, true, 0.01, "°C");
		put(0x09, "count", 1, false, 1, "");
		put(0x0A, "energy", 3, false, 0.001, "kWh");
		put(0x0B, "power", 3, false, 0.01, "W");
		put(0x0C, "voltage", 2, false, 0.001, "V");
		put(0x0D, "PM2.5", 2, false, 1, "µg/m³");
		put(0x0E, "PM10", 2, false, 1, "µg/m³");
		put(0x12, "CO2", 2, false, 1, "ppm");
		put(0x13, "TVOC", 2, false, 1, "µg/m³");
		put(0x14, "moisture", 2, false, 0.01, "%");
		put(0x2E, "humidity", 1, false, 1, "%");
		put(0x2F, "moisture", 1, false, 1, "%");
		put(0x3A, "button", 1, false, 1, "");
		put(0x3D, "count", 2, false, 1, "");
		put(0x3E, "count", 4, false, 1, "");
		put(0x3F, "rotation", 2, true, 0.1, "°");
		put(0x40, "distance", 2, false, 1, "mm");
		put(0x41, "distance", 2, false, 0.1, "m");
		put(0x43, "current", 2, false, 0.001, "A");
		put(0x44, "speed", 2, false, 0.01, "m/s");
		put(0x45, "temperature", 2, true, 0.1, "°C");
		put(0x46, "UV index", 1, false, 0.1, "");
		put(0x4A, "voltage", 2, false, 0.1, "V");
		put(0x50, "timestamp", 4, false, 1, "s");
		// Binary sensors, one byte each: 0 off, 1 on.
		String[] binary = {"generic", "power", "opening", null, null, null, "battery low", "battery charging", "CO", "cold",
			"connectivity", "door", "garage door", "gas", "heat", "light", "lock", "moisture", "motion", "moving",
			"occupancy", "plug", "presence", "problem", "running", "safety", "smoke", "sound", "tamper", "vibration",
			"window"};
		for (int i = 0; i < binary.length; i++) {
			if (binary[i] != null) {
				put(0x0F + i, binary[i], 1, false, 1, "bool");
			}
		}
	}

	private BtHome() {
	}

	static void decode(Decoder.Result r, Decoder.Bytes p) {
		r.kind = "BTHome";
		Integer info = p.u8(0);
		if (info == null) {
			r.lines.add("BTHome: " + p.hex());
			return;
		}
		int version = info >> 5;
		if (version != 2) {
			r.lines.add("BTHome v" + version + ": " + p.hex());
			return;
		}
		if ((info & 1) != 0) {
			r.lines.add("BTHome: encrypted " + p.slice(1, p.length()).hex());
			return;
		}
		List<String> values = new ArrayList<>();
		int i = 1;
		while (i < p.length()) {
			Integer id = p.u8(i);
			Field f = id == null ? null : FIELDS.get(id);
			if (f == null) {
				values.add("object " + (id == null ? "?" : String.format(Locale.ROOT, "0x%02X", id)) + ": "
						+ p.slice(i + 1, p.length()).hex());
				break;
			}
			Long v = p.get(i + 1, f.size, true, f.signed);
			String text;
			if ("bool".equals(f.unit)) {
				text = v == null ? "?" : v != 0 ? "on" : "off";
			} else {
				int decimals = f.factor >= 1 ? 0 : (int) Math.round(-Math.log10(f.factor));
				text = Decoder.num(v, f.factor, decimals) + (f.unit.isEmpty() ? "" : " " + f.unit);
			}
			values.add(f.name + " " + text);
			i += 1 + f.size;
		}
		Decoder.sensor(r, "BTHome", String.join(", ", values) + ((info & 4) != 0 ? " (on change)" : ""));
	}
}
