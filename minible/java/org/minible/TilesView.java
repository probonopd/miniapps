/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.miniapps.ui.Ui;

/**
 * What was measured: one tile per sensor with its latest values big and when they came. A value sent only once (a
 * scale) stays with its time. A tap on a tile hands it to the pick listener (its time series).
 */
final class TilesView extends View {
	static final class Tile {
		final String label;
		final int color;
		final String value;
		final String when;
		/** What the tile stands for, for its time series. */
		final Object tag;

		Tile(String label, int color, String value, String when, Object tag) {
			this.label = label;
			this.color = color;
			this.value = value;
			this.when = when;
			this.tag = tag;
		}
	}

	private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private List<Tile> tiles = new ArrayList<>();
	private String empty = "";
	private Consumer<Tile> onPick;

	TilesView(Context context) {
		super(context);
		paint.setTypeface(Ui.font(context));
	}

	void setOnPick(Consumer<Tile> onPick) {
		this.onPick = onPick;
	}

	void setTiles(List<Tile> tiles, String empty) {
		this.tiles = tiles;
		this.empty = empty;
		invalidate();
	}

	private static final int COLUMNS = 2;
	private static final int MAX_SHOWN = 6;

	/** Where tile i is: left, top, width, height; the same for drawing and for taps. */
	private float[] cell(int i) {
		float small = getHeight() / 20f;
		int shown = Math.min(tiles.size(), MAX_SHOWN);
		int lines = (shown + COLUMNS - 1) / COLUMNS;
		float gap = small / 2;
		float w = (getWidth() - gap * (COLUMNS - 1)) / COLUMNS;
		float h = (getHeight() - gap * (lines - 1)) / Math.max(lines, 2);
		return new float[] {(i % COLUMNS) * (w + gap), (i / COLUMNS) * (h + gap), w, h};
	}

	@Override
	public boolean onTouchEvent(MotionEvent e) {
		if (onPick == null) {
			return false;
		}
		if (e.getAction() == MotionEvent.ACTION_UP) {
			for (int i = 0; i < Math.min(tiles.size(), MAX_SHOWN); i++) {
				float[] c = cell(i);
				if (e.getX() >= c[0] && e.getX() < c[0] + c[2] && e.getY() >= c[1] && e.getY() < c[1] + c[3]) {
					onPick.accept(tiles.get(i));
					break;
				}
			}
		}
		return true;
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
		int shown = Math.min(tiles.size(), MAX_SHOWN);
		float gap = small / 2;
		for (int i = 0; i < shown; i++) {
			Tile t = tiles.get(i);
			float[] c = cell(i);
			float x = c[0];
			float y = c[1];
			float w = c[2];
			float h = c[3];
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
