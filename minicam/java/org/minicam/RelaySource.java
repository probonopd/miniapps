/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicam;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSpec;
import java.io.BufferedInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import javax.net.ssl.SSLSocket;
import org.miniapps.ui.Ui;

/**
 * A camera's live view as an endless MPEG-TS stream for the player (TAPO-API.md, "The live view"): one relay session
 * per open(), the video parts handed on as they come, the camera's messages checked for a refusal.
 */
final class RelaySource extends BaseDataSource {
	// Silence for this long means the camera is gone; the player then reports an error and the tile reconnects.
	private static final int IDLE_MS = 12000;

	private final Cloud cloud;
	private final Tls tls;
	private final String deviceId;
	private final String profile;
	private final AtomicLong received;
	private SSLSocket socket;
	private RelayStream stream;
	private byte[] video = new byte[0];
	private int at;
	private Uri uri;
	private boolean started;

	/**
	 * {@code profile} is "HD" (the main stream) or "VGA" (the sub stream); {@code received} counts every byte from the
	 * relay, for the bandwidth on the screen.
	 */
	RelaySource(Cloud cloud, Tls tls, String deviceId, String profile, AtomicLong received) {
		super(true);
		this.cloud = cloud;
		this.tls = tls;
		this.deviceId = deviceId;
		this.profile = profile;
		this.received = received;
	}

	@Override
	public long open(DataSpec spec) throws IOException {
		// The player only ever sees this harmless URI: the relay URL and token stay out of its logs and errors.
		uri = spec.uri;
		transferInitializing(spec);
		String track = "preview-" + deviceId;
		Cloud.RelayParams relay = cloud.requestRelay(deviceId, track, profile);
		URI target;
		try {
			target = new URI(relay.url);
		} catch (URISyntaxException e) {
			throw new IOException("relay: bad URL");
		}
		if (!"https".equals(target.getScheme()) || target.getHost() == null) {
			throw new IOException("relay: not an HTTPS URL");
		}
		String host = target.getHost();
		String path = (target.getRawPath() == null || target.getRawPath().isEmpty() ? "/" : target.getRawPath())
				+ "?" + (target.getRawQuery() == null ? "" : target.getRawQuery()) + "&retryTime=0";

		Map<String, String> head = new LinkedHashMap<>();
		head.put("Host", host);
		head.put("User-Agent", "Client=" + LoginSignature.CLIENT + " Android " + LoginSignature.CLIENT_VERSION
				+ "/1.3");
		head.put("Accept", "*/*");
		head.put("Keep-Relay", "3600");
		head.put("Content-Type", "multipart/mixed;boundary=" + RelayStream.OUR_BOUNDARY);
		// The request body never ends: the largest length there is.
		head.put("Content-Length", String.valueOf(Long.MAX_VALUE));
		head.put("X-token", relay.token);
		head.put("X-Client-Model", "minicam");
		head.put("X-Client-UUID", cloud.terminalUuid());
		head.put("X-Track-Id", track);
		head.put("X-Redirect-Times", "0");
		head.put("X-Pull-Mode", "2");
		head.put("X-Compete", "1");
		head.put("X-Version", "2.0");
		head.put("X-Arrive-Latency", "200");
		if (path.indexOf('\r') >= 0 || path.indexOf('\n') >= 0) {
			throw new IOException("relay: line break in the path");
		}
		StringBuilder request = new StringBuilder("POST ").append(path).append(" HTTP/1.1\r\n");
		for (Map.Entry<String, String> h : head.entrySet()) {
			// Values come from the cloud: a line break in one would smuggle in headers of its own.
			if (h.getValue().indexOf('\r') >= 0 || h.getValue().indexOf('\n') >= 0) {
				throw new IOException("relay: line break in " + h.getKey());
			}
			request.append(h.getKey()).append(": ").append(h.getValue()).append("\r\n");
		}
		request.append("\r\n");

		socket = tls.connect(relay.ip.isEmpty() ? host : relay.ip, host, 443, IDLE_MS);
		try {
			socket.getOutputStream().write(request.toString().getBytes(StandardCharsets.UTF_8));
			socket.getOutputStream().write(RelayStream.message("{\"type\":\"request\",\"seq\":1,\"params\":{"
					+ "\"preview\":{\"audio\":[\"default\"],\"channels\":[0],\"resolutions\":[\"" + profile + "\"]},"
					+ "\"method\":\"get\"}}"));
			socket.getOutputStream().flush();
			stream = new RelayStream(new BufferedInputStream(new Counting(socket.getInputStream()), 1 << 16));
			Map<String, String> answer = new HashMap<>();
			int status = stream.response(answer);
			if (status != 200) {
				throw new IOException("relay: HTTP " + status + " (" + answer.getOrDefault("x-request-type", "") + ")");
			}
		} catch (IOException e) {
			closeSocket();
			throw e;
		}
		started = true;
		transferStarted(spec);
		return C.LENGTH_UNSET;
	}

	@Override
	public int read(byte[] buffer, int offset, int length) throws IOException {
		if (length == 0) {
			return 0;
		}
		while (at >= video.length) {
			RelayStream.Part p = stream.next();
			if (p == null) {
				// The relay ends a session after an hour (Keep-Relay); the tile opens the next one.
				return C.RESULT_END_OF_INPUT;
			}
			if (p.isVideo()) {
				video = p.data;
				at = 0;
			} else if (p.isMessage() && p.refusal() != 0) {
				throw new IOException(Ui.word("Kamera verweigert das Bild", "Camera refuses the picture") + " ("
						+ p.refusal() + ")");
			}
		}
		int n = Math.min(length, video.length - at);
		System.arraycopy(video, at, buffer, offset, n);
		at += n;
		bytesTransferred(n);
		return n;
	}

	@Override
	public Uri getUri() {
		return uri;
	}

	@Override
	public void close() {
		// Closing the socket ends the relay session; one left open would keep holding the camera.
		closeSocket();
		video = new byte[0];
		at = 0;
		if (started) {
			started = false;
			transferEnded();
		}
		uri = null;
	}

	private void closeSocket() {
		if (socket != null) {
			try {
				socket.close();
			} catch (IOException e) {
				// already gone
			}
			socket = null;
			stream = null;
		}
	}

	/** Counts the bytes as they come off the connection: part headers and messages use the line too. */
	private final class Counting extends FilterInputStream {
		Counting(InputStream in) {
			super(in);
		}

		@Override
		public int read() throws IOException {
			int b = super.read();
			if (b >= 0) {
				received.incrementAndGet();
			}
			return b;
		}

		@Override
		public int read(byte[] b, int off, int len) throws IOException {
			int n = super.read(b, off, len);
			if (n > 0) {
				received.addAndGet(n);
			}
			return n;
		}
	}
}
