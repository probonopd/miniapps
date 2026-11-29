/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.miniapps.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

/**
 * A menu over the whole screen in the mini apps' look, in the style of minitv's radio pages: a title, the entries as
 * wide pill buttons in one column, the selected or active ones in the accent blue, a chevron where an entry leads
 * further, and "Zurück" at the bottom. Pages stack: an entry can open another page, Back or "Zurück" returns. By
 * touch an entry is tapped; with a remote the arrows move a white frame and OK presses what it frames. For overlays
 * over a picture, ListPanel is the lighter choice (minitv's channel list).
 */
public final class MenuView extends View {
	/** One button of a page. */
	public static final class Entry {
		final String text;
		final boolean marked;
		final boolean more;
		final Runnable action;

		/**
		 * {@code marked}: drawn in the accent blue (the current one, switched on); {@code more}: it opens another
		 * page. {@code action} runs on the main thread when it is pressed.
		 */
		public Entry(String text, boolean marked, boolean more, Runnable action) {
			this.text = text;
			this.marked = marked;
			this.more = more;
			this.action = action;
		}
	}

	/** Told when the menu opens and closes. */
	public interface OnOpen {
		void changed(boolean open);
	}

	public static final class Page {
		final String title;
		final List<Entry> entries = new ArrayList<>();
		int first;

		public Page(String title) {
			this.title = title;
		}

		public String title() {
			return title;
		}

		public Page add(Entry e) {
			entries.add(e);
			return this;
		}
	}

	private static final float TOUCH_SLOP = 48;
	private final List<Page> pages = new ArrayList<>();
	private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
	private final List<RectF> rects = new ArrayList<>();
	// What each rectangle does: an entry, or one of the buttons below.
	private final List<Runnable> actions = new ArrayList<>();
	private RectF previous;
	private RectF next;
	private int focus;
	private boolean remote;
	private float downX;
	private float downY;
	private OnOpen onOpen;
	// How many entries the current page shows at once; set while drawing.
	private int perPage = 1;

	public MenuView(Context context) {
		super(context);
		text.setTypeface(Ui.font(context));
		text.setColor(Ui.TEXT);
		setVisibility(GONE);
	}

	public void setOnOpen(OnOpen listener) {
		onOpen = listener;
	}

	public boolean isOpen() {
		return getVisibility() == VISIBLE;
	}

	/** Shows {@code root} as the only page. */
	public void open(Page root, boolean byRemote) {
		pages.clear();
		show(root);
		remote = byRemote;
		setVisibility(VISIBLE);
		if (onOpen != null) {
			onOpen.changed(true);
		}
	}

	/** Puts {@code page} over the current one. */
	public void show(Page page) {
		page.first = 0;
		pages.add(page);
		focus = 0;
		requestLayout();
		invalidate();
	}

	public void close() {
		pages.clear();
		setVisibility(GONE);
		if (onOpen != null) {
			onOpen.changed(false);
		}
	}

	/** One page back; closes the menu on the first page. */
	public void back() {
		if (pages.size() > 1) {
			pages.remove(pages.size() - 1);
			focus = 0;
			invalidate();
		} else {
			close();
		}
	}

	/**
	 * The remote's keys while the menu is open; true when the key was the menu's. Back is not among them: the
	 * activity's onBackPressed calls {@link #back}, so that its key-up does not also end the activity.
	 */
	public boolean key(int keyCode) {
		switch (keyCode) {
		case KeyEvent.KEYCODE_DPAD_UP:
			arrow(0, -1);
			return true;
		case KeyEvent.KEYCODE_DPAD_DOWN:
			arrow(0, 1);
			return true;
		case KeyEvent.KEYCODE_DPAD_LEFT:
			arrow(-1, 0);
			return true;
		case KeyEvent.KEYCODE_DPAD_RIGHT:
			arrow(1, 0);
			return true;
		case KeyEvent.KEYCODE_DPAD_CENTER:
		case KeyEvent.KEYCODE_ENTER:
		case KeyEvent.KEYCODE_NUMPAD_ENTER:
			if (!remote) {
				remote = true;
				invalidate();
			} else if (focus < actions.size()) {
				actions.get(focus).run();
			}
			return true;
		case KeyEvent.KEYCODE_MENU:
			back();
			return true;
		default:
			return false;
		}
	}

	@Override
	public boolean onTouchEvent(MotionEvent e) {
		if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
			downX = e.getX();
			downY = e.getY();
		} else if (e.getActionMasked() == MotionEvent.ACTION_UP
				&& Math.hypot(e.getX() - downX, e.getY() - downY) < TOUCH_SLOP) {
			remote = false;
			for (int i = 0; i < rects.size(); i++) {
				if (rects.get(i).contains(e.getX(), e.getY())) {
					actions.get(i).run();
					break;
				}
			}
		}
		// The picture below gets nothing while the menu is open.
		return true;
	}

	/** The frame to the nearest button in that direction, straight on before across (as in minitv). */
	private void arrow(int dx, int dy) {
		if (!remote) {
			remote = true;
			invalidate();
			return;
		}
		if (rects.isEmpty()) {
			return;
		}
		RectF from = rects.get(Math.min(focus, rects.size() - 1));
		int best = -1;
		float bestScore = Float.MAX_VALUE;
		for (int i = 0; i < rects.size(); i++) {
			RectF r = rects.get(i);
			float primary = dx != 0 ? (r.centerX() - from.centerX()) * dx : (r.centerY() - from.centerY()) * dy;
			if (r == from || primary <= 1) {
				continue;
			}
			float side = dx != 0 ? Math.abs(r.centerY() - from.centerY()) : Math.abs(r.centerX() - from.centerX());
			float score = primary + 3 * side;
			if (score < bestScore) {
				bestScore = score;
				best = i;
			}
		}
		if (best >= 0) {
			focus = best;
		} else if (dy != 0) {
			// Past the last or first entry of a long page: the next or previous part of it.
			Page p = pages.get(pages.size() - 1);
			if (dy > 0 && next != null) {
				p.first += perPage;
				focus = 0;
			} else if (dy < 0 && previous != null) {
				p.first = Math.max(0, p.first - perPage);
				focus = 0;
			}
		}
		invalidate();
	}

	@Override
	protected void onDraw(Canvas c) {
		if (pages.isEmpty()) {
			return;
		}
		Page p = pages.get(pages.size() - 1);
		int w = getWidth(), h = getHeight();
		float gap = Ui.gap(w, h);
		float bar = Ui.bar(h);
		c.drawColor(Ui.BAR);
		text.setTextSize(bar * 0.4f);
		text.setTextAlign(Paint.Align.CENTER);
		Paint.FontMetrics fm = text.getFontMetrics();
		c.drawText(p.title, w / 2f, bar / 2f - (fm.ascent + fm.descent) / 2, text);

		// The entries between the title and the bottom row, as many as fit at 0.8 of a bar each.
		float rowH = bar * 0.8f;
		float top = bar, bottom = h - bar - gap;
		perPage = Math.max(1, (int) ((bottom - top + gap) / (rowH + gap)));
		if (p.first >= p.entries.size()) {
			p.first = 0;
		}
		int last = Math.min(p.entries.size(), p.first + perPage);
		float bw = Math.min(w - 4 * gap, h * 1.6f);
		float left = (w - bw) / 2;
		rects.clear();
		actions.clear();
		float y = top;
		for (int i = p.first; i < last; i++) {
			Entry e = p.entries.get(i);
			RectF r = new RectF(left, y, left + bw, y + rowH);
			pill(c, r, e.marked ? Ui.ACCENT : Ui.BUTTON, e.text, e.more);
			rects.add(r);
			actions.add(e.action);
			y += rowH + gap;
		}

		// Bottom row: Zurück, and where a page is longer than the screen, back and forth through it.
		float by = h - bar * 0.8f - gap;
		RectF back = new RectF(gap * 2, by, gap * 2 + bar * 3.2f, by + bar * 0.8f);
		pill(c, back, Ui.BUTTON, "‹ " + Ui.word("Zurück", "Back"), false);
		rects.add(back);
		actions.add(this::back);
		previous = null;
		next = null;
		if (p.first > 0) {
			previous = new RectF(w - gap * 2 - bar * 3.4f, by, w - gap * 2 - bar * 1.8f, by + bar * 0.8f);
			pill(c, previous, Ui.BUTTON, "▲", false);
			rects.add(previous);
			actions.add(() -> {
				p.first = Math.max(0, p.first - perPage);
				focus = 0;
				invalidate();
			});
		}
		if (last < p.entries.size()) {
			next = new RectF(w - gap * 2 - bar * 1.6f, by, w - gap * 2, by + bar * 0.8f);
			pill(c, next, Ui.BUTTON, "▼", false);
			rects.add(next);
			actions.add(() -> {
				p.first += perPage;
				focus = 0;
				invalidate();
			});
		}
		if (focus >= rects.size()) {
			focus = 0;
		}
		if (remote && !rects.isEmpty()) {
			RectF r = new RectF(rects.get(focus));
			r.inset(-gap / 2, -gap / 2);
			fill.setStyle(Paint.Style.STROKE);
			fill.setStrokeWidth(gap / 2);
			fill.setColor(Ui.TEXT);
			c.drawRoundRect(r, r.height() / 2, r.height() / 2, fill);
		}
	}

	private void pill(Canvas c, RectF r, int color, String label, boolean more) {
		fill.setStyle(Paint.Style.FILL);
		fill.setColor(color);
		c.drawRoundRect(r, r.height() / 2, r.height() / 2, fill);
		text.setTextSize(r.height() * 0.45f);
		float pad = r.height() * 0.6f;
		float room = r.width() - 2 * pad - (more ? pad : 0);
		CharSequence s = TextUtils.ellipsize(label, text, room, TextUtils.TruncateAt.END);
		Paint.FontMetrics fm = text.getFontMetrics();
		float base = r.centerY() - (fm.ascent + fm.descent) / 2;
		text.setTextAlign(Paint.Align.CENTER);
		c.drawText(s, 0, s.length(), r.centerX() - (more ? pad / 2 : 0), base, text);
		if (more) {
			text.setTextAlign(Paint.Align.RIGHT);
			c.drawText("›", r.right - pad, base, text);
		}
	}
}
