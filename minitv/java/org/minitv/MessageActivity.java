/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minitv;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.PowerManager;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * A message (pushed or scheduled) while the TV is not running: the text on black, with the display lit for it
 * (Announcer), and nothing else; when the text goes, the screen is as it was before. A key or a touch ends it.
 */
public class MessageActivity extends Activity {
	// Whether this screen is up: a message that comes meanwhile replaces the one shown.
	static volatile boolean running;
	private Announcer announcer;
	// Set when this screen ends itself (its text is gone, or it had none): a voice still speaking goes on then.
	private boolean done;

	/**
	 * Presents a message where it belongs: over the TV when the TV is in front; else a message that is only to be heard
	 * is spoken and leaves the screen alone, and one with a text comes on a black screen of its own. extras holds
	 * "message" (a text) or "message_json" (checked with MessageSpec.check).
	 */
	static void deliver(Context context, Intent extras) {
		MessageSpec m = spec(extras);
		if (MainActivity.running) {
			open(context, MainActivity.class, extras);
		} else if (MessageActivity.running || (m.screen() && !m.text.isEmpty())) {
			open(context, MessageActivity.class, extras);
		} else if (m.text.isEmpty()) {
			Speech.stop();
		} else if (Speech.refusal() != null) {
			// Not to be heard now (speech off, a call): shown instead, so that it is not lost (Announcer says why).
			open(context, MessageActivity.class, extras);
		} else {
			Log.i("minitv", "message: spoken only, the screen stays as it is");
			MqttService.messageChanged(false, m.mode);
			Speech.say(m.text, Settings.speechVoice(), m.repeat, m.pause, rendered -> {
				MqttService.messageChanged(false, "");
				// A text that could not be rendered is shown instead (the failure is already an error event).
				if (!rendered) open(context, MessageActivity.class, textOnly(m));
			});
		}
	}

	/** The same message for the screen only: its voice could not be rendered. */
	private static Intent textOnly(MessageSpec m) {
		try {
			return new Intent().putExtra("message_json", new JSONObject().put("text", m.text).put("mode", MessageSpec.TEXT)
					.put("show_seconds", m.showSeconds).toString());
		} catch (JSONException e) {
			// put only throws for numbers that are not finite.
			throw new IllegalStateException(e);
		}
	}

	private static MessageSpec spec(Intent extras) {
		String json = extras.getStringExtra("message_json");
		if (json == null) return MessageSpec.of(extras.getStringExtra("message"));
		try {
			return MessageSpec.of(new JSONObject(json));
		} catch (JSONException e) {
			// Only checked JSON is put here (MqttService, the schedule).
			throw new IllegalArgumentException("message_json: " + e.getMessage());
		}
	}

	private static void open(Context context, Class<? extends Activity> screen, Intent extras) {
		// Both are singleTask: a running one gets this in onNewIntent.
		Intent intent = new Intent(context, screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
		if (extras.getExtras() != null) intent.putExtras(extras.getExtras());
		context.startActivity(intent);
	}

	private final Runnable speechChanged = () -> announcer.report();

	@Override
	@SuppressWarnings("deprecation")
	protected void onCreate(Bundle state) {
		super.onCreate(state);
		// The message must be seen even when the display has gone to sleep (Android 7 on the Echo: the flags, not
		// setTurnScreenOn, which needs Android 8.1).
		getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
				| WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
		Settings.init(this);
		Speech.init(this);
		FrameLayout root = new FrameLayout(this);
		root.setBackgroundColor(0xFF000000);
		android.widget.TextView text = Announcer.createView(this);
		root.addView(text, new FrameLayout.LayoutParams(-1, -1));
		setContentView(root);
		announcer = new Announcer(text, new Announcer.Host() {
			@Override
			public void shown() {
			}

			@Override
			public void gone() {
				// Back to whatever was on the screen before.
				done = true;
				finish();
			}
		});
		Speech.listeners.add(speechChanged);
		present(getIntent());
	}

	@Override
	protected void onNewIntent(Intent intent) {
		super.onNewIntent(intent);
		present(intent);
	}

	/**
	 * Ends a screensaver (the Echo Show's clock is one) or sleep: the window flags only light a sleeping display, and a
	 * screensaver stays in front of this screen and stops it at once. A wake lock that wakes is the app's way to do it.
	 */
	@SuppressWarnings("deprecation")
	private void wake() {
		PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
		power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "minitv:message")
				.acquire(WAKE_MS);
	}

	// Only to wake: the window keeps the display on afterwards (FLAG_KEEP_SCREEN_ON).
	private static final long WAKE_MS = 3000;

	private void present(Intent intent) {
		MessageSpec m = spec(intent);
		// Also a text only to be heard: it comes here only when it cannot be (speech off, a call) and is shown instead.
		if (!m.text.isEmpty()) wake();
		announcer.present(m);
		// Nothing to show (an empty text ended the message, or it is only spoken): this screen has no purpose.
		if (!announcer.shown()) {
			done = true;
			finish();
		}
	}

	@Override
	protected void onStart() {
		super.onStart();
		running = true;
	}

	@Override
	@SuppressWarnings("deprecation")
	public void onWindowFocusChanged(boolean focus) {
		super.onWindowFocusChanged(focus);
		if (focus) {
			getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
					| View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
					| View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN
					| View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
		}
	}

	/** A touch ends the message (text and voice), as on the TV. */
	@Override
	public boolean dispatchTouchEvent(MotionEvent e) {
		if (e.getActionMasked() == MotionEvent.ACTION_DOWN) announcer.end();
		return true;
	}

	/** So does any key; the volume keys still work. */
	@Override
	public boolean dispatchKeyEvent(KeyEvent e) {
		int key = e.getKeyCode();
		if (key == KeyEvent.KEYCODE_VOLUME_UP || key == KeyEvent.KEYCODE_VOLUME_DOWN || key == KeyEvent.KEYCODE_VOLUME_MUTE) {
			return super.dispatchKeyEvent(e);
		}
		if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) announcer.end();
		return true;
	}

	@Override
	protected void onStop() {
		running = false;
		// Left some other way (Home, another app): the message ends with it, its voice too.
		if (!done) announcer.end();
		announcer.leave();
		if (!isFinishing()) finish();
		super.onStop();
	}

	@Override
	protected void onDestroy() {
		Speech.listeners.remove(speechChanged);
		super.onDestroy();
	}
}
