/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minitv;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import java.util.Locale;

/** The big red button that ends the TV: the power symbol and "AUS" (or "OFF"), so that nobody has to guess. */
final class PowerButton extends View {
	private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint symbol = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final RectF r = new RectF(), arc = new RectF();

	PowerButton(Context context) {
		super(context);
		fill.setColor(0xFFD01818);
		symbol.setColor(Color.WHITE);
		symbol.setStyle(Paint.Style.STROKE);
		symbol.setStrokeCap(Paint.Cap.ROUND);
		text.setColor(Color.WHITE);
		text.setTypeface(Font.bold(context));
		setVisibility(GONE);
	}

	/** The size for a screen of this height: as high as the radio's tab bar. */
	static int height(int screenHeight) {
		return Math.round(screenHeight / 6f);
	}

	static int width(int screenHeight) {
		return Math.round(height(screenHeight) * 2.3f);
	}

	static String label() {
		return "de".equals(Locale.getDefault().getLanguage()) ? "AUS" : "OFF";
	}

	@Override
	protected void onDraw(Canvas canvas) {
		float h = getHeight(), w = getWidth(), m = h * 0.1f;
		r.set(m, m, w - m, h - m);
		canvas.drawRoundRect(r, r.height() / 2, r.height() / 2, fill);
		// The power symbol: a ring open at the top, and a bar through the opening.
		float s = r.height() * 0.5f, cx = r.left + r.height() * 0.6f, cy = r.centerY();
		symbol.setStrokeWidth(s / 6);
		arc.set(cx - s / 2, cy - s / 2 + s / 12, cx + s / 2, cy + s / 2 + s / 12);
		canvas.drawArc(arc, -60, 300, false, symbol);
		canvas.drawLine(cx, cy - s / 2 - s / 12, cx, cy, symbol);
		text.setTextSize(r.height() * 0.45f);
		float tx = cx + s / 2 + r.height() * 0.2f;
		canvas.drawText(label(), tx + (r.right - r.height() * 0.3f - tx - text.measureText(label())) / 2,
				cy - (text.ascent() + text.descent()) / 2, text);
	}
}
