/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

import java.util.ArrayList;
import java.util.List;
import org.miniapps.ui.Ui;

/**
 * What the numbers probably mean, in plain words, from what kind of device it is and how it behaves. Guesses, each
 * with the evidence it rests on; the user sees them as such.
 */
public final class Interpret {
	/** Typical signal bands; walls and bodies weaken the signal as much as distance does. */
	static final int ROOM_DBM = -65;
	static final int HOME_DBM = -80;
	static final int OUTSIDE_DBM = -85;
	/** Share of the listened nights a group must be here on to sleep here. */
	static final double SLEEPS = 0.7;

	private Interpret() {
	}

	/** Where the device usually is, from its median signal. */
	static String place(int typical) {
		if (typical >= ROOM_DBM) {
			return Ui.word("meist in diesem Raum", "usually in this room") + " (" + typical + " dBm)";
		}
		if (typical >= HOME_DBM) {
			return Ui.word("meist anderswo in der Wohnung", "usually elsewhere in the home") + " (" + typical
					+ " dBm)";
		}
		if (typical < OUTSIDE_DBM) {
			return Ui.word("wohl beim Nachbarn oder draußen", "probably a neighbor's or outside") + " (" + typical
					+ " dBm)";
		}
		return Ui.word("am Rand der Reichweite", "at the edge of range") + " (" + typical + " dBm)";
	}

	/** What a device's way of coming and going means for its kind. */
	static String motion(Motion.Verdict v, Role role, Decoder.Result r) {
		switch (v) {
		case MOVES:
			if (role == Role.FIXED) {
				return Ui.word("blendet ein und aus, obwohl fest: eher ein Nachbar, dessen Signal schwankt",
						"fades in and out although fixed: more likely a neighbor's with a varying signal");
			}
			return Ui.word("kommt und geht allmählich: wird hereingetragen und hinaus (beweglich)",
					"fades in and out: carried in and out (mobile)");
		case SWITCHES:
			if (role == Role.PERSON) {
				return Ui.word("erscheint und verschwindet schlagartig: Telefon schläft ein oder Bluetooth aus, "
						+ "nicht unbedingt fort", "appears and vanishes at once: the phone sleeps or Bluetooth is "
								+ "off, not necessarily gone");
			}
			if (role == Role.ITEM) {
				return Ui.word("erscheint und verschwindet schlagartig: wird ein- und ausgeschaltet (z. B. Kopfhörer)",
						"appears and vanishes at once: switched on and off (headphones, for example)");
			}
			return Ui.word("erscheint und verschwindet schlagartig: wird ein- und ausgeschaltet (fest)",
					"appears and vanishes at once: switched on and off (fixed)");
		default:
			return null;
		}
	}

	/** What a kind of device says by being here. */
	static String kind(Decoder.Result r, Role role) {
		String k = r.kind == null ? "" : r.kind;
		if (k.equals("Apple Find My")) {
			return Ui.word("ein Gegenstand fern vom Telefon seines Besitzers (oder ein Apple-Gerät ohne Netz)",
					"an item away from its owner's phone (or an Apple device without network)");
		}
		if (k.equals("Google Fast Pair") || k.equals("Apple proximity pairing (AirPods)")) {
			return Ui.word("Kopfhörer, eingeschaltet", "headphones, switched on");
		}
		if (k.equals("Apple AirPlay target")) {
			return Ui.word("ein AirPlay-Empfänger (Fernseher, Lautsprecher)", "an AirPlay receiver (TV, speaker)");
		}
		if (r.status != null) {
			return Ui.word("ein Apple-Gerät in Benutzung: ", "an Apple device in use: ") + r.status;
		}
		if (r.model != null) {
			return r.model;
		}
		if (role == Role.PERSON) {
			return Ui.word("am Körper getragen oder in der Tasche", "worn or carried");
		}
		return null;
	}

	/** What a group's nights and appliances say. */
	static List<String> group(int nightsHere, int nightsListened, List<String> applianceLines) {
		List<String> out = new ArrayList<>();
		if (nightsListened >= Household.MIN_NIGHTS && nightsHere >= SLEEPS * nightsListened) {
			out.add(String.format(java.util.Locale.ROOT, Ui.word("schläft wohl hier (%d von %d Nächten)",
					"probably sleeps here (%d of %d nights)"), nightsHere, nightsListened));
		} else if (nightsListened >= Household.MIN_NIGHTS && nightsHere == 0) {
			out.add(Ui.word("nachts nie da: kommt zu Besuch, zur Arbeit oder geht vorbei",
					"never here at night: visits, works here or passes by"));
		}
		for (String a : applianceLines) {
			out.add(Ui.word("schaltet wohl ein: ", "probably switches on: ") + a);
		}
		return out;
	}
}
