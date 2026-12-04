/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minidial;

import android.media.AudioManager;
import android.media.ToneGenerator;

/** Touch tones through the loudspeaker, for another phone's microphone: that phone's line carries them on. */
final class Tones {
	/** Longer than the 40 ms the standard (ITU-T Q.24) asks for: the tones also pass a microphone and a codec. */
	private static final int TONE_MS = 150, GAP_MS = 100;

	private Tones() {
	}

	/** Plays the keys (0-9, *, #) one after the other, blocking; call it off the main thread. */
	static void play(String keys) throws InterruptedException {
		ToneGenerator g = new ToneGenerator(AudioManager.STREAM_MUSIC, ToneGenerator.MAX_VOLUME);
		try {
			for (int i = 0; i < keys.length(); i++) {
				g.startTone(tone(keys.charAt(i)), TONE_MS);
				Thread.sleep(TONE_MS + GAP_MS);
			}
		} finally {
			g.release();
		}
	}

	private static int tone(char key) {
		if (key >= '0' && key <= '9') {
			return ToneGenerator.TONE_DTMF_0 + (key - '0');
		}
		switch (key) {
		case '*':
			return ToneGenerator.TONE_DTMF_S;
		case '#':
			return ToneGenerator.TONE_DTMF_P;
		default:
			throw new IllegalArgumentException("no touch tone for " + key);
		}
	}
}
