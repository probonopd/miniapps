/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.DisplayCutout;
import android.view.View;
import android.view.WindowInsets;

import java.util.ArrayList;
import java.util.List;

/**
 * The transfer as plain lines, as large as the screen allows: for copying by eye and for a scanner or a banking
 * app that reads text. Labels in a column on the left, values beside them.
 */
final class PlainView extends View {
	private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint value = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final String[][] fields;
	/** Fields that are read as a whole and never broken over lines. */
	private static final String UNBROKEN = "IBAN BIC Betrag";

	PlainView(Context c, Payment p) {
		super(c);
		label.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
		label.setColor(Color.DKGRAY);
		value.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
		value.setColor(Color.BLACK);
		List<String[]> f = new ArrayList<>();
		f.add(new String[] { "Empfänger", p.name });
		f.add(new String[] { "IBAN", Iban.format(p.iban) });
		if (!p.bic.isEmpty()) {
			f.add(new String[] { "BIC", p.bic });
		}
		f.add(new String[] { "Betrag", p.cents > 0 ? Payment.germanAmount(p.cents) + " EUR" : "" });
		if (!p.reference.isEmpty()) {
			f.add(new String[] { "Verwendungszweck", p.reference });
		}
		fields = f.toArray(new String[0][]);
	}

	/**
	 * The side margin: clear of a camera cutout or island, which in landscape is at the left or right; the same on
	 * both sides, since the phone may be turned either way.
	 */
	private float side() {
		float m = getWidth() * 0.06f;
		WindowInsets in = getRootWindowInsets();
		if (android.os.Build.VERSION.SDK_INT >= 28 && in != null) {
			DisplayCutout cut = in.getDisplayCutout();
			if (cut != null) {
				m = Math.max(m, Math.max(cut.getSafeInsetLeft(), cut.getSafeInsetRight()) + getWidth() * 0.02f);
			}
		}
		return m;
	}

	@Override
	protected void onDraw(Canvas c) {
		c.drawColor(Color.WHITE);
		float side = side(), top = getHeight() * 0.05f;
		float w = getWidth() - 2 * side, h = getHeight() - 2 * top;
		// The largest type at which every line fits.
		List<String[]> lines = null;
		float size = h / 4, labelWidth = 0;
		for (; size > 8; size *= 0.95f) {
			label.setTextSize(size * 0.7f);
			value.setTextSize(size);
			labelWidth = 0;
			for (String[] f : fields) {
				labelWidth = Math.max(labelWidth, label.measureText(f[0]));
			}
			labelWidth += size * 0.8f;
			lines = layout(w - labelWidth);
			if (lines != null && lines.size() * size * 1.3f <= h) {
				break;
			}
		}
		if (lines == null) {
			return;
		}
		float y = top + size;
		for (String[] l : lines) {
			c.drawText(l[0], side, y, label);
			c.drawText(l[1], side + labelWidth, y, value);
			y += size * 1.3f;
		}
	}

	/** Pairs of label (only on a field's first line) and value line, or null if a value cannot fit in room. */
	private List<String[]> layout(float room) {
		List<String[]> out = new ArrayList<>();
		for (String[] f : fields) {
			List<String> parts = new ArrayList<>();
			if (UNBROKEN.contains(f[0])) {
				if (value.measureText(f[1]) > room) {
					return null;
				}
				parts.add(f[1]);
			} else if (!wrap(f[1], room, parts)) {
				return null;
			}
			for (int i = 0; i < parts.size(); i++) {
				out.add(new String[] { i == 0 ? f[0] : "", parts.get(i) });
			}
		}
		return out;
	}

	/** Words into lines no wider than room; false when a single word is wider. */
	private boolean wrap(String s, float room, List<String> out) {
		StringBuilder line = new StringBuilder();
		for (String word : s.split("\\s+")) {
			if (value.measureText(word) > room) {
				return false;
			}
			String next = line.length() == 0 ? word : line + " " + word;
			if (value.measureText(next) > room) {
				out.add(line.toString());
				line.setLength(0);
				line.append(word);
			} else {
				line.setLength(0);
				line.append(next);
			}
		}
		out.add(line.toString());
		return true;
	}
}
