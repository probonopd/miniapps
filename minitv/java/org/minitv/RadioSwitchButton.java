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

/**
 * The blue "RADIO" button beside the power button on the TV: the counterpart of the radio's TV button, in the same
 * place and look, so that one touch goes back and forth between the two.
 */
final class RadioSwitchButton extends View {
	private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final RectF r = new RectF();

	RadioSwitchButton(Context context) {
		super(context);
		fill.setColor(RadioView.ACCENT);
		text.setColor(Color.WHITE);
		text.setTypeface(Font.bold(context));
		text.setTextAlign(Paint.Align.CENTER);
		setVisibility(GONE);
	}

	@Override
	protected void onDraw(Canvas canvas) {
		// The radio's TV button: a bar as high as the power button, its text 0.4 of that.
		float h = getHeight(), m = h * 0.1f;
		r.set(m, m, getWidth() - m, h - m);
		canvas.drawRoundRect(r, r.height() / 2, r.height() / 2, fill);
		text.setTextSize(h * 0.4f);
		canvas.drawText("RADIO", r.centerX(), r.centerY() - (text.ascent() + text.descent()) / 2, text);
	}
}
