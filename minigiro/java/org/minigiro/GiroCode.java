/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.nio.charset.StandardCharsets;

/**
 * The text of a GiroCode, the EPC QR code of a SEPA credit transfer (EPC069-12): the lines BCD, version, character
 * set, SCT, BIC, name, IBAN, amount, purpose, structured reference, unstructured reference, note. Version 002:
 * the BIC may be left out within the EEA, which saves the user typing it.
 */
final class GiroCode {
	private GiroCode() {
	}

	/** The largest payload EPC069-12 allows (QR version 13 at error correction M). */
	static final int MAX_BYTES = 331;

	/** The payload of a transfer, or an IllegalArgumentException naming the field that does not fit. */
	static String build(Payment p) {
		if (p.name.isEmpty() || p.name.length() > 70) {
			throw new IllegalArgumentException("name");
		}
		if (!Iban.valid(p.iban)) {
			throw new IllegalArgumentException("iban");
		}
		if (!p.bic.isEmpty() && !Bic.valid(p.bic)) {
			throw new IllegalArgumentException("bic");
		}
		if (p.cents < 0 || p.cents > 99999999999L) {
			throw new IllegalArgumentException("amount");
		}
		boolean rf = Rf.valid(p.reference);
		if (!rf && p.reference.length() > 140) {
			throw new IllegalArgumentException("reference");
		}
		StringBuilder b = new StringBuilder();
		b.append("BCD\n002\n1\nSCT\n");
		b.append(p.bic).append('\n');
		b.append(p.name).append('\n');
		b.append(Iban.compact(p.iban)).append('\n');
		b.append(p.cents > 0 ? "EUR" + Payment.plainAmount(p.cents) : "").append('\n');
		b.append('\n');
		b.append(rf ? Rf.compact(p.reference) : "").append('\n');
		b.append(rf ? "" : p.reference);
		String s = b.toString().replaceAll("\n+$", "");
		if (s.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
			throw new IllegalArgumentException("reference");
		}
		return s;
	}

	/**
	 * The text of a GiroCode without our limits, for storing a transfer that came from elsewhere (an e-invoice):
	 * what it holds must be kept as it is, even where it would be too long to print.
	 */
	static String text(Payment p) {
		return "BCD\n002\n1\nSCT\n" + p.bic + "\n" + p.name.replace('\n', ' ') + "\n" + p.iban + "\n"
				+ (p.cents > 0 ? "EUR" + Payment.plainAmount(p.cents) : "") + "\n\n\n" + p.reference.replace('\n', ' ');
	}

	/** The character sets of EPC069-12 by their number in the code's third line. */
	private static final String[] CHARSETS = { null, "UTF-8", "ISO-8859-1", "ISO-8859-2", "ISO-8859-4", "ISO-8859-5",
			"ISO-8859-7", "ISO-8859-10", "ISO-8859-15" };

	/**
	 * The text of a GiroCode from its raw bytes, in the character set its third line names. Codes that name UTF-8
	 * but hold ISO-8859-1 (written by software that never checked an umlaut) are read as ISO-8859-1.
	 */
	static String decode(byte[] raw) {
		String ascii = new String(raw, StandardCharsets.ISO_8859_1);
		String[] l = ascii.split("\r?\n", 4);
		String name = "UTF-8";
		if (l.length >= 3 && l[2].trim().matches("[1-8]")) {
			name = CHARSETS[Integer.parseInt(l[2].trim())];
		}
		java.nio.charset.CharsetDecoder d = java.nio.charset.Charset.forName(name).newDecoder()
				.onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
				.onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
		try {
			return d.decode(java.nio.ByteBuffer.wrap(raw)).toString();
		} catch (java.nio.charset.CharacterCodingException e) {
			return ascii;
		}
	}

	/** The transfer in a GiroCode's text (also version 001 and the ISO 8859 character sets), or null. */
	static Payment parse(String text) {
		String[] l = text.split("\r?\n", -1);
		if (l.length < 7 || !l[0].trim().equals("BCD") || !l[3].trim().equals("SCT")) {
			return null;
		}
		String iban = Iban.compact(l[6]);
		if (!Iban.valid(iban)) {
			return null;
		}
		long cents = 0;
		String amount = l.length > 7 ? l[7].trim() : "";
		if (amount.startsWith("EUR")) {
			try {
				cents = Math.round(Double.parseDouble(amount.substring(3)) * 100);
			} catch (NumberFormatException e) {
				return null;
			}
		}
		String structured = l.length > 9 ? l[9].trim() : "";
		String unstructured = l.length > 10 ? l[10].trim() : "";
		return new Payment(l[5].trim(), iban, l[4].trim(), cents, structured.isEmpty() ? unstructured : structured);
	}
}
