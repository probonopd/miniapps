/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Reads a BLE advertisement (its AD structures, as hex) into lines a person can read. Only formats that are
 * published, or documented by the open projects that read them, are decoded; everything else is shown as what it
 * is (whose manufacturer data, which service) and its bytes. Bytes the helper masked ("xx", the device address)
 * read as unknown: values made from them show "?".
 */
public final class Decoder {
	/** What one advertisement says. */
	public static final class Result {
		/** The local name, or null. */
		public String name;
		/** The most telling kind of data, for the list (e.g. "iBeacon", "BTHome"), or null. */
		public String kind;
		public Category category = Category.UNKNOWN;
		/**
		 * What the device says about itself that stays when its address changes: a beacon ID or its name, or null.
		 * Not unique (two headphones of one model share a name), only evidence.
		 */
		public String identity;
		/**
		 * Bytes that stay the same when the device changes its address, for a while (Becker et al., PoPETs 2019):
		 * a Windows beacon's last 23 bytes (about an hour), an iPhone's Handoff counter and data (until the user
		 * does something). Equal tokens on two addresses are strong evidence for one device; null if none.
		 */
		public String token;
		/** What the device is doing, where it says so (Apple Nearby Info: "screen on", "watch on wrist", ...). */
		public String status;
		/** What kind of device it calls itself, where it says so (Windows beacons: "Windows desktop", ...). */
		public String model;
		/** Measured values (temperature, humidity, battery, ...) as text, for sensors. */
		public final List<String> values = new ArrayList<>();
		/** The same values as numbers, for their time series. */
		public final List<Reading> readings = new ArrayList<>();
		public final List<String> lines = new ArrayList<>();
	}

	private static final Map<Integer, String> COMPANIES = new HashMap<>();
	private static final Map<Integer, String> SERVICES = new HashMap<>();
	private static final String[] APPEARANCE = {"unknown", "phone", "computer", "watch", "clock", "display",
		"remote control", "eyeglasses", "tag", "keyring", "media player", "barcode scanner", "thermometer",
		"heart rate sensor", "blood pressure", "HID", "glucose meter", "running/walking sensor", "cycling",
		"control device", "network device", "sensor", "light fixture", "fan", "HVAC", "air conditioning",
		"humidifier", "heating", "access control", "motorized device", "power device", "light source",
		"window covering", "audio sink", "audio source", "motorized vehicle", "domestic appliance", "wearable audio",
		"aircraft", "AV equipment", "display equipment", "hearing aid", "gaming", "signage"};

	static {
		COMPANIES.put(0x0002, "Intel");
		COMPANIES.put(0x000A, "Qualcomm (CSR)");
		COMPANIES.put(0x000D, "Texas Instruments");
		COMPANIES.put(0x001D, "Qualcomm");
		COMPANIES.put(0x0006, "Microsoft");
		COMPANIES.put(0x004C, "Apple");
		COMPANIES.put(0x0059, "Nordic Semiconductor");
		COMPANIES.put(0x0075, "Samsung");
		COMPANIES.put(0x0087, "Garmin");
		COMPANIES.put(0x00E0, "Google");
		COMPANIES.put(0x012D, "Sony");
		COMPANIES.put(0x0157, "Huami");
		COMPANIES.put(0x0171, "Amazon");
		COMPANIES.put(0x01DA, "Logitech");
		COMPANIES.put(0x02E5, "Espressif");
		COMPANIES.put(0x038F, "Xiaomi");
		COMPANIES.put(0x0499, "Ruuvi");
		COMPANIES.put(0x0969, "SwitchBot (Woan)");
		// Not assigned by the Bluetooth SIG; Govee devices use it anyway.
		COMPANIES.put(0xEC88, "Govee");

		SERVICES.put(0x1800, "Generic Access");
		SERVICES.put(0x1801, "Generic Attribute");
		SERVICES.put(0x180A, "Device Information");
		SERVICES.put(0x180D, "Heart Rate");
		SERVICES.put(0x180F, "Battery");
		SERVICES.put(0x1812, "HID");
		SERVICES.put(0x1816, "Cycling Speed and Cadence");
		SERVICES.put(0x181A, "Environmental Sensing");
		SERVICES.put(0xFCD2, "BTHome");
		SERVICES.put(0xFD5A, "Samsung SmartTag");
		SERVICES.put(0xFD6F, "Exposure Notification");
		SERVICES.put(0xFE00, "Amazon");
		SERVICES.put(0xFE03, "Amazon");
		SERVICES.put(0xFE0F, "Signify (Philips Hue)");
		SERVICES.put(0xFE2C, "Google Fast Pair");
		SERVICES.put(0xFE59, "Nordic DFU");
		SERVICES.put(0xFE95, "Xiaomi MiBeacon");
		SERVICES.put(0xFE9F, "Google");
		SERVICES.put(0xFEAA, "Eddystone");
		SERVICES.put(0xFEBE, "Bose");
		SERVICES.put(0xFEE0, "Huami");
		SERVICES.put(0xFEED, "Tile");
	}

	private Decoder() {
	}

	/** The advertisement as hex, masked bytes as "xx". */
	public static Result decode(String hex) {
		Bytes all = Bytes.parse(hex);
		Result r = new Result();
		// The name first: some manufacturer formats are recognized only by it.
		List<int[]> structures = new ArrayList<>();
		int i = 0;
		while (i < all.length()) {
			Integer len = all.u8(i);
			if (len == null || len == 0 || i + 1 + len > all.length()) {
				r.lines.add("malformed rest: " + all.slice(i, all.length()).hex());
				break;
			}
			structures.add(new int[] {i + 1, len});
			Integer type = all.u8(i + 1);
			if (type != null && (type == 0x08 || type == 0x09)) {
				r.name = all.slice(i + 2, i + 1 + len).text();
			}
			i += 1 + len;
		}
		for (int[] s : structures) {
			Integer type = all.u8(s[0]);
			Bytes d = all.slice(s[0] + 1, s[0] + s[1]);
			structure(r, type == null ? -1 : type, d);
		}
		r.category = Category.of(r.kind);
		if (r.identity == null && r.name != null) {
			r.identity = "name " + r.name;
		}
		return r;
	}

	private static void structure(Result r, int type, Bytes d) {
		switch (type) {
		case 0x01:
			r.lines.add("flags: " + flags(d.u8(0)));
			break;
		case 0x02:
		case 0x03:
		case 0x14:
			r.lines.add((type == 0x14 ? "solicits: " : "services: ") + uuids16(d));
			break;
		case 0x04:
		case 0x05:
			r.lines.add("services (32-bit): " + d.hex());
			break;
		case 0x06:
		case 0x07:
		case 0x15:
			r.lines.add((type == 0x15 ? "solicits: " : "services: ") + uuids128(d));
			break;
		case 0x08:
		case 0x09:
			r.lines.add("name: " + d.text());
			break;
		case 0x0A:
			r.lines.add("tx power: " + num(d.s8(0), 1, 0) + " dBm");
			break;
		case 0x16:
			serviceData(r, d);
			break;
		case 0x19:
			appearance(r, d.u16le(0));
			break;
		case 0x24:
			r.lines.add("URI: " + d.slice(1, d.length()).text());
			break;
		case 0xFF:
			manufacturer(r, d);
			break;
		default:
			r.lines.add(String.format(Locale.ROOT, "AD type 0x%02X: %s", type, d.hex()));
		}
	}

	private static String flags(Integer f) {
		if (f == null) {
			return "?";
		}
		List<String> s = new ArrayList<>();
		if ((f & 1) != 0) {
			s.add("limited discoverable");
		}
		if ((f & 2) != 0) {
			s.add("general discoverable");
		}
		if ((f & 4) != 0) {
			s.add("LE only");
		}
		if ((f & 0x18) != 0) {
			s.add("LE + classic");
		}
		return s.isEmpty() ? "none" : String.join(", ", s);
	}

	private static String uuids16(Bytes d) {
		List<String> s = new ArrayList<>();
		for (int i = 0; i + 2 <= d.length(); i += 2) {
			s.add(service(d.u16le(i)));
		}
		return String.join(", ", s);
	}

	private static String uuids128(Bytes d) {
		List<String> s = new ArrayList<>();
		for (int i = 0; i + 16 <= d.length(); i += 16) {
			s.add(uuid(d.slice(i, i + 16).reversed()));
		}
		return String.join(", ", s);
	}

	private static String service(Integer u) {
		if (u == null) {
			return "?";
		}
		String name = SERVICES.get(u);
		return String.format(Locale.ROOT, "0x%04X", u) + (name != null ? " " + name : "");
	}

	private static void appearance(Result r, Integer a) {
		if (a == null) {
			r.lines.add("appearance: ?");
			return;
		}
		int category = a >> 6;
		String name = category < APPEARANCE.length ? APPEARANCE[category] : "category " + category;
		r.lines.add(String.format(Locale.ROOT, "appearance: %s (0x%04X)", name, a));
	}

	private static void serviceData(Result r, Bytes d) {
		Integer u = d.u16le(0);
		Bytes p = d.slice(2, d.length());
		if (u == null) {
			r.lines.add("service data: " + d.hex());
			return;
		}
		switch (u) {
		case 0xFEAA:
			eddystone(r, p);
			break;
		case 0xFCD2:
			BtHome.decode(r, p);
			break;
		case 0x181A:
			environmental(r, p);
			break;
		case 0xFE95:
			miBeacon(r, p);
			break;
		case 0xFE2C:
			r.kind = "Google Fast Pair";
			if (p.length() == 3) {
				r.lines.add("Fast Pair: ready to pair, model " + p.hex());
			} else {
				r.lines.add("Fast Pair: not pairing (account data " + p.hex() + ")");
			}
			break;
		case 0xFD6F:
			r.kind = "Exposure Notification";
			r.lines.add("Exposure Notification: rolling ID " + p.slice(0, 16).hex() + ", metadata "
					+ p.slice(16, p.length()).hex());
			break;
		default:
			if (SERVICES.containsKey(u) && r.kind == null) {
				r.kind = SERVICES.get(u);
			}
			r.lines.add("service data " + service(u) + ": " + p.hex());
		}
	}

	private static void eddystone(Result r, Bytes p) {
		Integer frame = p.u8(0);
		r.kind = "Eddystone";
		if (frame == null) {
			r.lines.add("Eddystone: ?");
			return;
		}
		switch (frame) {
		case 0x00:
			r.identity = "Eddystone " + p.slice(2, 18).hex();
			r.lines.add("Eddystone UID: namespace " + p.slice(2, 12).hex() + ", instance " + p.slice(12, 18).hex()
					+ ", tx " + num(p.s8(1), 1, 0) + " dBm at 0 m");
			break;
		case 0x10:
			r.lines.add("Eddystone URL: " + eddystoneUrl(p) + ", tx " + num(p.s8(1), 1, 0) + " dBm at 0 m");
			break;
		case 0x20:
			Integer t = p.s16be(4);
			r.lines.add("Eddystone TLM: battery " + num(p.u16be(2), 1, 0) + " mV, "
					+ (t == null || t == -0x8000 ? "no temperature" : num(t, 1 / 256.0, 1) + " °C") + ", "
					+ num(p.u32be(6), 1, 0) + " frames, up " + num(p.u32be(10), 0.1 / 3600, 1) + " h");
			break;
		case 0x30:
			r.lines.add("Eddystone EID: " + p.slice(2, 10).hex());
			break;
		default:
			r.lines.add("Eddystone frame " + String.format(Locale.ROOT, "0x%02X", frame) + ": " + p.hex());
		}
	}

	private static final String[] URL_SCHEMES = {"http://www.", "https://www.", "http://", "https://"};
	private static final String[] URL_CODES = {".com/", ".org/", ".edu/", ".net/", ".info/", ".biz/", ".gov/",
		".com", ".org", ".edu", ".net", ".info", ".biz", ".gov"};

	private static String eddystoneUrl(Bytes p) {
		Integer scheme = p.u8(2);
		StringBuilder sb = new StringBuilder(scheme != null && scheme < URL_SCHEMES.length ? URL_SCHEMES[scheme] : "?");
		for (int i = 3; i < p.length(); i++) {
			Integer c = p.u8(i);
			if (c == null) {
				sb.append('?');
			} else if (c < URL_CODES.length) {
				sb.append(URL_CODES[c]);
			} else if (c > 0x20 && c < 0x7F) {
				sb.append((char) (int) c);
			} else {
				sb.append('?');
			}
		}
		return sb.toString();
	}

	/** The two custom formats of the alternative firmware for Xiaomi thermometers (ATC1441, pvvx). */
	private static void environmental(Result r, Bytes p) {
		if (p.length() == 13) {
			r.kind = "Thermometer (ATC)";
			sensor(r, "ATC", reading(r, TEMPERATURE, p.s16be(6), 0.1, 1, "°C") + ", "
					+ reading(r, HUMIDITY, p.u8(8), 1, 0, "%") + ", battery " + reading(r, BATTERY, p.u8(9), 1, 0, "%")
					+ " (" + reading(r, VOLTAGE, p.u16be(10), 1, 0, "mV") + "), count " + num(p.u8(12), 1, 0));
		} else if (p.length() == 15) {
			r.kind = "Thermometer (pvvx)";
			sensor(r, "pvvx", reading(r, TEMPERATURE, p.s16le(6), 0.01, 2, "°C") + ", "
					+ reading(r, HUMIDITY, p.u16le(8), 0.01, 2, "%") + ", battery "
					+ reading(r, BATTERY, p.u8(12), 1, 0, "%") + " (" + reading(r, VOLTAGE, p.u16le(10), 1, 0, "mV")
					+ "), count " + num(p.u8(13), 1, 0));
		} else {
			r.lines.add("service data 0x181A Environmental Sensing: " + p.hex());
		}
	}

	private static void miBeacon(Result r, Bytes p) {
		r.kind = "Xiaomi MiBeacon";
		Integer control = p.u16le(0);
		if (control == null) {
			r.lines.add("MiBeacon: " + p.hex());
			return;
		}
		r.lines.add(String.format(Locale.ROOT, "MiBeacon v%d: product 0x%04X, frame %s, %s", (control >> 12) & 0xF,
				p.u16le(2) == null ? -1 : p.u16le(2), num(p.u8(4), 1, 0),
				(control & 0x08) != 0 ? "encrypted" : "not encrypted"));
		r.identity = String.format(Locale.ROOT, "Xiaomi product 0x%04X", p.u16le(2) == null ? -1 : p.u16le(2));
		if ((control & 0x08) != 0) {
			r.lines.add("MiBeacon data: " + p.slice(5, p.length()).hex());
			return;
		}
		// Not (or no longer: the helper decrypts with a device's key) encrypted: header, then objects.
		int i = 5;
		if ((control & 0x10) != 0) {
			i += 6;
		}
		if ((control & 0x20) != 0) {
			Integer capability = p.u8(i);
			i += capability != null && (capability & 0x20) != 0 ? 3 : 1;
		}
		if ((control & 0x40) == 0) {
			r.lines.add("MiBeacon: no data (unpaired or announcing itself)");
			return;
		}
		while (i + 3 <= p.length()) {
			Integer id = p.u16le(i);
			Integer len = p.u8(i + 2);
			if (id == null || len == null || i + 3 + len > p.length()) {
				r.lines.add("MiBeacon rest: " + p.slice(i, p.length()).hex());
				return;
			}
			miObject(r, id, p.slice(i + 3, i + 3 + len));
			i += 3 + len;
		}
	}

	/** One MiBeacon object: the common ones decoded (after the open xiaomi-ble project), the others as bytes. */
	private static void miObject(Result r, int id, Bytes v) {
		switch (id) {
		case 0x1004:
			sensor(r, "MiBeacon", reading(r, TEMPERATURE, v.s16le(0), 0.1, 1, "°C"));
			break;
		case 0x1006:
			sensor(r, "MiBeacon", reading(r, HUMIDITY, v.u16le(0), 0.1, 1, "%"));
			break;
		case 0x100A:
			sensor(r, "MiBeacon", "battery " + reading(r, BATTERY, v.u8(0), 1, 0, "%"));
			break;
		case 0x100D:
			sensor(r, "MiBeacon", reading(r, TEMPERATURE, v.s16le(0), 0.1, 1, "°C") + ", "
					+ reading(r, HUMIDITY, v.u16le(2), 0.1, 1, "%"));
			break;
		case 0x4E16:
			// Xiaomi scale S200 (MJTZC02YM), after ESPHome's xiaomi_body_scale: profile, weight in 0.01 kg.
			r.kind = "Scale";
			sensor(r, "Scale", reading(r, WEIGHT, v.u32le(1), 0.01, 2, "kg") + ", profile " + num(v.u8(0), 1, 0));
			break;
		default:
			r.lines.add(String.format(Locale.ROOT, "MiBeacon object 0x%04X: %s", id, v.hex()));
		}
	}

	private static void manufacturer(Result r, Bytes d) {
		Integer company = d.u16le(0);
		Bytes p = d.slice(2, d.length());
		String who = company == null ? "?" : COMPANIES.get(company);
		String label = company == null ? "?" : String.format(Locale.ROOT, "0x%04X", company)
				+ (who != null ? " " + who : "");
		if (company != null && company == 0x004C) {
			apple(r, p);
		} else if (company != null && company == 0x0006) {
			microsoft(r, p);
		} else if (company != null && company == 0x0499) {
			ruuvi(r, p);
		} else if (company != null && company == 0xEC88 && govee(r, p)) {
			// Decoded by name.
		} else {
			if (who == null && r.name != null && (r.name.startsWith("Govee_") || r.name.startsWith("GV"))) {
				// Govee lights send under 0x8843, which nobody was assigned; only the name tells.
				who = "Govee";
			}
			if (who != null && r.kind == null) {
				r.kind = who;
			}
			r.lines.add("manufacturer " + label + ": " + p.hex());
		}
	}

	private static final Map<Integer, String> APPLE = new HashMap<>();

	static {
		APPLE.put(0x02, "iBeacon");
		APPLE.put(0x03, "AirPrint");
		APPLE.put(0x05, "AirDrop");
		APPLE.put(0x06, "HomeKit");
		APPLE.put(0x07, "proximity pairing (AirPods)");
		APPLE.put(0x08, "Hey Siri");
		APPLE.put(0x09, "AirPlay target");
		APPLE.put(0x0A, "AirPlay source");
		APPLE.put(0x0B, "Magic Switch");
		APPLE.put(0x0C, "Handoff");
		APPLE.put(0x0D, "tethering target");
		APPLE.put(0x0E, "tethering source");
		APPLE.put(0x0F, "nearby action");
		APPLE.put(0x10, "nearby info");
		APPLE.put(0x12, "Find My");
	}

	/** Apple's manufacturer data: a list of type, length, data; iBeacon is one of the types. */
	private static void apple(Result r, Bytes p) {
		int i = 0;
		while (i + 2 <= p.length()) {
			Integer type = p.u8(i);
			Integer len = p.u8(i + 1);
			if (type == null || len == null || i + 2 + len > p.length()) {
				r.lines.add("Apple: " + p.slice(i, p.length()).hex());
				return;
			}
			Bytes v = p.slice(i + 2, i + 2 + len);
			String name = APPLE.get(type);
			if (type == 0x0C && len >= 3) {
				// The clipboard flag changes on its own; the counter and the data only when the user acts.
				r.token = "handoff " + v.slice(1, len).hex();
			}
			if (type == 0x10 && len >= 2) {
				r.lines.add("Apple nearby info: " + nearby(r, v));
				if (r.kind == null) {
					r.kind = "Apple nearby info";
				}
				i += 2 + len;
				continue;
			}
			if (type == 0x02 && len == 21) {
				r.kind = "iBeacon";
				String id = uuid(v.slice(0, 16)) + ", major " + num(v.u16be(16), 1, 0) + ", minor "
						+ num(v.u16be(18), 1, 0);
				r.identity = "iBeacon " + id;
				r.lines.add("iBeacon: " + id + ", tx " + num(v.s8(20), 1, 0) + " dBm at 1 m");
			} else {
				if (r.kind == null) {
					r.kind = "Apple " + (name != null ? name : "device");
				}
				r.lines.add("Apple " + (name != null ? name : String.format(Locale.ROOT, "type 0x%02X", type)) + ": "
						+ v.hex());
			}
			i += 2 + len;
		}
	}

	/**
	 * Apple's Nearby Info, after github.com/furiousMAC/continuity (messages/nearby_info.md): the low half of the
	 * first byte is what the device is doing; the second byte holds flags. The project marks some bits uncertain.
	 */
	private static String nearby(Result r, Bytes v) {
		Integer status = v.u8(0);
		Integer flags = v.u8(1);
		if (status == null || flags == null) {
			return v.hex();
		}
		String action;
		switch (status & 0x0F) {
		case 0x01:
			action = "disabled";
			break;
		case 0x03:
			action = "idle, locked";
			break;
		case 0x05:
			action = "audio, locked";
			break;
		case 0x07:
			action = "screen on";
			break;
		case 0x09:
			action = "screen on, video";
			break;
		case 0x0A:
			action = "watch on wrist, unlocked";
			break;
		case 0x0B:
			action = "recently used";
			break;
		case 0x0D:
			action = "driving";
			break;
		case 0x0E:
			action = "call or FaceTime";
			break;
		default:
			action = String.format(Locale.ROOT, "action 0x%X", status & 0x0F);
		}
		r.status = action;
		List<String> f = new ArrayList<>();
		if ((status & 0x10) != 0) {
			f.add("primary device");
		}
		if ((status & 0x40) != 0) {
			f.add("AirDrop receiving");
		}
		if ((flags & 0x04) != 0) {
			f.add("WLAN on");
		}
		if ((flags & 0x20) != 0) {
			f.add("watch locked");
		}
		return action + (f.isEmpty() ? "" : ", " + String.join(", ", f)) + " (" + v.hex() + ")";
	}

	private static final String[] WINDOWS_DEVICES = {"?", "Xbox One", "?", "?", "?", "?", "iPhone", "iPad",
		"Android", "Windows desktop", "?", "Windows phone", "Linux", "Windows IoT", "Surface Hub", "Windows laptop",
		"Windows tablet"};

	private static void microsoft(Result r, Bytes p) {
		Integer scenario = p.u8(0);
		Integer device = p.u8(1);
		if (scenario != null && scenario == 0x01 && device != null) {
			int t = device & 0x1F;
			r.kind = "Microsoft CDP";
			r.model = t < WINDOWS_DEVICES.length && !"?".equals(WINDOWS_DEVICES[t]) ? WINDOWS_DEVICES[t] : null;
			if (p.length() >= 25) {
				r.token = "cdp " + p.slice(p.length() - 23, p.length()).hex();
			}
			r.lines.add("Microsoft Connected Devices: " + (t < WINDOWS_DEVICES.length ? WINDOWS_DEVICES[t] : "?")
					+ " (type " + t + "), " + p.slice(2, p.length()).hex());
		} else if (scenario != null && scenario == 0x03) {
			r.kind = "Microsoft Swift Pair";
			r.lines.add("Microsoft Swift Pair: " + p.slice(1, p.length()).hex());
		} else {
			r.kind = "Microsoft";
			r.lines.add("manufacturer 0x0006 Microsoft: " + p.hex());
		}
	}

	/** Ruuvi's published RAWv1 (3) and RAWv2 (5) formats. */
	private static void ruuvi(Result r, Bytes p) {
		Integer format = p.u8(0);
		r.kind = "RuuviTag";
		if (format != null && format == 5 && p.length() >= 18) {
			Integer power = p.u16be(13);
			sensor(r, "Ruuvi", reading(r, TEMPERATURE, p.s16be(1), 0.005, 2, "°C") + ", "
					+ reading(r, HUMIDITY, p.u16be(3), 0.0025, 2, "%") + ", "
					+ reading(r, PRESSURE, p.u16be(5) == null ? null : p.u16be(5) + 50000, 0.01, 2, "hPa"));
			r.lines.add("Ruuvi: acceleration " + num(p.s16be(7), 1, 0) + "/" + num(p.s16be(9), 1, 0) + "/"
					+ num(p.s16be(11), 1, 0) + " mG, battery " + num(power == null ? null : (power >> 5) + 1600, 1, 0)
					+ " mV, tx " + num(power == null ? null : (power & 0x1F) * 2 - 40, 1, 0) + " dBm, moves "
					+ num(p.u8(15), 1, 0) + ", sequence " + num(p.u16be(16), 1, 0));
		} else if (format != null && format == 3 && p.length() >= 14) {
			Integer whole = p.u8(2);
			Integer frac = p.u8(3);
			Double t = whole == null || frac == null ? null
					: ((whole & 0x80) != 0 ? -1 : 1) * ((whole & 0x7F) + frac / 100.0);
			sensor(r, "Ruuvi", reading(r, TEMPERATURE, t, 1, 2, "°C") + ", " + reading(r, HUMIDITY, p.u8(1), 0.5, 1, "%")
					+ ", " + reading(r, PRESSURE, p.u16be(4) == null ? null : p.u16be(4) + 50000, 0.01, 2, "hPa")
					+ ", battery " + reading(r, VOLTAGE, p.u16be(12), 1, 0, "mV"));
		} else {
			r.lines.add("manufacturer 0x0499 Ruuvi: " + p.hex());
		}
	}

	/** Govee thermometers; the format depends on the model, which only the name tells. */
	private static boolean govee(Result r, Bytes p) {
		String n = r.name == null ? "" : r.name;
		if (n.matches("GVH(5072|5075|5101|5102|5174|5177)_.*") && p.length() >= 5) {
			Integer b1 = p.u8(1);
			Integer b2 = p.u8(2);
			Integer b3 = p.u8(3);
			String values = "?";
			if (b1 != null && b2 != null && b3 != null) {
				int v = (b1 << 16) | (b2 << 8) | b3;
				boolean negative = (v & 0x800000) != 0;
				v &= 0x7FFFFF;
				values = reading(r, TEMPERATURE, (negative ? -1 : 1) * (v / 1000) / 10.0, 1, 1, "°C") + ", "
						+ reading(r, HUMIDITY, v % 1000 / 10.0, 1, 1, "%");
			}
			r.kind = "Govee thermometer";
			sensor(r, "Govee", values + ", battery " + reading(r, BATTERY, p.u8(4), 1, 0, "%"));
			return true;
		}
		if (n.startsWith("Govee_H5074") && p.length() >= 6) {
			r.kind = "Govee thermometer";
			sensor(r, "Govee", reading(r, TEMPERATURE, p.s16le(1), 0.01, 2, "°C") + ", "
					+ reading(r, HUMIDITY, p.u16le(3), 0.01, 2, "%") + ", battery " + reading(r, BATTERY, p.u8(5), 1, 0, "%"));
			return true;
		}
		return false;
	}

	static final String TEMPERATURE = "temperature";
	static final String HUMIDITY = "humidity";
	static final String BATTERY = "battery";
	static final String VOLTAGE = "battery voltage";
	static final String PRESSURE = "pressure";
	static final String WEIGHT = "weight";

	/** A measured value as a number: what it is, its unit, its value. */
	public static final class Reading {
		public final String name;
		public final String unit;
		public final double value;

		Reading(String name, String unit, double value) {
			this.name = name;
			this.unit = unit;
			this.value = value;
		}
	}

	/** A value as text for the list and the tiles, kept as a number too when it is known. */
	static String reading(Result r, String name, Number raw, double factor, int decimals, String unit) {
		if (raw != null) {
			r.readings.add(new Reading(name, unit, raw.doubleValue() * factor));
		}
		return num(raw, factor, decimals) + (unit.isEmpty() ? "" : " " + unit);
	}

	/** A measured value: a line of the list and a value of the tiles. */
	static void sensor(Result r, String source, String values) {
		r.lines.add(source + ": " + values);
		r.values.add(values);
	}

	/** A 128-bit UUID from its 16 bytes in reading order. */
	private static String uuid(Bytes b) {
		String h = b.hex();
		if (h.length() != 32) {
			return h;
		}
		return h.substring(0, 8) + "-" + h.substring(8, 12) + "-" + h.substring(12, 16) + "-" + h.substring(16, 20)
				+ "-" + h.substring(20);
	}

	/** A value times its factor, or "?" when it was made from masked or missing bytes. */
	static String num(Number raw, double factor, int decimals) {
		if (raw == null) {
			return "?";
		}
		return String.format(Locale.ROOT, "%." + decimals + "f", raw.doubleValue() * factor);
	}

	/** Bytes of an advertisement, any of which may be unknown (masked). */
	static final class Bytes {
		private final int[] b;

		Bytes(int[] b) {
			this.b = b;
		}

		static Bytes parse(String hex) {
			int[] b = new int[hex.length() / 2];
			for (int i = 0; i < b.length; i++) {
				String h = hex.substring(2 * i, 2 * i + 2);
				b[i] = "xx".equals(h) ? -1 : Integer.parseInt(h, 16);
			}
			return new Bytes(b);
		}

		int length() {
			return b.length;
		}

		Bytes slice(int from, int to) {
			from = Math.min(Math.max(from, 0), b.length);
			to = Math.min(Math.max(to, from), b.length);
			int[] s = new int[to - from];
			System.arraycopy(b, from, s, 0, s.length);
			return new Bytes(s);
		}

		Bytes reversed() {
			int[] s = new int[b.length];
			for (int i = 0; i < b.length; i++) {
				s[i] = b[b.length - 1 - i];
			}
			return new Bytes(s);
		}

		String hex() {
			StringBuilder sb = new StringBuilder();
			for (int v : b) {
				sb.append(v < 0 ? "xx" : String.format(Locale.ROOT, "%02x", v));
			}
			return sb.length() == 0 ? "(none)" : sb.toString();
		}

		String text() {
			byte[] t = new byte[b.length];
			for (int i = 0; i < b.length; i++) {
				t[i] = (byte) (b[i] < 0 ? '?' : b[i]);
			}
			return new String(t, StandardCharsets.UTF_8);
		}

		/** Little or big endian unsigned or signed integers of n bytes at i, or null if any byte is unknown. */
		Long get(int i, int n, boolean little, boolean signed) {
			if (i < 0 || i + n > b.length) {
				return null;
			}
			long v = 0;
			for (int k = 0; k < n; k++) {
				int x = b[little ? i + n - 1 - k : i + k];
				if (x < 0) {
					return null;
				}
				v = (v << 8) | x;
			}
			if (signed && (v & (1L << (8 * n - 1))) != 0) {
				v -= 1L << (8 * n);
			}
			return v;
		}

		Integer u8(int i) {
			return toInt(get(i, 1, true, false));
		}

		Integer s8(int i) {
			return toInt(get(i, 1, true, true));
		}

		Integer u16le(int i) {
			return toInt(get(i, 2, true, false));
		}

		Integer s16le(int i) {
			return toInt(get(i, 2, true, true));
		}

		Integer u16be(int i) {
			return toInt(get(i, 2, false, false));
		}

		Integer s16be(int i) {
			return toInt(get(i, 2, false, true));
		}

		Long u32le(int i) {
			return get(i, 4, true, false);
		}

				Long u32be(int i) {
			return get(i, 4, false, false);
		}

		private static Integer toInt(Long v) {
			return v == null ? null : (int) (long) v;
		}
	}
}
