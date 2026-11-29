/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicam;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.miniapps.ui.Ui;

/**
 * The camera's main stream: which resolutions, codecs and frame rates the camera offers (getVideoCapability), which
 * ones it records and sends (getVideoQualities), and switching them (setResolution, setVideoEncodeType,
 * setFrameRate).
 */
final class VideoQuality {
	static final String AUTO = "auto";
	private static final int TIMEOUT_MS = 10000;

	private VideoQuality() {
	}

	/** What the camera offers for its main stream. */
	static final class Offer {
		/** "W*H" (or "auto"). */
		final List<String> resolutions = new ArrayList<>();
		/** "H264", "H265". */
		final List<String> codecs = new ArrayList<>();
		/** Whether the camera lets the codec be switched (codec_switch_support). */
		boolean codecSwitch;
		/** Frame rates as the camera writes them: 65536 plus frames per second. */
		final List<String> frameRates = new ArrayList<>();
		/** Whether the camera lets the frame rate be changed (change_fps_support). */
		boolean frameRateChange;
	}

	/** What the main stream is now; "" for what the camera does not report. */
	static final class Stream {
		final String resolution;
		final String codec;
		final String frameRate;

		Stream(String resolution, String codec, String frameRate) {
			this.resolution = resolution;
			this.codec = codec;
			this.frameRate = frameRate;
		}
	}

	static Offer offer(Cloud cloud, String deviceId) throws IOException {
		try {
			return parseOffer(cloud.request(deviceId, "getVideoCapability", new JSONObject().put("video_capability",
					new JSONObject().put("name", new JSONArray().put("main"))), TIMEOUT_MS));
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	static Offer parseOffer(JSONObject result) {
		Offer o = new Offer();
		JSONObject cap = result.optJSONObject("video_capability");
		JSONObject main = cap == null ? null : cap.optJSONObject("main");
		if (main == null) {
			return o;
		}
		strings(main.optJSONArray("resolutions"), o.resolutions);
		strings(main.optJSONArray("encode_types"), o.codecs);
		o.codecSwitch = "1".equals(main.optString("codec_switch_support"));
		strings(main.optJSONArray("frame_rates"), o.frameRates);
		o.frameRateChange = "1".equals(main.optString("change_fps_support"));
		return o;
	}

	private static void strings(JSONArray a, List<String> into) {
		for (int i = 0; a != null && i < a.length(); i++) {
			if (!a.optString(i).isEmpty()) {
				into.add(a.optString(i));
			}
		}
	}

	static Stream stream(Cloud cloud, String deviceId) throws IOException {
		try {
			return parseStream(cloud.request(deviceId, "getVideoQualities", new JSONObject().put("video",
					new JSONObject().put("name", new JSONArray().put("main"))), TIMEOUT_MS));
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	static Stream parseStream(JSONObject result) {
		JSONObject video = result.optJSONObject("video");
		JSONObject main = video == null ? null : video.optJSONObject("main");
		return main == null ? new Stream("", "", "") : new Stream(main.optString("resolution", ""),
				main.optString("encode_type", ""), main.optString("frame_rate", ""));
	}

	/** Sets the main stream's frame rate (setFrameRate), in the camera's own form. */
	static void setFrameRate(Cloud cloud, String deviceId, String frameRate) throws IOException {
		try {
			cloud.request(deviceId, "setFrameRate", new JSONObject().put("video", new JSONObject().put(
					"set_frame_rate", new JSONObject().put("secname", "main").put("frame_rate", frameRate))),
					TIMEOUT_MS);
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	/** "65551" as "15 Bilder/s": the camera writes 65536 plus the frames per second. */
	static String frameRateLabel(String frameRate) {
		try {
			return (Integer.parseInt(frameRate) - 65536) + Ui.word(" Bilder/s", " fps");
		} catch (NumberFormatException e) {
			return frameRate;
		}
	}

	/**
	 * Switches the main stream's codec (setVideoEncodeType with the trigger
	 * "auto"). It is the camera's setting: recordings and every other viewer get it too.
	 */
	static void setCodec(Cloud cloud, String deviceId, String codec) throws IOException {
		try {
			cloud.request(deviceId, "setVideoEncodeType", new JSONObject().put("video", new JSONObject().put("main",
					new JSONObject().put("encode_type", codec).put("codec_switch_trigger", "auto"))), TIMEOUT_MS);
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	/**
	 * Whether this device decodes {@code mime} at {@code resolution} ("W*H") in hardware. A software decoder does not
	 * count: H.265 in software would overload a TV box and is no gain over H.264 in hardware.
	 */
	static boolean hardwareDecoder(String mime, String resolution) {
		int star = resolution.indexOf('*');
		int w, h;
		try {
			w = Integer.parseInt(resolution.substring(0, star));
			h = Integer.parseInt(resolution.substring(star + 1));
		} catch (RuntimeException e) {
			return false;
		}
		for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
			if (!info.isEncoder() && !software(info)) {
				for (String type : info.getSupportedTypes()) {
					if (type.equalsIgnoreCase(mime)
							&& info.getCapabilitiesForType(type).getVideoCapabilities().isSizeSupported(w, h)) {
						return true;
					}
				}
			}
		}
		return false;
	}

	/** Android's own codecs are software; isHardwareAccelerated() only exists from Android 10. */
	private static boolean software(MediaCodecInfo info) {
		if (Build.VERSION.SDK_INT >= 29) {
			return !info.isHardwareAccelerated();
		}
		String n = info.getName().toLowerCase(Locale.ROOT);
		return n.startsWith("omx.google.") || n.startsWith("c2.android.") || !n.startsWith("omx.")
				&& !n.startsWith("c2.");
	}

	static void set(Cloud cloud, String deviceId, String resolution) throws IOException {
		try {
			cloud.request(deviceId, "setResolution", new JSONObject().put("video", new JSONObject().put(
					"set_resolution", new JSONObject().put("secname", "main").put("resolution", resolution))),
					TIMEOUT_MS);
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	/** "1920*1080" as "1920 x 1080 (1080p)", "auto" as "Automatisch". */
	static String label(String resolution) {
		if (AUTO.equals(resolution)) {
			return Ui.word("Automatisch", "Automatic");
		}
		int star = resolution.indexOf('*');
		if (star < 0) {
			return resolution;
		}
		String h = resolution.substring(star + 1);
		String text = resolution.substring(0, star) + " x " + h;
		switch (resolution) {
		case "2560*1440":
			return text + " (2K QHD)";
		case "2304*1296":
			return text + " (3 MP)";
		case "1920*1080":
		case "1280*720":
		case "640*360":
			return text + " (" + h + "p)";
		default:
			return text;
		}
	}
}
