/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.util.List;

/**
 * A photo with only what the recognition works on left visible: the lines of bank details, amounts and
 * references, and the footer. Kept with the invoice to find out why something was misread,
 * without keeping the addressee's name and address or anything else on the page.
 */
final class Redact {
	private Redact() {
	}

	static Gray keepRelevant(Page page, Gray photo) {
		List<List<Page.Word>> lines = page.lines();
		byte[] out = new byte[photo.pixels.length];
		for (int i = 0; i < lines.size(); i++) {
			List<Page.Word> l = lines.get(i);
			String t = Page.text(l);
			boolean keep = Zoom.IBAN_HINT.matcher(t).find() || InvoiceReader.NAME_LABEL.matcher(t).find()
					|| t.matches("(?is).*\\b(bic|swift)\\b.*") || InvoiceReader.hasAmount(t)
					|| InvoiceReader.hasReferenceLabel(t) || i > 0 && InvoiceReader.hasReferenceLabel(Page.text(lines.get(i - 1)))
							&& Zoom.below(lines.get(i - 1), l)
					|| footer(photo, l);
			if (keep) {
				copy(photo, out, l);
			}
		}
		// Whatever a value was read from stays too (a recipient in the letterhead), so that the app can show it next
		// to the field for comparing; the addressee is never a candidate.
		for (InvoiceReader.Candidate c : InvoiceReader.read(page).candidates) {
			InvoiceReader.Source s = c.source;
			if (s != null) {
				// The same surroundings the app shows next to the field (see MainActivity.showSource).
				int m = s.lineHeight * 3 / 2;
				for (int y = Math.max(0, s.y - m); y < Math.min(photo.height, s.y + s.h + m); y++) {
					int x0 = Math.max(0, s.x - 12 * s.lineHeight), x1 = Math.min(photo.width, s.x + s.w + 6 * s.lineHeight);
					System.arraycopy(photo.pixels, y * photo.width + x0, out, y * photo.width + x0, x1 - x0);
				}
			}
		}
		return new Gray(photo.width, photo.height, out);
	}

	/**
	 * The footer with bank and company details, in the bottom quarter: often in small type, but not always, so its
	 * lines are kept whatever their size.
	 */
	private static boolean footer(Gray photo, List<Page.Word> l) {
		return l.get(0).y > photo.height * 3 / 4;
	}

	/** The line's box with a margin of a third of its height. */
	private static void copy(Gray photo, byte[] out, List<Page.Word> l) {
		int h = Zoom.median(l) / 3;
		int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, x1 = 0, y1 = 0;
		for (Page.Word w : l) {
			x0 = Math.min(x0, w.x);
			y0 = Math.min(y0, w.y);
			x1 = Math.max(x1, w.x + w.w);
			y1 = Math.max(y1, w.y + w.h);
		}
		x0 = Math.max(0, x0 - h);
		y0 = Math.max(0, y0 - h);
		x1 = Math.min(photo.width, x1 + h);
		y1 = Math.min(photo.height, y1 + h);
		for (int y = y0; y < y1; y++) {
			System.arraycopy(photo.pixels, y * photo.width + x0, out, y * photo.width + x0, x1 - x0);
		}
	}
}
