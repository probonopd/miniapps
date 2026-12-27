/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicall;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;

/** The call: the far end as large as fits and one button to hang up; the own picture is not shown. */
public final class CallActivity extends Activity implements CallService.Listener, VideoBridge.Display {
	private final Handler main = new Handler(Looper.getMainLooper());
	private FrameLayout root;
	private SurfaceView remote;
	private TextureView self;
	private TextView status;
	private int remoteW = 4, remoteH = 3;
	private android.view.ScaleGestureDetector scale;
	private android.view.GestureDetector moveTap;
	private float zoom = 1f, panX, panY;

	@Override
	protected void onCreate(Bundle state) {
		super.onCreate(state);
		showOverEverything();

		root = new FrameLayout(this);
		root.setBackgroundColor(Color.BLACK);

		remote = new SurfaceView(this);
		root.addView(remote, new FrameLayout.LayoutParams(1, 1, Gravity.CENTER));
		remote.getHolder().addCallback(new SurfaceHolder.Callback() {
			@Override
			public void surfaceCreated(SurfaceHolder h) {
				VideoBridge v = video();
				if (v != null) v.setRemoteSurface(h.getSurface(), CallActivity.this);
			}

			@Override
			public void surfaceChanged(SurfaceHolder h, int format, int w, int hgt) {
				// The decoder scales to whatever size the surface has.
			}

			@Override
			public void surfaceDestroyed(SurfaceHolder h) {
				VideoBridge v = video();
				if (v != null) v.setRemoteSurface(null, null);
			}
		});

		CallService svc = CallService.get();
		// Babyphone: this phone sends no picture, so there is nothing to show of it.
		if (svc != null && svc.settings() != null && svc.settings().selfView && !svc.babyphone()) addSelfView();

		status = new TextView(this);
		status.setTextColor(Color.WHITE);
		status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
		status.setShadowLayer(4, 0, 0, Color.BLACK);
		FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
				FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
		tp.setMargins(dp(20), dp(16), dp(20), dp(16));
		root.addView(status, tp);

		Button hangup = new Button(this);
		hangup.setText(Tv.w("Auflegen", "Hang up"));
		hangup.setAllCaps(false);
		hangup.setTextColor(Color.WHITE);
		hangup.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
		GradientDrawable red = new GradientDrawable();
		red.setCornerRadius(dp(36));
		red.setColor(0xffd32f2f);
		hangup.setBackground(red);
		hangup.setOnClickListener(v -> {
			CallService s = CallService.get();
			if (s != null) s.hangup();
			finish();
		});
		FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(dp(220), dp(72),
				Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
		bp.setMargins(0, 0, 0, dp(20));
		root.addView(hangup, bp);

		root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> layoutRemote());

		// Pinch to zoom the FAR end's camera onto a person (the picture shown here); the far device does the crop in
		// its GPU before it encodes, so it costs no CPU and no bandwidth there. Two fingers pinch to zoom (1x to 4x),
		// one finger drags to move the cut-out while zoomed, a double tap goes back to the full picture. The hang-up
		// button, a single tap, still works because it consumes its own touch.
		scale = new android.view.ScaleGestureDetector(this, new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
			@Override
			public boolean onScale(android.view.ScaleGestureDetector d) {
				zoom = Math.max(1f, Math.min(4f, zoom * d.getScaleFactor()));
				applyZoom();
				return true;
			}
		});
		moveTap = new android.view.GestureDetector(this, new android.view.GestureDetector.SimpleOnGestureListener() {
			@Override
			public boolean onScroll(android.view.MotionEvent e1, android.view.MotionEvent e2, float dx, float dy) {
				if (zoom <= 1f || scale.isInProgress()) {
					return false;
				}
				int w = Math.max(1, root.getWidth()), h = Math.max(1, root.getHeight());
				// Drag the picture with the finger: it follows the finger (dx, dy are previous-minus-current, and
				// GL's y points up, so the finger-follow signs are -dx and +dy).
				panX -= dx * 2f / w;
				panY += dy * 2f / h;
				applyZoom();
				return true;
			}

			@Override
			public boolean onDoubleTap(android.view.MotionEvent e) {
				zoom = 1f;
				panX = 0f;
				panY = 0f;
				applyZoom();
				return true;
			}
		});
		root.setOnTouchListener((v, e) -> {
			scale.onTouchEvent(e);
			moveTap.onTouchEvent(e);
			return true;
		});
		setContentView(root);
	}

	private void applyZoom() {
		CallService s = CallService.get();
		if (s != null) {
			// Zooms the far end's camera (the picture shown here), e.g. onto a person across the room.
			s.setRemoteZoom(zoom, panX, panY);
		}
	}

	@Override
	protected void onResume() {
		super.onResume();
		CallService s = CallService.get();
		if (s == null || s.state() == CallService.State.IDLE) {
			finish();
			return;
		}
		// An incoming call may have found the service without camera and microphone, see ForegroundActivity.
		CallService.start(this, new Intent(this, CallService.class).setAction(CallService.ACTION_FOREGROUND));
		s.setListener(this);
		// The far camera starts at its own zoom each call; the pinch here drives it from 1x.
		zoom = 1f;
		panX = 0f;
		panY = 0f;
		onStateChanged();
	}

	@Override
	protected void onPause() {
		CallService s = CallService.get();
		if (s != null) s.setListener(null);
		super.onPause();
	}

	// The back key callback that Android 7 has (OnBackInvokedCallback came with Android 13).
	@SuppressWarnings("deprecation")
	@Override
	public void onBackPressed() {
		// Back must not leave a call running unseen: it hangs up like the button.
		CallService s = CallService.get();
		if (s != null) s.hangup();
		super.onBackPressed();
	}

	@Override
	public void onStateChanged() {
		CallService s = CallService.get();
		if (s == null || s.state() == CallService.State.IDLE) {
			finish();
			return;
		}
		String st = s.status();
		status.setText(st.isEmpty() ? s.peer() : s.peer() + " - " + st);
	}

	/** The own picture, small in a corner; the camera's frame is drawn into it by the GPU, mirrored. */
	private void addSelfView() {
		self = new TextureView(this);
		FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(dp(176), dp(99), Gravity.TOP | Gravity.END);
		sp.setMargins(dp(12), dp(12), dp(12), dp(12));
		root.addView(self, sp);
		self.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
			@Override
			public void onSurfaceTextureAvailable(SurfaceTexture t, int w, int h) {
				VideoBridge v = video();
				if (v == null) return;
				v.setSelfTexture(t, w, h);
				int[] size = v.selfSize();
				if (size != null) onSelfSize(size[0], size[1]);
			}

			@Override
			public void onSurfaceTextureSizeChanged(SurfaceTexture t, int w, int h) {
				VideoBridge v = video();
				if (v != null) v.setSelfTexture(t, w, h);
			}

			@Override
			public boolean onSurfaceTextureDestroyed(SurfaceTexture t) {
				VideoBridge v = video();
				if (v != null) v.setSelfTexture(null, 0, 0);
				return true;
			}

			@Override
			public void onSurfaceTextureUpdated(SurfaceTexture t) {
				// Nothing to do per frame.
			}
		});
	}

	@Override
	public void onSelfSize(int width, int height) {
		main.post(() -> {
			if (self == null || width <= 0 || height <= 0) return;
			FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) self.getLayoutParams();
			lp.width = dp(176);
			lp.height = dp(176) * height / width;
			self.setLayoutParams(lp);
		});
	}

	@Override
	public void onRemoteSize(int width, int height) {
		main.post(() -> {
			remoteW = width;
			remoteH = height;
			layoutRemote();
		});
	}

	/**
	 * The far end's picture fills the screen, keeping its shape: what sticks out beyond the screen's edges is cut
	 * off (the middle stays), instead of black bars beside or above it.
	 */
	private void layoutRemote() {
		int w = root.getWidth(), h = root.getHeight();
		if (w == 0 || h == 0) return;
		int vw = w, vh = w * remoteH / remoteW;
		if (vh < h) {
			vh = h;
			vw = h * remoteW / remoteH;
		}
		FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) remote.getLayoutParams();
		if (lp.width != vw || lp.height != vh) {
			lp.width = vw;
			lp.height = vh;
			remote.setLayoutParams(lp);
		}
	}

	// These flags are what Android 7 has; the replacements came with Android 8.1 and 11.
	@SuppressWarnings("deprecation")
	private void showOverEverything() {
		// A call has to be seen even when the screen was off or showed the clock.
		getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
				| WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
				| WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
				| WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);
		getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
				| View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
				| View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
				| View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
		if (Build.VERSION.SDK_INT >= 28) {
			// The picture also under a phone's camera hole: otherwise that edge stays a black strip.
			WindowManager.LayoutParams lp = getWindow().getAttributes();
			lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
			getWindow().setAttributes(lp);
		}
	}

	private static VideoBridge video() {
		CallService s = CallService.get();
		return s != null ? s.video() : null;
	}

	private int dp(int v) {
		return Math.round(v * getResources().getDisplayMetrics().density);
	}
}
