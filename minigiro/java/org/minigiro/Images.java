/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.pdf.PdfRenderer;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** Photos and PDF pages as grayscale pixels, the form both the text and the QR code recognition take. */
final class Images {
	private Images() {
	}

	/** Longer side of a photo for recognition: body text of an A4 page then is about 30 px high. */
	private static final int MAX_SIDE = 3600;
	/** PDF pages are rendered at 300 dpi, what Tesseract is tuned for. */
	private static final float PDF_DPI = 300;
	/** Invoices are short; a long PDF is mostly terms and conditions. */
	private static final int MAX_PDF_PAGES = 4;

	/** A photo for recognition, and how it was made from the file: to cut parts again from the full original. */
	static final class Photo {
		final Gray gray;
		final Uri uri;
		/** Clockwise turn of the file's pixels by its EXIF orientation. */
		final int exif;
		/** Size of the file's pixels, before the EXIF turn. */
		final int rawWidth, rawHeight;
		/** gray's size divided by the upright original's. */
		final double scale;

		Photo(Gray gray, Uri uri, int exif, int rawWidth, int rawHeight, double scale) {
			this.gray = gray;
			this.uri = uri;
			this.exif = exif;
			this.rawWidth = rawWidth;
			this.rawHeight = rawHeight;
			this.scale = scale;
		}
	}

	/**
	 * A part of the original file at full resolution: the rectangle x, y, w, h of the photo after a further turn
	 * (Orientation), enlarged by scale relative to the photo. The reduced photo has lost detail that small print
	 * needs; enlarging its pixels adds none.
	 */
	static Gray original(ContentResolver cr, Photo p, int turn, int x, int y, int w, int h, double scale)
			throws IOException {
		int uw = p.exif % 180 == 0 ? p.rawWidth : p.rawHeight, uh = p.exif % 180 == 0 ? p.rawHeight : p.rawWidth;
		int gw = (int) Math.round(uw * p.scale), gh = (int) Math.round(uh * p.scale);
		// Back through the upright turn (in the reduced photo), the reduction, and the EXIF turn.
		int[] r = Gray.unturn(Math.max(0, x), Math.max(0, y), w, h, turn, gw, gh);
		int[] u = { (int) Math.floor(r[0] / p.scale), (int) Math.floor(r[1] / p.scale), (int) Math.ceil(r[2] / p.scale),
				(int) Math.ceil(r[3] / p.scale) };
		int[] raw = Gray.unturn(u[0], u[1], u[2], u[3], p.exif, p.rawWidth, p.rawHeight);
		android.graphics.Rect rect = new android.graphics.Rect(Math.max(0, raw[0]), Math.max(0, raw[1]),
				Math.min(p.rawWidth, raw[0] + raw[2]), Math.min(p.rawHeight, raw[1] + raw[3]));
		if (rect.isEmpty()) {
			throw new IOException("empty crop");
		}
		Bitmap bm;
		try (InputStream in = cr.openInputStream(p.uri)) {
			if (in == null) {
				throw new IOException("cannot open " + p.uri);
			}
			@SuppressWarnings("deprecation")
			android.graphics.BitmapRegionDecoder d = android.graphics.BitmapRegionDecoder.newInstance(in, false);
			bm = d.decodeRegion(rect, null);
			d.recycle();
		}
		if (bm == null) {
			throw new IOException("cannot decode a part of " + p.uri);
		}
		Gray g = gray(bm).rotate((p.exif + turn) % 360);
		bm.recycle();
		// scale is relative to the reduced photo; the original is larger by 1 / p.scale.
		double s = scale * p.scale;
		return Math.abs(s - 1) < 0.01 ? g : g.crop(0, 0, g.width, g.height, s);
	}

	/** A photo, upright and scaled for recognition. */
	static Gray photo(ContentResolver cr, Uri uri) throws IOException {
		return load(cr, uri).gray;
	}

	static Photo load(ContentResolver cr, Uri uri) throws IOException {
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
		int rawWidth = o.outWidth, rawHeight = o.outHeight;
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
		int rotation = 0;
		try (InputStream in = new java.io.ByteArrayInputStream(data)) {
			switch (new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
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
				break;
			}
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
		Gray g = gray(bm);
		bm.recycle();
		int uprightWidth = rotation % 180 == 0 ? rawWidth : rawHeight;
		return new Photo(g, uri, rotation, rawWidth, rawHeight, g.width / (double) uprightWidth);
	}

	/** The first pages of a PDF invoice (shared from a mail app), rendered like a sharp photo. */
	static List<Gray> pdf(ContentResolver cr, Uri uri) throws IOException {
		List<Gray> pages = new ArrayList<>();
		try (ParcelFileDescriptor fd = cr.openFileDescriptor(uri, "r")) {
			if (fd == null) {
				throw new IOException("cannot open " + uri);
			}
			try (PdfRenderer r = new PdfRenderer(fd)) {
				for (int i = 0; i < Math.min(MAX_PDF_PAGES, r.getPageCount()); i++) {
					try (PdfRenderer.Page p = r.openPage(i)) {
						float s = PDF_DPI / 72f;
						int w = Math.round(p.getWidth() * s), h = Math.round(p.getHeight() * s);
						float fit = Math.min(1f, MAX_SIDE / (float) Math.max(w, h));
						w = Math.round(w * fit);
						h = Math.round(h * fit);
						Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
						// The renderer leaves the paper transparent, which would read as black.
						new Canvas(bm).drawColor(Color.WHITE);
						p.render(bm, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
						pages.add(gray(bm));
						bm.recycle();
					}
				}
			}
		}
		return pages;
	}

	/** Writes a grayscale picture as a JPEG. */
	static void saveJpeg(Gray g, java.io.File file) throws IOException {
		Bitmap bm = Bitmap.createBitmap(g.width, g.height, Bitmap.Config.ARGB_8888);
		int[] row = new int[g.width];
		for (int y = 0; y < g.height; y++) {
			for (int x = 0; x < g.width; x++) {
				int v = g.pixels[y * g.width + x] & 0xff;
				row[x] = 0xff000000 | v << 16 | v << 8 | v;
			}
			bm.setPixels(row, 0, g.width, 0, y, g.width, 1);
		}
		try (java.io.FileOutputStream out = new java.io.FileOutputStream(file)) {
			if (!bm.compress(Bitmap.CompressFormat.JPEG, 85, out)) {
				throw new IOException("cannot write " + file);
			}
		} finally {
			bm.recycle();
		}
	}

	private static Gray gray(Bitmap bm) {
		int w = bm.getWidth(), h = bm.getHeight();
		byte[] out = new byte[w * h];
		int[] row = new int[w];
		for (int y = 0; y < h; y++) {
			bm.getPixels(row, 0, w, 0, y, w, 1);
			for (int x = 0; x < w; x++) {
				int c = row[x];
				out[y * w + x] = (byte) ((((c >> 16) & 0xff) * 77 + ((c >> 8) & 0xff) * 150 + (c & 0xff) * 29) >> 8);
			}
		}
		return new Gray(w, h, out);
	}
}
