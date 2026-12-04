/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.math.BigInteger;
import java.util.Locale;

/** ISO 11649 creditor references ("RF18 5390 0754 7034"): the structured reference of a GiroCode. */
final class Rf {
	private Rf() {
	}

	static String compact(String s) {
		return s.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
	}

	static boolean valid(String s) {
		String c = compact(s);
		if (!c.matches("RF[0-9]{2}[A-Z0-9]{1,21}")) {
			return false;
		}
		String r = c.substring(4) + c.substring(0, 4);
		StringBuilder n = new StringBuilder();
		for (char ch : r.toCharArray()) {
			n.append(Character.isDigit(ch) ? String.valueOf(ch) : String.valueOf(ch - 'A' + 10));
		}
		return new BigInteger(n.toString()).mod(BigInteger.valueOf(97)).intValue() == 1;
	}

	/** Characters that recognition reads for one another, in both directions. */
	private static final String[] LOOKALIKE = { "0O", "1I", "5S", "8B", "2Z", "6G" };

	/**
	 * The one valid reference that a single lookalike substitution (0/O, 1/I, 5/S, 8/B, 2/Z, 6/G) makes of a
	 * misread one, or null when none or several do: a checksum-backed repair as for the IBAN.
	 */
	static String repair(String s) {
		String c = compact(s);
		if (!c.matches("RF[0-9OISBZG]{2}[A-Z0-9]{1,21}")) {
			return null;
		}
		String found = null;
		for (int i = 2; i < c.length(); i++) {
			for (String pair : LOOKALIKE) {
				int k = pair.indexOf(c.charAt(i));
				if (k < 0) {
					continue;
				}
				String t = c.substring(0, i) + pair.charAt(1 - k) + c.substring(i + 1);
				if (valid(t)) {
					if (found != null && !found.equals(t)) {
						return null;
					}
					found = t;
				}
			}
		}
		return found;
	}
}
