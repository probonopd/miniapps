/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minimirror;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import android.util.Range;
import android.view.Display;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.miniapps.ui.Ui;

/**
 * One camera's picture: the camera opened with camera2, its frames straight into a TextureView (the GPU scales,
 * turns and mirrors them; no frame passes through the app), its settings, and a line of text while there is no
 * picture. The screen has one for the whole screen and one for the picture in the picture.
 */
final class CameraView extends FrameLayout implements TextureView.SurfaceTextureListener {
	interface Host {
		boolean mirrored();

		/** The size to ask the camera for, out of what it offers (largest first). */
		Picture.Size size(CameraView view, List<Picture.Size> sizes);

		/** The settings of this view's camera, or their values, changed. */
		void changed(CameraView view);

		/** This view's camera runs and its driver's settings were looked for: the next camera may start. */
		void settled(CameraView view);

		/** The device nodes the other views' cameras use, so that this one does not take theirs. */
		Set<String> claimed(CameraView view);
	}

	private static final String TAG = "minimirror";
	/** No frame for this long while the picture should run: the camera stack lost the camera without a word. */
	private static final long STALL_MS = 4000;

	private final CameraManager cameras;
	private final Handler main;
	private final Host host;
	private final TextureView view;
	private final TextView status;
	private final CameraSettings settings;
	// All of it on the main thread, where the camera's callbacks arrive too.
	private String cameraId;
	private boolean active;
	private CameraDevice camera;
	// The open asked for last, answered or not. Answers to an earlier one are ignored: its error (as it was evicted)
	// would otherwise end the current one, and each eviction makes the camera available again, which would open it
	// again, round and round. While it is not answered, a second openCamera would evict it too.
	private CameraDevice.StateCallback current;
	private boolean opening;
	private CameraCaptureSession session;
	private CaptureRequest.Builder request;
	private CameraControls controls;
	private List<Picture.Size> sizes = Collections.emptyList();
	private int[][] fpsRanges;
	private Picture.Size size;
	private int rotation;
	private long lastFrame;
	private final Runnable watchdog = new Runnable() {
		@Override
		public void run() {
			// A USB camera plugged in or out can make the camera driver stop the one on the screen without telling.
			if (session != null && SystemClock.uptimeMillis() - lastFrame > STALL_MS) {
				Log.i(TAG, "camera " + cameraId + ": no frame for " + STALL_MS + " ms, opening it again");
				restart();
				return;
			}
			main.postDelayed(this, STALL_MS / 2);
		}
	};

	CameraView(Context context, CameraManager cameras, Handler main, String helper, SharedPreferences prefs,
			float textSp, Host host) {
		super(context);
		this.cameras = cameras;
		this.main = main;
		this.host = host;
		setBackgroundColor(Ui.BLACK);
		view = new TextureView(context);
		view.setSurfaceTextureListener(this);
		addView(view);
		status = Ui.text(context, textSp);
		status.setGravity(Gravity.CENTER);
		addView(status, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
		settings = new CameraSettings(helper, prefs, main, new CameraSettings.Listener() {
			@Override
			public void changed() {
				host.changed(CameraView.this);
			}

			@Override
			public void requestChanged() {
				repeat();
			}

			@Override
			public void settled() {
				host.settled(CameraView.this);
			}

			@Override
			public Set<String> claimed() {
				return host.claimed(CameraView.this);
			}

			@Override
			public void failed(String why) {
				Log.i(TAG, why);
				say(why);
				main.postDelayed(() -> say(""), STALL_MS);
			}
		});
	}

	String cameraId() {
		return cameraId;
	}

	boolean active() {
		return active;
	}

	CameraSettings settings() {
		return settings;
	}

	List<Picture.Size> sizes() {
		return sizes;
	}

	Picture.Size size() {
		return size;
	}

	/** Shows camera {@code id} from now on, until {@link #stop()}. */
	void show(String id) {
		if (active && id.equals(cameraId)) {
			return;
		}
		stop();
		cameraId = id;
		active = true;
		open();
	}

	/** Releases the camera at once: another app (a call) may want it. */
	void stop() {
		active = false;
		close();
		say("");
	}

	/** Opens the camera again with the current settings, as after choosing another size. */
	void restart() {
		close();
		open();
	}

	/** Opens the camera if it should run and is not open or on its way; called again when it becomes available. */
	void open() {
		if (!active || camera != null || opening) {
			return;
		}
		try {
			CameraCharacteristics c = cameras.getCameraCharacteristics(cameraId);
			controls = new CameraControls(c);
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
			current = new CameraDevice.StateCallback() {
				@Override
				public void onOpened(CameraDevice device) {
					if (this != current || !active) {
						device.close();
						return;
					}
					opening = false;
					camera = device;
					startPicture();
				}

				@Override
				public void onDisconnected(CameraDevice device) {
					// Unplugged, or taken by an app with a higher priority; availability brings it back.
					lost(this, device, Ui.word("Kamera getrennt", "Camera disconnected"));
				}

				@Override
				public void onError(CameraDevice device, int error) {
					Log.i(TAG, "camera " + cameraId + " error " + error);
					boolean busy = error == ERROR_CAMERA_IN_USE || error == ERROR_MAX_CAMERAS_IN_USE;
					lost(this, device, busy ? Ui.word("Die Kamera wird von einer anderen App benutzt",
							"Another app is using the camera") : Ui.word("Kamerafehler " + error, "Camera error " + error));
				}
			};
			cameras.openCamera(cameraId, current, main);
		} catch (CameraAccessException | IllegalArgumentException e) {
			opening = false;
			current = null;
			Log.i(TAG, "open " + cameraId + ": " + e);
			say(Ui.word("Kamera nicht verfügbar:\n", "Camera not available:\n") + e.getMessage());
		}
	}

	private void lost(CameraDevice.StateCallback from, CameraDevice device, String why) {
		device.close();
		if (from != current) {
			return;
		}
		close();
		say(why);
	}

	private void close() {
		// An open on its way is answered into nothing; the next open asks anew.
		current = null;
		opening = false;
		main.removeCallbacks(watchdog);
		settings.stop();
		request = null;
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
		size = host.size(this, sizes);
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
						request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
						for (Surface t : targets) {
							request.addTarget(t);
						}
						int[] fps = Picture.fpsRange(fpsRanges, size.fps);
						if (fps != null) {
							request.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, new Range<>(fps[0], fps[1]));
						}
						Log.i(TAG, "camera " + cameraId + ": showing " + size
								+ (fps == null ? "" : ", range " + fps[0] + "-" + fps[1]));
						say("");
						// Puts the saved settings into the request and starts it (requestChanged).
						settings.started(cameraId, controls);
						lastFrame = SystemClock.uptimeMillis();
						main.removeCallbacks(watchdog);
						main.postDelayed(watchdog, STALL_MS / 2);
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

	/** (Re)starts the repeating request with the current settings of Android's camera stack. */
	private void repeat() {
		if (session == null || request == null) {
			return;
		}
		settings.android().apply(request);
		try {
			session.setRepeatingRequest(request.build(), null, main);
		} catch (CameraAccessException | IllegalStateException e) {
			Log.i(TAG, "request: " + e);
			say(Ui.word("Kamerafehler: ", "Camera error: ") + e.getMessage());
		}
	}

	private int displayDegrees() {
		Display display = getDisplay();
		if (display == null) {
			return 0;
		}
		switch (display.getRotation()) {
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

	/** Upright, in its own proportions, as large as the view holds it, and turned around like a mirror if wanted. */
	void place() {
		int w = view.getWidth();
		int h = view.getHeight();
		if (size == null || w == 0 || h == 0) {
			return;
		}
		float[] f = Picture.fit(w, h, size.width, size.height, rotation);
		Matrix m = new Matrix();
		m.postScale(f[0], f[1], w / 2f, h / 2f);
		m.postRotate(rotation, w / 2f, h / 2f);
		if (host.mirrored()) {
			m.postScale(-1, 1, w / 2f, h / 2f);
		}
		view.setTransform(m);
	}

	void say(String text) {
		status.setText(text);
		status.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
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
		lastFrame = SystemClock.uptimeMillis();
	}
}
