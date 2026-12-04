/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

/** What a device is, roughly, for colors and grouping: one color per category on every screen. */
public enum Category {
	PEOPLE("Telefone und Computer", "phones and computers", 0xFF7F77DD),
	WEARABLE("Uhren und Kopfhörer", "watches and headphones", 0xFFD4537E),
	TRACKER("Tracker", "trackers", 0xFFD85A30),
	HOME("Haus und Licht", "home and lights", 0xFFEF9F27),
	SENSOR("Sensoren", "sensors", 0xFF1D9E75),
	BEACON("Beacons", "beacons", 0xFF378ADD),
	UNKNOWN("Unbekannt", "unknown", 0xFF888780);

	public final String german;
	public final String english;
	public final int color;

	Category(String german, String english, int color) {
		this.german = german;
		this.english = english;
		this.color = color;
	}

	/** The category of a decoded advertisement, from its kind. */
	static Category of(String kind) {
		if (kind == null) {
			return UNKNOWN;
		}
		switch (kind) {
		case "BTHome":
		case "Thermometer (ATC)":
		case "Thermometer (pvvx)":
		case "RuuviTag":
		case "Govee thermometer":
		case "Xiaomi MiBeacon":
		case "Scale":
			return SENSOR;
		case "iBeacon":
		case "Eddystone":
			return BEACON;
		case "Apple Find My":
		case "Tile":
		case "Samsung SmartTag":
			return TRACKER;
		case "Huami":
		case "Garmin":
		case "Bose":
		case "Sony":
		case "Google Fast Pair":
		case "Apple proximity pairing (AirPods)":
			return WEARABLE;
		case "Govee":
		case "Signify (Philips Hue)":
		case "Amazon":
		case "SwitchBot (Woan)":
		case "Apple HomeKit":
		case "Apple AirPlay target":
			return HOME;
		default:
			if (kind.startsWith("Apple") || kind.startsWith("Microsoft") || kind.equals("Samsung")
					|| kind.equals("Google") || kind.equals("Exposure Notification")) {
				return PEOPLE;
			}
			return UNKNOWN;
		}
	}
}
