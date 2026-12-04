/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.EncodeHintType;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.multi.qrcode.QRCodeMultiReader;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** GiroCodes: reading one printed on an invoice, and drawing ours. */
final class QrCodes {
	private QrCodes() {
	}

	/** The texts of all QR codes in the picture; an invoice may carry others besides a GiroCode. */
	static List<String> texts(Gray g) {
		List<String> out = new ArrayList<>();
		decode(g, 0, 0, g.width, g.height, false, out);
		if (hasGiroCode(out)) {
			return out;
		}
		// A GiroCode next to another code (a portal link) or small on a whole page is missed by the first look:
		// overlapping quarters, then the whole at half size, each also with the other binarization.
		int hw = g.width / 2, hh = g.height / 2, ow = g.width / 8, oh = g.height / 8;
		int[][] parts = { { 0, 0 }, { hw - ow, 0 }, { 0, hh - oh }, { hw - ow, hh - oh } };
		for (boolean global : new boolean[] { false, true }) {
			for (int[] q : parts) {
				decode(g, q[0], q[1], hw + ow, hh + oh, global, out);
				if (hasGiroCode(out)) {
					return out;
				}
			}
		}
		Gray half = g.crop(0, 0, g.width, g.height, 0.5);
		decode(half, 0, 0, half.width, half.height, false, out);
		if (!hasGiroCode(out)) {
			decode(half, 0, 0, half.width, half.height, true, out);
		}
		return out;
	}

	private static boolean hasGiroCode(List<String> texts) {
		for (String t : texts) {
			if (GiroCode.parse(t) != null) {
				return true;
			}
		}
		return false;
	}

	/** The codes in a part of the picture, added to out once each. */
	private static void decode(Gray g, int x, int y, int w, int h, boolean global, List<String> out) {
		Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
		hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
		hints.put(DecodeHintType.POSSIBLE_FORMATS, java.util.Collections.singletonList(BarcodeFormat.QR_CODE));
		hints.put(DecodeHintType.CHARACTER_SET, "ISO-8859-1");
		w = Math.min(w, g.width - x);
		h = Math.min(h, g.height - y);
		PlanarYUVLuminanceSource src = new PlanarYUVLuminanceSource(g.pixels, g.width, g.height, x, y, w, h, false);
		com.google.zxing.Binarizer bin = global ? new com.google.zxing.common.GlobalHistogramBinarizer(src)
				: new HybridBinarizer(src);
		try {
			for (Result r : new QRCodeMultiReader().decodeMultiple(new BinaryBitmap(bin), hints)) {
				String t = text(r);
				if (!out.contains(t)) {
					out.add(t);
				}
			}
		} catch (com.google.zxing.NotFoundException e) {
			return;
		}
	}

	/** The transfer of a GiroCode in the picture, or null. */
	static Payment find(Gray g) {
		for (String t : texts(g)) {
			Payment p = GiroCode.parse(t);
			if (p != null) {
				return p;
			}
		}
		return null;
	}

	/**
	 * The code's text in the character set the GiroCode names in its third line (UTF-8 or one of the ISO 8859
	 * sets), which ZXing's own guess does not know about. ZXing is told to read bytes as ISO-8859-1, one character
	 * per byte, so that the exact bytes come back however the code mixes byte, digit and letter parts; a code that
	 * declared its character set by ECI is already decoded right.
	 */
	private static String text(Result r) {
		String t = r.getText();
		for (int i = 0; i < t.length(); i++) {
			if (t.charAt(i) > 0xff) {
				return t;
			}
		}
		return GiroCode.decode(t.getBytes(StandardCharsets.ISO_8859_1));
	}

	/** The modules of a GiroCode with its quiet zone: true = dark. Error correction M, as EPC069-12 requires. */
	static boolean[][] encode(String payload) {
		return encode(payload, "UTF-8");
	}

	/** As {@link #encode(String)} in another character set: codes as other software writes them, for tests. */
	static boolean[][] encode(String payload, String charset) {
		Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
		hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
		hints.put(EncodeHintType.CHARACTER_SET, charset);
		hints.put(EncodeHintType.MARGIN, 4);
		BitMatrix m;
		try {
			m = new QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 0, 0, hints);
		} catch (WriterException e) {
			throw new IllegalArgumentException(e);
		}
		boolean[][] out = new boolean[m.getHeight()][m.getWidth()];
		for (int y = 0; y < m.getHeight(); y++) {
			for (int x = 0; x < m.getWidth(); x++) {
				out[y][x] = m.get(x, y);
			}
		}
		return out;
	}
}
