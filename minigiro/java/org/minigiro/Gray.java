/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.nio.charset.StandardCharsets;

/** An 8-bit grayscale picture, the form both the text and the QR code recognition take. */
final class Gray {
	final int width, height;
	final byte[] pixels;

	Gray(int width, int height, byte[] pixels) {
		this.width = width;
		this.height = height;
		this.pixels = pixels;
	}

	/** As a binary PGM, what the helper reads. */
	byte[] pgm() {
		byte[] header = ("P5\n" + width + " " + height + "\n255\n").getBytes(StandardCharsets.US_ASCII);
		byte[] out = new byte[header.length + pixels.length];
		System.arraycopy(header, 0, out, 0, header.length);
		System.arraycopy(pixels, 0, out, header.length, pixels.length);
		return out;
	}

	/** The rectangle x, y, w, h (clipped to the picture), enlarged by scale with bilinear interpolation. */
	Gray crop(int x, int y, int w, int h, double scale) {
		int x0 = Math.max(0, x), y0 = Math.max(0, y);
		int x1 = Math.min(width, x + w), y1 = Math.min(height, y + h);
		int ow = Math.max(1, (int) Math.round((x1 - x0) * scale)), oh = Math.max(1, (int) Math.round((y1 - y0) * scale));
		byte[] out = new byte[ow * oh];
		for (int oy = 0; oy < oh; oy++) {
			double sy = y0 + (oy + 0.5) / scale - 0.5;
			int iy = (int) Math.floor(sy);
			double fy = sy - iy;
			int ya = clamp(iy, y0, y1 - 1), yb = clamp(iy + 1, y0, y1 - 1);
			for (int ox = 0; ox < ow; ox++) {
				double sx = x0 + (ox + 0.5) / scale - 0.5;
				int ix = (int) Math.floor(sx);
				double fx = sx - ix;
				int xa = clamp(ix, x0, x1 - 1), xb = clamp(ix + 1, x0, x1 - 1);
				double top = at(xa, ya) * (1 - fx) + at(xb, ya) * fx;
				double bottom = at(xa, yb) * (1 - fx) + at(xb, yb) * fx;
				out[oy * ow + ox] = (byte) Math.round(top * (1 - fy) + bottom * fy);
			}
		}
		return new Gray(ow, oh, out);
	}

	/**
	 * The rectangle x, y, w, h of a picture turned clockwise by turn degrees, in the picture before the turn
	 * (width x height before the turn): the inverse of {@link #rotate}, for finding a place again in the original.
	 */
	static int[] unturn(int x, int y, int w, int h, int turn, int width, int height) {
		switch (turn) {
		case 90:
			// rotate(90) puts (x, y) at (height - 1 - y, x).
			return new int[] { y, height - x - w, h, w };
		case 180:
			return new int[] { width - x - w, height - y - h, w, h };
		case 270:
			// rotate(270) puts (x, y) at (y, width - 1 - x).
			return new int[] { width - y - h, x, h, w };
		default:
			return new int[] { x, y, w, h };
		}
	}

	/** Turned clockwise by 90, 180 or 270 degrees. */
	Gray rotate(int degrees) {
		if (degrees == 0) {
			return this;
		}
		boolean swap = degrees != 180;
		int ow = swap ? height : width, oh = swap ? width : height;
		byte[] out = new byte[pixels.length];
		for (int y = 0; y < height; y++) {
			for (int x = 0; x < width; x++) {
				int nx, ny;
				if (degrees == 90) {
					nx = height - 1 - y;
					ny = x;
				} else if (degrees == 180) {
					nx = width - 1 - x;
					ny = height - 1 - y;
				} else {
					nx = y;
					ny = width - 1 - x;
				}
				out[ny * ow + nx] = pixels[y * width + x];
			}
		}
		return new Gray(ow, oh, out);
	}

	private int at(int x, int y) {
		return pixels[y * width + x] & 0xff;
	}

	private static int clamp(int v, int lo, int hi) {
		return Math.max(lo, Math.min(hi, v));
	}
}
