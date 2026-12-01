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
import android.view.ViewConfiguration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.miniapps.ui.Ui;

/**
 * What is near right now, on the one axis a single receiver can tell: signal strength. One row per device,
 * strongest first, a dot at its smoothed signal and a line over the range of its last readings (a moving device or
 * one behind changing obstacles has a long line). Bands mark roughly near, the room, the house and beyond; they are
 * signal strengths, not distances, as walls and bodies weaken the signal as much as distance does. As tall as its
 * rows, to sit in a ScrollView; a second instance made with axis = true draws only the band names, to stay above it.
 */
final class ProximityView extends View {
	static final class Row {
		final String label;
		final int color;
		final int rssi;
		final int min;
		final int max;
		final boolean stale;
		/** What a tap on the row hands to the listener. */
		final Object tag;

		Row(String label, int color, int rssi, int min, int max, boolean stale, Object tag) {
			this.label = label;
			this.color = color;
			this.rssi = rssi;
			this.min = min;
			this.max = max;
			this.stale = stale;
			this.tag = tag;
		}
	}

	/** Band edges in dBm, strongest first, and the bands' names. */
	private static final int[] EDGES = {-40, -60, -75, -90, -105};
	private static final String[][] BANDS = {{"nah", "near"}, {"Raum", "room"}, {"Haus", "house"},
		{"weiter weg", "beyond"}};
	private static final int[] BAND_COLORS = {0xFF1F2A22, 0xFF1A2126, 0xFF1A1A22, 0xFF141414};

	private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final float row;
	private final boolean axis;
	private List<Row> rows = new ArrayList<>();
	private Consumer<Object> onPick;
	private float downY;

	ProximityView(Context context, float row, boolean axis) {
		super(context);
		this.row = row;
		this.axis = axis;
		paint.setTypeface(Ui.font(context));
	}

	void setOnPick(Consumer<Object> onPick) {
		this.onPick = onPick;
	}

	/** Strongest first. */
	void setRows(List<Row> rows) {
		boolean resized = rows.size() != this.rows.size();
		this.rows = rows;
		if (resized) {
			requestLayout();
		}
		invalidate();
	}

	@Override
	protected void onMeasure(int widthSpec, int heightSpec) {
		int shown = axis ? 1 : Math.max(1, rows.size());
		setMeasuredDimension(MeasureSpec.getSize(widthSpec), Math.round(shown * row));
	}

	/** A tap (not a drag, which the ScrollView takes) on a row picks it. */
	@Override
	public boolean onTouchEvent(MotionEvent e) {
		if (axis || onPick == null) {
			return false;
		}
		if (e.getAction() == MotionEvent.ACTION_DOWN) {
			downY = e.getY();
		} else if (e.getAction() == MotionEvent.ACTION_UP
				&& Math.abs(e.getY() - downY) < ViewConfiguration.get(getContext()).getScaledTouchSlop()) {
			int i = (int) (e.getY() / row);
			if (i >= 0 && i < rows.size()) {
				onPick.accept(rows.get(i).tag);
			}
		}
		return true;
	}

	private float x(int dbm, float left, float width) {
		int clamped = Math.max(EDGES[EDGES.length - 1], Math.min(EDGES[0], dbm));
		return left + width * (EDGES[0] - clamped) / (float) (EDGES[0] - EDGES[EDGES.length - 1]);
	}

	@Override
	protected void onDraw(Canvas canvas) {
		float text = row * 0.6f;
		paint.setTextSize(text);
		float left = getWidth() * 0.34f;
		float width = getWidth() - left;
		for (int b = 0; b < BANDS.length; b++) {
			float x0 = x(EDGES[b], left, width);
			float x1 = x(EDGES[b + 1], left, width);
			if (axis) {
				paint.setColor(0xFF888780);
				canvas.drawText(Ui.word(BANDS[b][0], BANDS[b][1]), x0 + text / 3, row * 0.72f, paint);
			} else {
				paint.setColor(BAND_COLORS[b]);
				canvas.drawRect(x0, 0, x1, getHeight(), paint);
			}
		}
		if (axis) {
			return;
		}
		for (int i = 0; i < rows.size(); i++) {
			Row r = rows.get(i);
			float y = i * row + row / 2;
			paint.setColor(Ui.TEXT);
			paint.setAlpha(r.stale ? 110 : 255);
			canvas.drawText(fit(r.label, left - text / 2), 0, y + text / 3, paint);
			paint.setColor(r.color);
			paint.setAlpha(r.stale ? 90 : 255);
			paint.setStrokeWidth(Math.max(2, row / 8));
			canvas.drawLine(x(r.max, left, width), y, x(r.min, left, width), y, paint);
			canvas.drawCircle(x(r.rssi, left, width), y, row * 0.25f, paint);
		}
		paint.setAlpha(255);
	}

	private String fit(String s, float max) {
		if (paint.measureText(s) <= max) {
			return s;
		}
		String t = s;
		while (t.length() > 1 && paint.measureText(t + "…") > max) {
			t = t.substring(0, t.length() - 1);
		}
		return t + "…";
	}
}
