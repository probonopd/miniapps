/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

/**
 * Which way up the paper lies in a photo. Tesseract reads only upright text; turned by 90, 180 or 270 degrees
 * it finds little, and that little with low confidence. So a reduced copy is read in each orientation and the
 * one with the most confidently read words wins.
 */
final class Orientation {
	private Orientation() {
	}

	/** Longer side of the reduced copy: enough for body text, a fraction of the time of the full photo. */
	static final int TEST_SIDE = 1400;
	/** Confident words enough to call 0 degrees right without trying the others. */
	static final int ENOUGH = 40;

	/** Reads a picture: the helper's TSV for it (see {@link Page#parse}). */
	interface Reader {
		String read(Gray g) throws java.io.IOException;
	}

	/**
	 * How sure the reading is: the number of words of three or more letters or digits read with confidence and
	 * lying horizontally. Tesseract turns text lying sideways upright by itself in one of the two directions; its
	 * words then have tall boxes in the photo, and the lines this app builds from them would be wrong.
	 */
	static int score(String tsv) {
		int n = 0;
		for (String l : tsv.split("\n")) {
			String[] f = l.split("\t", 7);
			if (f.length == 7 && Integer.parseInt(f[1]) >= 75 && Integer.parseInt(f[4]) > Integer.parseInt(f[5])
					&& f[6].trim().matches("[\\p{L}\\p{N}][\\p{L}\\p{N}.,:-]{2,}")) {
				n++;
			}
		}
		return n;
	}

	/** The clockwise turn (0, 90, 180, 270) that makes the photo upright. */
	static int find(Gray photo, Reader ocr) throws java.io.IOException {
		double scale = Math.min(1, TEST_SIDE / (double) Math.max(photo.width, photo.height));
		Gray small = scale < 1 ? photo.crop(0, 0, photo.width, photo.height, scale) : photo;
		int best = 0, bestScore = score(ocr.read(small));
		if (bestScore >= ENOUGH) {
			return 0;
		}
		for (int d : new int[] { 90, 270, 180 }) {
			int s = score(ocr.read(small.rotate(d)));
			if (s > bestScore) {
				best = d;
				bestScore = s;
			}
		}
		return best;
	}
}
