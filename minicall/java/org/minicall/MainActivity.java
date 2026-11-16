/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicall;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** One big button per contact (a touch calls), and one per TV (how it is, and a message to it). */
public final class MainActivity extends Activity implements CallService.Listener {
	private TextView status;
	private GridLayout grid;
	private LinearLayout tvList;
	private TvDialogs tvDialogs;
	// The TVs that have a card: a TV found from a device contact gets one when minitv first answers.
	private List<Tv> shownTvs = new ArrayList<>();

	@Override
	protected void onCreate(Bundle state) {
		super.onCreate(state);
		CallService.start(this, new Intent(this, CallService.class));

		LinearLayout col = new LinearLayout(this);
		col.setOrientation(LinearLayout.VERTICAL);
		col.setBackgroundColor(Ui.BACKGROUND);
		col.setPadding(dp(24), dp(16), dp(24), dp(16));

		status = new TextView(this);
		status.setTextColor(0xffb0bec5);
		status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
		col.addView(status);

		tvDialogs = new TvDialogs(this);
		tvList = new LinearLayout(this);
		tvList.setOrientation(LinearLayout.VERTICAL);
		grid = new GridLayout(this);
		grid.setColumnCount(3);
		LinearLayout content = new LinearLayout(this);
		content.setOrientation(LinearLayout.VERTICAL);
		content.addView(tvList);
		content.addView(grid);
		ScrollView scroll = new ScrollView(this);
		scroll.addView(content);
		LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1);
		gp.topMargin = dp(12);
		col.addView(scroll, gp);
		setContentView(col);
	}

	@Override
	protected void onResume() {
		super.onResume();
		CallService s = CallService.get();
		if (s != null) s.setListener(this);
		rebuild();
	}

	@Override
	protected void onPause() {
		CallService s = CallService.get();
		if (s != null) s.setListener(null);
		super.onPause();
	}

	@Override
	public void onStateChanged() {
		rebuild();
		tvDialogs.refresh();
	}

	private void rebuild() {
		CallService s = CallService.get();
		if (s == null) {
			status.setText("starting");
			status.postDelayed(this::onResume, 500);
			return;
		}
		Settings st = s.settings();
		if (st == null) {
			status.setText("Not set up: " + s.error());
			grid.removeAllViews();
			return;
		}
		String reach = st.hasAccount() ? (s.registered() ? "reachable as " + st.sipUser + "@" + st.sipDomain
				: "connecting to " + st.sipDomain) : "reachable in the local network";
		status.setText(s.error().isEmpty() ? reach : reach + " - " + s.error());
		showTvs(st);
		int devices = 0;
		for (Settings.Contact c : st.contacts) {
			if (c.uri.startsWith("mqtt:")) devices++;
		}
		if (grid.getChildCount() == st.contacts.size() + devices) return;
		grid.removeAllViews();
		int w = (getResources().getDisplayMetrics().widthPixels - dp(48)) / 3 - dp(16);
		for (Settings.Contact c : st.contacts) {
			Button b = Ui.button(this, c.name, Ui.GREEN, 30);
			b.setOnClickListener(v -> {
				CallService svc = CallService.get();
				if (svc != null) svc.call(c.name);
			});
			GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
			lp.width = w;
			lp.height = dp(140);
			lp.setMargins(dp(8), dp(8), dp(8), dp(8));
			grid.addView(b, lp);
		}
		// Babyphone: a device's camera and microphone, one way, nothing changes on its screen. The device decides
		// who may (babyphone= in its minicall.conf).
		for (Settings.Contact c : st.contacts) {
			if (!c.uri.startsWith("mqtt:")) continue;
			Button b = Ui.button(this, "Babyphone\n" + c.name, Ui.BLUE, 20);
			b.setOnClickListener(v -> {
				CallService svc = CallService.get();
				if (svc != null) svc.babyphone(c.name);
			});
			GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
			lp.width = w;
			lp.height = dp(140);
			lp.setMargins(dp(8), dp(8), dp(8), dp(8));
			grid.addView(b, lp);
		}
	}

	/**
	 * One wide card per TV: its name and, below it, how it is (online, what is on, a message); a touch opens its
	 * dialog. The cards are made once and then only their texts follow the TV.
	 */
	private void showTvs(Settings st) {
		List<Tv> tvs = new ArrayList<>();
		for (Tv tv : st.tvs) {
			if (tv.shown() && !(tv.guessed && ownTv(st, tv))) tvs.add(tv);
		}
		if (!tvs.equals(shownTvs)) {
			shownTvs = tvs;
			tvList.removeAllViews();
			for (Tv tv : tvs) {
				Button card = Ui.button(this, "", Ui.GRAY, 18);
				card.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
				card.setPadding(dp(20), dp(12), dp(20), dp(12));
				card.setOnClickListener(v -> tvDialogs.show(tv));
				LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(110));
				lp.setMargins(dp(8), dp(8), dp(8), dp(8));
				tvList.addView(card, lp);
			}
		}
		for (int i = 0; i < tvs.size(); i++) {
			Tv tv = tvs.get(i);
			Button card = (Button) tvList.getChildAt(i);
			// The name large, the state below it; a green dot when the TV is on.
			android.text.SpannableStringBuilder t = new android.text.SpannableStringBuilder();
			t.append(tv.online() ? "\u25CF " : "\u25CB ");
			t.setSpan(new android.text.style.ForegroundColorSpan(tv.online() ? 0xff66bb6a : 0xff90a4ae), 0, 1, 0);
			int start = t.length();
			t.append("TV ").append(tv.name);
			t.setSpan(new android.text.style.RelativeSizeSpan(1.5f), start, t.length(), 0);
			t.append("\n").append(tv.summary());
			card.setText(t);
		}
	}

	/**
	 * Whether a TV found from a contact is this device's own minitv: on a TV the contacts' topics lie next to its own
	 * (tv/wohnzimmer/phone beside tv/wohnzimmer/call), so one level up is itself, not a TV of the contact.
	 */
	private boolean ownTv(Settings st, Tv tv) {
		int slash = st.mqttTopic.lastIndexOf('/');
		if (slash <= 0 || !st.mqttTopic.substring(0, slash).equals(tv.topic)) return false;
		try {
			getPackageManager().getPackageInfo("org.minitv", 0);
			return true;
		} catch (android.content.pm.PackageManager.NameNotFoundException e) {
			return false;
		}
	}

	private int dp(int v) {
		return Math.round(v * getResources().getDisplayMetrics().density);
	}
}
