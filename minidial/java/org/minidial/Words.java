/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minidial;

import java.util.ArrayList;
import java.util.List;

/** The helper's answer (helper/ocr.cpp) as text. */
final class Words {
	private Words() {
	}

	/** The helper's word lines (LINE, CONFIDENCE, X, Y, W, H, TEXT, tab separated) as text lines. */
	static String lines(String tsv) {
		List<StringBuilder> lines = new ArrayList<>();
		for (String row : tsv.split("\n")) {
			String[] f = row.split("\t", 7);
			if (f.length < 7 || f[6].isEmpty()) {
				continue;
			}
			int line = Integer.parseInt(f[0]);
			while (lines.size() <= line) {
				lines.add(new StringBuilder());
			}
			StringBuilder l = lines.get(line);
			if (l.length() > 0) {
				l.append(' ');
			}
			l.append(f[6]);
		}
		StringBuilder out = new StringBuilder();
		for (StringBuilder l : lines) {
			if (l.length() > 0) {
				out.append(l).append('\n');
			}
		}
		return out.toString();
	}

}
