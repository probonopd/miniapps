/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Second looks at the lines that matter: bank details and references. They often stand in small type in the
 * footer, where one misread character is enough to lose them; read again cut out on their own (and enlarged when
 * small), such lines come out right far more often.
 */
final class Zoom {
	private Zoom() {
	}

	/** Text height that Tesseract reads best. */
	static final double TARGET_HEIGHT = 48;
	/** "IBAN", or the start of a German IBAN in groups ("DE89 3704 0044"), however badly read. */
	static final Pattern IBAN_HINT = Pattern.compile(
			"(?i)\\b[1I|l]?BAN\\b|\\b[D0O][EF][0-9OIlSB]{2}\\s[0-9OIlSB]{4}\\s[0-9OIlSB]{4}");
	/** Second looks per photo at most: each is a recognition run. */
	private static final int MAX = 12;

	/** A part of the photo, enlarged, and what it holds: worth reading with only the characters of that field. */
	static final class Crop {
		final Gray gray;
		final boolean iban;
		final boolean amount;

		Crop(Gray gray, boolean iban) {
			this(gray, iban, false);
		}

		Crop(Gray gray, boolean iban, boolean amount) {
			this.gray = gray;
			this.iban = iban;
			this.amount = amount;
		}

		/** The characters a second reading may recognize, or null: then a second binarization instead. */
		String allowed() {
			return iban ? "DE0123456789 " : amount ? "0123456789.,-€EUR " : null;
		}
	}

	/**
	 * The fine print that matters, cut out and enlarged. The reference lines (Verwendungszweck, invoice and
	 * customer number) and the line under each, where a value often stands below its label: always, since one
	 * misread digit there sends the money astray. The bank details (the lines with the IBAN or the account
	 * holder's label, and the lines just before and after them): when the page gave no IBAN as read or no account
	 * holder by label. When it gave no IBAN at all and no such line, the bottom of the page enlarged.
	 */
	/** Cuts a part of the photo, enlarged by scale: from the photo itself, or from a sharper original of it. */
	interface Cutter {
		Gray cut(int x, int y, int w, int h, double scale) throws java.io.IOException;
	}

	static List<Crop> finePrint(Page page, Gray photo) {
		try {
			return finePrint(page, photo, photo::crop);
		} catch (java.io.IOException e) {
			throw new IllegalStateException(e);
		}
	}

	static List<Crop> finePrint(Page page, Gray photo, Cutter cutter) throws java.io.IOException {
		List<List<Page.Word>> lines = page.lines();
		boolean anyIban = false, ibanRead = false;
		Set<Integer> pick = new TreeSet<>(), references = new TreeSet<>();
		for (int i = 0; i < lines.size(); i++) {
			String t = Page.text(lines.get(i));
			for (Iban.Found f : Iban.find(t)) {
				anyIban = true;
				ibanRead |= !f.repaired;
			}
			if (InvoiceReader.hasReferenceLabel(t)) {
				references.add(i);
			}
			if (IBAN_HINT.matcher(t).find() || InvoiceReader.NAME_LABEL.matcher(t).find()) {
				for (int k = Math.max(0, i - 1); k <= Math.min(lines.size() - 1, i + 1); k++) {
					pick.add(k);
				}
			}
		}
		boolean holderRead = false;
		for (InvoiceReader.Candidate c : InvoiceReader.read(page).of(InvoiceReader.Field.NAME)) {
			holderRead |= c.score >= InvoiceReader.HOLDER;
		}
		List<Crop> out = new ArrayList<>();
		if (ibanRead && holderRead) {
			pick.clear();
		} else if (pick.isEmpty() && !anyIban) {
			// Print too small to be found as text at all: the bottom of the page, where invoices put the bank
			// details, enlarged as a whole.
			int top = (int) (photo.height * 0.6);
			out.add(new Crop(cutter.cut(0, top, photo.width, photo.height - top, 2), true));
		}
		for (int i : pick) {
			if (out.size() < MAX) {
				out.add(crop(cutter, lines.get(i), IBAN_HINT.matcher(Page.text(lines.get(i))).find(), false));
			}
		}
		// The amount has no checksum: the lines of the two best amounts are read again, enlarged, once more with
		// only digits allowed, so that two readings must agree before an amount counts as confirmed.
		List<InvoiceReader.Candidate> amounts = InvoiceReader.read(page).of(InvoiceReader.Field.AMOUNT);
		for (int k = 0; k < Math.min(2, amounts.size()); k++) {
			String a = amounts.get(k).value;
			for (List<Page.Word> l : lines) {
				if (Page.text(l).contains(a) && out.size() < MAX) {
					out.add(crop(cutter, l, false, true));
					break;
				}
			}
		}
		for (int i : references) {
			// The label with the line under it in one crop: the value often stands below its label.
			List<Page.Word> both = new ArrayList<>(lines.get(i));
			if (i + 1 < lines.size() && below(lines.get(i), lines.get(i + 1))) {
				both.addAll(lines.get(i + 1));
			}
			if (out.size() < MAX) {
				out.add(crop(cutter, both, false, false));
			}
		}
		return out;
	}

	/** Whether line b stands right under line a (and not in another column or far below). */
	static boolean below(List<Page.Word> a, List<Page.Word> b) {
		int ay = 0, by = Integer.MAX_VALUE;
		for (Page.Word w : a) {
			ay = Math.max(ay, w.y + w.h);
		}
		for (Page.Word w : b) {
			by = Math.min(by, w.y);
		}
		return by > ay - median(a) / 2 && by - ay < 2 * median(a);
	}

	/** The words' box with some white around it, enlarged to the text height Tesseract reads best. */
	private static Crop crop(Cutter cutter, List<Page.Word> words, boolean iban, boolean amount)
			throws java.io.IOException {
		int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, x1 = 0, y1 = 0;
		for (Page.Word w : words) {
			x0 = Math.min(x0, w.x);
			y0 = Math.min(y0, w.y);
			x1 = Math.max(x1, w.x + w.w);
			y1 = Math.max(y1, w.y + w.h);
		}
		int h = Math.max(8, median(words));
		// Bank details and references are often in small type, but not always: large text is read again cut out
		// on its own, at its own size.
		double scale = Math.max(1, Math.min(4, TARGET_HEIGHT / h));
		// Not so much white that a neighbor line comes in.
		return new Crop(cutter.cut(x0 - 2 * h, y0 - h / 3, x1 - x0 + 4 * h, y1 - y0 + 2 * h / 3, scale), iban, amount);
	}

	static int median(List<Page.Word> l) {
		List<Integer> hs = new ArrayList<>();
		for (Page.Word w : l) {
			hs.add(w.h);
		}
		hs.sort(null);
		return hs.get(hs.size() / 2);
	}
}
