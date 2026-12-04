/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.HashMap;
import java.util.Map;

/**
 * German banks by bank code (Bankleitzahl), from the Bundesbank's register (data/blz.txt, see tools/blz.sh). A
 * German IBAN carries the bank code in places 5 to 12, so the register gives the BIC and the bank's name for an
 * IBAN: a second, independent check of an IBAN read from a photo, and of the BIC printed beside it.
 */
final class Banks {
	static final class Bank {
		final String bic;
		/** The Bundesbank's code of the bank's account number check (see {@link AccountCheck}). */
		final String method;
		final String name;

		Bank(String bic, String method, String name) {
			this.bic = bic;
			this.method = method;
			this.name = name;
		}
	}

	private static volatile Map<String, Bank> register;

	private Banks() {
	}

	/** Loads the register (lines "BLZ;BIC;check method;name", "#" comments). */
	static void load(Reader in) throws IOException {
		Map<String, Bank> m = new HashMap<>();
		BufferedReader r = new BufferedReader(in);
		String line;
		while ((line = r.readLine()) != null) {
			if (line.startsWith("#") || line.isEmpty()) {
				continue;
			}
			String[] f = line.split(";", 4);
			if (f.length != 4 || !f[0].matches("[0-9]{8}") || !f[2].matches("[0-9A-E][0-9]")) {
				throw new IOException("bad line in the bank register: " + line);
			}
			m.put(f[0], new Bank(f[1], f[2], f[3]));
		}
		register = m;
	}

	static boolean loaded() {
		return register != null;
	}

	/** The bank of a German IBAN, or null (not German, or a bank code that does not exist). */
	static Bank of(String iban) {
		String c = Iban.compact(iban);
		Map<String, Bank> m = register;
		if (m == null || !c.matches("DE[0-9]{20}")) {
			return null;
		}
		return m.get(c.substring(4, 12));
	}

	/**
	 * Whether a German IBAN can exist: its bank code is in the register, and its account number passes that
	 * bank's own check digit method (a third check besides the IBAN's checksum and the bank code). True when no
	 * register is loaded or for other countries, which it cannot judge.
	 */
	static boolean plausible(String iban) {
		String c = Iban.compact(iban);
		if (register == null || !c.startsWith("DE")) {
			return true;
		}
		Bank b = of(c);
		return b != null && account(c) != AccountCheck.Result.INVALID;
	}

	/** The bank's check of the account number in a German IBAN; UNCHECKED when the bank code is unknown. */
	static AccountCheck.Result account(String iban) {
		String c = Iban.compact(iban);
		Bank b = of(c);
		if (b == null) {
			return AccountCheck.Result.UNCHECKED;
		}
		return AccountCheck.check(b.method, c.substring(4, 12), c.substring(12));
	}

	/**
	 * Whether a BIC belongs to the bank of a German IBAN: the same bank, country and location (the first eight
	 * characters); a branch code, when both have one other than XXX, must match too.
	 */
	static boolean matches(String iban, String bic) {
		Bank b = of(iban);
		if (b == null || b.bic.isEmpty()) {
			return false;
		}
		// Lookalikes folded: a BIC read from paper often has "I" for "1" or "O" for "0", yet is the same BIC.
		String x = fold(bic.toUpperCase(java.util.Locale.ROOT));
		String y = fold(b.bic);
		if (x.length() < 8 || !x.substring(0, 8).equals(y.substring(0, 8))) {
			return false;
		}
		String bx = x.length() == 11 ? x.substring(8) : "XXX", by = y.length() == 11 ? y.substring(8) : "XXX";
		return bx.equals(by) || bx.equals("XXX") || by.equals("XXX");
	}

	/** Whether a BIC as read is the given one except for lookalike characters. */
	static boolean lookalike(String read, String bic) {
		String r = read.toUpperCase(java.util.Locale.ROOT);
		return !bic.isEmpty() && r.length() == bic.length() && fold(r).equals(fold(bic));
	}

	private static String fold(String s) {
		return s.replace('1', 'I').replace('0', 'O').replace('5', 'S').replace('8', 'B').replace('2', 'Z');
	}
}
