/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The words of one recognized photo, regrouped into rows and cells. Tesseract splits a page into blocks, so a
 * label ("Gesamtbetrag") and its value at the right margin often end up in different lines; reading an invoice
 * needs them in one row. Cells are the parts of a row separated by wide gaps (columns).
 */
final class Page {
	static final class Word {
		final int line;
		final int conf;
		final int x, y, w, h;
		final String text;
		/** Position after deskewing. */
		double cx, cy;

		Word(int line, int conf, int x, int y, int w, int h, String text) {
			this.line = line;
			this.conf = conf;
			this.x = x;
			this.y = y;
			this.w = w;
			this.h = h;
			this.text = text;
		}
	}

	static final class Cell {
		final List<Word> words = new ArrayList<>();

		String text() {
			StringBuilder b = new StringBuilder();
			for (Word w : words) {
				if (b.length() > 0) {
					b.append(' ');
				}
				b.append(w.text);
			}
			return b.toString();
		}

		double left() {
			return words.get(0).cx;
		}

		double right() {
			Word w = words.get(words.size() - 1);
			return w.cx + w.w;
		}

		double height() {
			List<Integer> hs = new ArrayList<>();
			for (Word w : words) {
				hs.add(w.h);
			}
			Collections.sort(hs);
			return hs.get(hs.size() / 2);
		}

		int minConf() {
			int m = 100;
			for (Word w : words) {
				m = Math.min(m, w.conf);
			}
			return m;
		}
	}

	static final class Row {
		final List<Cell> cells = new ArrayList<>();
		double y;
		/** 0 = top of the page, 1 = bottom. */
		double pos;

		String text() {
			StringBuilder b = new StringBuilder();
			for (Cell c : cells) {
				if (b.length() > 0) {
					b.append("   ");
				}
				b.append(c.text());
			}
			return b.toString();
		}
	}

	final List<Row> rows = new ArrayList<>();
	/** The usual height of body text, to tell headlines and totals in larger type. */
	final double bodyHeight;

	/** Parses the helper's output: LINE, CONF, X, Y, W, H, TEXT per line. */
	static Page parse(String tsv) {
		List<Word> words = new ArrayList<>();
		for (String l : tsv.split("\n")) {
			String[] f = l.split("\t", 7);
			if (f.length < 7 || f[6].trim().isEmpty()) {
				continue;
			}
			// Precomposed umlauts ("ü" as one character): patterns and comparisons expect them so.
			words.add(new Word(Integer.parseInt(f[0]), Integer.parseInt(f[1]), Integer.parseInt(f[2]),
					Integer.parseInt(f[3]), Integer.parseInt(f[4]), Integer.parseInt(f[5]),
					java.text.Normalizer.normalize(f[6].trim(), java.text.Normalizer.Form.NFC)));
		}
		return new Page(words);
	}

	Page(List<Word> words) {
		double skew = skew(words);
		double minY = Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
		List<Integer> hs = new ArrayList<>();
		for (Word w : words) {
			double mx = w.x + w.w / 2.0, my = w.y + w.h / 2.0;
			w.cx = w.x + my * skew;
			w.cy = my - mx * skew;
			minY = Math.min(minY, w.cy);
			maxY = Math.max(maxY, w.cy);
			hs.add(w.h);
		}
		Collections.sort(hs);
		bodyHeight = hs.isEmpty() ? 1 : Math.max(1, hs.get(hs.size() / 2));

		List<Word> sorted = new ArrayList<>(words);
		sorted.sort((a, b) -> Double.compare(a.cy, b.cy));
		List<List<Word>> groups = new ArrayList<>();
		List<Double> centers = new ArrayList<>();
		for (Word w : sorted) {
			int best = -1;
			for (int i = groups.size() - 1; i >= 0 && i >= groups.size() - 4; i--) {
				if (Math.abs(centers.get(i) - w.cy) < 0.45 * Math.min(w.h, bodyHeight * 1.5)) {
					best = i;
					break;
				}
			}
			if (best < 0) {
				groups.add(new ArrayList<>());
				centers.add(w.cy);
				best = groups.size() - 1;
			}
			List<Word> g = groups.get(best);
			g.add(w);
			centers.set(best, (centers.get(best) * (g.size() - 1) + w.cy) / g.size());
		}
		double span = Math.max(1, maxY - minY);
		for (int i = 0; i < groups.size(); i++) {
			List<Word> g = groups.get(i);
			g.sort((a, b) -> Double.compare(a.cx, b.cx));
			Row r = new Row();
			r.y = centers.get(i);
			r.pos = (r.y - minY) / span;
			Cell c = null;
			double lastRight = 0;
			for (Word w : g) {
				double h = Math.max(w.h, bodyHeight);
				if (c == null || w.cx - lastRight > 2.2 * h) {
					c = new Cell();
					r.cells.add(c);
				}
				c.words.add(w);
				lastRight = w.cx + w.w;
			}
			rows.add(r);
		}
	}

	/** The page's slope (dy/dx), the median over Tesseract's own lines, which follow the skew. */
	private static double skew(List<Word> words) {
		List<Double> slopes = new ArrayList<>();
		int i = 0;
		while (i < words.size()) {
			int j = i;
			while (j < words.size() && words.get(j).line == words.get(i).line) {
				j++;
			}
			Word a = words.get(i), b = words.get(j - 1);
			double dx = (b.x + b.w / 2.0) - (a.x + a.w / 2.0);
			if (j - i >= 3 && dx > 10 * a.h) {
				slopes.add(((b.y + b.h / 2.0) - (a.y + a.h / 2.0)) / dx);
			}
			i = j;
		}
		if (slopes.isEmpty()) {
			return 0;
		}
		Collections.sort(slopes);
		return slopes.get(slopes.size() / 2);
	}

	/**
	 * The words by Tesseract's own lines, in its order, each left to right: they follow a skewed photo, so a crop
	 * around one has no neighbor line in it.
	 */
	List<List<Word>> lines() {
		java.util.Map<Integer, List<Word>> by = new java.util.TreeMap<>();
		for (Row row : rows) {
			for (Cell c : row.cells) {
				for (Word w : c.words) {
					by.computeIfAbsent(w.line, k -> new ArrayList<>()).add(w);
				}
			}
		}
		List<List<Word>> out = new ArrayList<>(by.values());
		for (List<Word> l : out) {
			l.sort((a, b) -> Integer.compare(a.x, b.x));
		}
		return out;
	}

	/** The words of a line as text. */
	static String text(List<Word> line) {
		StringBuilder b = new StringBuilder();
		for (Word w : line) {
			if (b.length() > 0) {
				b.append(' ');
			}
			b.append(w.text);
		}
		return b.toString();
	}

	String text() {
		StringBuilder b = new StringBuilder();
		for (Row r : rows) {
			b.append(r.text()).append('\n');
		}
		return b.toString();
	}
}
