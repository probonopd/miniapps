/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.view.WindowManager;

/**
 * IBANs and amounts kept out of screenshots, screen recordings and the recent-apps preview. Not in a debuggable
 * build, whose screenshots are how a misread is reported.
 */
final class Secure {
	private Secure() {
	}

	static void apply(Activity a) {
		if ((a.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0) {
			a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
		}
	}
}
