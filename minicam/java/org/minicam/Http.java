/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicam;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONException;
import org.json.JSONObject;

/** One HTTPS request at a time to the Tapo cloud, always over the TLS of {@link Tls}. */
final class Http {
	private static final int MAX_BODY = 4 << 20;

	static final class Response {
		final int code;
		final byte[] body;

		Response(int code, byte[] body) {
			this.code = code;
			this.body = body;
		}

		/** The body as JSON; an empty body is an empty object, as some error answers have none. */
		JSONObject json() throws CloudException {
			if (body.length == 0) {
				return new JSONObject();
			}
			try {
				return new JSONObject(new String(body, StandardCharsets.UTF_8));
			} catch (JSONException e) {
				throw new CloudException("HTTP " + code + ": answer is not JSON");
			}
		}

		/** The cloud's own error text, for messages; never the whole body, which may carry account data. */
		String message() {
			try {
				JSONObject j = json();
				String m = j.optString("message", j.optString("msg", ""));
				if (!m.isEmpty()) {
					return m.length() > 200 ? m.substring(0, 200) : m;
				}
			} catch (CloudException e) {
				// no JSON: the status code alone has to do
			}
			return "HTTP " + code;
		}
	}

	private final Tls tls;

	Http(Tls tls) {
		this.tls = tls;
	}

	Response get(String url, Map<String, String> headers, int timeoutMs) throws IOException {
		return send("GET", url, headers, null, timeoutMs);
	}

	Response post(String url, Map<String, String> headers, byte[] body, int timeoutMs) throws IOException {
		return send("POST", url, headers, body, timeoutMs);
	}

	private Response send(String method, String url, Map<String, String> headers, byte[] body, int timeoutMs)
			throws IOException {
		// Host names come from the cloud's own answers (per-device servers); a token must never go out in clear.
		if (!url.startsWith("https://")) {
			throw new IOException("refusing a non-HTTPS URL");
		}
		HttpsURLConnection c = (HttpsURLConnection) new URL(url).openConnection();
		try {
			c.setSSLSocketFactory(tls.factory());
			c.setConnectTimeout(Math.min(timeoutMs, 15000));
			c.setReadTimeout(timeoutMs);
			c.setRequestMethod(method);
			c.setUseCaches(false);
			for (Map.Entry<String, String> h : headers.entrySet()) {
				c.setRequestProperty(h.getKey(), h.getValue());
			}
			if (body != null) {
				c.setDoOutput(true);
				c.setFixedLengthStreamingMode(body.length);
				try (OutputStream out = c.getOutputStream()) {
					out.write(body);
				}
			}
			int code = c.getResponseCode();
			InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
			return new Response(code, in == null ? new byte[0] : readAll(in));
		} finally {
			c.disconnect();
		}
	}

	private static byte[] readAll(InputStream in) throws IOException {
		try (InputStream i = in) {
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			byte[] buf = new byte[16384];
			for (int n; (n = i.read(buf)) > 0;) {
				out.write(buf, 0, n);
				if (out.size() > MAX_BODY) {
					throw new IOException("answer too large");
				}
			}
			return out.toByteArray();
		}
	}
}
