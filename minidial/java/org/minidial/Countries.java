/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minidial;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Calling codes and dialing prefixes of the countries conference invitations usually list numbers for. */
final class Countries {
	private static final Map<String, String> CODES = new HashMap<>();

	static {
		String[] table = {
			"de", "49", "at", "43", "ch", "41", "li", "423", "lu", "352", "nl", "31", "be", "32", "fr", "33",
			"it", "39", "es", "34", "pt", "351", "gb", "44", "ie", "353", "dk", "45", "se", "46", "no", "47",
			"fi", "358", "pl", "48", "cz", "420", "sk", "421", "hu", "36", "si", "386", "hr", "385", "ro", "40",
			"bg", "359", "gr", "30", "us", "1", "ca", "1", "au", "61", "nz", "64", "jp", "81", "in", "91",
			"br", "55", "mx", "52", "za", "27", "il", "972", "tr", "90", "sg", "65", "hk", "852",
		};
		for (int i = 0; i < table.length; i += 2) {
			CODES.put(table[i], table[i + 1]);
		}
	}

	private Countries() {
	}

	/** The calling code of the country (ISO 3166 two letters, as the SIM reports it), or null if unknown. */
	static String callingCode(String iso) {
		return iso == null ? null : CODES.get(iso.toLowerCase(Locale.ROOT));
	}

	/** The calling code a full number ("+" and digits) starts with, among those known here, or null. */
	static String callingCodeOf(String digits) {
		// Calling codes are prefix-free: at most one of the three lengths fits.
		for (int n = 1; n <= 3 && n < digits.length(); n++) {
			if (CODES.containsValue(digits.substring(0, n))) {
				return digits.substring(0, n);
			}
		}
		return null;
	}

	/** What a phone in the country of that calling code dials for "+": "011" in North America, else "00". */
	static String internationalPrefix(String callingCode) {
		return "1".equals(callingCode) ? "011" : "00";
	}

	/** What a phone in that country dials before a national number: "1" in North America, none in Italy. */
	static String trunkPrefix(String callingCode) {
		switch (callingCode) {
		case "1":
			return "1";
		case "39":
			return "";
		default:
			return "0";
		}
	}
}
