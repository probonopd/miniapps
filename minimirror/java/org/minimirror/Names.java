/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minimirror;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.miniapps.ui.Ui;

/**
 * The menu's words for the camera's controls. The driver names them in English and in its own terms ("Exposure,
 * Auto Priority"); the standard V4L2 controls get plain words in the device's language, any other keeps the
 * driver's name.
 */
final class Names {
	private static final Map<Integer, String[]> CONTROLS = new HashMap<>();
	private static final Map<String, String[]> ITEMS = new HashMap<>();

	private static void control(int id, String german, String english) {
		CONTROLS.put(id, new String[] {german, english});
	}

	private static void item(String driver, String german, String english) {
		ITEMS.put(driver, new String[] {german, english});
	}

	static {
		// V4L2_CID_BASE (0x00980900) and V4L2_CID_CAMERA_CLASS_BASE (0x009a0900), linux/v4l2-controls.h.
		control(0x00980900, "Helligkeit", "Brightness");
		control(0x00980901, "Kontrast", "Contrast");
		control(0x00980902, "Farbsättigung", "Saturation");
		control(0x00980903, "Farbton", "Hue");
		control(0x0098090c, "Auto-Weißabgleich", "Auto white balance");
		control(0x00980910, "Gamma", "Gamma");
		control(0x00980913, "Verstärkung", "Gain");
		control(0x00980918, "Netzfrequenz", "Mains frequency");
		control(0x00980919, "Auto-Farbton", "Auto hue");
		control(0x0098091a, "Farbtemperatur", "Color temperature");
		control(0x0098091b, "Schärfe", "Sharpness");
		control(0x0098091c, "Gegenlichtausgleich", "Backlight compensation");
		control(0x009a0901, "Belichtung", "Exposure");
		control(0x009a0902, "Belichtungszeit", "Exposure time");
		control(0x009a0903, "Weniger Bilder bei wenig Licht", "Fewer frames in dim light");
		control(0x009a0908, "Schwenken", "Pan");
		control(0x009a0909, "Neigen", "Tilt");
		control(0x009a090a, "Fokus (Entfernung)", "Focus distance");
		control(0x009a090c, "Autofokus", "Autofocus");
		control(0x009a090d, "Zoom", "Zoom");
		control(0x009a0910, "Abdeckung", "Privacy shutter");
		control(0x009a0911, "Blende", "Iris");
		item("Disabled", "Aus", "Off");
		item("Auto", "Automatisch", "Automatic");
		item("Auto Mode", "Automatisch", "Automatic");
		item("Manual Mode", "Manuell", "Manual");
		item("Shutter Priority Mode", "Zeitvorwahl", "Shutter priority");
		item("Aperture Priority Mode", "Automatisch", "Automatic");
	}

	private Names() {
	}

	static String of(Control c) {
		String[] words = c.key.startsWith("v4l2:") ? CONTROLS.get(c.id) : null;
		return words == null ? c.name : Ui.word(words[0], words[1]);
	}

	/** The current or given value as the menu shows it. */
	static String value(Control c, int v) {
		switch (c.type) {
		case Control.BOOLEAN:
			return v != 0 ? Ui.word("an", "on") : Ui.word("aus", "off");
		case Control.MENU:
		case Control.INTEGER_MENU: {
			String label = c.items.get(v);
			if (label == null) {
				return String.valueOf(v);
			}
			String[] words = ITEMS.get(label);
			return words == null ? label : Ui.word(words[0], words[1]);
		}
		case Control.BUTTON:
			return "";
		default:
			if (c.key.equals(CameraControls.ZOOM)) {
				// Kept in tenths.
				return String.format(Locale.ROOT, "%.1fx", v / 10f);
			}
			return String.valueOf(v);
		}
	}
}
