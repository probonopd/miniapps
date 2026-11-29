/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicam;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Pan and tilt of a camera with a motor (component "ptz"), and its saved positions, through the cloud passthrough.
 * The method that saves one is spelled "addMotorPostion".
 */
final class Ptz {
	static final String COMPONENT = "ptz";
	private static final int TIMEOUT_MS = 10000;
	private static final int MOVE_WAIT_MS = 1500;

	/** A saved position. */
	static final class Preset {
		final String id;
		final String name;

		Preset(String id, String name) {
			this.id = id;
			this.name = name;
		}
	}

	private final Cloud cloud;
	private final String deviceId;

	Ptz(Cloud cloud, String deviceId) {
		this.cloud = cloud;
		this.deviceId = deviceId;
	}

	/**
	 * Turns the camera by a relative step: x pans, y tilts (positive y moves the view up). Steps are roughly
	 * proportional: 10 a nudge, 150 a large sweep.
	 */
	void move(int x, int y) throws IOException {
		try {
			cloud.request(deviceId, "motorMove", new JSONObject().put("motor", new JSONObject().put("move",
					new JSONObject().put("x_coord", String.valueOf(x)).put("y_coord", String.valueOf(y)))), MOVE_WAIT_MS);
		} catch (SocketTimeoutException e) {
			// Seen live (TC70): the cloud answers a move only after more than 10 s, while the camera turns at once.
			// Waiting for that answer would make the pad and the remote sluggish; the request is out, the step
			// counts as sent. Refusals and connection errors still come through as errors.
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	List<Preset> presets() throws IOException {
		JSONObject r;
		try {
			r = cloud.request(deviceId, "getPresetConfig", new JSONObject().put("preset", new JSONObject().put("name",
					new JSONArray().put("preset"))), TIMEOUT_MS);
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
		return parsePresets(r);
	}

	/** The positions in a getPresetConfig answer: parallel lists of ids and names. */
	static List<Preset> parsePresets(JSONObject result) {
		List<Preset> list = new ArrayList<>();
		JSONObject outer = result.optJSONObject("preset");
		JSONObject block = outer == null ? null : outer.optJSONObject("preset");
		JSONArray ids = block == null ? null : block.optJSONArray("id");
		JSONArray names = block == null ? null : block.optJSONArray("name");
		for (int i = 0; ids != null && i < ids.length(); i++) {
			String id = ids.optString(i);
			String name = names == null ? "" : names.optString(i, "");
			list.add(new Preset(id, name.isEmpty() ? "Position " + id : name));
		}
		return list;
	}

	/** Saves where the camera points now under {@code name} (save_ptz "1": the current position). */
	void save(String name) throws IOException {
		try {
			cloud.request(deviceId, "addMotorPostion", new JSONObject().put("preset", new JSONObject().put(
					"set_preset", new JSONObject().put("name", name).put("save_ptz", "1"))), TIMEOUT_MS);
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	void delete(Preset p) throws IOException {
		try {
			cloud.request(deviceId, "deletePreset", new JSONObject().put("preset", new JSONObject().put(
					"remove_preset", new JSONObject().put("id", new JSONArray().put(p.id)))), TIMEOUT_MS);
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	void goTo(Preset p) throws IOException {
		try {
			cloud.request(deviceId, "motorMoveToPreset", new JSONObject().put("preset", new JSONObject().put(
					"goto_preset", new JSONObject().put("id", p.id))), TIMEOUT_MS);
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}
}
