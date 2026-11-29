/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicam;

import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The camera's microphone: its volume and its noise cancelling (audio_config/microphone), both set with
 * setMicrophoneVolume (seen on a TC70 and a C212). In a quiet room the noise cancelling filters everything to
 * silence.
 */
final class Microphone {
	static final int[] VOLUMES = {100, 80, 60, 40};
	private static final int TIMEOUT_MS = 10000;

	/** What the camera reports; volume -1 when it reports none. */
	final int volume;
	final boolean noiseCancelling;

	Microphone(int volume, boolean noiseCancelling) {
		this.volume = volume;
		this.noiseCancelling = noiseCancelling;
	}

	static Microphone read(Cloud cloud, String deviceId) throws IOException {
		try {
			return parse(cloud.request(deviceId, "getAudioConfig", new JSONObject().put("audio_config",
					new JSONObject().put("name", new JSONArray().put("microphone"))), TIMEOUT_MS));
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	static Microphone parse(JSONObject result) {
		JSONObject audio = result.optJSONObject("audio_config");
		JSONObject mic = audio == null ? null : audio.optJSONObject("microphone");
		if (mic == null) {
			return null;
		}
		int volume;
		try {
			volume = Integer.parseInt(mic.optString("volume", "-1"));
		} catch (NumberFormatException e) {
			volume = -1;
		}
		return new Microphone(volume, "on".equals(mic.optString("noise_cancelling")));
	}

	/** Both values in one request, as the camera took them live. */
	static void write(Cloud cloud, String deviceId, Microphone m) throws IOException {
		try {
			cloud.request(deviceId, "setMicrophoneVolume", new JSONObject().put("audio_config", new JSONObject().put(
					"microphone", new JSONObject().put("volume", String.valueOf(m.volume))
							.put("noise_cancelling", m.noiseCancelling ? "on" : "off"))), TIMEOUT_MS);
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}
}
