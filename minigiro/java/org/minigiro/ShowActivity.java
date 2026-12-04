/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;

/**
 * A transfer full screen, in landscape and at full brightness, with nothing else on the screen: the GiroCode, the
 * paper form, and the plain text. A swipe goes to the next one, two fingers zoom, a tap closes.
 */
public final class ShowActivity extends Activity {
	static final String NAME = "name", IBAN = "iban", BIC = "bic", CENTS = "cents", REFERENCE = "reference",
			PAYER = "payer", PAYER_IBAN = "payerIban";

	static Intent intent(Activity from, Payment p) {
		return new Intent(from, ShowActivity.class).putExtra(NAME, p.name).putExtra(IBAN, p.iban)
				.putExtra(BIC, p.bic).putExtra(CENTS, p.cents).putExtra(REFERENCE, p.reference)
				.putExtra(PAYER, Settings.payerName(from)).putExtra(PAYER_IBAN, Settings.payerIban(from));
	}

	private Pager pager;

	@Override
	protected void onCreate(Bundle saved) {
		super.onCreate(saved);
		Secure.apply(this);
		Intent i = getIntent();
		Payment p = new Payment(i.getStringExtra(NAME), i.getStringExtra(IBAN), i.getStringExtra(BIC),
				i.getLongExtra(CENTS, 0), i.getStringExtra(REFERENCE));
		// A banking app's camera reads a bright screen far better.
		WindowManager.LayoutParams lp = getWindow().getAttributes();
		lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL;
		if (android.os.Build.VERSION.SDK_INT >= 28) {
			// The whole screen, also beside a camera cutout.
			lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
		}
		getWindow().setAttributes(lp);
		getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

		Typeface ocrB = Typeface.createFromAsset(getAssets(), "fonts/OCRB.otf");
		QrView qr = new QrView(this);
		qr.show(QrCodes.encode(GiroCode.build(p)));
		TransferFormView form = new TransferFormView(this, ocrB);
		form.show(new TransferForm(p, i.getStringExtra(PAYER), i.getStringExtra(PAYER_IBAN)));
		pager = new Pager(this, this::finish, qr, form, new PlainView(this, p));
		pager.page = saved == null ? 0 : saved.getInt("page");
		setContentView(pager);
	}

	@Override
	protected void onSaveInstanceState(Bundle out) {
		super.onSaveInstanceState(out);
		out.putInt("page", pager.page);
	}

	// The flags are the only way below API 30 (WindowInsetsController), and minigiro runs from API 24.
	@SuppressWarnings("deprecation")
	@Override
	public void onWindowFocusChanged(boolean focus) {
		super.onWindowFocusChanged(focus);
		if (focus) {
			// Not even the status and navigation bars: a scanner should see nothing but the page.
			getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
					| View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
					| View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
					| View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
		}
	}

	/**
	 * Pages side by side: dragged sideways to the next, a tap without dragging closes. Two fingers zoom into the
	 * page, one finger then moves the zoomed page; back at normal size, a drag turns the page again.
	 */
	private static final class Pager extends FrameLayout {
		private static final float MAX_ZOOM = 6;
		private final Runnable onTap;
		private final int slop;
		private final ScaleGestureDetector scaler;
		int page;
		private float downX, lastX, lastY;
		private boolean dragging, zoomed;
		private float zoom = 1, panX, panY;

		Pager(Context c, Runnable onTap, View... pages) {
			super(c);
			this.onTap = onTap;
			slop = ViewConfiguration.get(c).getScaledTouchSlop();
			setBackgroundColor(Color.WHITE);
			for (View v : pages) {
				v.setPivotX(0);
				v.setPivotY(0);
				addView(v, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
			}
			scaler = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
				@Override
				public boolean onScale(ScaleGestureDetector d) {
					float z = Math.max(1, Math.min(MAX_ZOOM, zoom * d.getScaleFactor()));
					// The point between the fingers stays where it is.
					panX = d.getFocusX() - (d.getFocusX() - panX) * z / zoom;
					panY = d.getFocusY() - (d.getFocusY() - panY) * z / zoom;
					zoom = z;
					place(0);
					return true;
				}
			});
		}

		@Override
		protected void onLayout(boolean changed, int l, int t, int r, int b) {
			super.onLayout(changed, l, t, r, b);
			place(0);
		}

		private void place(float dx) {
			// The zoomed page always covers the screen: no moving it out of sight.
			panX = Math.max(getWidth() * (1 - zoom), Math.min(0, panX));
			panY = Math.max(getHeight() * (1 - zoom), Math.min(0, panY));
			for (int i = 0; i < getChildCount(); i++) {
				View v = getChildAt(i);
				boolean current = i == page;
				v.setScaleX(current ? zoom : 1);
				v.setScaleY(current ? zoom : 1);
				v.setTranslationX((i - page) * getWidth() + dx + (current ? panX : 0));
				v.setTranslationY(current ? panY : 0);
			}
		}

		@Override
		public boolean onTouchEvent(MotionEvent e) {
			scaler.onTouchEvent(e);
			float dx = e.getX() - downX;
			switch (e.getActionMasked()) {
			case MotionEvent.ACTION_DOWN:
				downX = lastX = e.getX();
				lastY = e.getY();
				dragging = false;
				zoomed = false;
				return true;
			case MotionEvent.ACTION_POINTER_DOWN:
				zoomed = true;
				return true;
			case MotionEvent.ACTION_MOVE:
				if (zoomed || scaler.isInProgress()) {
					lastX = e.getX();
					lastY = e.getY();
					return true;
				}
				dragging |= Math.abs(dx) > slop;
				if (dragging && zoom > 1.01f) {
					panX += e.getX() - lastX;
					panY += e.getY() - lastY;
					place(0);
				} else if (dragging) {
					place(dx);
				}
				lastX = e.getX();
				lastY = e.getY();
				return true;
			case MotionEvent.ACTION_UP:
				if (zoomed || dragging && zoom > 1.01f) {
					return true;
				}
				if (!dragging) {
					performClick();
					return true;
				}
				int target = page;
				if (dx < -getWidth() / 5f && page < getChildCount() - 1) {
					target++;
				} else if (dx > getWidth() / 5f && page > 0) {
					target--;
				}
				float from = dx + (page - target) * getWidth();
				page = target;
				ValueAnimator a = ValueAnimator.ofFloat(from, 0);
				a.setDuration(200);
				a.addUpdateListener(v -> place((Float) v.getAnimatedValue()));
				a.start();
				return true;
			case MotionEvent.ACTION_CANCEL:
				place(0);
				return true;
			default:
				return true;
			}
		}

		@Override
		public boolean performClick() {
			super.performClick();
			onTap.run();
			return true;
		}
	}
}
