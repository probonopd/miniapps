/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicall;

import android.app.Activity;
import android.content.Intent;

/**
 * Invisible and gone at once. Android 11 and newer give a service that was started in the background (after a boot
 * or an update) no camera and no microphone; starting it again while the app has a window in front does, so that a
 * babyphone request, which shows no screen of its own, needs this one.
 */
public final class ForegroundActivity extends Activity {
	@Override
	protected void onResume() {
		super.onResume();
		CallService.start(this, new Intent(this, CallService.class).setAction(CallService.ACTION_FOREGROUND));
		finish();
	}
}
