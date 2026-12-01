/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicam;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Reads what the relay sends for one live view (TAPO-API.md, "The live view"): an HTTP response head, then parts
 * without end, each MPEG-TS or a JSON message from the camera, every part introduced by the camera's boundary line,
 * its header lines and an empty line. Also writes the parts minicam sends the other way.
 */
final class RelayStream {
	static final String OUR_BOUNDARY = "--client-stream-boundary--";
	private static final String CAMERA_BOUNDARY = "--device-stream-boundary--";
	// Larger lines or parts than these are no relay stream: a corrupt or hostile peer, not something to buffer.
	private static final int LINE_LIMIT = 1 << 20;
	private static final int PART_LIMIT = 64 << 20;

	/** One part as the camera sent it. */
	static final class Part {
		final String type;
		final byte[] data;

		Part(String type, byte[] data) {
			this.type = type;
			this.data = data;
		}

		boolean isVideo() {
			return type.contains("video/mp2t");
		}

		boolean isMessage() {
			return type.contains("application/json");
		}

		/** The error a JSON answer reports, 0 when it reports none or is no answer. */
		int refusal() {
			try {
				JSONObject m = new JSONObject(new String(data, StandardCharsets.UTF_8));
				JSONObject params = "response".equals(m.optString("type")) ? m.optJSONObject("params") : null;
				return params == null ? 0 : params.optInt("error_code", 0);
			} catch (JSONException e) {
				return 0;
			}
		}
	}

	private final InputStream in;
	private final ByteArrayOutputStream line = new ByteArrayOutputStream(256);

	RelayStream(InputStream in) {
		this.in = in;
	}

	/** One part of ours: a JSON message to the camera. */
	static byte[] message(String json) {
		byte[] body = json.getBytes(StandardCharsets.UTF_8);
		String head = "--" + OUR_BOUNDARY + "\r\n"
				+ "Content-Type: application/json\r\n"
				+ "X-Data-Window-Size: 40\r\n"
				+ "Content-Length: " + body.length + "\r\n"
				+ "\r\n";
		ByteArrayOutputStream out = new ByteArrayOutputStream(head.length() + body.length + 2);
		out.write(head.getBytes(StandardCharsets.US_ASCII), 0, head.length());
		out.write(body, 0, body.length);
		out.write('\r');
		out.write('\n');
		return out.toByteArray();
	}

	/** One part of ours carrying a speaker MPEG-TS chunk for the camera (TAPO-API.md, "Talk"). */
	static byte[] audioPart(byte[] ts, String sessionId) {
		String head = "--" + OUR_BOUNDARY + "\r\n"
				+ "Content-Type: audio/mp2t\r\n"
				+ (sessionId == null || sessionId.isEmpty() ? "" : "X-Session-Id: " + sessionId + "\r\n")
				+ "Content-Length: " + ts.length + "\r\n"
				+ "\r\n";
		ByteArrayOutputStream out = new ByteArrayOutputStream(head.length() + ts.length + 2);
		out.write(head.getBytes(StandardCharsets.US_ASCII), 0, head.length());
		out.write(ts, 0, ts.length);
		out.write('\r');
		out.write('\n');
		return out.toByteArray();
	}

	/** The status code of the response; its header lines are read and dropped into {@code headers}. */
	int response(Map<String, String> headers) throws IOException {
		String status = nextLine();
		if (status == null) {
			throw new IOException("relay: no response");
		}
		String[] words = status.trim().split(" +");
		int code;
		try {
			code = words.length > 1 ? Integer.parseInt(words[1]) : -1;
		} catch (NumberFormatException e) {
			code = -1;
		}
		if (code < 0) {
			throw new IOException("relay: no HTTP status");
		}
		headers.putAll(headerBlock());
		return code;
	}

	/** The next part, or null where the relay ended the stream between parts. */
	Part next() throws IOException {
		for (String l; (l = nextLine()) != null;) {
			if (!l.contains(CAMERA_BOUNDARY)) {
				continue;
			}
			Map<String, String> h = headerBlock();
			int length;
			try {
				length = Integer.parseInt(h.getOrDefault("content-length", "").trim());
			} catch (NumberFormatException e) {
				throw new IOException("relay: part without a length");
			}
			if (length < 0 || length > PART_LIMIT) {
				throw new IOException("relay: part of " + length + " bytes");
			}
			byte[] data = new byte[length];
			int have = 0;
			while (have < length) {
				int n = in.read(data, have, length - have);
				if (n < 0) {
					throw new IOException("relay: stream ended inside a part");
				}
				have += n;
			}
			return new Part(h.getOrDefault("content-type", ""), data);
		}
		return null;
	}

	/** Header lines up to the empty one; names in lower case. */
	private Map<String, String> headerBlock() throws IOException {
		Map<String, String> h = new HashMap<>();
		for (String l; (l = nextLine()) != null && !l.isEmpty();) {
			int colon = l.indexOf(':');
			if (colon > 0) {
				h.put(l.substring(0, colon).trim().toLowerCase(Locale.ROOT), l.substring(colon + 1).trim());
			}
		}
		return h;
	}

	/** The next line without its CR LF, or null at the end of the stream. */
	private String nextLine() throws IOException {
		line.reset();
		int c;
		while ((c = in.read()) >= 0 && c != '\n') {
			if (line.size() >= LINE_LIMIT) {
				throw new IOException("relay: line too long");
			}
			line.write(c);
		}
		if (c < 0 && line.size() == 0) {
			return null;
		}
		String s = new String(line.toByteArray(), StandardCharsets.ISO_8859_1);
		return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
	}
}
