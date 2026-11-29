/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minimirror;

import android.graphics.Rect;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureRequest;
import android.util.Range;
import java.util.ArrayList;
import java.util.List;
import org.miniapps.ui.Ui;

/**
 * The settings Android's camera stack offers for a camera: digital zoom, exposure compensation, white balance,
 * focus, anti-flicker and effects, each only when the camera has more than one choice for it. A USB camera's own
 * controls come through {@link V4l2} instead; on a device whose camera driver passes them on, both appear.
 */
final class CameraControls {
	static final String ZOOM = "c2:zoom";
	private static final String EXPOSURE = "c2:exposure";
	private static final String WHITE_BALANCE = "c2:awb";
	private static final String FOCUS = "c2:af";
	private static final String ANTIBANDING = "c2:antibanding";
	private static final String EFFECT = "c2:effect";

	private final List<Control> controls = new ArrayList<>();
	private final Rect sensor;

	CameraControls(CameraCharacteristics c) {
		sensor = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
		Float zoom = c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
		if (zoom != null && zoom > 1 && sensor != null) {
			// In tenths: 10 is the whole picture.
			controls.add(new Control(ZOOM, 0, Control.INTEGER, 10, (int) (zoom * 10), 1, 10, 10, 0,
					Ui.word("Digitalzoom", "Digital zoom")));
		}
		Range<Integer> ev = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
		if (ev != null && ev.getLower() < ev.getUpper()) {
			controls.add(new Control(EXPOSURE, 0, Control.INTEGER, ev.getLower(), ev.getUpper(), 1, 0, 0, 0,
					Ui.word("Belichtungskorrektur", "Exposure compensation")));
		}
		menu(WHITE_BALANCE, Ui.word("Weißabgleich", "White balance"),
				c.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES), CameraMetadata.CONTROL_AWB_MODE_AUTO,
				new String[][] {{"Aus", "Off"}, {"Automatisch", "Automatic"}, {"Glühlampe", "Incandescent"},
						{"Leuchtstoffröhre", "Fluorescent"}, {"Warme Leuchtstoffröhre", "Warm fluorescent"},
						{"Tageslicht", "Daylight"}, {"Bewölkt", "Cloudy"}, {"Dämmerung", "Twilight"},
						{"Schatten", "Shade"}});
		menu(FOCUS, Ui.word("Fokus", "Focus"), c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES),
				CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO,
				new String[][] {{"Fest", "Fixed"}, {"Automatisch", "Automatic"}, {"Nah", "Close-up"},
						{"Laufend (Video)", "Continuous (video)"}, {"Laufend (Foto)", "Continuous (photo)"},
						{"Erweiterte Schärfentiefe", "Extended depth of field"}});
		menu(ANTIBANDING, Ui.word("Gegen Flimmern", "Against flicker"),
				c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES),
				CameraMetadata.CONTROL_AE_ANTIBANDING_MODE_AUTO,
				new String[][] {{"Aus", "Off"}, {"50 Hz", "50 Hz"}, {"60 Hz", "60 Hz"}, {"Automatisch", "Automatic"}});
		menu(EFFECT, Ui.word("Effekt", "Effect"), c.get(CameraCharacteristics.CONTROL_AVAILABLE_EFFECTS),
				CameraMetadata.CONTROL_EFFECT_MODE_OFF,
				new String[][] {{"Keiner", "None"}, {"Schwarzweiß", "Black and white"}, {"Negativ", "Negative"},
						{"Solarisation", "Solarize"}, {"Sepia", "Sepia"}, {"Posterisation", "Posterize"},
						{"Weiße Tafel", "Whiteboard"}, {"Schwarze Tafel", "Blackboard"}, {"Aqua", "Aqua"}});
	}

	/** A choice among the camera's modes, when it has more than one; the labels are indexed by the mode's value. */
	private void menu(String key, String name, int[] modes, int preferred, String[][] labels) {
		if (modes == null || modes.length < 2) {
			return;
		}
		int def = modes[0];
		for (int m : modes) {
			if (m == preferred) {
				def = m;
			}
		}
		Control c = new Control(key, 0, Control.MENU, 0, 0, 1, def, def, 0, name);
		for (int m : modes) {
			c.items.put(m, m >= 0 && m < labels.length ? Ui.word(labels[m][0], labels[m][1]) : String.valueOf(m));
		}
		controls.add(c);
	}

	List<Control> controls() {
		return controls;
	}

	/** Puts the current values into a request; the screen's repeating request is built anew after each change. */
	void apply(CaptureRequest.Builder request) {
		for (Control c : controls) {
			switch (c.key) {
			case ZOOM: {
				float zoom = c.value / 10f;
				int w = Math.round(sensor.width() / zoom);
				int h = Math.round(sensor.height() / zoom);
				int x = sensor.left + (sensor.width() - w) / 2;
				int y = sensor.top + (sensor.height() - h) / 2;
				request.set(CaptureRequest.SCALER_CROP_REGION, new Rect(x, y, x + w, y + h));
				break;
			}
			case EXPOSURE:
				request.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, c.value);
				break;
			case WHITE_BALANCE:
				request.set(CaptureRequest.CONTROL_AWB_MODE, c.value);
				break;
			case FOCUS:
				request.set(CaptureRequest.CONTROL_AF_MODE, c.value);
				break;
			case ANTIBANDING:
				request.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, c.value);
				break;
			case EFFECT:
				request.set(CaptureRequest.CONTROL_EFFECT_MODE, c.value);
				break;
			default:
				throw new IllegalStateException(c.key);
			}
		}
	}
}
