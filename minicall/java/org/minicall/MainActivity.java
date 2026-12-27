/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicall;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * The start screen, in three sections: calls (one card per contact), TVs (how each is, and a message to it) and
 * babyphone (one card per device contact). Big cards, plain words, German on a German phone. A TV shows only the
 * name of the app: it takes calls, and they come in on their own call screen.
 */
public final class MainActivity extends Activity implements CallService.Listener {
	// A TV has none of the views and dialogs below.
	private boolean onTv;
	private TextView status;
	private TextView callsHeading, tvsHeading, babyHeading;
	private GridLayout calls, babies;
	private LinearLayout tvList;
	private Button keyButton;
	private TvDialogs tvDialogs;
	// The TVs that have a card: a TV found from a device contact gets one when minitv first answers.
	private List<Tv> shownTvs = new ArrayList<>();
	// A video link shared from another app, kept until a TV is known and the family can be asked which one.
	private String pendingPlayUrl;
	// The contacts the cards were made for: they are made again only when these change.
	private List<Settings.Contact> shownContacts;

	@Override
	protected void onCreate(Bundle state) {
		super.onCreate(state);
		// A phone holds this screen upright; a TV (leanback) keeps it landscape. The video call sets its own.
		onTv = getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK);
		setRequestedOrientation(onTv ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
				: android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
		CallService.start(this, new Intent(this, CallService.class));
		if (onTv) {
			TextView name = Ui.text(this, "minicall", 64, Ui.TEXT);
			name.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
			name.setGravity(Gravity.CENTER);
			name.setBackgroundColor(Ui.BACKGROUND);
			setContentView(name);
			return;
		}
		tvDialogs = new TvDialogs(this);

		LinearLayout col = new LinearLayout(this);
		col.setOrientation(LinearLayout.VERTICAL);
		col.setBackgroundColor(Ui.BACKGROUND);
		col.setPadding(dp(16), dp(12), dp(16), dp(8));

		// Header: the name of the app, and whether it is ready.
		LinearLayout header = new LinearLayout(this);
		header.setGravity(Gravity.CENTER_VERTICAL);
		TextView title = Ui.text(this, "minicall", 26, Ui.TEXT);
		title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
		header.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
		status = Ui.text(this, "", 16, Ui.DIM);
		status.setGravity(Gravity.END);
		header.addView(status);
		header.setPadding(dp(8), 0, dp(8), 0);
		col.addView(header);

		LinearLayout content = new LinearLayout(this);
		content.setOrientation(LinearLayout.VERTICAL);
		callsHeading = Ui.heading(this, Tv.w("ANRUFEN", "CALL"));
		calls = grid();
		tvsHeading = Ui.heading(this, Tv.w("FERNSEHER", "TV"));
		tvList = new LinearLayout(this);
		tvList.setOrientation(LinearLayout.VERTICAL);
		babyHeading = Ui.heading(this, "BABYPHONE");
		babies = grid();
		keyButton = Ui.button(this, Tv.w("Babyphone einrichten", "Set up babyphone"), Ui.BACKGROUND, 15);
		keyButton.setTextColor(Ui.DIM);
		for (android.view.View v : new android.view.View[] { callsHeading, calls, tvsHeading, tvList, babyHeading, babies }) {
			content.addView(v);
		}
		LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48));
		kp.gravity = Gravity.CENTER_HORIZONTAL;
		kp.topMargin = dp(16);
		content.addView(keyButton, kp);
		ScrollView scroll = new ScrollView(this);
		scroll.addView(content);
		col.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
		setContentView(col);
		handleShareIntent(getIntent());
	}

	@Override
	protected void onNewIntent(Intent intent) {
		super.onNewIntent(intent);
		setIntent(intent);
		handleShareIntent(intent);
		rebuild();
	}

	/** A link shared from another app (the YouTube app's "Share"): remember it, and ask which TV once TVs are known. */
	private void handleShareIntent(Intent intent) {
		if (intent == null || !Intent.ACTION_SEND.equals(intent.getAction())) {
			return;
		}
		String text = intent.getStringExtra(Intent.EXTRA_TEXT);
		java.util.regex.Matcher m = text == null ? null : java.util.regex.Pattern.compile("https?://\\S+").matcher(text);
		if (m != null && m.find()) {
			pendingPlayUrl = m.group();
		} else {
			android.widget.Toast.makeText(this, Tv.w("Kein Link gefunden", "No link found"), android.widget.Toast.LENGTH_SHORT).show();
		}
	}

	private GridLayout grid() {
		GridLayout g = new GridLayout(this);
		// Three cards side by side where there is room (landscape), else two.
		g.setColumnCount(columns());
		return g;
	}

	private int columns() {
		android.util.DisplayMetrics m = getResources().getDisplayMetrics();
		return m.widthPixels / m.density >= 560 ? 3 : 2;
	}

	@Override
	protected void onResume() {
		super.onResume();
		CallService s = CallService.get();
		if (s != null) s.setListener(this);
		String why = s == null ? null : s.failure();
		if (why != null && !onTv) tvDialogs.notice(Tv.w("Keine Verbindung", "No connection"), why);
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
		if (!onTv) tvDialogs.refresh();
	}

	/** The status at the top right: a coloured dot and a word or two; problems in full. */
	private void setStatus(int color, String text) {
		android.text.SpannableStringBuilder t = new android.text.SpannableStringBuilder("\u25CF ");
		t.setSpan(new android.text.style.ForegroundColorSpan(color), 0, 1, 0);
		t.append(text);
		status.setText(t);
	}

	private void rebuild() {
		CallService s = CallService.get();
		if (s == null) {
			if (!onTv) setStatus(0xffffb300, Tv.w("Startet ...", "Starting ..."));
			getWindow().getDecorView().postDelayed(this::onResume, 500);
			return;
		}
		// A call or babyphone that runs must never be hidden behind this screen (opened from the app icon, a
		// notification, another app): it has no hang-up button, so the call could not even be ended here.
		if (s.state() != CallService.State.IDLE) {
			s.showCallScreen();
			return;
		}
		if (onTv) {
			return;
		}
		Settings st = s.settings();
		if (st == null) {
			setStatus(0xffe53935, Tv.w("Nicht eingerichtet: ", "Not set up: ") + s.error());
			calls.removeAllViews();
			babies.removeAllViews();
			shownContacts = null;
			return;
		}
		String offline = s.offline();
		if (!s.error().isEmpty()) setStatus(0xffe53935, s.error());
		else if (offline != null) setStatus(s.brokerConnecting() ? 0xffffb300 : 0xffe53935, offline);
		else if (st.hasAccount() && !s.registered()) setStatus(0xffffb300, Tv.w("Verbinde ...", "Connecting ..."));
		else setStatus(0xff66bb6a, Tv.w("Bereit", "Ready"));
		showTvs(st);
		if (pendingPlayUrl != null) {
			String url = pendingPlayUrl;
			pendingPlayUrl = null;
			List<Tv> tvs = new ArrayList<>();
			for (Tv tv : st.tvs) {
				if (tv.shown() && !(tv.guessed && ownTv(st, tv))) tvs.add(tv);
			}
			tvDialogs.playOn(tvs, url);
		}
		showContacts(st);
		boolean watches = false;
		for (Settings.Contact c : st.contacts) watches |= c.uri.startsWith("mqtt:");
		keyButton.setVisibility(watches && s.babyphoneKey() != null ? android.view.View.VISIBLE : android.view.View.GONE);
		keyButton.setOnClickListener(v -> tvDialogs.babyphoneKey(st.displayName, s.babyphoneKey()));
	}

	/** One green card per contact (calls), one blue card per device contact (babyphone). */
	private void showContacts(Settings st) {
		if (st.contacts.equals(shownContacts)) return;
		shownContacts = st.contacts;
		calls.removeAllViews();
		babies.removeAllViews();
		for (Settings.Contact c : st.contacts) {
			Button b = Ui.card(this, "\uD83D\uDCDE", c.name, Ui.GREEN);
			b.setOnClickListener(v -> {
				CallService svc = CallService.get();
				String why = svc == null ? Tv.w("minicall startet noch", "minicall is still starting") : svc.call(c.name);
				if (why != null) tvDialogs.notice(Tv.w("Anruf nicht möglich", "Cannot call"), why);
			});
			calls.addView(b, cell());
			// Babyphone: a device's camera and microphone, one way, nothing changes on its screen. The device decides
			// who may (babyphone-key= in its minicall.conf).
			if (!c.uri.startsWith("mqtt:")) continue;
			Button bb = Ui.card(this, "\uD83D\uDC76", c.name, Ui.BLUE);
			bb.setOnClickListener(v -> {
				CallService svc = CallService.get();
				String why = svc == null ? Tv.w("minicall startet noch", "minicall is still starting") : svc.babyphone(c.name);
				if (why != null) tvDialogs.notice(Tv.w("Babyphone nicht möglich", "Cannot start babyphone"), why);
			});
			babies.addView(bb, cell());
		}
		callsHeading.setVisibility(calls.getChildCount() > 0 ? android.view.View.VISIBLE : android.view.View.GONE);
		babyHeading.setVisibility(babies.getChildCount() > 0 ? android.view.View.VISIBLE : android.view.View.GONE);
	}

	private GridLayout.LayoutParams cell() {
		int n = columns();
		int w = (getResources().getDisplayMetrics().widthPixels - dp(32)) / n - dp(12);
		GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
		lp.width = w;
		lp.height = dp(120);
		lp.setMargins(dp(6), dp(6), dp(6), dp(6));
		return lp;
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
		tvsHeading.setVisibility(tvs.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
		if (!tvs.equals(shownTvs)) {
			shownTvs = tvs;
			tvList.removeAllViews();
			for (Tv tv : tvs) {
				Button card = Ui.button(this, "", Ui.GRAY, 18);
				card.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
				card.setPadding(dp(20), dp(12), dp(20), dp(12));
				card.setOnClickListener(v -> tvDialogs.show(tv));
				LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(104));
				lp.setMargins(dp(6), dp(6), dp(6), dp(6));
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
			t.append("\uD83D\uDCFA ").append(tv.name);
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
