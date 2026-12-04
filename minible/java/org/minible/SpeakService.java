/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import java.util.Locale;

/**
 * Says a text with the system's speech engine, in the device's language. Started by the root helper (am
 * startservice, as root, so it need not be exported) after the scale's final weight: Android's speech engines
 * serve only apps, not the helper's app_process program.
 */
public final class SpeakService extends Service {
	private TextToSpeech tts;

	@Override
	public IBinder onBind(Intent intent) {
		return null;
	}

	@Override
	public int onStartCommand(Intent intent, int flags, final int startId) {
		final String text = intent == null ? null : intent.getStringExtra("text");
		if (text == null || text.isEmpty()) {
			stopSelf(startId);
			return START_NOT_STICKY;
		}
		if (tts != null) {
			tts.speak(text, TextToSpeech.QUEUE_ADD, null, Integer.toString(startId));
			return START_NOT_STICKY;
		}
		tts = new TextToSpeech(this, new TextToSpeech.OnInitListener() {
			@Override
			public void onInit(int status) {
				if (status != TextToSpeech.SUCCESS) {
					stopSelf();
					return;
				}
				tts.setLanguage(Locale.getDefault());
				tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
					@Override
					public void onStart(String id) {
					}

					@Override
					public void onDone(String id) {
						stopSelf();
					}

					// Still abstract in Android 7, though deprecated for the variant with an error code.
					@SuppressWarnings("deprecation")
					@Override
					public void onError(String id) {
						stopSelf();
					}

					@Override
					public void onError(String id, int code) {
						stopSelf();
					}
				});
				tts.speak(text, TextToSpeech.QUEUE_ADD, null, Integer.toString(startId));
			}
		});
		return START_NOT_STICKY;
	}

	@Override
	public void onDestroy() {
		if (tts != null) {
			tts.shutdown();
		}
		super.onDestroy();
	}
}
