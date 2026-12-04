/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import org.miniapps.ui.Ui;

/**
 * The time series of one tile: one band per quantity (temperature, humidity, battery, weight, ...) over a shared
 * time axis, each with its newest value big and its lowest and highest. A state (the scale's battery) is drawn as
 * steps with its names instead of numbers.
 */
final class SeriesView extends View {
	static final class Series {
		final String name;
		final String unit;
		final int decimals;
		final int color;
		/** Names for the values 0, 1, 2, ... of a state; null for a quantity. */
		final String[] states;
		final List<Long> times = new ArrayList<>();
		final List<Double> values = new ArrayList<>();

		Series(String name, String unit, int decimals, int color, String[] states) {
			this.name = name;
			this.unit = unit;
			this.decimals = decimals;
			this.color = color;
			this.states = states;
		}

		void add(long time, double value) {
			int i = times.size();
			// Usually in order already; runs of several devices are not.
			while (i > 0 && times.get(i - 1) > time) {
				i--;
			}
			times.add(i, time);
			values.add(i, value);
		}

		String text(double v) {
			if (states != null) {
				int s = (int) Math.round(v);
				return s >= 0 && s < states.length ? states[s] : Integer.toString(s);
			}
			return String.format(Locale.ROOT, "%." + decimals + "f", v) + (unit.isEmpty() ? "" : " " + unit);
		}
	}

	private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private String title = "";
	private List<Series> series = new ArrayList<>();
	private String empty = "";
	private long now;

	SeriesView(Context context) {
		super(context);
		paint.setTypeface(Ui.font(context));
	}

	void setSeries(String title, List<Series> series, String empty, long now) {
		this.title = title;
		this.series = series;
		this.empty = empty;
		this.now = now;
		invalidate();
	}

	@Override
	protected void onDraw(Canvas canvas) {
		float small = getHeight() / 22f;
		float w = getWidth();
		paint.setStyle(Paint.Style.FILL);
		paint.setTextSize(small * 1.2f);
		paint.setColor(Ui.TEXT);
		canvas.drawText(title, 0, small * 1.3f, paint);
		paint.setTextSize(small * 0.8f);
		paint.setColor(Ui.TEXT_DIM);
		String back = Ui.word("antippen: zurück", "tap: back");
		canvas.drawText(back, w - paint.measureText(back), small * 1.3f, paint);
		List<Series> shown = new ArrayList<>();
		long from = Long.MAX_VALUE;
		for (Series s : series) {
			if (!s.times.isEmpty()) {
				shown.add(s);
				from = Math.min(from, s.times.get(0));
			}
		}
		if (shown.isEmpty()) {
			paint.setTextSize(small);
			canvas.drawText(empty, 0, small * 3.5f, paint);
			return;
		}
		long to = now;
		// From the first value, with a margin; at least an hour, so that a single value is not at the edge.
		from = Math.min(from - (to - from) / 20, to - 3600);
		float top = small * 2.2f;
		float axis = small * 1.6f;
		float band = (getHeight() - top - axis) / shown.size();
		for (int i = 0; i < shown.size(); i++) {
			draw(canvas, shown.get(i), top + i * band, band, from, to, small, w);
		}
		drawAxis(canvas, from, to, getHeight() - axis, small, w);
	}

	private void draw(Canvas canvas, Series s, float y, float h, long from, long to, float small, float w) {
		double min = Double.MAX_VALUE;
		double max = -Double.MAX_VALUE;
		for (double v : s.values) {
			min = Math.min(min, v);
			max = Math.max(max, v);
		}
		if (s.states != null) {
			min = 0;
			max = Math.max(max, s.states.length - 1);
		}
		double span = max - min;
		if (span == 0) {
			span = Math.max(Math.abs(max) * 0.01, 1);
			min -= span / 2;
			max += span / 2;
		}
		paint.setStyle(Paint.Style.FILL);
		paint.setTextSize(small);
		paint.setColor(s.color);
		double last = s.values.get(s.values.size() - 1);
		String head = s.name + "  " + s.text(last);
		canvas.drawText(head, 0, y + small * 1.1f, paint);
		paint.setColor(Ui.TEXT_DIM);
		paint.setTextSize(small * 0.8f);
		String range = s.states != null ? "" : "min " + s.text(min(s.values)) + "  ·  max "
				+ s.text(max(s.values)) + "  ·  " + s.values.size() + Ui.word(" Werte", " values");
		canvas.drawText(range, w - paint.measureText(range), y + small * 1.1f, paint);
		float plotTop = y + small * 1.6f;
		float plotBottom = y + h - small * 0.6f;
		paint.setColor(Ui.TEXT_DIM);
		paint.setAlpha(60);
		canvas.drawLine(0, plotBottom, w, plotBottom, paint);
		paint.setAlpha(255);
		if (s.states != null) {
			for (int k = 0; k < s.states.length; k++) {
				float ly = yOf(k, min, max, plotTop, plotBottom);
				canvas.drawText(s.states[k], 0, ly - small * 0.1f, paint);
			}
		}
		paint.setColor(s.color);
		paint.setStrokeWidth(Math.max(2, small / 8));
		Path path = new Path();
		for (int k = 0; k < s.times.size(); k++) {
			float x = xOf(s.times.get(k), from, to, w);
			float py = yOf(s.values.get(k), min, max, plotTop, plotBottom);
			if (k == 0) {
				path.moveTo(x, py);
			} else if (s.states != null) {
				path.lineTo(x, yOf(s.values.get(k - 1), min, max, plotTop, plotBottom));
				path.lineTo(x, py);
			} else {
				path.lineTo(x, py);
			}
		}
		if (s.states != null) {
			// A state holds until now.
			path.lineTo(w, yOf(last, min, max, plotTop, plotBottom));
		}
		paint.setStyle(Paint.Style.STROKE);
		canvas.drawPath(path, paint);
		paint.setStyle(Paint.Style.FILL);
		// Few values (weigh-ins) are points that matter one by one.
		if (s.times.size() <= 200) {
			for (int k = 0; k < s.times.size(); k++) {
				canvas.drawCircle(xOf(s.times.get(k), from, to, w),
						yOf(s.values.get(k), min, max, plotTop, plotBottom), small / 5, paint);
			}
		}
	}

	private void drawAxis(Canvas canvas, long from, long to, float y, float small, float w) {
		paint.setStyle(Paint.Style.FILL);
		paint.setTextSize(small * 0.8f);
		paint.setColor(Ui.TEXT_DIM);
		long span = to - from;
		// The finest step that still leaves room for the labels: about six of them.
		long step = STEPS[STEPS.length - 1];
		for (long st : STEPS) {
			if (span / st <= 6) {
				step = st;
				break;
			}
		}
		SimpleDateFormat f = new SimpleDateFormat(step >= 24 * 3600 ? "dd.MM." : span < 24 * 3600 ? "HH:mm"
				: "dd.MM. HH:mm", Locale.ROOT);
		// Ticks on whole days or hours of local time.
		long offset = java.util.TimeZone.getDefault().getOffset(from * 1000) / 1000;
		long first = ((from + offset) / step + 1) * step - offset;
		float lastRight = -1;
		for (long t = first; t < to; t += step) {
			float x = xOf(t, from, to, w);
			String label = f.format(new Date(t * 1000));
			float lw = paint.measureText(label);
			if (x - lw / 2 < lastRight + small || x + lw / 2 > w) {
				continue;
			}
			canvas.drawLine(x, y, x, y + small * 0.3f, paint);
			canvas.drawText(label, x - lw / 2, y + small * 1.2f, paint);
			lastRight = x + lw / 2;
		}
	}

	private static final long[] STEPS = {600, 1800, 3600, 2 * 3600, 3 * 3600, 6 * 3600, 12 * 3600, 24 * 3600,
		7 * 24 * 3600, 30 * 24 * 3600};

	private static float xOf(long t, long from, long to, float w) {
		return (float) ((t - from) * (double) w / Math.max(1, to - from));
	}

	private static float yOf(double v, double min, double max, float top, float bottom) {
		return (float) (bottom - (v - min) / (max - min) * (bottom - top));
	}

	private static double min(List<Double> l) {
		double m = Double.MAX_VALUE;
		for (double v : l) {
			m = Math.min(m, v);
		}
		return m;
	}

	private static double max(List<Double> l) {
		double m = -Double.MAX_VALUE;
		for (double v : l) {
			m = Math.max(m, v);
		}
		return m;
	}
}
