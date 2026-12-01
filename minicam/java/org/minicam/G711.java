/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicam;

import android.util.SparseArray;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.TrackOutput;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.extractor.ts.ElementaryStreamReader;
import androidx.media3.extractor.ts.PesReader;
import androidx.media3.extractor.ts.TsPayloadReader;

/**
 * The cameras' sound: G.711 in the MPEG-TS under private stream types (0x90 A-law, 0x91 mu-law) that no player
 * knows. Decoded here to 16-bit PCM, which every Android plays without a codec, so that sound and picture stay in
 * step in one player.
 */
final class G711 {
	static final int STREAM_ALAW = 0x90;
	static final int STREAM_ULAW = 0x91;
	private static final float MAX_GAIN = 12f;
	// The peak level aimed at: about 6 dB below full scale.
	private static final float TARGET_PEAK = 16000f;
	// How far the gain moves towards a higher target per packet (packets come every few tens of ms).
	private static final float GAIN_RISE = 0.02f;

	private G711() {
	}

	static short alaw(int a) {
		a ^= 0x55;
		int t = (a & 0x0f) << 4;
		int seg = (a & 0x70) >> 4;
		if (seg == 0) {
			t += 8;
		} else {
			t = (t + 0x108) << (seg - 1);
		}
		return (short) ((a & 0x80) != 0 ? t : -t);
	}

	static short ulaw(int u) {
		u = ~u & 0xff;
		int t = (((u & 0x0f) << 3) + 0x84) << ((u & 0x70) >> 4);
		return (short) ((u & 0x80) != 0 ? 0x84 - t : t - 0x84);
	}

	/**
	 * One 16-bit PCM sample to a G.711 A-law byte, the inverse of {@link #alaw(int)}: for the sound this device sends
	 * to a camera's speaker (TAPO-API.md, "Talk").
	 */
	static int encodeAlaw(int pcm) {
		int mask;
		pcm >>= 3;
		if (pcm >= 0) {
			mask = 0xD5;
		} else {
			mask = 0x55;
			pcm = -pcm - 1;
		}
		int seg = 0;
		for (int bound = 0x1F; seg < 8 && pcm > bound; seg++, bound = (bound << 1) | 1) {
			// Find the A-law segment the value falls in.
		}
		if (seg >= 8) {
			return (0x7F ^ mask) & 0xff;
		}
		int low = seg < 2 ? (pcm >> 1) & 0x0f : (pcm >> seg) & 0x0f;
		return (((seg << 4) | low) ^ mask) & 0xff;
	}

	/** The TS payload readers of Media3, plus the G.711 streams. */
	static final class Payloads implements TsPayloadReader.Factory {
		// The cameras' H.264 has no access unit delimiters: without this flag Media3 never finds where one picture
		// ends, and the player waits for the first one forever.
		private final DefaultTsPayloadReaderFactory standard = new DefaultTsPayloadReaderFactory(
				DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS);

		@Override
		public SparseArray<TsPayloadReader> createInitialPayloadReaders() {
			return standard.createInitialPayloadReaders();
		}

		@Override
		public TsPayloadReader createPayloadReader(int streamType, TsPayloadReader.EsInfo esInfo) {
			// Sample rates as the cameras send them: A-law 8 kHz, mu-law 16 kHz.
			if (streamType == STREAM_ALAW) {
				return new PesReader(new Reader(true, 8000));
			}
			if (streamType == STREAM_ULAW) {
				return new PesReader(new Reader(false, 16000));
			}
			return standard.createPayloadReader(streamType, esInfo);
		}
	}

	/** One PES packet of G.711 becomes one PCM sample at the packet's time. */
	static final class Reader implements ElementaryStreamReader {
		private final boolean alaw;
		private final int rate;
		private TrackOutput out;
		private long timeUs = C.TIME_UNSET;
		// The packet's PCM until it is complete: a sample goes out with its size and time in one piece.
		private byte[] pcm = new byte[4096];
		private int size;
		private float gain = 1f;

		Reader(boolean alaw, int rate) {
			this.alaw = alaw;
			this.rate = rate;
		}

		/**
		 * Automatic gain: the cameras' microphones are quiet (speech about 25 dB below full scale, seen live on a
		 * C212, even at microphone volume 100), so quiet passages are raised up to MAX_GAIN times (+22 dB). The
		 * gain drops at once when a packet would clip and rises again slowly, so a clap does not distort and the
		 * room noise does not pump. One multiplication per sample.
		 */
		private void level(byte[] b, int n) {
			int peak = 0;
			for (int i = 0; i < n; i += 2) {
				peak = Math.max(peak, Math.abs((short) ((b[i] & 0xff) | (b[i + 1] << 8))));
			}
			float want = Math.min(MAX_GAIN, TARGET_PEAK / Math.max(peak, 1f));
			gain = want < gain ? want : gain + (want - gain) * GAIN_RISE;
			if (gain <= 1.01f) {
				return;
			}
			for (int i = 0; i < n; i += 2) {
				int v = Math.round((short) ((b[i] & 0xff) | (b[i + 1] << 8)) * gain);
				v = Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, v));
				b[i] = (byte) v;
				b[i + 1] = (byte) (v >> 8);
			}
		}

		@Override
		public void seek() {
			size = 0;
			timeUs = C.TIME_UNSET;
		}

		@Override
		public void createTracks(ExtractorOutput output, TsPayloadReader.TrackIdGenerator ids) {
			ids.generateNewId();
			out = output.track(ids.getTrackId(), C.TRACK_TYPE_AUDIO);
			out.format(new Format.Builder().setId(ids.getFormatId()).setSampleMimeType(MimeTypes.AUDIO_RAW)
					.setPcmEncoding(C.ENCODING_PCM_16BIT).setChannelCount(1).setSampleRate(rate).build());
		}

		@Override
		public void packetStarted(long pesTimeUs, int flags) {
			// A packet without a time follows on from the one before.
			if (pesTimeUs != C.TIME_UNSET) {
				timeUs = pesTimeUs;
			}
			size = 0;
		}

		@Override
		public void consume(ParsableByteArray data) {
			int n = data.bytesLeft();
			if (pcm.length < size + 2 * n) {
				pcm = java.util.Arrays.copyOf(pcm, Math.max(2 * pcm.length, size + 2 * n));
			}
			byte[] g = data.getData();
			int at = data.getPosition();
			for (int i = 0; i < n; i++) {
				short s = alaw ? alaw(g[at + i] & 0xff) : ulaw(g[at + i] & 0xff);
				sound.sample(s);
				pcm[size++] = (byte) s;
				pcm[size++] = (byte) (s >> 8);
			}
			data.skipBytes(n);
		}

		private final Diagnostics.Level sound = new Diagnostics.Level();

		@Override
		public void packetFinished() {
			sound.report(gain);
			// Sound before the first time stamp cannot be placed and is dropped.
			if (size > 0 && timeUs != C.TIME_UNSET) {
				level(pcm, size);
				out.sampleData(new ParsableByteArray(pcm, size), size);
				out.sampleMetadata(timeUs, C.BUFFER_FLAG_KEY_FRAME, size, 0, null);
				timeUs += size / 2 * 1000000L / rate;
			}
			size = 0;
		}
	}
}
