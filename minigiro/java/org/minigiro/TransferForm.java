/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What goes into the fields of the German SEPA transfer form ("Überweisungsträger", Belegschlüssel 16): capital
 * letters, one per box (27 per line) where it fits, otherwise in the machine spacing the form also allows (35 per
 * line at 1/10 inch). Kept apart from the drawing so that it can be tested.
 */
final class TransferForm {
	static final int BOXES = 27;
	static final int MACHINE = 35;

	/** A line of text and how it is placed: in the boxes or at machine spacing. */
	static final class Line {
		final String text;
		final boolean machine;

		Line(String text, boolean machine) {
			this.text = text;
			this.machine = machine;
		}
	}

	final Line name;
	final String iban;
	final String bic;
	final String amount;
	final Line reference1;
	final Line reference2;
	final Line payerName;
	final String payerIban;
	/** Fields that did not fit even at machine spacing and were cut. */
	final List<String> cut = new ArrayList<>();

	TransferForm(Payment p, String payer, String payerIban) {
		name = line(p.name, "Empfänger");
		iban = p.iban;
		bic = p.bic;
		amount = p.cents > 0 ? Payment.germanAmount(p.cents) : "";
		String ref = boxText(p.reference);
		List<String> lines = wrap(ref, BOXES);
		boolean machine = lines.size() > 2;
		if (machine) {
			lines = wrap(ref, MACHINE);
			if (lines.size() > 2) {
				cut.add("Verwendungszweck");
			}
		}
		reference1 = new Line(lines.size() > 0 ? lines.get(0) : "", machine);
		reference2 = new Line(lines.size() > 1 ? lines.get(1) : "", machine);
		payerName = line(payer, "Kontoinhaber");
		this.payerIban = Iban.compact(payerIban);
	}

	private Line line(String s, String field) {
		String t = boxText(s);
		if (t.length() <= BOXES) {
			return new Line(t, false);
		}
		if (t.length() > MACHINE) {
			cut.add(field);
			t = t.substring(0, MACHINE);
		}
		return new Line(t, true);
	}

	/** Capital letters, as the form asks for; single spaces. */
	static String boxText(String s) {
		return s.trim().replaceAll("\\s+", " ").toUpperCase(Locale.GERMANY).replace("ẞ", "SS");
	}

	/** Words into lines of at most width characters; a longer word is split. */
	static List<String> wrap(String s, int width) {
		List<String> lines = new ArrayList<>();
		StringBuilder line = new StringBuilder();
		for (String w : s.split(" ")) {
			if (w.isEmpty()) {
				continue;
			}
			while (w.length() > width) {
				if (line.length() > 0) {
					lines.add(line.toString());
					line.setLength(0);
				}
				lines.add(w.substring(0, width));
				w = w.substring(width);
			}
			if (line.length() > 0 && line.length() + 1 + w.length() > width) {
				lines.add(line.toString());
				line.setLength(0);
			}
			if (line.length() > 0) {
				line.append(' ');
			}
			line.append(w);
		}
		if (line.length() > 0) {
			lines.add(line.toString());
		}
		return lines;
	}
}
