/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicall;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.TextView;

/** The app's look: dark background, big rounded buttons, large text. */
final class Ui {
	static final int BACKGROUND = 0xff101418, TEXT = 0xffeceff1, DIM = 0xffb0bec5;
	static final int GREEN = 0xff2e7d32, BLUE = 0xff1565c0, GRAY = 0xff37474f, RED = 0xffc62828;

	private Ui() {
	}

	static int dp(Context c, float v) {
		return Math.round(v * c.getResources().getDisplayMetrics().density);
	}

	static GradientDrawable rounded(Context c, int color) {
		GradientDrawable bg = new GradientDrawable();
		bg.setCornerRadius(dp(c, 16));
		bg.setColor(color);
		return bg;
	}

	static Button button(Context c, String text, int color, float sp) {
		Button b = new Button(c);
		b.setText(text);
		b.setAllCaps(false);
		b.setTextColor(Color.WHITE);
		b.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
		b.setGravity(Gravity.CENTER);
		b.setBackground(rounded(c, color));
		return b;
	}

	/** A section heading: small, bright, spaced from what is above. */
	static TextView heading(Context c, String text) {
		TextView t = text(c, text, 16, DIM);
		t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
		t.setLetterSpacing(0.08f);
		t.setPadding(dp(c, 8), dp(c, 20), dp(c, 8), dp(c, 4));
		return t;
	}

	/** A card to touch: a large symbol above the name. */
	static Button card(Context c, String symbol, String name, int color) {
		android.text.SpannableStringBuilder t = new android.text.SpannableStringBuilder(symbol);
		t.setSpan(new android.text.style.RelativeSizeSpan(1.6f), 0, t.length(), 0);
		t.append("\n").append(name);
		Button b = button(c, "", color, 22);
		b.setText(t);
		b.setLineSpacing(dp(c, 4), 1f);
		return b;
	}

	static TextView text(Context c, String text, float sp, int color) {
		TextView t = new TextView(c);
		t.setText(text);
		t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
		t.setTextColor(color);
		return t;
	}
}
