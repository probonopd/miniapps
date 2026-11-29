/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicam;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import org.json.JSONObject;

/** Host tests of the login signature, the relay's multipart format, G.711 and the battery decision. */
public final class MinicamTest {
	private static int failed;

	private static void check(boolean ok, String what) {
		System.out.println((ok ? "ok   " : "FAIL ") + what);
		if (!ok) {
			failed++;
		}
	}

	public static void main(String[] args) throws Exception {
		// Reference values for this path, body and nonce, computed with Python's hashlib and hmac.
		java.util.Map<String, String> sig = LoginSignature.headers("/api/v2/account/login",
				"{\"a\": 1}".getBytes(StandardCharsets.UTF_8), "NONCE123");
		check("Qre08pIXiOoU2sVWbm8G0A==".equals(sig.get("Content-MD5")), "Content-MD5");
		check(sig.get("X-Authorization").startsWith("Timestamp=9999999999, Nonce=NONCE123, AccessKey=")
				&& sig.get("X-Authorization").endsWith(", Signature=97b82a244961e299fd3b6d89015148d600b05f16"),
				"X-Authorization");
		check(LoginSignature.randomId().matches("[0-9A-F]{32}"), "terminal id");

		check(G711.ulaw(0xff) == 0 && G711.ulaw(0x7f) == 0, "mu-law zero");
		check(G711.ulaw(0x00) == -32124 && G711.ulaw(0x80) == 32124, "mu-law extremes");
		check(G711.alaw(0xd5) == 8 && G711.alaw(0x55) == -8, "A-law smallest");
		check(G711.alaw(0xaa) == 32256 && G711.alaw(0x2a) == -32256, "A-law extremes");

		check(Wake.isBattery(Arrays.asList("video", "noHubBatteryCam"), "C200"), "battery by component");
		check(!Wake.isBattery(Arrays.asList("video"), "C425"), "components win over the model list");
		check(Wake.isBattery(Collections.emptyList(), "C425"), "battery by model without components");
		check(!Wake.isBattery(Collections.emptyList(), "TC70"), "mains model without components");

		check(Cloud.nickname(new JSONObject().put("nickname", "S8O8Y2hl").put("deviceName", "C200")).equals("Küche"),
				"nickname decoded");
		check(Cloud.nickname(new JSONObject().put("deviceName", "C200")).equals("C200"), "device name fallback");

		String frame = new String(RelayStream.message("{\"ü\":1}"), StandardCharsets.UTF_8);
		check(frame.equals("----client-stream-boundary--\r\nContent-Type: application/json\r\nX-Data-Window-Size: 40\r\n"
				+ "Content-Length: 8\r\n\r\n{\"ü\":1}\r\n"), "message counts bytes");

		String head = "HTTP/1.1 200 OK\r\nX-Request-Type: preview\r\n\r\n";
		String json = "{\"type\":\"response\",\"seq\":1,\"params\":{\"error_code\":-52405}}";
		String body = "--device-stream-boundary--\r\nContent-Type: video/mp2t\r\nContent-Length: 4\r\n\r\nGTS!\r\n"
				+ "--device-stream-boundary--\r\nContent-Type: application/json\r\nContent-Length: " + json.length()
				+ "\r\n\r\n" + json + "\r\n";
		RelayStream rs = new RelayStream(new ByteArrayInputStream((head + body).getBytes(StandardCharsets.ISO_8859_1)));
		java.util.Map<String, String> answer = new java.util.HashMap<>();
		check(rs.response(answer) == 200, "status");
		check("preview".equals(answer.get("x-request-type")), "headers in lower case");
		RelayStream.Part p = rs.next();
		check(p.isVideo() && new String(p.data, StandardCharsets.US_ASCII).equals("GTS!"), "TS part");
		p = rs.next();
		check(p.isMessage() && p.refusal() == -52405, "refusal code");
		check(new RelayStream.Part("application/json", "{\"type\":\"notification\"}".getBytes(StandardCharsets.UTF_8))
				.refusal() == 0, "notification is no error");
		check(rs.next() == null, "end of stream");
		boolean refused = false;
		try {
			new RelayStream(new ByteArrayInputStream(("--device-stream-boundary--\r\nContent-Length: 999999999\r\n"
					+ "\r\n").getBytes(StandardCharsets.US_ASCII))).next();
		} catch (IOException e) {
			refused = true;
		}
		check(refused, "oversized part refused");

		java.util.List<Ptz.Preset> ps = Ptz.parsePresets(new JSONObject("{\"preset\":{\"preset\":{\"id\":[\"1\",\"2\"],"
				+ "\"name\":[\"Tür\",\"\"]}}}"));
		check(ps.size() == 2 && ps.get(0).id.equals("1") && ps.get(0).name.equals("Tür")
				&& ps.get(1).name.equals("Position 2"), "presets parsed");
		check(Ptz.parsePresets(new JSONObject()).isEmpty(), "no presets");

		check(DayNight.parse(new JSONObject("{\"image\":{\"common\":{\"inf_type\":\"auto\"}}}")).equals("auto"),
				"day/night mode");
		check(DayNight.parse(new JSONObject()).isEmpty(), "no day/night mode");

		VideoQuality.Offer offer = VideoQuality.parseOffer(new JSONObject("{\"video_capability\":{\"main\":"
				+ "{\"resolutions\":[\"2304*1296\",\"1920*1080\"],\"encode_types\":[\"H264\",\"H265\"],"
				+ "\"codec_switch_support\":\"1\",\"frame_rates\":[\"65551\",\"65561\"],\"change_fps_support\":\"1\"}}}"));
		check(offer.resolutions.size() == 2 && offer.resolutions.get(1).equals("1920*1080"), "resolutions offered");
		check(offer.codecs.contains("H265") && offer.codecSwitch, "codecs offered");
		check(offer.frameRates.size() == 2 && offer.frameRateChange, "frame rates offered");
		check(VideoQuality.frameRateLabel("65561").startsWith("25 "), "frame rate label");
		VideoQuality.Stream stream = VideoQuality.parseStream(new JSONObject("{\"video\":{\"main\":"
				+ "{\"resolution\":\"2304*1296\",\"encode_type\":\"H264\"}}}"));
		check(stream.resolution.equals("2304*1296") && stream.codec.equals("H264"), "current stream");
		check(VideoQuality.label("1920*1080").equals("1920 x 1080 (1080p)") && VideoQuality.label("auto")
				.equals("Automatisch"), "resolution labels");

		Microphone mic = Microphone.parse(new JSONObject("{\"audio_config\":{\"microphone\":{\"volume\":\"58\","
				+ "\"noise_cancelling\":\"on\",\"mute\":\"off\"}}}"));
		check(mic != null && mic.volume == 58 && mic.noiseCancelling, "microphone parsed");
		check(Microphone.parse(new JSONObject()) == null, "no microphone");

		check(new CloudException("Thing is offline").offline(), "hard offline");
		check(!new CloudException("timeout").offline(), "not hard offline");

		if (failed > 0) {
			System.out.println(failed + " failed");
			System.exit(1);
		}
	}
}
