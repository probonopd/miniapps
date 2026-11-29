/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.miniapps.ui;

import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.TextView;
import java.util.List;

/**
 * minitv's channel list for any app: a translucent panel over the left part of the picture that slides in, the
 * selected row in blue and a little larger, with a second line for it when there is one, kept a third from the
 * top. The activity moves it with the remote (Up, Down, OK, Back); on a touch screen a row is tapped.
 */
public final class ListPanel extends ListView {
	/** A row was chosen: OK on the remote, or a tap. */
	public interface Listener {
		void chosen(int index);
	}

	public static final int SELECTED = 0xCC2060C0;
	private static final int BACKGROUND = 0xB0000000;
	private static final int SLIDE_MS = 300;
	private List<String> rows;
	private List<String> details;
	private int cursor;
	private boolean closing;

	private final BaseAdapter adapter = new BaseAdapter() {
		@Override
		public int getCount() {
			return rows == null ? 0 : rows.size();
		}

		@Override
		public Object getItem(int position) {
			return rows.get(position);
		}

		@Override
		public long getItemId(int position) {
			return position;
		}

		@Override
		public View getView(int position, View convert, ViewGroup parent) {
			TextView row = convert instanceof TextView ? (TextView) convert : new TextView(getContext());
			row.setTypeface(Ui.font(getContext()));
			boolean selected = position == cursor;
			row.setTextColor(Ui.TEXT);
			row.setTextSize(selected ? 26 : 24);
			row.setGravity(Gravity.CENTER_VERTICAL);
			row.setPadding(40, 14, 40, 14);
			row.setBackgroundColor(selected ? SELECTED : Color.TRANSPARENT);
			String detail = selected && details != null ? details.get(position) : null;
			row.setText(detail == null || detail.isEmpty() ? rows.get(position) : rows.get(position) + "\n" + detail);
			return row;
		}
	};

	public ListPanel(Context context, Listener listener) {
		super(context);
		setBackgroundColor(BACKGROUND);
		setDivider(null);
		// The activity moves the cursor from the keys; the list only shows it.
		setFocusable(false);
		setVerticalScrollBarEnabled(false);
		setVisibility(GONE);
		setAdapter(adapter);
		setOnItemClickListener((parent, view, position, id) -> {
			cursor = position;
			refresh();
			listener.chosen(position);
		});
	}

	/**
	 * Shows {@code rows} with the cursor on {@code current}; {@code details} (or null) holds the second line each
	 * row shows while it is selected.
	 */
	public void open(List<String> rows, List<String> details, int current) {
		this.rows = rows;
		this.details = details;
		cursor = Math.max(0, Math.min(current, rows.size() - 1));
		// Slides in from the left while fading in.
		animate().cancel();
		closing = false;
		boolean wasHidden = getVisibility() != VISIBLE;
		setVisibility(VISIBLE);
		refresh();
		if (wasHidden) {
			setAlpha(0f);
			setTranslationX(-slideWidth());
			animate().alpha(1f).translationX(0f).setDuration(SLIDE_MS).setInterpolator(new DecelerateInterpolator())
					.start();
		} else {
			setAlpha(1f);
			setTranslationX(0f);
		}
	}

	/** Slides out to the left while fading out. */
	public void close() {
		if (getVisibility() != VISIBLE || closing) {
			return;
		}
		closing = true;
		animate().cancel();
		animate().alpha(0f).translationX(-slideWidth()).setDuration(SLIDE_MS)
				.setInterpolator(new AccelerateInterpolator()).withEndAction(() -> {
					setVisibility(GONE);
					closing = false;
					setAlpha(1f);
					setTranslationX(0f);
				}).start();
	}

	private float slideWidth() {
		ViewGroup.LayoutParams params = getLayoutParams();
		return params != null && params.width > 0 ? params.width : getWidth();
	}

	/** Open, and not on its way out: the keys belong to the list. */
	public boolean isOpen() {
		return getVisibility() == VISIBLE && !closing;
	}

	public int cursor() {
		return cursor;
	}

	/** Up (-1) or down (+1), round from the last row to the first. */
	public void move(int step) {
		if (rows == null || rows.isEmpty()) {
			return;
		}
		cursor = (cursor + step + rows.size()) % rows.size();
		refresh();
	}

	private void refresh() {
		adapter.notifyDataSetChanged();
		// Keeps the selected row a third from the top, so there is always context above and below.
		setSelectionFromTop(cursor, Math.max(getHeight() / 3, 0));
	}
}
