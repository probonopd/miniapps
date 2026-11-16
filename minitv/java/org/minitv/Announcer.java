/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minitv;

import android.content.Context;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.TextView;
import java.io.IOException;

/**
 * Presents messages (pushed or scheduled) in a text view: the text as large as fits, spoken as the message says, for
 * show_seconds or until ended. Used over the TV (MainActivity) and, when the TV is not running, on a black screen of
 * its own (MessageActivity). While the text is on the screen a display darkened by minitv ("Bildschirm aus",
 * cmd/screen) is lit, and darkened again when the text goes; a message that is only spoken leaves the display as it is.
 */
final class Announcer {
	interface Host {
		/** The text came up: whatever else is on the screen makes room. */
		void shown();

		/** The text is gone, after its fade. */
		void gone();
	}

	private static final int FADE_IN_MS = 300, FADE_OUT_MS = 400;
	private final TextView view;
	private final Host host;
	// The active message, a token that every delayed action of it checks (a newer message or an ending raises it, so
	// nothing of an old message fires later), and the generation of its voice series (0: none).
	private MessageSpec active;
	private int generation, speech;
	// Whether the text is shown: the state, not the view, which is still visible while it fades out.
	private boolean shown;
	// Raised by every fade, so that the end of an old fade out never hides a text that came back meanwhile.
	private int fade;
	// Set while the text lights a display that minitv had darkened: it is darkened again when the text goes.
	private boolean lit;

	Announcer(TextView view, Host host) {
		this.view = view;
		this.host = host;
	}

	/** The text view of a message: large white bold text, centered; background is the caller's. */
	static TextView createView(Context context) {
		TextView v = new TextView(context);
		v.setTypeface(Font.bold(context));
		v.setTextColor(0xFFFFFFFF);
		v.setTextSize(48);
		v.setGravity(Gravity.CENTER);
		v.setPadding(160, 80, 160, 80);
		if (android.os.Build.VERSION.SDK_INT >= 23) {
			// Whole words only, as fit() measured them: Android 6+ would otherwise hyphenate ("Arztter-min").
			v.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
			v.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
		}
		v.setVisibility(View.GONE);
		return v;
	}

	/** The text is on the screen (not fading out). */
	boolean shown() {
		return shown;
	}

	/** Any part of a message, or any speech, is going on: a key or a touch then ends it and does nothing else. */
	boolean busy() {
		return shown || Speech.busy();
	}

	/** A message that was to be heard only, still being spoken (a call is about to stop the speech). */
	boolean unspoken() {
		return active != null && !active.screen() && Speech.busy(speech);
	}

	/** Shows the active message after all (a call stopped its speech: it must not be lost). */
	void showActive() {
		if (active != null) showScreen(active);
	}

	/**
	 * Makes this the active message, replacing the one before completely; an empty text only ends the old one. A voice
	 * part that cannot be spoken (speech off, a video call, no audio for the text) is shown instead, so that a reminder
	 * is never lost.
	 */
	void present(MessageSpec m) {
		// A text that replaces a shown one takes over the screen without fading out and in.
		end(m.text.isEmpty() || !m.screen());
		if (m.text.isEmpty()) return;
		active = m;
		int g = generation;
		Log.i("minitv", "message: " + m.mode + ", " + m.showSeconds + " s on screen, " + m.repeat + " x with " + m.pause + " s pause");
		if (m.screen()) showScreen(m);
		String refused = m.voice() ? Speech.refusal() : null;
		if (m.voice() && refused == null) {
			// The text stays while it is spoken; show_seconds counts from the end of the last repeat.
			speech = Speech.say(m.text, Settings.speechVoice(), m.repeat, m.pause, rendered -> {
				if (g != generation) return;
				// A text that could not be rendered is shown instead (the failure is already an error event).
				if (!rendered && !m.screen()) showScreen(m);
				startTimer(m, g);
				// Also when the screen that presented it is gone meanwhile: the state must not stay at "speaking".
				report();
			});
		} else {
			if (refused != null) {
				MqttService.error("speech", "message not spoken: " + refused, "not-spoken");
				if (!m.screen()) showScreen(m);
			}
			startTimer(m, g);
		}
		report();
	}

	/** Ends the active message (text and voice) and any other speech; nothing of it fires afterwards. */
	void end() {
		end(true);
	}

	/** The same; hide false leaves the text on the screen for the message that replaces it. */
	private void end(boolean hide) {
		generation++;
		speech = 0;
		active = null;
		if (hide) hideScreen();
		Speech.stop();
		report();
	}

	/** <base>/state: whether the text is shown, and the mode of the active message while any part of it runs. */
	void report() {
		boolean running = active != null && (shown || Speech.busy(speech));
		MqttService.messageChanged(shown, running ? active.mode : "");
	}

	private void showScreen(MessageSpec m) {
		fit(m.text);
		view.setText(m.text);
		boolean full = shown && view.getVisibility() == View.VISIBLE && view.getAlpha() == 1f;
		if (!shown) light();
		shown = true;
		if (!full) {
			int f = ++fade;
			view.animate().cancel();
			if (view.getVisibility() != View.VISIBLE) {
				view.setAlpha(0f);
				view.setVisibility(View.VISIBLE);
			}
			view.animate().alpha(1f).setDuration(FADE_IN_MS).setInterpolator(new DecelerateInterpolator())
					.withEndAction(() -> {
						if (f == fade) Log.i("minitv", "message: shown");
					});
		}
		host.shown();
		report();
	}

	/** The text fades out; the message is over at once (keys work normally during the fade). */
	private void hideScreen() {
		if (!shown && view.getVisibility() != View.VISIBLE) return;
		shown = false;
		int f = ++fade;
		view.animate().cancel();
		view.animate().alpha(0f).setDuration(FADE_OUT_MS).setInterpolator(new AccelerateInterpolator())
				.withEndAction(() -> {
					if (f != fade) return;
					view.setVisibility(View.GONE);
					Log.i("minitv", "message: gone");
					darkenAgain();
					host.gone();
				});
		report();
	}

	/**
	 * The screen of the text is going away: the text at once, without a fade (it would never end), and the display as
	 * it was before. The speech of the message goes on.
	 */
	void leave() {
		shown = false;
		fade++;
		view.animate().cancel();
		view.setVisibility(View.GONE);
		darkenAgain();
		report();
	}

	/** The text goes show_seconds from now (0: it stays until a key or a touch). */
	private void startTimer(MessageSpec m, int g) {
		if (m.showSeconds <= 0 || !shown) return;
		view.postDelayed(() -> {
			if (g != generation) return;
			Log.i("minitv", "message: text ended after " + m.showSeconds + " s");
			hideScreen();
		}, m.showSeconds * 1000L);
	}

	/** A text on a darkened display could not be read: the display comes on for it. */
	private void light() {
		if (!Screen.isOff()) return;
		try {
			Screen.setOff(false);
			lit = true;
		} catch (IOException e) {
			MqttService.error("screen", "cannot switch the display on for a message: " + e.getMessage(), "screen");
		}
	}

	/** Back to dark, if the text had lit it. */
	private void darkenAgain() {
		if (!lit) return;
		lit = false;
		try {
			Screen.setOff(true);
		} catch (IOException e) {
			MqttService.error("screen", "cannot switch the display off after a message: " + e.getMessage(), "screen");
		}
	}

	/**
	 * As large as fits the screen: the biggest size (160 sp down to 24 sp) at which no word is broken in the middle and
	 * the whole text fits in the height.
	 */
	@SuppressWarnings("deprecation")
	private void fit(String text) {
		DisplayMetrics metrics = view.getResources().getDisplayMetrics();
		int width = metrics.widthPixels - view.getPaddingLeft() - view.getPaddingRight();
		int height = metrics.heightPixels - view.getPaddingTop() - view.getPaddingBottom();
		TextPaint paint = new TextPaint(view.getPaint());
		for (int size = 160; size >= 24; size -= 4) {
			paint.setTextSize(size * metrics.scaledDensity);
			float widest = 0;
			for (String word : text.split("\\s+")) widest = Math.max(widest, paint.measureText(word));
			if (widest > width) continue;
			// StaticLayout.Builder needs Android 6; the Echo Show and the projector are newer, the minimum is not.
			StaticLayout layout = new StaticLayout(text, paint, width, Layout.Alignment.ALIGN_CENTER, 1f, 0f, false);
			if (layout.getHeight() <= height) {
				view.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
				return;
			}
		}
		view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
	}
}
