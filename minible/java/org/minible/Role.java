/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

/**
 * What a device says about people being here, after what the device types are known to do (see BLE.md): a person's
 * own carried device (Apple Nearby Info and Handoff are sent by phones, watches and Macs in use; bands and watches
 * are worn), an item that is only somewhere (Find My is sent by an item away from its owner's phone, tags,
 * headphones), a fixed device (lights, AirPlay receivers, desktop PCs, beacons), or unknown. Ordered by use for
 * presence: the timeline lists them in this order.
 */
public enum Role {
	PERSON("Person", "person"),
	ITEM("Gegenstand", "item"),
	UNKNOWN("Unbekannt", "unknown"),
	FIXED("Fest", "fixed");

	public final String german;
	public final String english;

	Role(String german, String english) {
		this.german = german;
		this.english = english;
	}

	static Role of(Decoder.Result r) {
		String kind = r.kind == null ? "" : r.kind;
		switch (kind) {
		case "Apple nearby info":
		case "Apple Handoff":
		case "Huami":
		case "Garmin":
		case "Exposure Notification":
			return PERSON;
		case "Microsoft CDP":
			if (r.model == null) {
				return UNKNOWN;
			}
			switch (r.model) {
			case "Windows desktop":
			case "Xbox One":
			case "Surface Hub":
			case "Windows IoT":
				return FIXED;
			default:
				return PERSON;
			}
		case "Google Fast Pair":
		case "Apple proximity pairing (AirPods)":
			return ITEM;
		case "Apple AirPlay target":
			return FIXED;
		default:
			break;
		}
		switch (r.category) {
		case TRACKER:
			return ITEM;
		case HOME:
		case BEACON:
		case SENSOR:
			return FIXED;
		case WEARABLE:
			return PERSON;
		default:
			return UNKNOWN;
		}
	}
}
