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
import android.view.View;

/** A QR code as large as the view allows, centered, with sharp module edges (a scaled bitmap would blur them). */
final class QrView extends View {
	private boolean[][] modules;
	private final Paint dark = new Paint();

	QrView(Context c) {
		super(c);
		dark.setColor(Color.BLACK);
	}

	void show(boolean[][] m) {
		modules = m;
		invalidate();
	}

	@Override
	protected void onDraw(Canvas c) {
		c.drawColor(Color.WHITE);
		if (modules == null) {
			return;
		}
		int n = modules.length;
		// Whole pixels per module (scanners read uneven modules badly), and the whole code with its quiet zone
		// inside the smaller side: a code cut off at any edge cannot be read.
		int px = Math.max(1, Math.min(getWidth(), getHeight()) / n);
		int left = (getWidth() - px * n) / 2, top = (getHeight() - px * n) / 2;
		for (int y = 0; y < n; y++) {
			for (int x = 0; x < n; x++) {
				if (modules[y][x]) {
					c.drawRect(left + x * px, top + y * px, left + (x + 1) * px, top + (y + 1) * px, dark);
				}
			}
		}
	}
}
