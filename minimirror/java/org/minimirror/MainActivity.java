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
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.Range;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.miniapps.ui.ListPanel;
import org.miniapps.ui.Ui;

/**
 * The picture of the attached camera on the whole screen, as in a mirror: nothing else. The frames go from the
 * camera straight into a TextureView, so the GPU scales and turns them and no frame passes through the app; there is
 * no sound. OK on the remote, or a tap, opens minitv's channel list with the settings.
 */
public final class MainActivity extends Activity implements TextureView.SurfaceTextureListener {
	private static final String TAG = "minimirror";
	private static final int PERMISSION_REQUEST = 1;
	private static final long LIST_CLOSE_MS = 15000;
	private static final String PREF_MIRRORED = "mirrored";
	private static final String PREF_SIZE = "size";

	private final Handler main = new Handler(Looper.getMainLooper());
	private final Runnable closeList = this::closeList;
	private SharedPreferences prefs;
	private CameraManager cameras;
	private TextureView view;
	private TextView message;
	private ListPanel list;
	// The open list page: null for the main page, else the sizes.
	private List<Picture.Size> sizePage;
	private boolean started;

	// The camera in use; all of it on the main thread, where its callbacks arrive too.
	private String cameraId;
	private CameraDevice camera;
	// Asked for and not answered yet: a second openCamera would evict the first, and each eviction makes the camera
	// available again, which would open it again, round and round.
	private boolean opening;
	private CameraCaptureSession session;
	private List<Picture.Size> sizes = Collections.emptyList();
	private int[][] fpsRanges;
	private Picture.Size size;
	private int rotation;

	private final CameraManager.AvailabilityCallback availability = new CameraManager.AvailabilityCallback() {
		@Override
		public void onCameraAvailable(String id) {
			// Plugged in, or released by the app that held it (minicall during a call).
			if (started && camera == null && !opening) {
				open();
			}
		}
	};

	@Override
	protected void onCreate(Bundle state) {
		super.onCreate(state);
		getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
		prefs = getPreferences(Context.MODE_PRIVATE);
		cameras = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
		FrameLayout screen = new FrameLayout(this);
		screen.setBackgroundColor(Ui.BLACK);
		view = new TextureView(this);
		view.setSurfaceTextureListener(this);
		screen.addView(view);
		message = Ui.text(this, 28);
		message.setGravity(Gravity.CENTER);
		screen.addView(message, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.MATCH_PARENT));
		list = new ListPanel(this, this::chosen);
		screen.addView(list, new FrameLayout.LayoutParams(getResources().getDisplayMetrics().widthPixels * 2 / 5,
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
			open();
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
	protected void onStop() {
		super.onStop();
		// The camera is free for other apps (a call) as soon as the mirror is not on the screen.
		started = false;
		cameras.unregisterAvailabilityCallback(availability);
		main.removeCallbacksAndMessages(null);
		close();
	}

	@Override
	public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
		if (requestCode != PERMISSION_REQUEST || !started) {
			return;
		}
		if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
			open();
		} else {
			say(Ui.word("minimirror darf die Kamera nicht benutzen", "minimirror may not use the camera"));
		}
	}

	// -- camera

	/** The camera to show: an attached (USB) one before the device's own, as that is why it was plugged in. */
	private String pickCamera() throws CameraAccessException {
		String first = null;
		for (String id : cameras.getCameraIdList()) {
			Integer facing = cameras.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
			if (facing != null && facing == CameraCharacteristics.LENS_FACING_EXTERNAL) {
				return id;
			}
			if (first == null || (facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT)) {
				first = id;
			}
		}
		return first;
	}

	private void open() {
		if (camera != null || opening || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
			return;
		}
		try {
			cameraId = pickCamera();
			if (cameraId == null) {
				say(Ui.word("Keine Kamera angeschlossen", "No camera attached"));
				return;
			}
			CameraCharacteristics c = cameras.getCameraCharacteristics(cameraId);
			StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
			List<Picture.Size> offered = new ArrayList<>();
			for (android.util.Size s : map.getOutputSizes(SurfaceTexture.class)) {
				offered.add(new Picture.Size(s.getWidth(), s.getHeight(),
						Picture.fps(map.getOutputMinFrameDuration(SurfaceTexture.class, s))));
			}
			sizes = Picture.sorted(offered);
			Range<Integer>[] ranges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
			fpsRanges = new int[ranges == null ? 0 : ranges.length][];
			for (int i = 0; i < fpsRanges.length; i++) {
				fpsRanges[i] = new int[] {ranges[i].getLower(), ranges[i].getUpper()};
			}
			Integer sensor = c.get(CameraCharacteristics.SENSOR_ORIENTATION);
			Integer facing = c.get(CameraCharacteristics.LENS_FACING);
			rotation = Picture.rotation(sensor == null ? 0 : sensor, displayDegrees(),
					facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT);
			say(Ui.word("Kamera wird geöffnet ...", "Opening the camera ..."));
			opening = true;
			cameras.openCamera(cameraId, new CameraDevice.StateCallback() {
				@Override
				public void onOpened(CameraDevice device) {
					opening = false;
					if (!started) {
						device.close();
						return;
					}
					camera = device;
					startPicture();
				}

				@Override
				public void onDisconnected(CameraDevice device) {
					// Unplugged, or taken by an app with a higher priority; availability brings it back.
					lost(device, Ui.word("Kamera getrennt", "Camera disconnected"));
				}

				@Override
				public void onError(CameraDevice device, int error) {
					Log.i(TAG, "camera error " + error);
					boolean busy = error == ERROR_CAMERA_IN_USE || error == ERROR_MAX_CAMERAS_IN_USE;
					lost(device, busy ? Ui.word("Die Kamera wird von einer anderen App benutzt",
							"Another app is using the camera") : Ui.word("Kamerafehler " + error, "Camera error " + error));
				}
			}, main);
		} catch (CameraAccessException | IllegalArgumentException e) {
			opening = false;
			Log.i(TAG, "open: " + e);
			say(Ui.word("Kamera nicht verfügbar:\n", "Camera not available:\n") + e.getMessage());
		}
	}

	private void lost(CameraDevice device, String why) {
		opening = false;
		device.close();
		if (device == camera) {
			camera = null;
			session = null;
		}
		say(why);
	}

	private void close() {
		if (session != null) {
			session.close();
			session = null;
		}
		if (camera != null) {
			camera.close();
			camera = null;
		}
	}

	// SessionConfiguration came with Android 9; this one is there from Android 7 on.
	@SuppressWarnings("deprecation")
	private static void createSession(CameraDevice device, List<Surface> targets,
			CameraCaptureSession.StateCallback callback, Handler handler) throws CameraAccessException {
		device.createCaptureSession(targets, callback, handler);
	}

	/** Starts the frames once both the camera and the view's surface are there; each calls it when it is ready. */
	private void startPicture() {
		SurfaceTexture texture = view.getSurfaceTexture();
		if (camera == null || texture == null) {
			return;
		}
		size = Picture.best(sizes, prefs.getString(PREF_SIZE, null));
		texture.setDefaultBufferSize(size.width, size.height);
		place();
		Surface surface = new Surface(texture);
		// A list of targets, so that a recorder's surface can join the screen's later.
		List<Surface> targets = Collections.singletonList(surface);
		CameraDevice device = camera;
		try {
			createSession(device, targets, new CameraCaptureSession.StateCallback() {
				@Override
				public void onConfigured(CameraCaptureSession s) {
					if (device != camera) {
						s.close();
						return;
					}
					session = s;
					try {
						CaptureRequest.Builder request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
						for (Surface t : targets) {
							request.addTarget(t);
						}
						int[] fps = Picture.fpsRange(fpsRanges, size.fps);
						if (fps != null) {
							request.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, new Range<>(fps[0], fps[1]));
						}
						s.setRepeatingRequest(request.build(), null, main);
						Log.i(TAG, "showing " + size + (fps == null ? "" : ", range " + fps[0] + "-" + fps[1]));
						say("");
					} catch (CameraAccessException | IllegalStateException e) {
						Log.i(TAG, "request: " + e);
						say(Ui.word("Kamerafehler: ", "Camera error: ") + e.getMessage());
					}
				}

				@Override
				public void onConfigureFailed(CameraCaptureSession s) {
					say(Ui.word("Die Kamera liefert " + size.key() + " nicht", "The camera does not deliver " + size.key()));
				}
			}, main);
		} catch (CameraAccessException | IllegalStateException e) {
			Log.i(TAG, "session: " + e);
			say(Ui.word("Kamerafehler: ", "Camera error: ") + e.getMessage());
		}
	}

	/** Restarts the frames with the current settings, as after choosing another size. */
	private void restart() {
		close();
		open();
	}

	// Activity.getDisplay() came with Android 11.
	@SuppressWarnings("deprecation")
	private int displayDegrees() {
		switch (getWindowManager().getDefaultDisplay().getRotation()) {
		case Surface.ROTATION_90:
			return 90;
		case Surface.ROTATION_180:
			return 180;
		case Surface.ROTATION_270:
			return 270;
		default:
			return 0;
		}
	}

	/** Upright, in its own proportions, as large as the screen holds it, and turned around like a mirror if wanted. */
	private void place() {
		int w = view.getWidth();
		int h = view.getHeight();
		if (size == null || w == 0 || h == 0) {
			return;
		}
		float[] f = Picture.fit(w, h, size.width, size.height, rotation);
		Matrix m = new Matrix();
		m.postScale(f[0], f[1], w / 2f, h / 2f);
		m.postRotate(rotation, w / 2f, h / 2f);
		if (prefs.getBoolean(PREF_MIRRORED, true)) {
			m.postScale(-1, 1, w / 2f, h / 2f);
		}
		view.setTransform(m);
	}

	private void say(String text) {
		message.setText(text);
		message.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
	}

	@Override
	public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
		startPicture();
	}

	@Override
	public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {
		place();
	}

	@Override
	public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
		close();
		return true;
	}

	@Override
	public void onSurfaceTextureUpdated(SurfaceTexture texture) {
	}

	// -- menu

	private void showMenu() {
		sizePage = null;
		List<String> rows = new ArrayList<>();
		rows.add(prefs.getBoolean(PREF_MIRRORED, true) ? Ui.word("Spiegelbild: an", "Mirrored: on")
				: Ui.word("Spiegelbild: aus", "Mirrored: off"));
		rows.add(Ui.word("Auflösung: ", "Resolution: ") + (size == null ? "-" : size.width + " x " + size.height));
		list.open(rows, null, 0);
		keepListOpen();
	}

	private void showSizes() {
		if (sizes.isEmpty()) {
			return;
		}
		sizePage = sizes;
		List<String> rows = new ArrayList<>();
		for (Picture.Size s : sizes) {
			rows.add(s.toString());
		}
		list.open(rows, null, size == null ? 0 : Math.max(0, sizes.indexOf(size)));
		keepListOpen();
	}

	private void chosen(int index) {
		if (sizePage != null) {
			prefs.edit().putString(PREF_SIZE, sizePage.get(index).key()).apply();
			closeList();
			restart();
		} else if (index == 0) {
			prefs.edit().putBoolean(PREF_MIRRORED, !prefs.getBoolean(PREF_MIRRORED, true)).apply();
			place();
			showMenu();
		} else {
			showSizes();
		}
	}

	private void keepListOpen() {
		main.removeCallbacks(closeList);
		main.postDelayed(closeList, LIST_CLOSE_MS);
	}

	private void closeList() {
		main.removeCallbacks(closeList);
		sizePage = null;
		list.close();
	}

	@Override
	public void onBackPressed() {
		if (list.isOpen()) {
			if (sizePage != null) {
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
