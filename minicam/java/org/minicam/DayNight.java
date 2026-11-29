/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicam;

import java.io.IOException;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The camera's day/night mode (image/common inf_type): automatic, always day (color, infrared off) or always night
 * (infrared, black and white).
 */
final class DayNight {
	static final String AUTO = "auto";
	static final String DAY = "off";
	static final String NIGHT = "on";
	private static final int TIMEOUT_MS = 10000;

	private DayNight() {
	}

	/** The current mode, or "" when the camera does not report one. */
	static String read(Cloud cloud, String deviceId) throws IOException {
		try {
			JSONObject r = cloud.request(deviceId, "getDayNightModeConfig",
					new JSONObject().put("image", new JSONObject().put("name", "common")), TIMEOUT_MS);
			return parse(r);
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	static String parse(JSONObject result) {
		JSONObject image = result.optJSONObject("image");
		JSONObject common = image == null ? null : image.optJSONObject("common");
		return common == null ? "" : common.optString("inf_type", "");
	}

	static void write(Cloud cloud, String deviceId, String mode) throws IOException {
		try {
			cloud.request(deviceId, "setDayNightModeConfig", new JSONObject().put("image", new JSONObject()
					.put("common", new JSONObject().put("inf_type", mode))), TIMEOUT_MS);
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}
}
