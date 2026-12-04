/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** IBANs: validation (ISO 13616 mod 97), formatting, and finding them in recognized text. */
final class Iban {
	private Iban() {
	}

	/**
	 * BBAN structure per country as in the SWIFT IBAN registry: n = digits, a = uppercase letters, c = alphanumeric.
	 * The structure tells for every position which lookalike characters a recognizer may have confused.
	 */
	private static final String[][] SPEC = { { "AD", "8n,12c" }, { "AT", "16n" }, { "BE", "12n" },
			{ "BG", "4a,6n,8c" }, { "CH", "5n,12c" }, { "CY", "8n,16c" }, { "CZ", "20n" }, { "DE", "18n" },
			{ "DK", "14n" }, { "EE", "16n" }, { "ES", "20n" }, { "FI", "14n" }, { "FO", "14n" },
			{ "FR", "10n,11c,2n" }, { "GB", "4a,14n" }, { "GI", "4a,15c" }, { "GL", "14n" }, { "GR", "7n,16c" },
			{ "HR", "17n" }, { "HU", "24n" }, { "IE", "4a,14n" }, { "IS", "22n" }, { "IT", "1a,10n,12c" },
			{ "LI", "5n,12c" }, { "LT", "16n" }, { "LU", "3n,13c" }, { "LV", "4a,13c" },
			{ "MC", "10n,11c,2n" }, { "MT", "4a,5n,18c" }, { "NL", "4a,10n" }, { "NO", "11n" }, { "PL", "24n" },
			{ "PT", "21n" }, { "RO", "4a,16c" }, { "SE", "20n" }, { "SI", "15n" }, { "SK", "20n" },
			{ "SM", "1a,10n,12c" }, { "VA", "18n" } };

	/** The character class of each BBAN position (n, a or c) per country code. */
	private static final Map<String, String> TYPES = new LinkedHashMap<>();
	/** The whole IBAN per country code as a pattern. */
	private static final Map<String, Pattern> PATTERN = new LinkedHashMap<>();

	static {
		for (String[] e : SPEC) {
			StringBuilder types = new StringBuilder();
			StringBuilder re = new StringBuilder(e[0] + "[0-9]{2}");
			for (String seg : e[1].split(",")) {
				char t = seg.charAt(seg.length() - 1);
				int n = Integer.parseInt(seg.substring(0, seg.length() - 1));
				for (int i = 0; i < n; i++) {
					types.append(t);
				}
				re.append(t == 'n' ? "[0-9]" : t == 'a' ? "[A-Z]" : "[A-Z0-9]").append('{').append(n).append('}');
			}
			TYPES.put(e[0], types.toString());
			PATTERN.put(e[0], Pattern.compile(re.toString()));
		}
	}

	/** The IBAN length of a country (a wrong length is a misread, whatever the checksum says), -1 if unknown. */
	static int length(String country) {
		String t = TYPES.get(country);
		return t == null ? -1 : t.length() + 4;
	}

	/** Uppercase, without spaces. */
	static String compact(String s) {
		return s.replaceAll("\\s+", "").toUpperCase(java.util.Locale.ROOT);
	}

	/** Groups of four, as printed. */
	static String format(String iban) {
		String c = compact(iban);
		StringBuilder b = new StringBuilder();
		for (int i = 0; i < c.length(); i++) {
			if (i > 0 && i % 4 == 0) {
				b.append(' ');
			}
			b.append(c.charAt(i));
		}
		return b.toString();
	}

	static boolean valid(String iban) {
		String c = compact(iban);
		if (c.length() < 4) {
			return false;
		}
		Pattern p = PATTERN.get(c.substring(0, 2));
		if (p == null || !p.matcher(c).matches()) {
			return false;
		}
		String r = c.substring(4) + c.substring(0, 4);
		StringBuilder n = new StringBuilder();
		for (int i = 0; i < r.length(); i++) {
			char ch = r.charAt(i);
			n.append(Character.isDigit(ch) ? String.valueOf(ch) : String.valueOf(ch - 'A' + 10));
		}
		return new BigInteger(n.toString()).mod(BigInteger.valueOf(97)).intValue() == 1;
	}

	/** An IBAN found in text; repaired = a misread digit was corrected with the checksum, so it may be wrong. */
	static final class Found {
		final String iban;
		final boolean repaired;

		Found(String iban, boolean repaired) {
			this.iban = iban;
			this.repaired = repaired;
		}
	}

	/** Letters that a recognizer reads instead of a digit, where only a digit can stand (German BBAN). */
	private static char asDigit(char c) {
		switch (c) {
		case 'O': case 'D': case 'Q': case 'U':
			return '0';
		case 'I': case 'L': case '|': case '!': case 'J': case 'T':
			return c == 'T' ? '7' : '1';
		case 'Z':
			return '2';
		case 'S':
			return '5';
		case 'G': case 'b':
			return '6';
		case 'B':
			return '8';
		case 'A':
			return '4';
		case 'g': case 'q':
			return '9';
		default:
			return c;
		}
	}

	/** Digits printed alike in common invoice fonts, the only substitutions a repair may try. */
	private static final String[] LOOKALIKE = { "0869", "174", "27", "3859", "41", "5638", "68505", "71", "83609",
			"980" };

	/** Letters printed alike in common invoice fonts, the only letter substitutions a repair may try. */
	private static final String[] LETTER_LOOKALIKE = { "OQD", "ILT", "UV", "CG", "EF", "BR", "MN", "SZ" };

	/** Digits that a recognizer reads instead of a letter, where only a letter can stand (BBAN bank code). */
	private static char asLetter(char c) {
		switch (Character.toUpperCase(c)) {
		case '0':
			return 'O';
		case '1':
			return 'I';
		case '5':
			return 'S';
		case '8':
			return 'B';
		case '2':
			return 'Z';
		case '6':
			return 'G';
		default:
			return Character.toUpperCase(c);
		}
	}

	/** The characters of a country's IBAN read by position: lookalikes become what the registry allows there. */
	private static String read(String cc, String raw) {
		String types = TYPES.get(cc);
		StringBuilder b = new StringBuilder(cc);
		for (int k = 0; k < raw.length(); k++) {
			char c = raw.charAt(k);
			// Check digits are digits in every country; 'c' positions can be both, so nothing is guessed there.
			char t = k < 2 ? 'n' : k - 2 < types.length() ? types.charAt(k - 2) : 'c';
			b.append(t == 'n' ? asDigit(c) : t == 'a' ? asLetter(c) : Character.toUpperCase(c));
		}
		return b.toString();
	}

	/**
	 * The IBANs in one line of recognized text. Spaces, dots and dashes between the groups do not matter; letters
	 * where only digits can be are read as the digit they look like, and digits where only letters can be as the
	 * letter. An IBAN whose checksum fails is repaired if exactly one lookalike substitution makes it valid.
	 */
	static List<Found> find(String line) {
		List<Found> out = new ArrayList<>();
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (c == ' ' || c == '.' || c == '-' || c == '·' || c == '\t') {
				continue;
			}
			sb.append(Character.isLowerCase(c) && c != 'b' && c != 'g' && c != 'q' ? Character.toUpperCase(c) : c);
		}
		String s = sb.toString();
		for (int i = 0; i + 4 <= s.length(); i++) {
			String cc = countryAt(s, i);
			if (cc == null) {
				continue;
			}
			int len = length(cc);
			if (i + len > s.length()) {
				continue;
			}
			String cand = read(cc, s.substring(i + 2, i + len));
			if (valid(cand)) {
				// A bank code that does not exist means a misread that happens to pass the checksum (or a register
				// too old for a new bank): kept, but as unsure as a repaired IBAN.
				add(out, new Found(cand, !Banks.plausible(cand)));
				i += len - 1;
			} else if (PATTERN.get(cc).matcher(cand).matches()) {
				String fixed = repair(cand);
				if (fixed != null) {
					add(out, new Found(fixed, true));
					i += len - 1;
				}
			}
		}
		if (out.isEmpty()) {
			out.addAll(findGrouped(line));
		}
		return out;
	}

	/** Length of printed group g of an IBAN of the given length: groups of four, the last one the remainder. */
	private static int groupLength(int g, int groups, int len) {
		return g < groups - 1 ? 4 : len - 4 * (groups - 1);
	}

	/** The country of a first printed group, with "DE" read from its usual misreads; null if there is none. */
	private static String groupedCountry(String first) {
		if (first.matches("[D0O][EF].{1,4}")) {
			return "DE";
		}
		if (first.matches("[A-Z]{2}.{1,4}") && TYPES.containsKey(first.substring(0, 2))) {
			return first.substring(0, 2);
		}
		return null;
	}

	/**
	 * An IBAN in which recognition added or lost one character (small print: "DEO03 6002 ..."). The group with
	 * the wrong length shows where, so a character is removed or added in that group only, and only a single
	 * result that passes the checksum is taken.
	 */
	private static List<Found> findGrouped(String line) {
		List<Found> out = new ArrayList<>();
		String[] w = line.trim().split("[\\s\u00b7]+");
		for (int k = 0; k < w.length; k++) {
			String first = w[k].toUpperCase(java.util.Locale.ROOT).replaceFirst("^IBAN:?", "");
			String cc = groupedCountry(first);
			if (cc == null) {
				continue;
			}
			int len = length(cc);
			int n = (len + 3) / 4;
			if (k + n > w.length) {
				continue;
			}
			String[] groups = new String[n];
			groups[0] = first;
			int bad = -1;
			boolean one = true;
			for (int g = 0; g < n; g++) {
				if (g > 0) {
					groups[g] = w[k + g].toUpperCase(java.util.Locale.ROOT);
				}
				if (groups[g].length() != groupLength(g, n, len)) {
					one &= bad < 0;
					bad = g;
				}
			}
			if (!one || bad < 0 || Math.abs(groups[bad].length() - groupLength(bad, n, len)) != 1) {
				continue;
			}
			String g = groups[bad];
			// The country code is not touched: only what follows it in the first group.
			int from = bad == 0 ? 2 : 0;
			java.util.Set<String> found = new java.util.LinkedHashSet<>();
			if (g.length() > groupLength(bad, n, len)) {
				// A stray letter where only digits can be is the likely insertion; any character only if not.
				for (boolean lettersOnly : new boolean[] { true, false }) {
					for (int i = from; i < g.length(); i++) {
						if (!lettersOnly || !Character.isDigit(g.charAt(i))) {
							tryGroup(cc, groups, bad, g.substring(0, i) + g.substring(i + 1), found);
						}
					}
					if (found.size() == 1) {
						break;
					}
					found.clear();
				}
			} else {
				String types = TYPES.get(cc);
				for (int i = from; i <= g.length(); i++) {
					// Only characters the registry allows at the lost position, so far fewer wrong checksum hits.
					int at = bad * 4 + i;
					char t = at < 4 ? 'n' : types.charAt(at - 4);
					for (char d = '0'; d <= '9'; d++) {
						if (t != 'a') {
							tryGroup(cc, groups, bad, g.substring(0, i) + d + g.substring(i), found);
						}
					}
					for (char d = 'A'; d <= 'Z' && t != 'n'; d++) {
						tryGroup(cc, groups, bad, g.substring(0, i) + d + g.substring(i), found);
					}
				}
			}
			if (found.size() == 1) {
				add(out, new Found(found.iterator().next(), true));
			}
		}
		return out;
	}

	private static void tryGroup(String cc, String[] groups, int bad, String replacement, java.util.Set<String> found) {
		StringBuilder b = new StringBuilder();
		for (int g = 0; g < groups.length; g++) {
			b.append(g == bad ? replacement : groups[g]);
		}
		String iban = read(cc, b.substring(2));
		if (valid(iban) && Banks.plausible(iban)) {
			found.add(iban);
		}
	}

	private static void add(List<Found> out, Found f) {
		for (Found o : out) {
			if (o.iban.equals(f.iban)) {
				return;
			}
		}
		out.add(f);
	}

	/** The country code at i; "0E" and "DF" are how "DE" is often misread. */
	private static String countryAt(String s, int i) {
		char a = Character.toUpperCase(s.charAt(i)), b = Character.toUpperCase(s.charAt(i + 1));
		char c = s.charAt(i + 2), d = s.charAt(i + 3);
		boolean checkDigits = (Character.isDigit(c) || asDigit(c) != c) && (Character.isDigit(d) || asDigit(d) != d);
		if (!checkDigits) {
			return null;
		}
		if ((a == 'D' || a == '0' || a == 'O') && (b == 'E' || b == 'F')) {
			// Not inside a longer word or number: "DE" must start the IBAN.
			if (i > 0 && Character.isLetterOrDigit(s.charAt(i - 1)) && s.charAt(i - 1) != ':') {
				return i >= 4 && s.substring(i - 4, i).equals("IBAN") ? "DE" : null;
			}
			return "DE";
		}
		String cc = "" + a + b;
		if (!TYPES.containsKey(cc) || !Character.isLetter(s.charAt(i)) || !Character.isLetter(s.charAt(i + 1))) {
			return null;
		}
		if (i > 0 && Character.isLetter(s.charAt(i - 1)) && !(i >= 4 && s.substring(i - 4, i).equals("IBAN"))) {
			return null;
		}
		return cc;
	}

	/**
	 * The one IBAN that a single lookalike substitution (a digit for a digit, a letter for a letter, never in
	 * alphanumeric positions) makes valid, with an existing bank code for German ones, or null when none or
	 * several do.
	 */
	private static String repair(String cand) {
		String types = TYPES.get(cand.substring(0, 2));
		String found = null;
		for (int k = 2; k < cand.length(); k++) {
			char t = k < 4 ? 'n' : types.charAt(k - 4);
			if (t == 'c') {
				continue;
			}
			char ch = cand.charAt(k);
			String alts = t == 'n' ? LOOKALIKE[ch - '0'].substring(1) : letterAlternatives(ch);
			for (char alt : alts.toCharArray()) {
				String x = cand.substring(0, k) + alt + cand.substring(k + 1);
				// A German repair must also give a bank code that exists: a second check besides the checksum.
				if (valid(x) && Banks.plausible(x)) {
					if (found != null && !found.equals(x)) {
						return null;
					}
					found = x;
				}
			}
		}
		return found;
	}

	private static String letterAlternatives(char ch) {
		for (String g : LETTER_LOOKALIKE) {
			if (g.indexOf(ch) >= 0) {
				return g.replace(String.valueOf(ch), "");
			}
		}
		return "";
	}
}
