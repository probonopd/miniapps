/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import java.util.ArrayList;
import java.util.List;
import org.miniapps.ui.Ui;

/**
 * What was measured: one tile per sensor with its latest values big and when they came. A value sent only once (a
 * scale) stays with its time.
 */
final class TilesView extends View {
	static final class Tile {
		final String label;
		final int color;
		final String value;
		final String when;

		Tile(String label, int color, String value, String when) {
			this.label = label;
			this.color = color;
			this.value = value;
			this.when = when;
		}
	}

	private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private List<Tile> tiles = new ArrayList<>();
	private String empty = "";

	TilesView(Context context) {
		super(context);
		paint.setTypeface(Ui.font(context));
	}

	void setTiles(List<Tile> tiles, String empty) {
		this.tiles = tiles;
		this.empty = empty;
		invalidate();
	}

	@Override
	protected void onDraw(Canvas canvas) {
		float small = getHeight() / 20f;
		if (tiles.isEmpty()) {
			paint.setTextSize(small);
			paint.setColor(Ui.TEXT_DIM);
			canvas.drawText(empty, 0, small * 2, paint);
			return;
		}
		int columns = 2;
		int shown = Math.min(tiles.size(), 6);
		int lines = (shown + columns - 1) / columns;
		float gap = small / 2;
		float w = (getWidth() - gap * (columns - 1)) / columns;
		float h = (getHeight() - gap * (lines - 1)) / Math.max(lines, 2);
		for (int i = 0; i < shown; i++) {
			Tile t = tiles.get(i);
			float x = (i % columns) * (w + gap);
			float y = (i / columns) * (h + gap);
			paint.setColor(t.color);
			paint.setAlpha(70);
			canvas.drawRoundRect(x, y, x + w, y + h, gap, gap, paint);
			paint.setAlpha(255);
			paint.setTextSize(small);
			canvas.drawText(fit(t.label + "  ·  " + t.when, w - gap * 2), x + gap, y + small * 1.4f, paint);
			paint.setColor(Ui.TEXT);
			float big = Math.min(h * 0.32f, small * 2.4f);
			paint.setTextSize(big);
			while (big > small && paint.measureText(t.value) > w - gap * 2) {
				big *= 0.9f;
				paint.setTextSize(big);
			}
			canvas.drawText(fit(t.value, w - gap * 2), x + gap, y + small * 1.6f + big, paint);
		}
	}

	private String fit(String s, float max) {
		String t = s;
		while (t.length() > 1 && paint.measureText(t) > max) {
			t = t.substring(0, t.length() - 1);
		}
		return t;
	}
}
