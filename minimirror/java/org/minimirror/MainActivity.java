/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minimirror;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.miniapps.ui.ListPanel;
import org.miniapps.ui.Ui;

/**
 * The picture of the attached camera on the whole screen, as in a mirror, and with a second camera attached the
 * other one small in a corner (picture in picture). No sound. OK on the remote, or a tap, opens minitv's channel
 * list with the settings.
 */
public final class MainActivity extends Activity implements CameraView.Host {
	private static final String TAG = "minimirror";
	private static final int PERMISSION_REQUEST = 1;
	private static final long LIST_CLOSE_MS = 15000;
	private static final String PREF_MIRRORED = "mirrored";
	private static final String PREF_SIZE = "size";
	private static final String PREF_MAIN = "camera.main";
	/** The corner of the picture in the picture, an index into CORNERS; -1, the default, is off. */
	private static final String PREF_PIP = "pip";
	private static final int[] CORNERS = {Gravity.BOTTOM | Gravity.END, Gravity.BOTTOM | Gravity.START,
			Gravity.TOP | Gravity.START, Gravity.TOP | Gravity.END};
	/** The picture in the picture is this part of the screen's width. */
	private static final int PIP_PART = 4;
	/** Values an integer setting's own list offers, spread over its range. */
	private static final int CHOICES = 11;

	private final Handler main = new Handler(Looper.getMainLooper());
	private final Runnable closeList = this::closeList;
	private SharedPreferences prefs;
	private CameraManager cameras;
	private CameraView big;
	private CameraView pip;
	private ListPanel list;
	// The open list page: the main page (both null), the sizes, or the values of one setting.
	private List<Picture.Size> sizePage;
	private Control valuePage;
	private List<Integer> values;
	// The settings on the main page, in its order after the fixed rows.
	private List<Control> rows = Collections.emptyList();
	private int fixedRows;
	private int mainCursor;
	private boolean started;

	private final CameraManager.AvailabilityCallback availability = new CameraManager.AvailabilityCallback() {
		@Override
		public void onCameraAvailable(String id) {
			// Plugged in, or released by the app that held it (minicall during a call).
			if (started) {
				startCameras();
			}
		}
	};

	@Override
	protected void onCreate(Bundle state) {
		super.onCreate(state);
		getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
		prefs = getPreferences(Context.MODE_PRIVATE);
		cameras = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
		String helper = getApplicationInfo().nativeLibraryDir + "/libv4l2ctl.so";
		FrameLayout screen = new FrameLayout(this);
		screen.setBackgroundColor(Ui.BLACK);
		big = new CameraView(this, cameras, main, helper, prefs, 28, this);
		screen.addView(big);
		pip = new CameraView(this, cameras, main, helper, prefs, 14, this);
		// A thin frame sets the small picture apart from the big one.
		GradientDrawable frame = new GradientDrawable();
		frame.setStroke(2, Ui.TEXT_DIM);
		pip.setForeground(frame);
		pip.setVisibility(View.GONE);
		DisplayMetrics screenSize = getResources().getDisplayMetrics();
		int pipWidth = screenSize.widthPixels / PIP_PART;
		FrameLayout.LayoutParams pipParams = new FrameLayout.LayoutParams(pipWidth, pipWidth * 9 / 16);
		int gap = Math.round(Ui.gap(screenSize.widthPixels, screenSize.heightPixels));
		pipParams.setMargins(gap, gap, gap, gap);
		screen.addView(pip, pipParams);
		list = new ListPanel(this, this::chosen);
		screen.addView(list, new FrameLayout.LayoutParams(screenSize.widthPixels * 2 / 5,
				ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START));
		screen.setOnClickListener(v -> {
			if (list.isOpen()) {
				closeList();
			} else {
				showMenu();
			}
		});
		// Only for taps: the remote's keys come to onKeyDown. Clickable would make it focusable on a TV, and then the
		// key-up of OK would click it and close the list that the key-down just changed.
		screen.setFocusable(false);
		setContentView(screen);
	}

	@Override
	protected void onStart() {
		super.onStart();
		started = true;
		hideBars();
		cameras.registerAvailabilityCallback(availability, main);
		if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
			startCameras();
		} else {
			requestPermissions(new String[] {Manifest.permission.CAMERA}, PERMISSION_REQUEST);
		}
	}

	// These flags are what Android 7 has; WindowInsetsController came with Android 11.
	@SuppressWarnings("deprecation")
	private void hideBars() {
		getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
				| View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
	}

	@Override
	protected void onDestroy() {
		big.settings().destroy();
		pip.settings().destroy();
		super.onDestroy();
	}

	@Override
	protected void onStop() {
		super.onStop();
		// The cameras are free for other apps (a call) as soon as the mirror is not on the screen.
		started = false;
		cameras.unregisterAvailabilityCallback(availability);
		main.removeCallbacksAndMessages(null);
		big.stop();
		pip.stop();
		pip.setVisibility(View.GONE);
	}

	@Override
	public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
		if (requestCode != PERMISSION_REQUEST || !started) {
			return;
		}
		if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
			startCameras();
		} else {
			big.say(Ui.word("minimirror darf die Kamera nicht benutzen", "minimirror may not use the camera"));
		}
	}

	// -- cameras

	private List<String> cameraIds() {
		try {
			return Arrays.asList(cameras.getCameraIdList());
		} catch (CameraAccessException e) {
			Log.i(TAG, "camera list: " + e);
			return Collections.emptyList();
		}
	}

	/** The camera for the whole screen: the one chosen last, else an attached (USB) one, else the front camera. */
	private String pickMain(List<String> ids) {
		String chosen = prefs.getString(PREF_MAIN, null);
		if (ids.contains(chosen)) {
			return chosen;
		}
		String first = null;
		for (String id : ids) {
			try {
				Integer facing = cameras.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
				if (facing != null && facing == CameraCharacteristics.LENS_FACING_EXTERNAL) {
					return id;
				}
				if (first == null || (facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT)) {
					first = id;
				}
			} catch (CameraAccessException | IllegalArgumentException e) {
				Log.i(TAG, "camera " + id + ": " + e);
			}
		}
		return first;
	}

	/** The next camera after {@code id}. */
	private static String other(List<String> ids, String id) {
		return ids.get((ids.indexOf(id) + 1) % ids.size());
	}

	/** The camera for the small picture, when it is on: the next one after the big one's. */
	private String pickPip(List<String> ids, String bigId) {
		return ids.size() < 2 || pipCorner() < 0 ? null : other(ids, bigId);
	}

	/**
	 * Shows the cameras as they should be: the big one first; the small one only after the big one's settings were
	 * looked for (see settled), so that each finds its own device node while only it streams.
	 */
	private void startCameras() {
		if (!started || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
			return;
		}
		List<String> ids = cameraIds();
		String bigId = pickMain(ids);
		if (bigId == null) {
			big.stop();
			pip.stop();
			pip.setVisibility(View.GONE);
			big.say(Ui.word("Keine Kamera angeschlossen", "No camera attached"));
			return;
		}
		big.show(bigId);
		big.open();
		String pipId = pickPip(ids, bigId);
		if (pipId == null) {
			pip.stop();
			pip.setVisibility(View.GONE);
		} else if (pip.active()) {
			pip.open();
		}
	}

	private void startPip() {
		String pipId = pickPip(cameraIds(), big.cameraId());
		if (pipId == null || !started) {
			return;
		}
		FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) pip.getLayoutParams();
		params.gravity = CORNERS[pipCorner()];
		pip.setLayoutParams(params);
		pip.setVisibility(View.VISIBLE);
		pip.show(pipId);
	}

	private int pipCorner() {
		// Off unless asked for: a second camera may be attached for another purpose (a call).
		return prefs.getInt(PREF_PIP, -1);
	}

	/** The small picture becomes the big one and the other way round; without it, the other camera is shown. */
	private void swap() {
		List<String> ids = cameraIds();
		if (ids.size() < 2 || big.cameraId() == null) {
			return;
		}
		prefs.edit().putString(PREF_MAIN, other(ids, big.cameraId())).remove(PREF_SIZE).apply();
		pip.stop();
		big.stop();
		startCameras();
	}

	@Override
	public boolean mirrored() {
		return prefs.getBoolean(PREF_MIRRORED, true);
	}

	@Override
	public Picture.Size size(CameraView view, List<Picture.Size> sizes) {
		return view == big ? Picture.best(sizes, prefs.getString(PREF_SIZE, null))
				: Picture.small(sizes, pip.getWidth());
	}

	@Override
	public void changed(CameraView view) {
		if (view == big && list.isOpen()) {
			refreshList();
		}
	}

	@Override
	public void settled(CameraView view) {
		if (view == big && !pip.active()) {
			startPip();
		}
	}

	@Override
	public Set<String> claimed(CameraView view) {
		Set<String> out = new HashSet<>();
		CameraView other = view == big ? pip : big;
		if (other.active() && other.settings().devicePath() != null) {
			out.add(other.settings().devicePath());
		}
		return out;
	}

	/** The name of the camera on the whole screen, as its driver gives it, or Android's number for it. */
	private String bigName() {
		String name = big.settings().deviceName();
		return name != null ? name : Ui.word("Kamera ", "Camera ") + big.cameraId();
	}

	private static String corner(int index) {
		switch (index) {
		case 0:
			return Ui.word("unten rechts", "bottom right");
		case 1:
			return Ui.word("unten links", "bottom left");
		case 2:
			return Ui.word("oben links", "top left");
		case 3:
			return Ui.word("oben rechts", "top right");
		default:
			return Ui.word("aus", "off");
		}
	}

	/** Off, then each corner in turn. */
	private void nextCorner(int direction) {
		int now = pipCorner();
		int next = (now + 1 + direction + CORNERS.length + 1) % (CORNERS.length + 1) - 1;
		prefs.edit().putInt(PREF_PIP, next).apply();
		if (next < 0) {
			pip.stop();
			pip.setVisibility(View.GONE);
		} else if (pip.active()) {
			FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) pip.getLayoutParams();
			params.gravity = CORNERS[next];
			pip.setLayoutParams(params);
		} else {
			startPip();
		}
		refreshList();
	}

	// -- menu

	private void showMenu() {
		boolean back = sizePage != null || valuePage != null;
		sizePage = null;
		valuePage = null;
		// Back from a sub page onto the row that led there.
		refreshList(back ? mainCursor : 0);
		keepListOpen();
	}

	/**
	 * The rows of the page that is open: mirroring, resolution, the picture in the picture and swapping when there
	 * are two cameras, then every setting of the big picture's camera with its value, then a reset;
	 * or the sizes; or the values of one setting.
	 */
	private void refreshList() {
		refreshList(list.isOpen() ? list.cursor() : 0);
	}

	private void refreshList(int cursor) {
		List<String> texts = new ArrayList<>();
		List<String> details = new ArrayList<>();
		if (sizePage != null) {
			for (Picture.Size s : sizePage) {
				texts.add(s.toString());
				details.add(null);
			}
		} else if (valuePage != null) {
			for (int v : values) {
				texts.add(Names.value(valuePage, v) + (v == valuePage.def ? Ui.word(" (Standard)", " (default)") : ""));
				details.add(null);
			}
		} else {
			texts.add(prefs.getBoolean(PREF_MIRRORED, true) ? Ui.word("Spiegelbild: an", "Mirrored: on")
					: Ui.word("Spiegelbild: aus", "Mirrored: off"));
			details.add(null);
			Picture.Size size = big.size();
			texts.add(Ui.word("Auflösung: ", "Resolution: ") + (size == null ? "-" : size.width + " x " + size.height));
			details.add(null);
			fixedRows = 2;
			if (cameraIds().size() > 1) {
				texts.add(Ui.word("Bild im Bild: ", "Picture in picture: ") + corner(pipCorner()));
				details.add(Ui.word("Links/Rechts ändert", "Left/Right changes"));
				texts.add(pipCorner() < 0 ? Ui.word("Andere Kamera", "Other camera")
						: Ui.word("Kameras tauschen", "Swap cameras"));
				details.add(null);
				fixedRows = 4;
			}
			rows = big.settings().controls();
			if (!rows.isEmpty()) {
				// The settings below are the big picture's camera's.
				details.set(1, bigName());
			}
			for (Control c : rows) {
				String value = Names.value(c, c.value);
				texts.add(Names.of(c) + (value.isEmpty() ? "" : ": " + value));
				details.add(detail(c));
			}
			if (!rows.isEmpty()) {
				texts.add(Ui.word("Alles zurücksetzen", "Reset everything"));
				details.add(null);
			}
		}
		list.open(texts, details, Math.min(cursor, texts.size() - 1));
	}

	/** The second line of a setting while it is selected: what can be done with it, or why not. */
	private static String detail(Control c) {
		if (c.readOnly()) {
			return Ui.word("Nur anzeigen", "Read only");
		}
		if (c.inactive()) {
			return Ui.word("Wird gerade automatisch geregelt", "Set automatically now");
		}
		switch (c.type) {
		case Control.BUTTON:
			return Ui.word("OK führt es aus", "OK runs it");
		case Control.INTEGER:
			return Names.value(c, c.min) + " - " + Names.value(c, c.max) + Ui.word(", Standard ", ", default ")
					+ Names.value(c, c.def) + Ui.word("; Links/Rechts ändert", "; Left/Right changes");
		default:
			return Ui.word("Links/Rechts ändert", "Left/Right changes");
		}
	}

	private void showSizes() {
		if (big.sizes().isEmpty()) {
			return;
		}
		mainCursor = list.cursor();
		sizePage = big.sizes();
		refreshList(Math.max(0, sizePage.indexOf(big.size())));
		keepListOpen();
	}

	private void showValues(Control c) {
		mainCursor = list.cursor();
		valuePage = c;
		if (c.isMenu()) {
			values = new ArrayList<>(c.items.keySet());
		} else {
			values = c.choices(CHOICES);
		}
		refreshList(Math.max(0, values.indexOf(c.value)));
		keepListOpen();
	}

	/** The setting on the main page's row {@code index}, or null for the fixed rows and the reset. */
	private Control rowControl(int index) {
		int i = index - fixedRows;
		return sizePage == null && valuePage == null && i >= 0 && i < rows.size() ? rows.get(i) : null;
	}

	private void chosen(int index) {
		if (sizePage != null) {
			prefs.edit().putString(PREF_SIZE, sizePage.get(index).key()).apply();
			closeList();
			big.restart();
			return;
		}
		if (valuePage != null) {
			big.settings().set(valuePage, values.get(index));
			showMenu();
			return;
		}
		if (index == 0) {
			prefs.edit().putBoolean(PREF_MIRRORED, !prefs.getBoolean(PREF_MIRRORED, true)).apply();
			big.place();
			pip.place();
			refreshList();
		} else if (index == 1) {
			showSizes();
		} else if (fixedRows > 2 && index == 2) {
			nextCorner(1);
		} else if (fixedRows > 2 && index == 3) {
			closeList();
			swap();
		} else if (index == rows.size() + fixedRows) {
			big.settings().reset();
		} else {
			Control c = rowControl(index);
			if (c.readOnly()) {
				return;
			}
			if (c.type == Control.BUTTON) {
				big.settings().set(c, 1);
			} else if (c.type == Control.BOOLEAN) {
				big.settings().set(c, c.next(1));
			} else {
				showValues(c);
			}
		}
	}

	/** Left or Right on a setting of the main page changes it in place. */
	private boolean adjust(int direction) {
		if (sizePage == null && valuePage == null && fixedRows > 2 && list.cursor() == 2) {
			nextCorner(direction);
			return true;
		}
		Control c = rowControl(list.cursor());
		if (c == null || c.readOnly() || c.type == Control.BUTTON) {
			return false;
		}
		int v = c.next(direction);
		if (v != c.value) {
			big.settings().set(c, v);
		}
		return true;
	}

	private void keepListOpen() {
		main.removeCallbacks(closeList);
		main.postDelayed(closeList, LIST_CLOSE_MS);
	}

	private void closeList() {
		main.removeCallbacks(closeList);
		sizePage = null;
		valuePage = null;
		list.close();
	}

	@Override
	public void onBackPressed() {
		if (list.isOpen()) {
			if (sizePage != null || valuePage != null) {
				showMenu();
			} else {
				closeList();
			}
			return;
		}
		super.onBackPressed();
	}

	@Override
	public boolean onKeyDown(int keyCode, KeyEvent event) {
		boolean ok = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
				|| keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER;
		// As minitv's channel list: Up and Down move, OK chooses; Back comes through onBackPressed.
		if (list.isOpen()) {
			if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
				list.move(keyCode == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1);
				keepListOpen();
				return true;
			}
			if (ok) {
				chosen(list.cursor());
				keepListOpen();
				return true;
			}
			if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
				adjust(keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
				keepListOpen();
				return true;
			}
			if (keyCode == KeyEvent.KEYCODE_MENU) {
				closeList();
				return true;
			}
		} else if (ok || keyCode == KeyEvent.KEYCODE_MENU) {
			showMenu();
			return true;
		}
		return super.onKeyDown(keyCode, event);
	}

	@Override
	public boolean dispatchTouchEvent(MotionEvent event) {
		if (list.isOpen()) {
			keepListOpen();
		}
		return super.dispatchTouchEvent(event);
	}
}
