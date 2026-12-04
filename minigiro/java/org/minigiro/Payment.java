/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.util.Locale;

/** One SEPA credit transfer: what goes into the GiroCode and onto the transfer form. */
final class Payment {
	final String name;
	final String iban;
	final String bic;
	/** Euro cents; 0 = no amount (the payer types it). */
	final long cents;
	/** An ISO 11649 RF reference or free text ("Verwendungszweck"). */
	final String reference;

	Payment(String name, String iban, String bic, long cents, String reference) {
		// Precomposed umlauts: a decomposed "ü" (u + diaeresis) is two characters and one byte more in the
		// GiroCode, and some banking apps show it as "u¨".
		name = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFC);
		reference = java.text.Normalizer.normalize(reference, java.text.Normalizer.Form.NFC);
		this.name = name.trim();
		this.iban = Iban.compact(iban);
		this.bic = bic.trim().toUpperCase(Locale.ROOT);
		this.cents = cents;
		this.reference = reference.trim();
	}

	/** "1234.56": the GiroCode's form. */
	static String plainAmount(long cents) {
		return String.format(Locale.ROOT, "%d.%02d", cents / 100, cents % 100);
	}

	/** "1.234,56": the German form. */
	static String germanAmount(long cents) {
		String euros = String.format(Locale.GERMANY, "%,d", cents / 100);
		return euros + String.format(Locale.ROOT, ",%02d", cents % 100);
	}

	/** Cents of a German amount as typed or printed ("1.234,56", "1234,5", "17"), or -1. */
	static long parseGerman(String s) {
		String t = s.replace("€", "").replace("EUR", "").replaceAll("\\s+", "");
		if (!t.matches("\\d{1,3}(\\.\\d{3})*(,\\d{1,2})?|\\d+(,\\d{1,2})?")) {
			return -1;
		}
		t = t.replace(".", "");
		int comma = t.indexOf(',');
		if (comma < 0) {
			return Long.parseLong(t) * 100;
		}
		String frac = (t.substring(comma + 1) + "0").substring(0, 2);
		return Long.parseLong(t.substring(0, comma)) * 100 + Integer.parseInt(frac);
	}
}
