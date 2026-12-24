/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minikeys;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.widget.TextView;

import java.util.ArrayDeque;
import java.util.Deque;

/** Shows and logs every key that Android hands to an app, the newest at the top. */
public class MainActivity extends Activity {
	private static final String TAG = "minikeys";
	private static final int LINES = 12;
	private static final int LEAVE_MS = 2000;

	private final Deque<String> keys = new ArrayDeque<>();
	private final Runnable leave = this::finish;
	private TextView text;

	@Override
	protected void onCreate(Bundle state) {
		super.onCreate(state);
		getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
		text = new TextView(this);
		text.setTextColor(Color.WHITE);
		text.setTypeface(Typeface.MONOSPACE);
		text.setTextSize(20);
		// Some TVs cut off the edges of the picture.
		int margin = (int) (32 * getResources().getDisplayMetrics().density);
		text.setPadding(margin, margin, margin, margin);
		setContentView(text);
		show();
	}

	private void show() {
		StringBuilder b = new StringBuilder("Press any key. Hold Back for 2 seconds to leave.\n\n");
		for (String key : keys) b.append(key).append('\n');
		text.setText(b);
	}

	/** Nothing is passed on, so that keys like Back can be looked at too. */
	@Override
	public boolean dispatchKeyEvent(KeyEvent e) {
		if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
			add(describe(e));
			if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) text.postDelayed(leave, LEAVE_MS);
		} else if (e.getAction() == KeyEvent.ACTION_UP && e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
			text.removeCallbacks(leave);
		}
		return true;
	}

	private void add(String key) {
		Log.i(TAG, key);
		keys.addFirst(key);
		if (keys.size() > LINES) keys.removeLast();
		show();
	}

	private static String describe(KeyEvent e) {
		// Keys the system makes up itself have no device, or its virtual keyboard.
		InputDevice device = e.getDeviceId() == KeyCharacterMap.VIRTUAL_KEYBOARD ? null : e.getDevice();
		return KeyEvent.keyCodeToString(e.getKeyCode()) + " (" + e.getKeyCode() + ")  scan code " + e.getScanCode()
				+ "  from " + (device == null ? "the system" : device.getName());
	}
}
