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
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import org.miniapps.ui.Ui;

/**
 * Who was here when: one row per device, a bar while it was heard. The stronger it came in, the brighter the bar; a
 * gap means it left or stopped sending. As tall as its rows, to sit in a ScrollView; a second instance made with
 * axis = true draws only the hour labels, to stay above it while the rows scroll.
 */
final class TimelineView extends View {
	static final class Row {
		final String label;
		final int color;
		/** {from, to, strongest RSSI}, Unix seconds. */
		final List<long[]> spans = new ArrayList<>();
		/** What a tap on the row hands to the listener. */
		final Object tag;

		Row(String label, int color, Object tag) {
			this.label = label;
			this.color = color;
			this.tag = tag;
		}
	}

	private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final SimpleDateFormat hours = new SimpleDateFormat("HH", Locale.ROOT);
	private List<Row> rows = new ArrayList<>();
	private long from;
	private long to;
	private String empty = "";
	private final float row;
	private final boolean axis;
	private Consumer<Object> onPick;
	private float downY;

	TimelineView(Context context, float row, boolean axis) {
		super(context);
		this.row = row;
		this.axis = axis;
		paint.setTypeface(Ui.font(context));
	}

	void setOnPick(Consumer<Object> onPick) {
		this.onPick = onPick;
	}

	/** A tap (not a drag, which the ScrollView takes) on a row picks it. */
	@Override
	public boolean onTouchEvent(MotionEvent e) {
		if (axis || onPick == null) {
			return false;
		}
		if (e.getAction() == MotionEvent.ACTION_DOWN) {
			downY = e.getY();
			return true;
		}
		if (e.getAction() == MotionEvent.ACTION_UP
				&& Math.abs(e.getY() - downY) < ViewConfiguration.get(getContext()).getScaledTouchSlop()) {
			int i = (int) (e.getY() / row);
			if (i >= 0 && i < rows.size()) {
				onPick.accept(rows.get(i).tag);
			}
			return true;
		}
		return true;
	}

	@Override
	protected void onMeasure(int widthSpec, int heightSpec) {
		int rowsShown = axis ? 1 : Math.max(1, rows.size());
		setMeasuredDimension(MeasureSpec.getSize(widthSpec), Math.round(rowsShown * row));
	}

	void setRows(List<Row> rows, long from, long to) {
		boolean resized = rows.size() != this.rows.size();
		this.rows = rows;
		this.from = from;
		this.to = to;
		if (resized) {
			requestLayout();
		}
		invalidate();
	}

	void setEmpty(String text) {
		empty = text;
		invalidate();
	}

	@Override
	protected void onDraw(Canvas canvas) {
		float text = row * 0.6f;
		paint.setTextSize(text);
		float labels = getWidth() * 0.28f;
		float width = getWidth() - labels;
		long span = to - from;
		if (axis) {
			if (span > 0) {
				paint.setColor(0xFF5F5E5A);
				for (long t : ticks()) {
					canvas.drawText(hours.format(new Date(t * 1000)), labels + width * (t - from) / span - text / 2,
							row * 0.72f, paint);
				}
			}
			return;
		}
		if (rows.isEmpty() || to <= from) {
			paint.setColor(Ui.TEXT_DIM);
			canvas.drawText(empty, 0, text * 2, paint);
			return;
		}
		paint.setColor(0xFF2C2C2A);
		for (long t : ticks()) {
			float x = labels + width * (t - from) / span;
			canvas.drawLine(x, 0, x, getHeight(), paint);
		}
		for (int i = 0; i < rows.size(); i++) {
			Row r = rows.get(i);
			float y = i * row;
			paint.setColor(Ui.TEXT);
			canvas.drawText(ellipsize(r.label, labels - text / 2), 0, y + row * 0.72f, paint);
			paint.setColor(r.color);
			for (long[] s : r.spans) {
				float x0 = labels + width * (Math.max(s[0], from) - from) / (to - from);
				float x1 = labels + width * (Math.min(s[1], to) - from) / (to - from);
				// Stronger comes in brighter: -100 dBm faint, -50 dBm full.
				int alpha = (int) Math.max(60, Math.min(255, 60 + (s[2] + 100) * 195 / 50));
				paint.setAlpha(alpha);
				canvas.drawRect(x0, y + row * 0.2f, Math.max(x1, x0 + 2), y + row * 0.85f, paint);
			}
			paint.setAlpha(255);
		}
	}

	/** Hour lines: every hour over a short span, every three over a day, daily beyond. */
	private List<Long> ticks() {
		List<Long> t = new ArrayList<>();
		long hour = 3600;
		long span = to - from;
		long step = span > 2 * 24 * hour ? 24 * hour : span > 12 * hour ? 3 * hour : hour;
		for (long x = (from / step + 1) * step; x < to; x += step) {
			t.add(x);
		}
		return t;
	}

	private String ellipsize(String s, float max) {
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
