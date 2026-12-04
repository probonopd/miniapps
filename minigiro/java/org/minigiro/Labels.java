/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.util.Locale;

/**
 * Field labels printed in front of values ("Zahlungsempfänger: Stadtwerke GmbH", "Verwendungszweck: 4711"):
 * they belong to the form of the invoice, not into the transfer. Recognized text often misspells them
 * ("Zahlungsemplänger") or loses the colon, so they are matched letter by letter with a few differences allowed.
 */
final class Labels {
	private Labels() {
	}

	private static final String[] WORDS = { "zahlungsempfänger", "empfänger", "kontoinhaber", "kontoinhaberin",
			"inhaber", "inhaberin", "begünstigter", "begünstigte", "verwendungszweck", "zahlungsreferenz", "name",
			"vorname", "firma" };

	/** The value without the labels in front of it ("Empfänger/Kontoinhaber: X GmbH" gives "X GmbH"). */
	static String strip(String value) {
		// "Angaben zum ..." as on the transfer form; "zum" alone may well start a name ("Zum Hirschen GmbH").
		String v = value.trim().replaceFirst("(?iu)^angaben\\s+zum\\s+", "");
		for (;;) {
			java.util.regex.Matcher m = java.util.regex.Pattern.compile("^([\\p{L}/.-]+)\\s*[:;.]?\\s*").matcher(v);
			if (!m.find() || m.end() >= v.length() || !isLabel(m.group(1))) {
				return v;
			}
			v = v.substring(m.end()).trim();
		}
	}

	private static boolean isLabel(String word) {
		String w = word.toLowerCase(Locale.GERMANY).replaceAll("[.:;]+$", "");
		for (String part : w.split("/")) {
			if (!part.isEmpty() && !matches(part)) {
				return false;
			}
		}
		return !w.isEmpty();
	}

	/** Exact for short words, up to one difference from 7 letters, up to two from 12. */
	private static boolean matches(String w) {
		for (String l : WORDS) {
			int allowed = l.length() >= 12 ? 2 : l.length() >= 7 ? 1 : 0;
			if (Math.abs(l.length() - w.length()) <= allowed && distance(l, w) <= allowed) {
				return true;
			}
		}
		return false;
	}

	/** Edit distance (insertions, deletions, substitutions). */
	static int distance(String a, String b) {
		int[] prev = new int[b.length() + 1], cur = new int[b.length() + 1];
		for (int j = 0; j <= b.length(); j++) {
			prev[j] = j;
		}
		for (int i = 1; i <= a.length(); i++) {
			cur[0] = i;
			for (int j = 1; j <= b.length(); j++) {
				int sub = prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
				cur[j] = Math.min(sub, Math.min(prev[j], cur[j - 1]) + 1);
			}
			int[] t = prev;
			prev = cur;
			cur = t;
		}
		return prev[b.length()];
	}
}
