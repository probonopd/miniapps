/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minidial;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

/**
 * Phone numbers as the old DIN 5008 wrote them: country code, area code and subscriber number apart, each in
 * pairs of digits from the right ("07 11 6 11 11", "+49 30 25 55 77 88"): no group longer than two digits, so
 * that a number is easy to check against the invitation and to dial by hand.
 */
final class Format {
	/**
	 * German numbers that are not of a place: mobile networks (015x, 016x, 017x), free and paid services, and
	 * their lengths of "area code" as written.
	 */
	private static final String[][] SERVICES = {
		{ "15", "3" }, { "16", "3" }, { "17", "3" }, { "800", "3" }, { "900", "3" }, { "700", "3" }, { "180", "4" },
		{ "137", "4" }, { "32", "2" },
	};

	/** The German area codes without the 0 (data/vorwahlen.txt). */
	private final Set<String> areaCodes;

	private Format(Set<String> areaCodes) {
		this.areaCodes = areaCodes;
	}

	/** From data/vorwahlen.txt: one area code per line, "#" lines are comments. */
	static Format load(InputStream in) throws IOException {
		Set<String> codes = new HashSet<>();
		try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
			String line;
			while ((line = r.readLine()) != null) {
				if (!line.isEmpty() && !line.startsWith("#")) {
					codes.add(line);
				}
			}
		}
		if (codes.isEmpty()) {
			throw new IOException("no area codes");
		}
		return new Format(codes);
	}

	/** From the copy of data/vorwahlen.txt in the APK; missing means a broken build. */
	static Format fromAssets(android.content.Context c) {
		try {
			return load(c.getAssets().open("vorwahlen.txt"));
		} catch (IOException e) {
			throw new IllegalStateException("vorwahlen.txt", e);
		}
	}

	/** The number ("+" and digits, or a German national number "0...") with its parts set apart. */
	String number(String n) {
		if (n.startsWith("+")) {
			String digits = n.substring(1);
			String cc = Countries.callingCodeOf(digits);
			if (cc == null) {
				return "+" + pairs(digits);
			}
			String rest = digits.substring(cc.length());
			String area = null;
			if (cc.equals("49")) {
				area = area(rest);
			} else if (cc.equals("1") && rest.length() > 3) {
				// North America's area codes all have three digits; elsewhere only the country code is certain.
				area = rest.substring(0, 3);
			}
			return "+" + cc + " " + (area == null ? pairs(rest) : pairs(area) + " " + pairs(rest.substring(area.length())));
		}
		if (n.startsWith("0") && !n.startsWith("00")) {
			String area = area(n.substring(1));
			if (area != null) {
				return pairs("0" + area) + " " + pairs(n.substring(1 + area.length()));
			}
		}
		return pairs(n);
	}

	/**
	 * The digits in pairs from the right ("6 11 11"), as the old DIN 5008 wrote them: the current one leaves
	 * them in one block, which is hard to read off while dialing.
	 */
	static String pairs(String digits) {
		StringBuilder s = new StringBuilder();
		int first = digits.length() % 2;
		for (int i = 0; i < digits.length(); i++) {
			if (i > 0 && (i - first) % 2 == 0) {
				s.append(' ');
			}
			s.append(digits.charAt(i));
		}
		return s.toString();
	}

	/**
	 * A code (meeting ID, passcode) in groups of three digits from the left ("851 234 567 89"), a closing "#" kept:
	 * long codes are typed or checked by hand.
	 */
	static String code(String keys) {
		StringBuilder s = new StringBuilder();
		int digits = 0;
		for (int i = 0; i < keys.length(); i++) {
			char c = keys.charAt(i);
			if (Character.isDigit(c)) {
				if (digits > 0 && digits % 3 == 0) {
					s.append(' ');
				}
				digits++;
			}
			s.append(c);
		}
		return s.toString();
	}

	/** The German area code (without the 0) the national number (without the 0) starts with, or null. */
	private String area(String nsn) {
		for (String[] s : SERVICES) {
			int len = Integer.parseInt(s[1]);
			if (nsn.startsWith(s[0]) && nsn.length() > len) {
				return nsn.substring(0, len);
			}
		}
		// Area codes are prefix-free: at most one length fits.
		for (int len = 2; len <= 5 && len < nsn.length(); len++) {
			if (areaCodes.contains(nsn.substring(0, len))) {
				return nsn.substring(0, len);
			}
		}
		return null;
	}
}
