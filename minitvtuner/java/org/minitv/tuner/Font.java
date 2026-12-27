/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minitv.tuner;

import android.content.Context;
import android.graphics.Typeface;

/** FreeSans Bold, the one typeface of every text: bold and plain, readable from the sofa. */
final class Font {
	private static Typeface bold;

	private Font() {
	}

	static synchronized Typeface bold(Context context) {
		if (bold == null) bold = Typeface.createFromAsset(context.getAssets(), "fonts/FreeSansBold.ttf");
		return bold;
	}
}
