package org.minitv.tuner;

import android.animation.ValueAnimator;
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

/** The list of all channels, opened with OK. The selected one also shows what is on, once that is known. */
final class ChannelList extends ListView {
	private List<String> names;
	private String[] details;
	private int cursor;
	private boolean opened;
	private ValueAnimator slideIn;
	private static final int SLIDE_MS = 300;

	private final BaseAdapter adapter = new BaseAdapter() {
		@Override
		public int getCount() {
			return names == null ? 0 : names.size();
		}

		@Override
		public Object getItem(int position) {
			return names.get(position);
		}

		@Override
		public long getItemId(int position) {
			return position;
		}

		@Override
		public View getView(int position, View convert, ViewGroup parent) {
			TextView row = convert instanceof TextView ? (TextView) convert : new TextView(getContext());
			row.setTypeface(Font.bold(getContext()));
			boolean selected = position == cursor;
			row.setTextColor(Color.WHITE);
			row.setTextSize(selected ? 26 : 24);
			row.setGravity(Gravity.CENTER_VERTICAL);
			row.setPadding(40, 14, 40, 14);
			row.setBackgroundColor(selected ? 0xCC2060C0 : Color.TRANSPARENT);
			String detail = selected ? details[position] : null;
			row.setText(detail == null ? names.get(position) : names.get(position) + "\n" + detail);
			return row;
		}
	};

	ChannelList(Context context) {
		super(context);
		setBackgroundColor(0xB0000000);
		setDivider(null);
		setFocusable(false);
		setVerticalScrollBarEnabled(false);
		setAdapter(adapter);
		// Stays visible (drawn) the whole time, parked off the left edge when closed. A list that became visible only
		// on open did not paint its slide-in frames over the tuner's live-video surface (it stayed half drawn until
		// the next key); keeping it in every draw pass, and only sliding it in and out, avoids that.
		setTranslationX(-10000f);
	}

	void open(List<String> channels, int current) {
		names = channels;
		details = new String[channels.size()];
		cursor = current;
		if (slideIn != null) {
			slideIn.cancel();
		}
		animate().cancel();
		setAlpha(1f);
		boolean wasClosed = !opened;
		opened = true;
		refresh();
		if (wasClosed) {
			// Slide in from the left. Each frame also invalidates the parent, so the picture under it recomposes.
			final float from = -slideWidth();
			setTranslationX(from);
			slideIn = ValueAnimator.ofFloat(from, 0f);
			slideIn.setDuration(SLIDE_MS);
			slideIn.setInterpolator(new DecelerateInterpolator());
			slideIn.addUpdateListener(a -> {
				setTranslationX((Float) a.getAnimatedValue());
				// A translation alone did not repaint over the tuner's video surface; only a layout pass did (that is
				// why an arrow press showed the list). Force one each frame so the slide actually paints.
				requestLayout();
				invalidate();
			});
			slideIn.start();
		} else {
			setTranslationX(0f);
		}
	}

	/** Slides out to the left and parks there, staying drawn for the next open. */
	void close() {
		if (!opened) {
			return;
		}
		opened = false;
		if (slideIn != null) {
			slideIn.cancel();
		}
		animate().cancel();
		animate().translationX(-slideWidth()).setDuration(SLIDE_MS).setInterpolator(new AccelerateInterpolator()).start();
	}

	private float slideWidth() {
		ViewGroup.LayoutParams params = getLayoutParams();
		return params != null && params.width > 0 ? params.width : getWidth();
	}

	/** Open, and not on its way out: the keys belong to the list. */
	boolean isOpen() {
		return opened;
	}

	int cursor() {
		return cursor;
	}

	/** A row chosen by touch: it becomes the selected one. */
	void select(int index) {
		cursor = index;
		refresh();
	}

	void move(int step) {
		cursor = (cursor + step + names.size()) % names.size();
		refresh();
	}

	void setDetail(int index, String detail) {
		if (details == null || index >= details.length) return;
		details[index] = detail;
		refresh();
	}

	private void refresh() {
		adapter.notifyDataSetChanged();
		// Keeps the selected row a third from the top, so there is always context above and below.
		setSelectionFromTop(cursor, Math.max(getHeight() / 3, 0));
	}
}
