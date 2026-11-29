/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.miniapps.ui;

import android.app.UiModeManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.widget.Button;
import android.widget.TextView;
import java.util.Locale;

/**
 * The look all mini apps share, as minitv set it: FreeSans Bold for every text, white on black, translucent black
 * bars over the picture, pill buttons in one blue and the accent blue for what is selected or active, and sizes
 * that follow the screen's height rather than its density, so that they read the same from the sofa on any device.
 */
public final class Ui {
	public static final int BLACK = 0xFF000000;
	public static final int TEXT = Color.WHITE;
	public static final int TEXT_DIM = 0xFFA0A0A0;
	/** Behind text over a picture. */
	public static final int BAR = 0xB3000000;
	public static final int BUTTON = 0xFF24344D;
	/** Selected, active, switched on. */
	public static final int ACCENT = 0xFF2F7BEA;
	public static final boolean GERMAN = "de".equals(Locale.getDefault().getLanguage());

	private static Typeface font;

	private Ui() {
	}

	/** The German or the English word, by the device's language; the apps carry no other languages. */
	public static String word(String german, String english) {
		return GERMAN ? german : english;
	}

	/** FreeSans Bold (GNU FreeFont, from the app's assets/fonts), the one typeface of every text. */
	public static synchronized Typeface font(Context context) {
		if (font == null) {
			font = Typeface.createFromAsset(context.getAssets(), "fonts/FreeSansBold.ttf");
		}
		return font;
	}

	/**
	 * A television (or a box on one): used with a remote from the sofa, so no buttons on the screen for what the
	 * remote's keys do.
	 */
	public static boolean isTv(Context context) {
		UiModeManager modes = (UiModeManager) context.getSystemService(Context.UI_MODE_SERVICE);
		return (modes != null && modes.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION)
				|| !context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN);
	}

	/** The basic spacing: a 32nd of the shorter side. */
	public static float gap(int width, int height) {
		return Math.min(width, height) / 32f;
	}

	/** The height of a bar or a big button: a sixth of the screen. */
	public static int bar(int height) {
		return Math.round(height / 6f);
	}

	/** White text in the shared typeface with a shadow, readable over any picture. */
	public static TextView text(Context context, float sp) {
		TextView t = new TextView(context);
		t.setTypeface(font(context));
		t.setTextColor(TEXT);
		t.setTextSize(sp);
		t.setShadowLayer(8, 0, 0, BLACK);
		return t;
	}

	/** A button as a pill: button blue, accent blue while focused or pressed. */
	public static void pill(Button b, float sp) {
		b.setTypeface(font(b.getContext()));
		b.setTextColor(TEXT);
		b.setTextSize(sp);
		b.setAllCaps(false);
		StateListDrawable states = new StateListDrawable();
		states.addState(new int[] {android.R.attr.state_pressed}, round(ACCENT));
		states.addState(new int[] {android.R.attr.state_focused}, round(ACCENT));
		states.addState(new int[] {}, round(BUTTON));
		b.setBackground(states);
	}

	private static GradientDrawable round(int color) {
		GradientDrawable d = new GradientDrawable();
		d.setColor(color);
		// Larger than any button is high: both ends round.
		d.setCornerRadius(10000);
		return d;
	}
}
