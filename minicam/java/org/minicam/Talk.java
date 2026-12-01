/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicam;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.util.Log;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SSLSocket;

/**
 * Talk: this device's microphone to a camera's speaker (TAPO-API.md, "Talk"). A talk-scoped relay connection of its
 * own (type dtspk), opened while the button is held, then the microphone up as G.711 A-law at 8 kHz wrapped in
 * MPEG-TS, the sound format the camera's own microphone uses the other way.
 */
final class Talk {
	private static final String TAG = "minicam";
	private static final int RATE = 8000;
	// 320 A-law bytes = 320 samples = 40 ms at 8 kHz, the chunk the camera expects.
	private static final int FRAME_SAMPLES = 320;
	// About a second of microphone buffered between capture and send; beyond this the oldest frame is dropped.
	private static final int QUEUE_FRAMES = 25;
	private static final int CONNECT_MS = 10000;
	// The keep-alive the camera expects on the talk control channel, and how often to send it.
	private static final String HEARTBEAT = "{\"type\":\"notification\",\"params\":{\"event_type\":\"heartbeat\"}}";
	private static final long HEARTBEAT_NS = 2_000_000_000L;

	private final Cloud cloud;
	private final Tls tls;
	private final String deviceId;
	private volatile boolean running;
	private Thread thread;
	// The phone's own noise suppression and automatic gain on the capture, as the camera's app runs them; no echo
	// canceller, which would mute the microphone here since nothing plays back on the phone to cancel against.
	private NoiseSuppressor ns;
	private AutomaticGainControl agc;

	Talk(Cloud cloud, Tls tls, String deviceId) {
		this.cloud = cloud;
		this.tls = tls;
		this.deviceId = deviceId;
	}

	boolean active() {
		return running;
	}

	/** Opens the talk connection and streams the microphone until {@link #stop()}; returns at once. */
	void start() {
		if (running) {
			return;
		}
		running = true;
		thread = new Thread(this::run, "minicam-talk");
		thread.start();
	}

	void stop() {
		running = false;
		Thread t = thread;
		thread = null;
		if (t != null) {
			t.interrupt();
		}
	}

	private void run() {
		SSLSocket socket = null;
		AudioRecord record = null;
		Thread capture = null;
		try {
			socket = connect();
			RelayStream stream = new RelayStream(new BufferedInputStream(socket.getInputStream(), 1 << 14));
			String session = handshake(stream);
			readReplies(stream);
			OutputStream out = socket.getOutputStream();
			TsMuxer mux = new TsMuxer();
			record = microphone();
			record.startRecording();
			// The microphone runs on its own thread into a short buffer; this thread drains it and sends. A slow
			// network write then never stalls the microphone, so no sound is lost and the voice stays unbroken.
			BlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(QUEUE_FRAMES);
			AudioRecord mic = record;
			capture = new Thread(() -> captureLoop(mic, queue), "minicam-talk-capture");
			capture.start();
			long nextBeat = System.nanoTime();
			while (running && !Thread.interrupted()) {
				// A heartbeat on the control channel every couple of seconds, as the camera's app sends: without it the
				// camera drops the talk connection after a few seconds and the voice breaks while it is rebuilt.
				if (System.nanoTime() >= nextBeat) {
					out.write(RelayStream.message(HEARTBEAT));
					nextBeat = System.nanoTime() + HEARTBEAT_NS;
				}
				byte[] alaw = queue.poll(200, TimeUnit.MILLISECONDS);
				if (alaw == null) {
					out.flush();
					continue;
				}
				// Each part is a self-contained transport stream (its own tables, then the frame), the way the
				// camera's own app sends talk; every part carries the session the camera named.
				out.write(RelayStream.audioPart(mux.unit(alaw), session));
				out.flush();
			}
		} catch (IOException e) {
			Log.i(TAG, "talk ended: " + e.getMessage());
		} catch (InterruptedException e) {
			// stop(): the button was let go.
		} catch (RuntimeException e) {
			Log.w(TAG, "talk failed: " + e);
		} finally {
			running = false;
			if (capture != null) {
				capture.interrupt();
			}
			if (record != null) {
				try {
					// Stopping first lets the capture thread's blocking read return, so it ends before the mic is freed.
					record.stop();
				} catch (IllegalStateException ignored) {
					// Never started.
				}
				if (capture != null) {
					try {
						capture.join(500);
					} catch (InterruptedException ignored) {
						Thread.currentThread().interrupt();
					}
				}
				record.release();
			}
			releaseEffects();
			if (socket != null) {
				try {
					socket.close();
				} catch (IOException ignored) {
					// Closing anyway.
				}
			}
		}
	}

	/** Reads the microphone (noise-suppressed and gained by the phone) and queues each frame as A-law for the sender. */
	private void captureLoop(AudioRecord record, BlockingQueue<byte[]> queue) {
		short[] pcm = new short[FRAME_SAMPLES];
		while (running && !Thread.currentThread().isInterrupted()) {
			int have = 0;
			while (have < FRAME_SAMPLES) {
				int n = record.read(pcm, have, FRAME_SAMPLES - have);
				if (n <= 0) {
					// The microphone was stopped as talk ends, or it failed: either way, no more frames.
					return;
				}
				have += n;
			}
			byte[] alaw = new byte[FRAME_SAMPLES];
			for (int i = 0; i < FRAME_SAMPLES; i++) {
				alaw[i] = (byte) G711.encodeAlaw(pcm[i]);
			}
			if (!queue.offer(alaw)) {
				// The network is behind; drop the oldest frame so the delay stays short rather than letting it grow.
				queue.poll();
				queue.offer(alaw);
			}
		}
	}

	private AudioRecord microphone() throws IOException {
		int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
		int size = Math.max(min, FRAME_SAMPLES * 2 * 8);
		AudioRecord record;
		try {
			// The voice-communication source, as the camera's app uses: it carries the phone's own voice tuning, and
			// the noise suppressor and automatic gain below ride on it to keep the speech smooth and even.
			record = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE,
					AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size);
		} catch (IllegalArgumentException e) {
			throw new IOException("microphone: " + e.getMessage());
		}
		if (record.getState() != AudioRecord.STATE_INITIALIZED) {
			record.release();
			throw new IOException("no microphone (permission?)");
		}
		int session = record.getAudioSessionId();
		if (NoiseSuppressor.isAvailable()) {
			ns = NoiseSuppressor.create(session);
			if (ns != null) {
				ns.setEnabled(true);
			}
		}
		if (AutomaticGainControl.isAvailable()) {
			agc = AutomaticGainControl.create(session);
			if (agc != null) {
				agc.setEnabled(true);
			}
		}
		return record;
	}

	private void releaseEffects() {
		if (ns != null) {
			ns.release();
			ns = null;
		}
		if (agc != null) {
			agc.release();
			agc = null;
		}
	}

	/**
	 * Opens the talk connection on the relay (TAPO-API.md, "Talk"). The cloud returns a relayUrl already scoped to the
	 * speaker channel (type dtspk); the connection posts to it as it comes, with the relay's CDN host as Host and its
	 * business host as the origin, then streams the microphone as the multipart body.
	 */
	private SSLSocket connect() throws IOException {
		Cloud.RelayParams relay = cloud.requestTalkRelay(deviceId);
		URI target;
		try {
			target = new URI(relay.url);
		} catch (URISyntaxException e) {
			throw new IOException("relay: bad URL");
		}
		if (!"https".equals(target.getScheme()) || target.getHost() == null) {
			throw new IOException("relay: not an HTTPS URL");
		}
		String relayHost = target.getHost();
		String cdnHost = hostOf(relay.cdnUrl, relayHost);
		String businessHost = hostOf(relay.businessUrl, relayHost);
		String path = (target.getRawPath() == null || target.getRawPath().isEmpty() ? "/" : target.getRawPath())
				+ "?" + (target.getRawQuery() == null ? "" : target.getRawQuery()) + "&retryTime=0";
		Map<String, String> head = new LinkedHashMap<>();
		head.put("User-Agent", "Client=" + LoginSignature.CLIENT + " Android " + LoginSignature.CLIENT_VERSION
				+ "/1.3");
		head.put("Keep-Relay", "3600");
		head.put("Accept", "*/*");
		head.put("Content-Type", "multipart/mixed;boundary=" + RelayStream.OUR_BOUNDARY);
		head.put("Host", cdnHost);
		// The body never ends: the length the app sends for an open-ended upload.
		head.put("Content-Length", "21474836470");
		head.put("X-CDN-Origin", businessHost);
		head.put("X-token", relay.token);
		head.put("X-Client-Model", "minicam");
		head.put("X-Client-UUID", cloud.terminalUuid());
		head.put("X-Redirect-Times", "0");
		head.put("X-Pull-Mode", "2");
		head.put("Cookie", "null");
		if (path.indexOf('\r') >= 0 || path.indexOf('\n') >= 0) {
			throw new IOException("relay: line break in the path");
		}
		StringBuilder request = new StringBuilder("POST ").append(path).append(" HTTP/1.1\r\n");
		for (Map.Entry<String, String> h : head.entrySet()) {
			if (h.getValue().indexOf('\r') >= 0 || h.getValue().indexOf('\n') >= 0) {
				throw new IOException("relay: line break in " + h.getKey());
			}
			request.append(h.getKey()).append(": ").append(h.getValue()).append("\r\n");
		}
		request.append("\r\n");
		SSLSocket socket = tls.connect(relay.ip.isEmpty() ? cdnHost : relay.ip, cdnHost, 443, CONNECT_MS);
		OutputStream out = socket.getOutputStream();
		out.write(request.toString().getBytes(StandardCharsets.UTF_8));
		// Open talk: a get request naming the push-to-talk mode and this player. The camera answers with the session
		// id that every audio part must then carry. No device id: that field is only for a hub's sub-camera.
		out.write(RelayStream.message("{\"type\":\"request\",\"seq\":1,\"params\":{\"method\":\"get\",\"talk\":{"
				+ "\"audio_config\":{\"encode_type\":\"G711alaw\",\"sample_rate\":\"8\"},"
				+ "\"mode\":\"half_duplex\",\"playerId\":\"" + cloud.terminalUuid() + "\"}}}"));
		out.flush();
		return socket;
	}

	/** The host of a relay URL, or {@code fallback} when it is empty or unparseable. */
	private static String hostOf(String url, String fallback) {
		if (url == null || url.isEmpty()) {
			return fallback;
		}
		try {
			String host = new URI(url).getHost();
			return host == null ? fallback : host;
		} catch (URISyntaxException e) {
			return fallback;
		}
	}

	/** Logs whatever the camera sends back on the talk channel, so a refusal shows the reason it closed. */
	private void readReplies(RelayStream stream) {
		Thread reader = new Thread(() -> {
			try {
				for (RelayStream.Part part; running && (part = stream.next()) != null;) {
					if (part.isMessage()) {
						Log.i(TAG, "talk reply: " + new String(part.data, StandardCharsets.UTF_8));
					} else {
						Log.i(TAG, "talk reply part: " + part.type + " " + part.data.length + " bytes");
					}
				}
			} catch (IOException e) {
				Log.i(TAG, "talk reader ended: " + e.getMessage());
			}
		}, "minicam-talk-read");
		reader.setDaemon(true);
		reader.start();
	}

	/** Reads the relay's HTTP answer and the camera's talk answer, and returns the session id it names. */
	private String handshake(RelayStream stream) throws IOException {
		Map<String, String> headers = new HashMap<>();
		int status = stream.response(headers);
		Log.i(TAG, "talk response: HTTP " + status);
		if (status != 200) {
			throw new IOException("talk refused: HTTP " + status);
		}
		for (int i = 0; i < 8; i++) {
			RelayStream.Part part = stream.next();
			if (part == null) {
				break;
			}
			if (!part.isMessage()) {
				continue;
			}
			String text = new String(part.data, StandardCharsets.UTF_8);
			Log.i(TAG, "talk part: " + text);
			String session = sessionIn(text);
			if (session != null && !session.isEmpty()) {
				return session;
			}
			if (part.refusal() != 0) {
				throw new IOException("talk refused: error " + part.refusal());
			}
		}
		throw new IOException("talk: no session id");
	}

	/** The session id the camera names as session_id, wherever it sits in the answer. */
	private static String sessionIn(String json) {
		Matcher m = Pattern.compile("\"session_id\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
		return m.find() ? m.group(1) : null;
	}

	/**
	 * Packs A-law frames into an MPEG-TS the camera plays: one program (PMT on PID 0x42), one audio stream (private
	 * type 0x90, PID 0x44), each frame a PES packet split into 188-byte transport packets.
	 */
	private static final class TsMuxer {
		// The PIDs the camera's own app uses for talk (PMT 0x42, audio 0x44): a lean receiver may look for the audio
		// on that exact PID rather than following the program map.
		private static final int PMT_PID = 0x42;
		private static final int AUDIO_PID = 0x44;
		private static final int STREAM_TYPE = 0x90;
		private int patCc, pmtCc, audioCc;
		private long samples;

		/**
		 * One self-contained transport stream for a single frame: the tables, then the frame. The camera's app sends
		 * talk this way, each part starting its own tables, so the continuity counters restart while the clock
		 * (the PTS) runs on.
		 */
		byte[] unit(byte[] alaw) {
			patCc = 0;
			pmtCc = 0;
			audioCc = 0;
			byte[] psi = psi();
			byte[] pes = frame(alaw);
			byte[] unit = new byte[psi.length + pes.length];
			System.arraycopy(psi, 0, unit, 0, psi.length);
			System.arraycopy(pes, 0, unit, psi.length, pes.length);
			return unit;
		}

		byte[] psi() {
			ByteArrayOutputStream out = new ByteArrayOutputStream(376);
			byte[] pat = psiPacket(0x0000, patCc++ & 0xf, section(pat()));
			byte[] pmt = psiPacket(PMT_PID, pmtCc++ & 0xf, section(pmt()));
			out.write(pat, 0, pat.length);
			out.write(pmt, 0, pmt.length);
			return out.toByteArray();
		}

		/** A table packet the plain way the camera's app writes it: the header, the section, then 0xFF to the end. */
		private static byte[] psiPacket(int pid, int cc, byte[] section) {
			byte[] p = new byte[188];
			java.util.Arrays.fill(p, (byte) 0xFF);
			p[0] = 0x47;
			p[1] = (byte) (0x40 | ((pid >> 8) & 0x1f));
			p[2] = (byte) (pid & 0xff);
			p[3] = (byte) (0x10 | cc);
			System.arraycopy(section, 0, p, 4, section.length);
			return p;
		}

		byte[] frame(byte[] alaw) {
			long pts = samples * 90000 / RATE;
			samples += alaw.length;
			byte[] pes = pes(alaw, pts);
			ByteArrayOutputStream out = new ByteArrayOutputStream(((pes.length + 183) / 184) * 188);
			int off = 0;
			boolean start = true;
			while (off < pes.length) {
				int take = Math.min(184, pes.length - off);
				byte[] p = tsPacketPayload(AUDIO_PID, start, audioCc++ & 0xf, pes, off, take);
				out.write(p, 0, p.length);
				off += take;
				start = false;
			}
			return out.toByteArray();
		}

		private static byte[] pes(byte[] alaw, long pts) {
			ByteArrayOutputStream pes = new ByteArrayOutputStream(14 + alaw.length);
			pes.write(0x00);
			pes.write(0x00);
			pes.write(0x01);
			pes.write(0xC0);
			int len = 3 + 5 + alaw.length;
			pes.write((len >> 8) & 0xff);
			pes.write(len & 0xff);
			pes.write(0x80);
			pes.write(0x80);
			pes.write(5);
			pes.write(0x21 | (int) ((pts >> 29) & 0x0e));
			pes.write((int) ((pts >> 22) & 0xff));
			pes.write(0x01 | (int) ((pts >> 14) & 0xfe));
			pes.write((int) ((pts >> 7) & 0xff));
			pes.write(0x01 | (int) ((pts << 1) & 0xfe));
			pes.write(alaw, 0, alaw.length);
			return pes.toByteArray();
		}

		private byte[] pat() {
			byte[] b = new byte[12];
			b[0] = 0x00;
			b[1] = (byte) 0xB0;
			// section_length counts through the CRC-32 the section carries: the nine bytes here plus those four.
			b[2] = 0x0D;
			b[3] = 0x00;
			b[4] = 0x01;
			b[5] = (byte) 0xC1;
			b[6] = 0x00;
			b[7] = 0x00;
			b[8] = 0x00;
			b[9] = 0x01;
			b[10] = (byte) (0xE0 | ((PMT_PID >> 8) & 0x1f));
			b[11] = (byte) (PMT_PID & 0xff);
			return b;
		}

		private byte[] pmt() {
			byte[] b = new byte[17];
			b[0] = 0x02;
			b[1] = (byte) 0xB0;
			// section_length counts through the CRC-32: fourteen bytes here plus those four.
			b[2] = 0x12;
			b[3] = 0x00;
			b[4] = 0x01;
			b[5] = (byte) 0xC1;
			b[6] = 0x00;
			b[7] = 0x00;
			// PCR_PID points away from the audio PID (as the camera's app does): there is no clock in this stream, so
			// a decoder that saw the audio PID here would wait forever for a program clock that never comes.
			b[8] = (byte) (0xE0 | ((0x100 >> 8) & 0x1f));
			b[9] = (byte) (0x100 & 0xff);
			b[10] = (byte) 0xF0;
			b[11] = 0x00;
			b[12] = (byte) STREAM_TYPE;
			b[13] = (byte) (0xE0 | ((AUDIO_PID >> 8) & 0x1f));
			b[14] = (byte) (AUDIO_PID & 0xff);
			b[15] = (byte) 0xF0;
			b[16] = 0x00;
			return b;
		}

		/** A PSI section: a pointer byte, the table, and the MPEG CRC-32 over it. */
		private static byte[] section(byte[] table) {
			long crc = crc32(table);
			byte[] s = new byte[1 + table.length + 4];
			System.arraycopy(table, 0, s, 1, table.length);
			int o = 1 + table.length;
			s[o] = (byte) (crc >> 24);
			s[o + 1] = (byte) (crc >> 16);
			s[o + 2] = (byte) (crc >> 8);
			s[o + 3] = (byte) crc;
			return s;
		}

		private static byte[] tsPacketPayload(int pid, boolean start, int cc, byte[] payload, int off, int len) {
			byte[] p = new byte[188];
			p[0] = 0x47;
			p[1] = (byte) (((start ? 1 : 0) << 6) | ((pid >> 8) & 0x1f));
			p[2] = (byte) (pid & 0xff);
			if (len < 184) {
				p[3] = (byte) (0x30 | cc);
				int stuffing = 184 - len - 1;
				p[4] = (byte) stuffing;
				if (stuffing > 0) {
					p[5] = 0x00;
					for (int i = 6; i < 5 + stuffing; i++) {
						p[i] = (byte) 0xFF;
					}
				}
				System.arraycopy(payload, off, p, 4 + 1 + stuffing, len);
			} else {
				p[3] = (byte) (0x10 | cc);
				System.arraycopy(payload, off, p, 4, 184);
			}
			return p;
		}

		private static long crc32(byte[] d) {
			long crc = 0xFFFFFFFFL;
			for (byte value : d) {
				crc ^= (long) (value & 0xff) << 24;
				for (int b = 0; b < 8; b++) {
					crc = (crc & 0x80000000L) != 0 ? ((crc << 1) ^ 0x04C11DB7L) & 0xFFFFFFFFL : (crc << 1) & 0xFFFFFFFFL;
				}
			}
			return crc & 0xFFFFFFFFL;
		}
	}
}
