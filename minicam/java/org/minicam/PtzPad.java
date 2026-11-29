/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicam;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.MotionEvent;
import android.view.View;
import org.miniapps.ui.Ui;

/**
 * The direction pad of a camera with a motor: a disc with four arrows; holding a side keeps the camera turning that
 * way.
 */
final class PtzPad extends View {
	interface Listener {
		/** One step in a direction: dx -1/0/+1 to the left/right, dy -1/0/+1 down/up. */
		void step(int dx, int dy);
	}

	private static final long REPEAT_MS = 350;
	private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Path arrow = new Path();
	private final Listener listener;
	private int dx;
	private int dy;
	private final Runnable repeat = new Runnable() {
		@Override
		public void run() {
			listener.step(dx, dy);
			postDelayed(this, REPEAT_MS);
		}
	};

	PtzPad(Context context, Listener listener) {
		super(context);
		this.listener = listener;
		setContentDescription(Ui.word("Kamera schwenken", "Turn the camera"));
	}

	@Override
	public boolean onTouchEvent(MotionEvent e) {
		switch (e.getActionMasked()) {
		case MotionEvent.ACTION_DOWN:
			float x = e.getX() - getWidth() / 2f, y = e.getY() - getHeight() / 2f;
			// The side of the disc the finger is on; the middle third does nothing.
			if (Math.hypot(x, y) < getWidth() / 6f) {
				return true;
			}
			if (Math.abs(x) > Math.abs(y)) {
				dx = x > 0 ? 1 : -1;
				dy = 0;
			} else {
				dx = 0;
				dy = y > 0 ? -1 : 1;
			}
			invalidate();
			removeCallbacks(repeat);
			repeat.run();
			return true;
		case MotionEvent.ACTION_UP:
		case MotionEvent.ACTION_CANCEL:
			removeCallbacks(repeat);
			dx = 0;
			dy = 0;
			invalidate();
			return true;
		default:
			return true;
		}
	}

	@Override
	protected void onDetachedFromWindow() {
		removeCallbacks(repeat);
		super.onDetachedFromWindow();
	}

	@Override
	protected void onDraw(Canvas c) {
		float w = getWidth(), h = getHeight(), r = Math.min(w, h) / 2f;
		paint.setStyle(Paint.Style.FILL);
		paint.setColor(Ui.BAR);
		c.drawCircle(w / 2, h / 2, r, paint);
		paint.setStyle(Paint.Style.STROKE);
		paint.setStrokeWidth(r / 30);
		paint.setColor(Ui.TEXT_DIM);
		c.drawCircle(w / 2, h / 2, r - r / 30, paint);
		paint.setStyle(Paint.Style.FILL);
		int[][] dirs = {{0, 1}, {1, 0}, {0, -1}, {-1, 0}};
		for (int[] d : dirs) {
			paint.setColor(d[0] == dx && d[1] == dy ? Ui.ACCENT : Ui.TEXT);
			// An arrow head pointing outwards at 0.7 of the radius: (ax, ay) is the direction on the screen.
			float ax = d[0], ay = -d[1], s = r / 7;
			float tx = w / 2 + ax * r * 0.78f, ty = h / 2 + ay * r * 0.78f;
			arrow.reset();
			arrow.moveTo(tx, ty);
			arrow.lineTo(tx - ax * s + ay * s, ty - ay * s - ax * s);
			arrow.lineTo(tx - ax * s - ay * s, ty - ay * s + ax * s);
			arrow.close();
			c.drawPath(arrow, paint);
		}
	}
}
