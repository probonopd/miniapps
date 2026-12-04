/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minidial;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** A photo of a screen (or a screenshot) as the grayscale PGM the helper reads. */
final class Photo {
	/**
	 * Longer side for recognition. A photographed screen shows each screen pixel as a few photo pixels; reducing
	 * with filtering also smooths away the moire of the screen's pixel grid.
	 */
	private static final int MAX_SIDE = 3000;
	/** Mean gray below which a picture is taken as light text on a dark screen: Tesseract wants dark on light. */
	private static final int DARK = 110;

	private Photo() {
	}

	static byte[] pgm(ContentResolver cr, Uri uri) throws IOException {
		byte[] data;
		try (InputStream in = cr.openInputStream(uri)) {
			if (in == null) {
				throw new IOException("cannot open " + uri);
			}
			ByteArrayOutputStream b = new ByteArrayOutputStream();
			byte[] buf = new byte[65536];
			int n;
			while ((n = in.read(buf)) > 0) {
				b.write(buf, 0, n);
			}
			data = b.toByteArray();
		}
		BitmapFactory.Options o = new BitmapFactory.Options();
		o.inJustDecodeBounds = true;
		BitmapFactory.decodeByteArray(data, 0, data.length, o);
		if (o.outWidth <= 0) {
			throw new IOException("not an image");
		}
		int sample = 1;
		while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= MAX_SIDE) {
			sample *= 2;
		}
		o = new BitmapFactory.Options();
		o.inSampleSize = sample;
		Bitmap bm = BitmapFactory.decodeByteArray(data, 0, data.length, o);
		if (bm == null) {
			throw new IOException("not an image");
		}
		float scale = Math.min(1f, MAX_SIDE / (float) Math.max(bm.getWidth(), bm.getHeight()));
		int rotation;
		switch (new ExifInterface(new ByteArrayInputStream(data))
				.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
		case ExifInterface.ORIENTATION_ROTATE_90:
			rotation = 90;
			break;
		case ExifInterface.ORIENTATION_ROTATE_180:
			rotation = 180;
			break;
		case ExifInterface.ORIENTATION_ROTATE_270:
			rotation = 270;
			break;
		default:
			rotation = 0;
			break;
		}
		if (rotation != 0 || scale < 1f) {
			Matrix m = new Matrix();
			m.postScale(scale, scale);
			m.postRotate(rotation);
			Bitmap t = Bitmap.createBitmap(bm, 0, 0, bm.getWidth(), bm.getHeight(), m, true);
			if (t != bm) {
				bm.recycle();
				bm = t;
			}
		}
		int w = bm.getWidth(), h = bm.getHeight();
		byte[] header = ("P5\n" + w + " " + h + "\n255\n").getBytes(StandardCharsets.US_ASCII);
		byte[] out = new byte[header.length + w * h];
		System.arraycopy(header, 0, out, 0, header.length);
		int[] row = new int[w];
		long sum = 0;
		for (int y = 0; y < h; y++) {
			bm.getPixels(row, 0, w, 0, y, w, 1);
			for (int x = 0; x < w; x++) {
				int c = row[x];
				int v = (((c >> 16) & 0xff) * 77 + ((c >> 8) & 0xff) * 150 + (c & 0xff) * 29) >> 8;
				out[header.length + y * w + x] = (byte) v;
				sum += v;
			}
		}
		bm.recycle();
		if (sum / ((long) w * h) < DARK) {
			for (int i = header.length; i < out.length; i++) {
				out[i] = (byte) (255 - (out[i] & 0xff));
			}
		}
		return out;
	}
}
