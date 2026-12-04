/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

/**
 * A quick look at a photo before the long recognition: blurred, too dark or without contrast. Such a photo reads
 * badly whatever follows, and the user can take a better one at once instead of wondering why nothing was found.
 */
final class Quality {
	private Quality() {
	}

	/**
	 * Below this variance of the Laplacian (on a copy of about 1000 px) the text has no sharp edges; measured on a
	 * test page: 650 sharp, 15 slightly blurred (still read), 2 unreadable. Only a note, as noise raises it too.
	 */
	static final double BLUR = 8;

	/** Sharpness: the variance of the Laplacian on a reduced copy (higher is sharper). */
	static double sharpness(Gray photo) {
		Gray g = small(photo);
		double sum = 0, sq = 0;
		int n = 0;
		for (int y = 1; y < g.height - 1; y++) {
			for (int x = 1; x < g.width - 1; x++) {
				int c = g.pixels[y * g.width + x] & 0xff;
				int lap = (g.pixels[(y - 1) * g.width + x] & 0xff) + (g.pixels[(y + 1) * g.width + x] & 0xff)
						+ (g.pixels[y * g.width + x - 1] & 0xff) + (g.pixels[y * g.width + x + 1] & 0xff) - 4 * c;
				sum += lap;
				sq += (double) lap * lap;
				n++;
			}
		}
		return n == 0 ? 0 : sq / n - (sum / n) * (sum / n);
	}

	/** What is wrong with the photo, in words for the user, or null when it looks usable. */
	static String problem(Gray photo) {
		int[] hist = new int[256];
		for (byte b : photo.pixels) {
			hist[b & 0xff]++;
		}
		int dark = percentile(hist, photo.pixels.length, 0.005), light = percentile(hist, photo.pixels.length, 0.95);
		if (light < 90) {
			return "zu dunkel: mehr Licht oder Blitz";
		}
		if (light - dark < 50) {
			return "kaum Kontrast: anders beleuchten";
		}
		if (sharpness(photo) < BLUR) {
			return "unscharf: das Telefon ruhiger halten und scharfstellen lassen";
		}
		return null;
	}

	private static int percentile(int[] hist, int total, double p) {
		long need = (long) (total * p), seen = 0;
		for (int v = 0; v < 256; v++) {
			seen += hist[v];
			if (seen > need) {
				return v;
			}
		}
		return 255;
	}

	private static Gray small(Gray g) {
		double s = Math.min(1, 1000.0 / Math.max(g.width, g.height));
		return s < 1 ? g.crop(0, 0, g.width, g.height, s) : g;
	}
}
