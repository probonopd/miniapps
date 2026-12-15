/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.miniapps.ui.Ui;

/**
 * Shows what the BLE devices around send, on four screens: how near each device is now (by signal strength), a timeline of who was here
 * when (from the helper's log), the measured values, and the full list with every decoded detail. A tap on a
 * device opens everything known about it. Devices are known only by the helper's short address and
 * five-character key, never by their full address; devices that change their address are joined into one by the
 * Linker where the evidence allows.
 */
public final class MainActivity extends Activity implements Feed.Listener {
	private static final long REFRESH_MS = 1000;
	/** The whole log is a week of sessions (30,000 and more): fetched and analyzed every few minutes, not every one. */
	private static final long HISTORY_MS = 5 * 60000;
	/** All of the log, for the statistics (households need nights, habits days, the chance check two days). */
	private static final long LOG_S = 7 * 24 * 3600;
	private static final long STALE_S = 15;
	/** The bottom edge an exit swipe starts in, and how far up it must go, as shares of the screen height. */
	private static final float EDGE_SHARE = 0.06f;
	private static final float SWIPE_SHARE = 0.15f;
	private static final long FORGET_S = 60;
	private static final long DAY_S = 24 * 3600;
	private static final String PREFS = "minible";
	/** MiBeacon device keys, one per line (32 hex digits each). */
	private static final String PREF_KEYS = "bindkeys";
	/** Xiaomi S200 login tokens, one per line (24 hex digits each). */
	private static final String PREF_TOKENS = "tokens";
	/** Runs of advertisements shown on a details page, newest first: rotating devices have hundreds. */
	private static final int DETAIL_RUNS = 40;
	private static final int RECENT = 20;
	/** Tracks heard less than this are left out of the together-analysis: too little to go by. */
	private static final long TOGETHER_MIN_S = 600;
	/** A person's device alone (not in a group) is a group of its own once heard this long. */
	private static final long ALONE_MIN_S = 3600;

	private enum Screen {
		RADAR("Nah", "Near"), TIMELINE("Verlauf", "History"), HOUSEHOLDS("Haushalte", "Households"),
		VALUES("Werte", "Values"), LIST("Liste", "List"),
		DETAILS(null, null), SERIES(null, null);

		final String german;
		final String english;

		Screen(String german, String english) {
			this.german = german;
			this.english = english;
		}
	}

	/** One address as heard live, or one session of it from the log. */
	private static final class Device {
		final String key;
		final String address;
		final int addressType;
		double rssi;
		int rssiMax = Integer.MIN_VALUE;
		int count;
		long first;
		long seen;
		String hex;
		Decoder.Result decoded;
		/** From the log: mean signal of a session's first two minutes, last two, and its median minute. */
		int startRssi;
		int endRssi;
		int typicalRssi;
		/** The last readings, for the range a live device's signal moves in. */
		// Only for devices heard live: the log's tens of thousands of sessions do not need it.
		int[] recent;
		int recentCount;

		Device(String key, String address, int addressType) {
			this.key = key;
			this.address = address;
			this.addressType = addressType;
		}

		Linker.Sighting sighting() {
			return new Linker.Sighting(key, addressType, first, seen, rssiMax, decoded.kind, decoded.identity,
					decoded.token);
		}
	}

	/** A device as the Linker joined it: its addresses' sessions or live sightings, oldest first. */
	private static final class Joined {
		final List<Device> parts = new ArrayList<>();

		Device latest() {
			return parts.get(parts.size() - 1);
		}

		/** Stays the same while the log holds its first session. */
		String id() {
			return parts.get(0).key + " " + parts.get(0).first;
		}
	}

	private final Map<String, Device> devices = new HashMap<>();
	private final List<Device> shown = new ArrayList<>();
	private final List<Device> history = new ArrayList<>();
	private final Map<Screen, View> screens = new EnumMap<>(Screen.class);
	private final Map<Screen, Button> tabs = new EnumMap<>(Screen.class);
	private final Handler handler = new Handler(Looper.getMainLooper());
	private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm", Locale.ROOT);
	private final SimpleDateFormat day = new SimpleDateFormat("dd.MM. HH:mm:ss", Locale.ROOT);
	private final Runnable refresher = new Runnable() {
		@Override
		public void run() {
			refresh();
			handler.postDelayed(this, REFRESH_MS);
		}
	};
	private final Runnable asker = new Runnable() {
		@Override
		public void run() {
			// Before every fetch: the helper may have restarted since; it writes the keys only when they changed.
			feed.sendKeys(secrets(PREF_KEYS), secrets(PREF_TOKENS));
			// All of them: the weight history goes back further than the log. Before the log: the helper answers
			// in turn, and the week of sessions takes it half a minute.
			feed.askWeighIns(0);
			if (!analyzing) {
				feed.ask(now() - LOG_S);
			}
			handler.postDelayed(this, HISTORY_MS);
		}
	};
	private Feed feed;
	private TextView header;
	private Adapter adapter;
	private ProximityView proximity;
	private ProximityView proximityAxis;
	/** From the together-analysis of the log: a letter per group, and per device what it comes and goes with. */
	private Map<String, String> groupOf = new HashMap<>();
	private Map<String, List<String>> partnersOf = new HashMap<>();
	/**
	 * The log linked into devices, with their tracks and whether they are fixed, and the people estimate: computed
	 * with the together-analysis once per log update, as linking a day of sessions takes seconds on the Echo.
	 */
	private List<Joined> historyJoined = new ArrayList<>();
	private Map<String, Linker.Track> trackOf = new HashMap<>();
	private Set<String> fixedIds = new java.util.HashSet<>();
	private int peopleNow = -1;
	/** From the analysis: per device what it says about households, habits, appliances, anomalies. */
	private Map<String, List<String>> notesOf = new HashMap<>();
	private CharSequence overview = "";
	/**
	 * An analysis is running. No new log is asked for meanwhile: a week of it does not fit into the app's memory
	 * twice (seen: out of memory with one waiting while another was analyzed).
	 */
	private boolean analyzing;
	private Coverage lastCoverage;
	private JSONArray coverageJson;
	/** The scale's stored weigh-ins: [time, member, user type, weight in 0.01 kg, flag], oldest first. */
	private JSONArray weighIns;
	private JSONArray scaleBattery;
	/** What a scale tile stands for: the weigh-ins and the scale's battery, not a device's advertisements. */
	private static final Object SCALE = new Object();
	private SeriesView series;
	private TilesView.Tile seriesTile;
	private JSONArray seriesPayloads;
	/** The latest live reading of the scale, and when it came. */
	private TextView households;
	private final java.util.concurrent.ExecutorService analysis =
			java.util.concurrent.Executors.newSingleThreadExecutor();
	private TimelineView timeline;
	private TimelineView timelineAxis;
	private TilesView tiles;
	private TextView details;
	private ScrollView detailsScroll;
	private Screen screen = Screen.RADAR;
	private Screen before = Screen.RADAR;
	private Joined picked;
	private JSONArray pickedPayloads;
	private String status = "";
	private int received;
	private int lastReceived;
	private float textPx;

	private static long now() {
		return System.currentTimeMillis() / 1000;
	}

	@Override
	protected void onCreate(Bundle state) {
		super.onCreate(state);
		getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
		DisplayMetrics metrics = getResources().getDisplayMetrics();
		int gap = Math.round(Ui.gap(metrics.widthPixels, metrics.heightPixels));
		textPx = Math.min(metrics.widthPixels, metrics.heightPixels) / 24f;

		LinearLayout root = new LinearLayout(this);
		root.setOrientation(LinearLayout.VERTICAL);
		root.setBackgroundColor(Ui.BLACK);
		root.setPadding(gap, gap / 2, gap, gap / 2);

		LinearLayout bar = new LinearLayout(this);
		bar.setOrientation(LinearLayout.HORIZONTAL);
		for (final Screen s : Screen.values()) {
			if (s.german == null) {
				continue;
			}
			Button b = new Button(this);
			Ui.pill(b, 1);
			b.setTextSize(TypedValue.COMPLEX_UNIT_PX, textPx);
			b.setText(Ui.word(s.german, s.english));
			b.setPadding(gap, 0, gap, 0);
			b.setOnClickListener(new View.OnClickListener() {
				@Override
				public void onClick(View v) {
					show(s);
				}
			});
			LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
					Math.round(textPx * 2.2f));
			lp.rightMargin = gap / 2;
			bar.addView(b, lp);
			tabs.put(s, b);
		}
		header = Ui.text(this, 1);
		header.setTextSize(TypedValue.COMPLEX_UNIT_PX, textPx * 0.9f);
		header.setTextColor(Ui.TEXT_DIM);
		header.setPadding(gap / 2, 0, 0, 0);
		bar.addView(header, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
		root.addView(bar);

		Consumer<Object> pick = new Consumer<Object>() {
			@Override
			public void accept(Object tag) {
				openDetails((Joined) tag);
			}
		};
		FrameLayout content = new FrameLayout(this);
		content.setPadding(0, gap / 2, 0, 0);
		float row = textPx * 1.5f;
		proximity = new ProximityView(this, row, false);
		proximity.setOnPick(pick);
		proximityAxis = new ProximityView(this, row, true);
		LinearLayout nearScreen = new LinearLayout(this);
		nearScreen.setOrientation(LinearLayout.VERTICAL);
		nearScreen.addView(proximityAxis);
		ScrollView nearScroll = new ScrollView(this);
		nearScroll.addView(proximity);
		nearScreen.addView(nearScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
		timeline = new TimelineView(this, row, false);
		timeline.setOnPick(pick);
		timelineAxis = new TimelineView(this, row, true);
		// The hours stay on top while the rows scroll under them.
		LinearLayout historyScreen = new LinearLayout(this);
		historyScreen.setOrientation(LinearLayout.VERTICAL);
		historyScreen.addView(timelineAxis);
		ScrollView scroll = new ScrollView(this);
		scroll.addView(timeline);
		historyScreen.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
		tiles = new TilesView(this);
		tiles.setOnPick(new Consumer<TilesView.Tile>() {
			@Override
			public void accept(TilesView.Tile t) {
				openSeries(t);
			}
		});
		series = new SeriesView(this);
		series.setOnClickListener(new View.OnClickListener() {
			@Override
			public void onClick(View v) {
				show(before);
			}
		});
		ListView list = new ListView(this);
		list.setDivider(null);
		adapter = new Adapter();
		list.setAdapter(adapter);
		list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
			@Override
			public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
				Joined j = new Joined();
				j.parts.add(shown.get(position));
				openDetails(j);
			}
		});
		details = Ui.text(this, 1);
		details.setTextSize(TypedValue.COMPLEX_UNIT_PX, textPx * 0.85f);
		details.setShadowLayer(0, 0, 0, 0);
		details.setOnClickListener(new View.OnClickListener() {
			@Override
			public void onClick(View v) {
				show(before);
			}
		});
		detailsScroll = new ScrollView(this);
		detailsScroll.addView(details);
		screens.put(Screen.RADAR, nearScreen);
		screens.put(Screen.TIMELINE, historyScreen);
		screens.put(Screen.VALUES, tiles);
		households = Ui.text(this, 1);
		households.setTextSize(TypedValue.COMPLEX_UNIT_PX, textPx * 0.85f);
		households.setShadowLayer(0, 0, 0, 0);
		ScrollView householdsScroll = new ScrollView(this);
		householdsScroll.addView(households);
		screens.put(Screen.HOUSEHOLDS, householdsScroll);
		screens.put(Screen.LIST, list);
		screens.put(Screen.DETAILS, detailsScroll);
		screens.put(Screen.SERIES, series);
		for (View v : screens.values()) {
			content.addView(v, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
					ViewGroup.LayoutParams.MATCH_PARENT));
		}
		root.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
		setContentView(root);
		// Without SystemUI the Echo has no back or home key: the swipe up from the bottom edge is the only way out.
		Toast.makeText(this, Ui.word("Beenden: vom unteren Rand nach oben wischen",
				"To leave: swipe up from the bottom edge"), Toast.LENGTH_LONG).show();
		feed = new Feed(this);
		show(Screen.RADAR);
		takeKey(getIntent());
	}

	@Override
	protected void onNewIntent(Intent intent) {
		super.onNewIntent(intent);
		takeKey(intent);
	}

	/**
	 * Device secrets from the intent that started minible, into its settings: on an Echo they are set with adb, not
	 * typed on the touchscreen. A MiBeacon key (32 hex digits) decrypts a device's broadcasts, an S200 token (24
	 * hex digits) lets the helper log in to the scale to read its stored weigh-ins:
	 * am start -n org.minible/.MainActivity --es bindkey 0123456789abcdef0123456789abcdef --es token 0123...
	 * (an empty value removes all of that kind). They never go into the source or the repository; the helper gets
	 * them over its socket.
	 */
	private void takeKey(Intent intent) {
		if (intent == null) {
			return;
		}
		boolean changed = takeSecret(intent, "bindkey", PREF_KEYS, "[0-9a-f]{32}")
				| takeSecret(intent, "token", PREF_TOKENS, "[0-9a-f]{24}");
		if (changed) {
			feed.sendKeys(secrets(PREF_KEYS), secrets(PREF_TOKENS));
			status = String.format(Locale.ROOT, Ui.word("%d Schlüssel, %d Token gesetzt", "%d keys, %d tokens set"),
					secrets(PREF_KEYS).size(), secrets(PREF_TOKENS).size());
		}
	}

	private boolean takeSecret(Intent intent, String extra, String pref, String pattern) {
		if (!intent.hasExtra(extra)) {
			return false;
		}
		String value = intent.getStringExtra(extra).trim().toLowerCase(Locale.ROOT);
		// Consumed: a later recreation of the activity must not add it again.
		intent.removeExtra(extra);
		List<String> values = secrets(pref);
		if (value.isEmpty()) {
			values.clear();
		} else if (!value.matches(pattern)) {
			status = extra + Ui.word(": falsches Format", ": wrong format");
			return false;
		} else if (!values.contains(value)) {
			values.add(value);
		}
		getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(pref, String.join("\n", values)).apply();
		return true;
	}

	private List<String> secrets(String pref) {
		String stored = getSharedPreferences(PREFS, MODE_PRIVATE).getString(pref, "");
		List<String> keys = new ArrayList<>();
		for (String k : stored.split("\n")) {
			if (!k.isEmpty()) {
				keys.add(k);
			}
		}
		return keys;
	}

	@Override
	protected void onResume() {
		super.onResume();
		hideBars();
		// The helper scans at full speed only while connected: only while the screens are seen.
		feed.start();
		handler.post(refresher);
		handler.postDelayed(asker, 2000);
	}

	// These flags are what Android 7 has; WindowInsetsController came with Android 11.
	@SuppressWarnings("deprecation")
	private void hideBars() {
		getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
				| View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
	}

	@Override
	protected void onPause() {
		handler.removeCallbacks(refresher);
		handler.removeCallbacks(asker);
		feed.stop();
		super.onPause();
	}

	/** Where an exit swipe started (raw y), or -1 when the current touch did not start at the bottom edge. */
	private float edgeStart = -1;

	/**
	 * A swipe up that starts in the bottom EDGE_SHARE of the screen leaves minible for the home app (minitv). Touches
	 * that start there go to no view, so that a tab or a list cannot react to the start of the swipe.
	 */
	@Override
	public boolean dispatchTouchEvent(MotionEvent e) {
		int height = getWindow().getDecorView().getHeight();
		switch (e.getActionMasked()) {
		case MotionEvent.ACTION_DOWN:
			edgeStart = e.getRawY() >= height * (1 - EDGE_SHARE) ? e.getRawY() : -1;
			break;
		case MotionEvent.ACTION_UP:
			if (edgeStart >= 0 && edgeStart - e.getRawY() >= height * SWIPE_SHARE) {
				startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
						.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
				finish();
			}
			break;
		default:
			break;
		}
		return edgeStart >= 0 || super.dispatchTouchEvent(e);
	}

	// Back from a details page goes to the screen it was opened from, not out of the app.
	@SuppressWarnings("deprecation")
	@Override
	public void onBackPressed() {
		if (screen == Screen.DETAILS || screen == Screen.SERIES) {
			show(before);
		} else {
			super.onBackPressed();
		}
	}

	private void show(Screen s) {
		screen = s;
		for (Map.Entry<Screen, View> e : screens.entrySet()) {
			e.getValue().setVisibility(e.getKey() == s ? View.VISIBLE : View.GONE);
		}
		for (Map.Entry<Screen, Button> e : tabs.entrySet()) {
			e.getValue().setAlpha(e.getKey() == s ? 1f : 0.55f);
		}
		refresh();
	}

	private void openDetails(Joined j) {
		if (screen != Screen.DETAILS) {
			before = screen;
		}
		picked = j;
		pickedPayloads = null;
		Set<String> keys = new LinkedHashSet<>();
		for (Device d : j.parts) {
			keys.add(d.key);
		}
		feed.askPayloads(new ArrayList<>(keys));
		showDetails();
		show(Screen.DETAILS);
		detailsScroll.scrollTo(0, 0);
	}

	@Override
	public void status(String s) {
		status = s;
		refresh();
	}

	@Override
	public void advertisement(String key, String address, int addressType, int rssi, String hex) {
		long now = now();
		Device d = devices.get(key);
		if (d == null) {
			d = new Device(key, address, addressType);
			d.rssi = rssi;
			d.first = now;
			devices.put(key, d);
		}
		// Smoothed, so that dots and order do not jump with every advertisement.
		d.rssi = 0.8 * d.rssi + 0.2 * rssi;
		d.rssiMax = Math.max(d.rssiMax, rssi);
		if (d.recent == null) {
			d.recent = new int[RECENT];
		}
		d.recent[d.recentCount++ % RECENT] = rssi;
		d.count++;
		d.seen = now;
		if (!hex.equals(d.hex)) {
			d.hex = hex;
			d.decoded = Decoder.decode(hex);
		}
		received++;
	}

	/** The log's sessions: parsed and decoded off the main thread (a day is a thousand sessions and more). */
	@Override
	public void sessions(final JSONArray sessions) {
		final JSONArray coverage = coverageJson;
		// One analysis at a time; a log asked for before this one started is out of date anyway.
		if (analyzing) {
			return;
		}
		analyzing = true;
		// Let go of the log as text as soon as it is parsed: it is as big as everything parsed from it.
		final JSONArray[] text = {sessions};
		analysis.execute(new Runnable() {
			@Override
			public void run() {
				final List<Device> parsed = new ArrayList<>();
				try {
					JSONArray log = text[0];
					text[0] = null;
					for (int i = 0; i < log.length(); i++) {
						JSONArray s = log.getJSONArray(i);
						Device d = new Device(s.getString(0), s.getString(1), s.getInt(2));
						d.first = s.getLong(3);
						d.seen = s.getLong(4);
						d.rssiMax = s.getInt(5);
						d.rssi = d.rssiMax;
						d.count = s.getInt(6);
						d.hex = s.getString(7);
						d.startRssi = s.optInt(8, d.rssiMax);
						d.endRssi = s.optInt(9, d.rssiMax);
						d.typicalRssi = s.optInt(10, d.rssiMax);
						d.decoded = Decoder.decode(d.hex);
						parsed.add(d);
					}
				} catch (final JSONException e) {
					handler.post(new Runnable() {
						@Override
						public void run() {
							status = "log: " + e.getMessage();
							analysisDone();
						}
					});
					return;
				}
				handler.post(new Runnable() {
					@Override
					public void run() {
						history.clear();
						history.addAll(parsed);
						refresh();
					}
				});
				analyze(parsed, coverage);
				handler.post(new Runnable() {
					@Override
					public void run() {
						analysisDone();
					}
				});
			}
		});
	}

	@Override
	public void coverage(JSONArray coverage) {
		coverageJson = coverage;
	}

	@Override
	public void scale(int weight, boolean stable, boolean last) {
		String scaleNow = String.format(Locale.ROOT, "%.2f kg", weight / 100.0)
				+ (last ? Ui.word(", fertig", ", final") : stable ? Ui.word(", stabil", ", stable") : "");
		status = Ui.word("Waage: ", "scale: ") + scaleNow;
		if (last) {
			// Shown with the announcement: the session stores it a few seconds later, and then the helper sends
			// all weigh-ins, which replace this one.
			JSONArray fresh = new JSONArray().put(now()).put(0).put(0).put(weight).put(-1);
			if (weighIns == null) {
				weighIns = new JSONArray();
			}
			weighIns.put(fresh);
			if (screen == Screen.SERIES) {
				showSeries();
			}
		}
		refresh();
	}

	@Override
	public void weighIns(JSONArray w) {
		weighIns = oneWeighing(w);
		if (screen == Screen.SERIES) {
			showSeries();
		}
		refresh();
	}

	/**
	 * Everything statistical, over the log, off the main thread (hundreds of tracks make tens of thousands of pairs):
	 * which minutes the log listened in, fixed devices, the people estimate, groups of devices that come and go
	 * together, households, appliances that switch with a group, habits and what to expect next, and what is unusual
	 * now. See THEORY.md.
	 */
	private void analyze(List<Device> snapshot, JSONArray coverageJson) {
		// Runs on the analysis thread, right after the parsing.
		if (coverageJson == null) {
			return;
		}
		final Analysis a = new Analysis();
		try {
			a.run(snapshot, coverageJson, now());
		} catch (JSONException e) {
			return;
		}
		handler.post(new Runnable() {
			@Override
			public void run() {
				historyJoined = a.all;
				trackOf = a.tracks;
				fixedIds = a.fixed;
				peopleNow = a.people;
				groupOf = a.groups;
				partnersOf = a.partners;
				notesOf = a.notes;
				overview = a.overview;
				lastCoverage = a.cov;
				refresh();
			}
		});
	}

	/** On the main thread, after an analysis: the next log is asked for at the next round of the asker. */
	private void analysisDone() {
		analyzing = false;
	}

	/** One run of the statistics; see analyze(). */
	private final class Analysis {
		final Map<String, Linker.Track> tracks = new HashMap<>();
		final Set<String> fixed = new java.util.HashSet<>();
		final Map<String, String> groups = new HashMap<>();
		final Map<String, List<String>> partners = new HashMap<>();
		final Map<String, List<String>> notes = new HashMap<>();
		final SpannableStringBuilder overview = new SpannableStringBuilder();
		List<Joined> all;
		Coverage cov;
		int people;

		void run(List<Device> snapshot, JSONArray coverageJson, long now) throws JSONException {
			java.util.TimeZone zone = java.util.TimeZone.getDefault();
			long[] minute = new long[coverageJson.length()];
			int[] count = new int[minute.length];
			for (int i = 0; i < minute.length; i++) {
				JSONArray c = coverageJson.getJSONArray(i);
				minute[i] = c.getLong(0);
				count[i] = c.getInt(1);
			}
			cov = new Coverage(minute, count);
			all = join(snapshot);
			List<Linker.Track> every = new ArrayList<>();
			List<Role> roles = new ArrayList<>();
			List<Joined> candidates = new ArrayList<>();
			List<Linker.Track> candidateTracks = new ArrayList<>();
			List<Joined> appliances = new ArrayList<>();
			for (Joined j : all) {
				Linker.Track t = track(j);
				tracks.put(j.id(), t);
				every.add(t);
				Role role = Role.of(j.latest().decoded);
				roles.add(role);
				boolean isFixed = Presence.fixed(t, cov);
				if (isFixed) {
					fixed.add(j.id());
				}
				if (isFixed || Presence.heard(t) < TOGETHER_MIN_S) {
					continue;
				}
				// Fixed-type devices that come and go (lights, TVs) are appliances, not people's devices.
				if (role == Role.FIXED) {
					appliances.add(j);
				} else {
					candidates.add(j);
					candidateTracks.add(t);
				}
			}
			people = Presence.people(every, roles, cov, now);

			// Groups of devices that come and go together, and people's devices that are alone.
			Together.Result r = Together.analyze(candidateTracks, cov);
			List<List<Joined>> units = new ArrayList<>();
			Map<Integer, Integer> unitOfGroup = new HashMap<>();
			for (int i = 0; i < candidates.size(); i++) {
				int g = r.group[i];
				Joined j = candidates.get(i);
				if (g >= 0) {
					Integer u = unitOfGroup.get(g);
					if (u == null) {
						u = units.size();
						unitOfGroup.put(g, u);
						units.add(new ArrayList<Joined>());
					}
					units.get(u).add(j);
				} else if (Role.of(j.latest().decoded) == Role.PERSON
						&& Presence.heard(tracks.get(j.id())) >= ALONE_MIN_S) {
					List<Joined> alone = new ArrayList<>();
					alone.add(j);
					units.add(alone);
				}
			}
			String[] letter = new String[units.size()];
			for (int u = 0; u < units.size(); u++) {
				letter[u] = u < 26 ? String.valueOf((char) ('A' + u)) : "Z" + (u - 25);
				for (Joined j : units.get(u)) {
					groups.put(j.id(), letter[u]);
				}
			}
			for (Together.Pair p : r.pairs) {
				String line = String.format(Locale.ROOT, "%d/%d %s, %d %% %s, phi %.2f%s", p.shared, p.events,
						Ui.word("Ankünfte/Abgänge gemeinsam", "arrivals/departures together"),
						Math.round(p.jaccard * 100), Ui.word("Überlappung", "overlap"), p.phi,
						Double.isNaN(p.chance) ? Ui.word(" (Zufall noch nicht prüfbar: < 2 Tage)",
								" (chance not checkable yet: < 2 days)")
								: String.format(Locale.ROOT, Ui.word(" (Zufall bis %.2f)", " (chance up to %.2f)"),
										p.chance));
				partner(partners, candidates.get(p.a), label(candidates.get(p.b).latest()) + ": " + line);
				partner(partners, candidates.get(p.b), label(candidates.get(p.a).latest()) + ": " + line);
			}

			// Per unit: its minutes, arrivals, all events (listened), habits.
			List<java.util.Set<Long>> unitMinutes = new ArrayList<>();
			List<List<Long>> unitArrivals = new ArrayList<>();
			List<List<Long>> unitEvents = new ArrayList<>();
			for (List<Joined> unit : units) {
				Linker.Track merged = merge(unit);
				unitMinutes.add(Together.minutes(merged, cov));
				List<Long> events = new ArrayList<>();
				List<Long> arrivals = new ArrayList<>();
				for (long x : Together.events(merged)) {
					if (cov.coveredAround(Math.abs(x), Together.TOLERANCE_S)) {
						events.add(x);
						if (x > 0) {
							arrivals.add(x);
						}
					}
				}
				// Arrivals at which the group faded in (came closer) are the clean ones: use them when there are some.
				List<Long> approaches = new ArrayList<>();
				for (Joined j : unit) {
					for (Device d : j.parts) {
						if (d.typicalRssi - d.startRssi >= Motion.FADE_DB
								&& cov.coveredAround(d.first, Together.TOLERANCE_S)) {
							approaches.add(d.first);
						}
					}
				}
				unitEvents.add(events);
				unitArrivals.add(approaches.size() >= 2 ? approaches : arrivals);
			}
			List<java.util.Set<Long>> applianceMinutes = new ArrayList<>();
			List<List<Long>> applianceStarts = new ArrayList<>();
			for (Joined j : appliances) {
				Linker.Track t = tracks.get(j.id());
				applianceMinutes.add(Together.minutes(t, cov));
				List<Long> starts = new ArrayList<>();
				for (long x : Together.events(t)) {
					if (x > 0 && cov.coveredAround(x, Together.TOLERANCE_S)) {
						starts.add(x);
					}
				}
				applianceStarts.add(starts);
			}
			Household.Result h = Household.analyze(unitMinutes, unitArrivals, applianceMinutes, applianceStarts,
					cov, zone);
			List<Long> listenedDays = listenedDays(zone);

			// Notes per device, and the overview.
			Map<Integer, List<Integer>> byHousehold = new java.util.TreeMap<>();
			for (int u = 0; u < units.size(); u++) {
				byHousehold.computeIfAbsent(h.household[u], k -> new ArrayList<Integer>()).add(u);
			}
			heading(Ui.word("Datenlage", "Data"));
			text(String.format(Locale.ROOT, Ui.word("%s gehört, %d Nächte; Lücken zählen nicht",
					"%s listened, %d nights; gaps do not count"), duration(cov.seconds()), h.nights));
			if (cov.last() - cov.first() < Together.DAY_MIN * 2) {
				text(Ui.word("Unter 2 Tagen: Gruppen nur aus gemeinsamen Ankünften und Abgängen, noch ohne Zufallsprüfung,"
						+ " Geräte und Haushalte noch nicht", "Under 2 days: groups only from shared arrivals and departures,"
								+ " without the chance check yet, no appliances or households yet"));
			}
			text(String.format(Locale.ROOT, Ui.word("%d Gruppen, %d Haushalte", "%d groups, %d households"),
					units.size(), byHousehold.containsKey(-1) ? byHousehold.size() - 1 : byHousehold.size()));
			List<String> anomalies = new ArrayList<>();
			java.util.Set<Long> dayNumbers = new java.util.HashSet<>();
			for (long noon : listenedDays) {
				dayNumbers.add(Visits.day(noon / 60, zone));
			}
			int passers = 0;
			List<Integer> onceLengths = new ArrayList<>();
			// Households first, the groups without one after them.
			List<Map.Entry<Integer, List<Integer>>> sections = new ArrayList<>(byHousehold.entrySet());
			sections.sort((x, y) -> x.getKey() < 0 ? 1 : y.getKey() < 0 ? -1 : Integer.compare(x.getKey(), y.getKey()));
			for (Map.Entry<Integer, List<Integer>> e : sections) {
				heading(e.getKey() < 0 ? Ui.word("Ohne Haushalt (zu wenige gemeinsame Nächte)",
						"No household (too few shared nights)")
						: Ui.word("Haushalt ", "Household ") + (e.getKey() + 1));
				if (e.getKey() >= 0) {
					text(householdNow(e.getValue(), units, letter, h, appliances, now));
				}
				for (int u : e.getValue()) {
					List<Joined> unit = units.get(u);
					Visits.Profile visits = Visits.of(unitMinutes.get(u), dayNumbers,
							Household.nights(unitMinutes.get(u), zone).size(), h.nights, now / 60, zone);
					// Passers-by are counted, not shown one by one: they are not the household's business.
					if (e.getKey() < 0 && visits.kind == Visits.Kind.PASSER) {
						passers++;
						continue;
					}
					// Here once only: too little to say who it is, and mostly the street's; counted the same way.
					if (e.getKey() < 0 && visits.stays.size() == 1) {
						onceLengths.add(visits.typical);
						continue;
					}
					StringBuilder members = new StringBuilder();
					for (Joined j : unit) {
						members.append(members.length() > 0 ? ", " : "").append(label(j.latest()));
					}
					text(Ui.word("Gruppe ", "Group ") + letter[u] + ": " + members);
					List<String> unitNotes = new ArrayList<>();
					if (e.getKey() >= 0) {
						unitNotes.add(Ui.word("Haushalt ", "Household ") + (e.getKey() + 1));
					}
					unitNotes.addAll(visitLines(visits));
					List<Routine.Habit> habits = Routine.habits(unitEvents.get(u), listenedDays, zone);
					for (Routine.Habit hb : habits) {
						unitNotes.add(habit(hb));
					}
					Routine.Habit next = Routine.next(habits, now, zone);
					if (next != null) {
						unitNotes.add(String.format(Locale.ROOT, Ui.word("als Nächstes erwartet: %s um %02d:%02d",
								"next expected: %s at %02d:%02d"), next.arrives ? Ui.word("kommt", "arrives")
										: Ui.word("geht", "leaves"), next.minute / 60, next.minute % 60));
					}
					for (Household.Appliance ap : h.appliances) {
						if (ap.group == u) {
							String line = appliance(label(appliances.get(ap.device).latest()), letter[u], ap);
							unitNotes.add(line);
							note(notes, appliances.get(ap.device), line);
						}
					}
					List<String> applianceNames = new ArrayList<>();
					for (Household.Appliance ap : h.appliances) {
						if (ap.group == u) {
							applianceNames.add(label(appliances.get(ap.device).latest()));
						}
					}
					// The nights are in the role line now; only what it switches on is left of the reading.
					for (String g : Interpret.group(0, 0, applianceNames)) {
						unitNotes.add(Ui.word("Deutung: ", "Reading: ") + g);
					}
					Linker.Track merged = merge(unit);
					Anomaly.Kind kind = Anomaly.check(Anomaly.profile(unitMinutes.get(u), cov, zone),
							now - merged.last() <= Presence.NOW_S, merged.first(), merged.rssiMax(), now,
							cov.first() * 60, cov.covered(now / 60 - 1), zone);
					if (kind != null) {
						String line = anomaly(kind) + ": " + Ui.word("Gruppe ", "group ") + letter[u];
						unitNotes.add(line);
						anomalies.add(line);
					}
					for (String n : unitNotes) {
						text("   " + n);
					}
					for (Joined j : unit) {
						for (String n : unitNotes) {
							note(notes, j, n);
						}
					}
				}
			}
			if (passers > 0 || !onceLengths.isEmpty()) {
				heading(Ui.word("Vorbeigehende und einmal Dagewesene", "Passing by and here once"));
			}
			if (passers > 0) {
				text(String.format(Locale.ROOT, Ui.word("%d Gruppen nur kurz da (bis %d min), nicht einzeln gezeigt",
						"%d groups only briefly here (up to %d min), not shown one by one"), passers, Visits.PASS_MIN));
			}
			if (!onceLengths.isEmpty()) {
				Collections.sort(onceLengths);
				text(String.format(Locale.ROOT, Ui.word("%d Gruppen nur einmal da, meist %s (%s bis %s), nicht einzeln"
						+ " gezeigt", "%d groups here only once, typically %s (%s to %s), not shown one by one"),
						onceLengths.size(), duration(onceLengths.get(onceLengths.size() / 2) * 60L),
						duration(onceLengths.get(onceLengths.size() / 4) * 60L),
						duration(onceLengths.get(onceLengths.size() * 3 / 4) * 60L)));
			}
			// What each device's kind, place and way of coming and going probably mean.
			for (Joined j : all) {
				List<Motion.Stay> stays = new ArrayList<>();
				List<Integer> typical = new ArrayList<>();
				for (Device d : j.parts) {
					stays.add(new Motion.Stay(d.first, d.seen, d.startRssi, d.endRssi, d.typicalRssi));
					typical.add(d.typicalRssi);
				}
				Collections.sort(typical);
				Role role = fixed.contains(j.id()) ? Role.FIXED : Role.of(j.latest().decoded);
				String guess = Interpret.kind(j.latest().decoded, role);
				if (guess != null) {
					note(notes, j, Ui.word("Deutung: ", "Reading: ") + guess);
				}
				note(notes, j, Ui.word("Deutung: ", "Reading: ") + Interpret.place(typical.get(typical.size() / 2)));
				String moves = Interpret.motion(Motion.verdict(stays, cov), role, j.latest().decoded);
				if (moves != null) {
					note(notes, j, Ui.word("Deutung: ", "Reading: ") + moves);
				}
			}
			// New devices close by, whatever they are.
			for (Joined j : all) {
				Linker.Track t = tracks.get(j.id());
				if (Anomaly.check(new double[24], now - t.last() <= Presence.NOW_S, t.first(), t.rssiMax(), now,
						cov.first() * 60, false, zone) == Anomaly.Kind.NEW_NEARBY) {
					String line = anomaly(Anomaly.Kind.NEW_NEARBY) + ": " + label(j.latest());
					anomalies.add(line);
					note(notes, j, line);
				}
			}
			heading(Ui.word("Auffällig jetzt", "Unusual now"));
			if (anomalies.isEmpty()) {
				text(Ui.word("nichts (oder noch zu wenige Tage für ein Urteil)",
						"nothing (or too few days to judge yet)"));
			}
			for (String line : anomalies) {
				text(line);
			}
		}

		/**
		 * Who of a household is here now: its groups heard now; if none is but one of its appliances is on, someone
		 * probably is (a phone gone quiet while the TV runs); else nobody, with when the last one was heard.
		 */
		private String householdNow(List<Integer> unitIds, List<List<Joined>> units, String[] letter,
				Household.Result h, List<Joined> appliances, long now) {
			List<String> here = new ArrayList<>();
			long last = 0;
			for (int u : unitIds) {
				Linker.Track t = merge(units.get(u));
				last = Math.max(last, t.last());
				if (now - t.last() <= Presence.NOW_S) {
					here.add(letter[u]);
				}
			}
			if (!here.isEmpty()) {
				return Ui.word("Jetzt da: Gruppe ", "Here now: group ") + String.join(", ", here);
			}
			for (Household.Appliance ap : h.appliances) {
				if (unitIds.contains(ap.group)
						&& now - tracks.get(appliances.get(ap.device).id()).last() <= Presence.NOW_S) {
					return Ui.word("Wahrscheinlich jemand da: ", "Probably someone here: ")
							+ label(appliances.get(ap.device).latest())
							+ Ui.word(" ist an, Telefone still", " is on, phones quiet");
				}
			}
			return Ui.word("Niemand da, zuletzt ", "Nobody here, last ") + clock.format(new Date(last * 1000));
		}

		/** Local days the log listened in for half of the day at least, as a Unix second within each. */
		private List<Long> listenedDays(java.util.TimeZone zone) {
			Map<Long, Integer> perDay = new HashMap<>();
			for (long m : cov.minutes()) {
				long ms = m * 60000;
				perDay.merge((ms + zone.getOffset(ms)) / 86400000, 1, Integer::sum);
			}
			List<Long> days = new ArrayList<>();
			for (Map.Entry<Long, Integer> e : perDay.entrySet()) {
				if (e.getValue() >= 12 * 60) {
					days.add(e.getKey() * 86400 + 43200 - zone.getOffset(e.getKey() * 86400000) / 1000);
				}
			}
			return days;
		}

		private void heading(String title) {
			overview.append(overview.length() > 0 ? "\n\n" : "");
			int s = overview.length();
			overview.append(title);
			overview.setSpan(new RelativeSizeSpan(1.2f), s, overview.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
		}

		private void text(String line) {
			overview.append("\n").append(line);
		}
	}

	/** All sightings of some devices as one track, for a group's own arrivals and departures. */
	private static Linker.Track merge(List<Joined> unit) {
		List<Linker.Sighting> s = new ArrayList<>();
		for (Joined j : unit) {
			for (Device d : j.parts) {
				s.add(d.sighting());
			}
		}
		Collections.sort(s, new Comparator<Linker.Sighting>() {
			@Override
			public int compare(Linker.Sighting a, Linker.Sighting b) {
				return Long.compare(a.first, b.first);
			}
		});
		Linker.Track t = new Linker.Track();
		t.sightings.addAll(s);
		return t;
	}

	private static String habit(Routine.Habit h) {
		return String.format(Locale.ROOT, Ui.word("%s meist um %02d:%02d ± %d min (%d von %d %s)",
				"%s usually at %02d:%02d ± %d min (%d of %d %s)"),
				h.arrives ? Ui.word("kommt", "arrives") : Ui.word("geht", "leaves"), h.minute / 60, h.minute % 60,
				h.spread, h.days, h.ofDays, h.weekend ? Ui.word("Wochenendtagen", "weekend days")
						: Ui.word("Werktagen", "weekdays"));
	}

	private static String appliance(String device, String group, Household.Appliance a) {
		String lag = a.lag == Long.MIN_VALUE ? ""
				: String.format(Locale.ROOT, Ui.word(", %+d min nach Ankunft, %d von %d Mal danach eingeschaltet",
						", %+d min after arrival, switched on after it %d of %d times"), a.lag / 60, a.follows,
						a.starts);
		return String.format(Locale.ROOT, Ui.word("%s ist an in %d %% der Minuten mit Gruppe %s, sonst %d %%%s",
				"%s is on in %d %% of the minutes with group %s, otherwise %d %%%s"), device,
				Math.round(a.onPresent * 100), group, Math.round(a.onAbsent * 100), lag);
	}

	private static String anomaly(Anomaly.Kind k) {
		switch (k) {
		case UNUSUAL_HOUR:
			return Ui.word("Ungewöhnliche Uhrzeit", "Unusual hour");
		case MISSING:
			return Ui.word("Fehlt zur gewohnten Zeit", "Missing at its usual time");
		default:
			return Ui.word("Neu und nah", "New and near");
		}
	}

	private static void note(Map<String, List<String>> notes, Joined j, String line) {
		partner(notes, j, line);
	}

	private static void partner(Map<String, List<String>> partners, Joined j, String line) {
		List<String> l = partners.get(j.id());
		if (l == null) {
			l = new ArrayList<>();
			partners.put(j.id(), l);
		}
		l.add(line);
	}

	@Override
	public void payloads(JSONArray payloads) {
		if (screen == Screen.SERIES) {
			seriesPayloads = payloads;
			showSeries();
			return;
		}
		pickedPayloads = payloads;
		if (screen == Screen.DETAILS) {
			showDetails();
		}
	}

	@Override
	public void scaleBattery(JSONArray states) {
		scaleBattery = states;
		if (screen == Screen.SERIES) {
			showSeries();
		}
	}

	/** A tile's values over time: a device's from its advertisements in the log, the scale's from its weigh-ins. */
	private void openSeries(TilesView.Tile t) {
		before = screen;
		seriesTile = t;
		seriesPayloads = null;
		if (t.tag == SCALE) {
			feed.askWeighIns(0);
			feed.askScaleBattery(0);
		} else {
			@SuppressWarnings("unchecked")
			List<String> keys = (List<String>) t.tag;
			feed.askPayloads(keys);
		}
		showSeries();
		show(Screen.SERIES);
	}

	private void showSeries() {
		TilesView.Tile t = seriesTile;
		List<SeriesView.Series> list = new ArrayList<>();
		try {
			if (t.tag == SCALE) {
				// One curve per person, told apart by weight (Weighers); empty weigh-ins left out.
				int n = weighIns == null ? 0 : weighIns.length();
				int[] weights = new int[n];
				for (int i = 0; i < n; i++) {
					weights[i] = weighIns.getJSONArray(i).getInt(3);
				}
				int[] person = Weighers.assign(weights);
				List<SeriesView.Series> people = new ArrayList<>();
				for (int i = 0; i < n; i++) {
					if (person[i] < 0) {
						continue;
					}
					while (people.size() <= person[i]) {
						int k = people.size();
						people.add(new SeriesView.Series("Person " + (k + 1), "kg", 2,
								PERSON_COLORS[k % PERSON_COLORS.length], null));
					}
					people.get(person[i]).add(weighIns.getJSONArray(i).getLong(0), weights[i] / 100.0);
				}
				if (people.isEmpty()) {
					people.add(new SeriesView.Series(Ui.word("Gewicht", "Weight"), "kg", 2, Category.SENSOR.color, null));
				}
				list.addAll(people);
				SeriesView.Series battery = new SeriesView.Series(Ui.word("Batterie", "Battery"), "", 0, Ui.TEXT,
						new String[] {Ui.word("gut", "ok"), Ui.word("schwach", "low"), Ui.word("sehr schwach", "very low")});
				for (int i = 0; scaleBattery != null && i < scaleBattery.length(); i++) {
					JSONArray b = scaleBattery.getJSONArray(i);
					battery.add(b.getLong(0), b.getInt(1));
				}
				list.add(battery);
			} else if (seriesPayloads != null) {
				// Each run of one advertisement held its values from its first to its last time.
				Map<String, SeriesView.Series> byName = new java.util.LinkedHashMap<>();
				for (int i = 0; i < seriesPayloads.length(); i++) {
					JSONArray p = seriesPayloads.getJSONArray(i);
					for (Decoder.Reading r : Decoder.decode(p.getString(1)).readings) {
						String name = r.name + (r.unit.isEmpty() ? "" : " (" + r.unit + ")");
						SeriesView.Series s = byName.get(name);
						if (s == null) {
							s = new SeriesView.Series(r.name, r.unit, decimals(r.unit), t.color, null);
							byName.put(name, s);
						}
						s.add(p.getLong(2), r.value);
						if (p.getLong(3) != p.getLong(2)) {
							s.add(p.getLong(3), r.value);
						}
					}
				}
				list.addAll(byName.values());
			}
		} catch (JSONException e) {
			status = e.getMessage();
		}
		String empty = t.tag != SCALE && seriesPayloads == null ? Ui.word("wird geladen …", "loading …")
				: Ui.word("Keine Werte im Protokoll", "No values in the log");
		series.setSeries(t.label, list, empty, now());
	}

	private static final int[] PERSON_COLORS = {Category.SENSOR.color, Category.HOME.color, Category.PEOPLE.color,
		Category.WEARABLE.color, Category.BEACON.color};

	private static int decimals(String unit) {
		switch (unit) {
		case "kg":
			return 2;
		case "mV":
		case "dBm":
			return 0;
		default:
			return 1;
		}
	}

	private void refresh() {
		if (proximity == null) {
			return;
		}
		long now = now();
		for (Iterator<Device> i = devices.values().iterator(); i.hasNext();) {
			if (now - i.next().seen > FORGET_S) {
				i.remove();
			}
		}
		List<Joined> live = join(new ArrayList<>(devices.values()));
		int rate = received - lastReceived;
		lastReceived = received;
		header.setText(String.format(Locale.ROOT, "%s · %s · %d %s · %d/s", status.isEmpty() ? "-" : status,
				people(now), live.size(), Ui.word("Geräte", "devices"), rate));
		switch (screen) {
		case RADAR:
			proximity.setRows(near(live, now));
			proximityAxis.invalidate();
			break;
		case TIMELINE:
			showTimeline(now);
			break;
		case VALUES:
			showTiles(now);
			break;
		case HOUSEHOLDS:
			households.setText(overview.length() > 0 ? overview
					: Ui.word("Die Auswertung läuft, sobald der Verlauf da ist.",
							"The analysis runs as soon as the history is in."));
			break;
		case LIST:
			shown.clear();
			shown.addAll(devices.values());
			Collections.sort(shown, new Comparator<Device>() {
				@Override
				public int compare(Device a, Device b) {
					return Double.compare(b.rssi, a.rssi);
				}
			});
			adapter.notifyDataSetChanged();
			break;
		case DETAILS:
			break;
		}
	}

	/** The Linker's tracks over these devices, each with its Devices (in the same order as its sightings). */
	private static List<Joined> join(List<Device> list) {
		List<Linker.Sighting> sightings = new ArrayList<>();
		Map<Linker.Sighting, Device> devices = new HashMap<>();
		for (Device d : list) {
			Linker.Sighting s = d.sighting();
			sightings.add(s);
			devices.put(s, d);
		}
		List<Joined> joined = new ArrayList<>();
		for (Linker.Track t : Linker.link(sightings)) {
			Joined j = new Joined();
			for (Linker.Sighting s : t.sightings) {
				j.parts.add(devices.get(s));
			}
			joined.add(j);
		}
		return joined;
	}

	private static Linker.Track track(Joined j) {
		List<Linker.Sighting> sightings = new ArrayList<>();
		for (Device d : j.parts) {
			sightings.add(d.sighting());
		}
		return Linker.link(sightings).get(0);
	}

	/** The people estimate, from the log (which lags a minute at most); "?" until the log arrived. */
	private String people(long now) {
		int n = peopleNow;
		if (n < 0) {
			return Ui.word("? Personen", "? people");
		}
		return "≈ " + n + " " + Ui.word(n == 1 ? "Person" : "Personen", n == 1 ? "person" : "people");
	}

	private List<ProximityView.Row> near(List<Joined> live, long now) {
		List<ProximityView.Row> rows = new ArrayList<>();
		for (Joined j : live) {
			Device d = j.latest();
			int min = Integer.MAX_VALUE;
			int max = Integer.MIN_VALUE;
			for (int i = 0; i < Math.min(d.recentCount, RECENT); i++) {
				min = Math.min(min, d.recent[i]);
				max = Math.max(max, d.recent[i]);
			}
			int rssi = (int) Math.round(d.rssi);
			rows.add(new ProximityView.Row(label(d), d.decoded.category.color, rssi,
					d.recentCount > 0 ? min : rssi, d.recentCount > 0 ? max : rssi, now - d.seen > STALE_S, j));
		}
		Collections.sort(rows, new Comparator<ProximityView.Row>() {
			@Override
			public int compare(ProximityView.Row a, ProximityView.Row b) {
				return Integer.compare(b.rssi, a.rssi);
			}
		});
		return rows;
	}

	/**
	 * A name for people: what the device calls itself, its beacon ID, what it is doing or what model it is, or what
	 * kind it is; plus its short address.
	 */
	private static String label(Device d) {
		Decoder.Result r = d.decoded;
		String what;
		if (r.name != null) {
			what = r.name;
		} else if (r.identity != null && r.identity.startsWith("iBeacon ")) {
			what = "iBeacon" + r.identity.substring(r.identity.indexOf(", major") + 1);
		} else if (r.status != null) {
			what = "Apple: " + r.status;
		} else if (r.model != null) {
			what = r.model;
		} else if (r.kind != null) {
			what = r.kind;
		} else {
			what = "?";
		}
		return what + " " + d.address;
	}

	/**
	 * One row per device (a track of the Linker: one device under all its addresses), the people's devices first,
	 * then items, unknown and fixed ones; within that by category and by when it first came, so that coming and
	 * going can be read row by row. Devices here nearly all the time count as fixed whatever they are.
	 */
	private void showTimeline(long now) {
		final Map<TimelineView.Row, Integer> order = new HashMap<>();
		final Map<TimelineView.Row, Long> firsts = new HashMap<>();
		List<TimelineView.Row> rows = new ArrayList<>();
		for (Joined j : historyJoined) {
			Device latest = j.latest();
			Linker.Track t = trackOf.get(j.id());
			boolean fixed = fixedIds.contains(j.id());
			Role role = fixed ? Role.FIXED : Role.of(latest.decoded);
			Category c = latest.decoded.category;
			String group = groupOf.get(j.id());
			String label = (group != null ? "[" + group + "] " : "") + label(latest)
					+ (fixed ? Ui.word(" · fest", " · fixed") : "");
			TimelineView.Row row = new TimelineView.Row(label, c.color, j);
			for (Device d : j.parts) {
				row.spans.add(new long[] {d.first, d.seen, d.rssiMax});
			}
			rows.add(row);
			order.put(row, role.ordinal() * 100 + c.ordinal());
			firsts.put(row, t.first());
		}
		Collections.sort(rows, new Comparator<TimelineView.Row>() {
			@Override
			public int compare(TimelineView.Row a, TimelineView.Row b) {
				int c = Integer.compare(order.get(a), order.get(b));
				return c != 0 ? c : Long.compare(firsts.get(a), firsts.get(b));
			}
		});
		timeline.setEmpty(Ui.word("Noch kein Verlauf", "No history yet"));
		timeline.setRows(rows, now - DAY_S, now);
		timelineAxis.setRows(rows, now - DAY_S, now);
	}

	private void showTiles(long now) {
		// The latest values per device: from the log, then what is heard live.
		Map<String, TilesView.Tile> byId = new HashMap<>();
		Map<String, Long> times = new HashMap<>();
		// Every address a sensor had, for its time series.
		Map<String, List<String>> keysById = new HashMap<>();
		List<Device> all = new ArrayList<>(history);
		all.addAll(devices.values());
		for (Device d : all) {
			if (d.decoded.values.isEmpty()) {
				continue;
			}
			String id = d.decoded.identity != null ? d.decoded.identity : d.key;
			List<String> keys = keysById.get(id);
			if (keys == null) {
				keys = new ArrayList<>();
				keysById.put(id, keys);
			}
			if (!keys.contains(d.key)) {
				keys.add(d.key);
			}
			Long t = times.get(id);
			if (t != null && t > d.seen) {
				continue;
			}
			times.put(id, d.seen);
			String when = now - d.seen < 2 * STALE_S ? Ui.word("jetzt", "now") : clock.format(new Date(d.seen * 1000));
			// The scale's broadcasts: its series is the weigh-ins, more complete than the broadcasts heard.
			byId.put(id, new TilesView.Tile(label(d), d.decoded.category.color,
					String.join(" · ", d.decoded.values), when, "Scale".equals(d.decoded.kind) ? SCALE : keys));
		}
		List<TilesView.Tile> list = new ArrayList<>(byId.values());
		if (weighIns != null && weighIns.length() > 0) {
			try {
				// The newest weigh-in the scale stored (read over a connection), and how many this week; empty ones
				// (0.00 kg) do not count.
				JSONArray w = null;
				int week = 0;
				for (int i = 0; i < weighIns.length(); i++) {
					JSONArray e = weighIns.getJSONArray(i);
					if (e.getInt(3) <= 0) {
						continue;
					}
					w = e;
					if (e.getLong(0) >= now - 7 * DAY_S) {
						week++;
					}
				}
				if (w != null) {
					String when = new SimpleDateFormat("dd.MM. HH:mm", Locale.ROOT).format(new Date(w.getLong(0) * 1000));
					list.add(new TilesView.Tile(Ui.word("Waage", "Scale") + " · " + week
							+ Ui.word(" diese Woche", " this week"), Category.SENSOR.color,
							String.format(Locale.ROOT, "%.2f kg", w.getInt(3) / 100.0), when, SCALE));
				}
			} catch (JSONException e) {
				status = "scale: " + e.getMessage();
			}
		}
		Collections.sort(list, new Comparator<TilesView.Tile>() {
			@Override
			public int compare(TilesView.Tile a, TilesView.Tile b) {
				return a.label.compareTo(b.label);
			}
		});
		tiles.setTiles(list, Ui.word("Noch keine Messwerte empfangen", "No measured values received yet"));
	}

	private static String addressType(int type) {
		switch (type) {
		case Linker.STATIC:
			return Ui.word("fest (statisch zufällig oder öffentlich)", "fixed (static random or public)");
		case Linker.RESOLVABLE:
			return Ui.word("wechselnd (auflösbar privat)", "changing (resolvable private)");
		case Linker.NON_RESOLVABLE:
			return Ui.word("wechselnd (nicht auflösbar)", "changing (non-resolvable)");
		default:
			return Ui.word("öffentlich?", "public?");
		}
	}

	/** Everything known about the picked device: what it is, its addresses, when it was here, what it sent. */
	private void showDetails() {
		long now = now();
		Joined j = picked;
		Device latest = j.latest();
		Decoder.Result r = latest.decoded;
		Linker.Track t = track(j);
		boolean fixed = lastCoverage != null && Presence.fixed(t, lastCoverage);
		Role role = fixed ? Role.FIXED : Role.of(r);
		SpannableStringBuilder sb = new SpannableStringBuilder();
		int start = sb.length();
		sb.append(label(latest));
		sb.setSpan(new RelativeSizeSpan(1.5f), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
		sb.setSpan(new ForegroundColorSpan(r.category.color), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
		sb.append(Ui.word("      (antippen: zurück)", "      (tap: back)"));
		section(sb, Ui.word("Was es ist", "What it is"));
		line(sb, Ui.word("Rolle", "Role"), Ui.word(role.german, role.english)
				+ (fixed ? Ui.word(" (fast immer da)", " (here nearly all the time)") : ""));
		line(sb, Ui.word("Art", "Kind"), Ui.word(r.category.german, r.category.english)
				+ (r.kind != null ? ", " + r.kind : ""));
		if (r.name != null) {
			line(sb, "Name", r.name);
		}
		if (r.model != null) {
			line(sb, Ui.word("Modell", "Model"), r.model);
		}
		if (r.status != null) {
			line(sb, Ui.word("Tut gerade", "Doing"), r.status);
		}
		if (r.identity != null) {
			line(sb, Ui.word("Kennung", "Identity"), r.identity);
		}
		if (r.token != null) {
			line(sb, Ui.word("Merkmal über Adresswechsel", "Kept across address changes"), r.token);
		}
		if (!r.values.isEmpty()) {
			line(sb, Ui.word("Messwerte", "Values"), String.join(" · ", r.values));
		}

		section(sb, Ui.word("Wann es da war", "When it was here"));
		long heard = Presence.heard(t);
		line(sb, Ui.word("Zuerst / zuletzt", "First / last"),
				day.format(new Date(t.first() * 1000)) + " / " + day.format(new Date(t.last() * 1000)));
		line(sb, Ui.word("Gehört insgesamt", "Heard in total"), duration(heard)
				+ (lastCoverage != null && lastCoverage.size() > 0 ? String.format(Locale.ROOT, " (%d %% %s)",
						Together.minutes(t, lastCoverage).size() * 100 / lastCoverage.size(),
						Ui.word("der gehörten Zeit", "of the time listened")) : ""));
		line(sb, Ui.word("Stärkstes Signal", "Strongest signal"), t.rssiMax() + " dBm");
		Device live = devices.get(latest.key);
		if (live != null) {
			line(sb, Ui.word("Jetzt", "Now"), String.format(Locale.ROOT, "%d dBm, %d %s",
					Math.round(live.rssi), live.count, Ui.word("Werbungen seit dem Öffnen", "adverts since opened")));
		}
		for (Device d : j.parts) {
			line(sb, clock.format(new Date(d.first * 1000)) + "–" + clock.format(new Date(d.seen * 1000)),
					String.format(Locale.ROOT, "%s, %s %d dBm, %d×", d.address, Ui.word("bis", "up to"), d.rssiMax,
							d.count));
		}

		List<String> notes = notesOf.get(j.id());
		if (notes != null) {
			section(sb, Ui.word("Haushalt, Gewohnheiten, Auffälliges", "Household, habits, unusual"));
			for (String n : notes) {
				sb.append("\n").append(n);
			}
		}
		section(sb, Ui.word("Kommt und geht zusammen mit", "Comes and goes together with"));
		List<String> partners = partnersOf.get(j.id());
		if (partners == null) {
			sb.append("\n").append(Ui.word("nichts Auffälliges (oder zu wenig Verlauf)",
					"nothing notable (or too little history)"));
		} else {
			String group = groupOf.get(j.id());
			if (group != null) {
				line(sb, Ui.word("Gruppe", "Group"), group);
			}
			for (String p : partners) {
				sb.append("\n").append(p);
			}
		}

		section(sb, Ui.word("Adressen", "Addresses"));
		Set<String> seenKeys = new LinkedHashSet<>();
		for (Device d : j.parts) {
			if (seenKeys.add(d.key)) {
				line(sb, d.address + " (" + d.key + ")", addressType(d.addressType));
			}
		}
		if (seenKeys.size() > 1) {
			sb.append("\n").append(Ui.word("Zu einem Gerät verbunden: gleiche Adresse, gleiches Merkmal, oder eine "
					+ "neue Adresse gleicher Art mit ähnlichem Signal gleich nach dem Ende der alten. Eine Vermutung.",
					"Joined into one device: same address, same kept bytes, or a new address of the same kind with a "
							+ "similar signal right after the old one ended. A guess."));
		}

		section(sb, Ui.word("Was es gesendet hat", "What it sent"));
		if (pickedPayloads == null) {
			sb.append("\n").append(Ui.word("wird geladen …", "loading …"));
		} else {
			int n = pickedPayloads.length();
			if (n > DETAIL_RUNS) {
				sb.append("\n").append(String.format(Locale.ROOT, Ui.word("die neuesten %d von %d", "the newest %d of %d"),
						DETAIL_RUNS, n));
			}
			try {
				for (int i = n - 1; i >= Math.max(0, n - DETAIL_RUNS); i--) {
					JSONArray p = pickedPayloads.getJSONArray(i);
					String hex = p.getString(1);
					line(sb, clock.format(new Date(p.getLong(2) * 1000)) + "–"
							+ clock.format(new Date(p.getLong(3) * 1000)), String.format(Locale.ROOT,
									"%d×, %s %d dBm", p.getInt(4), Ui.word("bis", "up to"), p.getInt(5)));
					int s0 = sb.length();
					for (String l : Decoder.decode(hex).lines) {
						sb.append("\n   ").append(l);
					}
					sb.append("\n   ").append(hex);
					sb.setSpan(new ForegroundColorSpan(Ui.TEXT_DIM), s0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
				}
			} catch (JSONException e) {
				sb.append("\n").append(e.getMessage());
			}
		}
		details.setText(sb);
	}

	private static void section(SpannableStringBuilder sb, String title) {
		sb.append("\n\n");
		int s = sb.length();
		sb.append(title);
		sb.setSpan(new RelativeSizeSpan(1.15f), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
	}

	private static void line(SpannableStringBuilder sb, String what, String value) {
		sb.append("\n");
		int s = sb.length();
		sb.append(what).append(": ");
		sb.setSpan(new ForegroundColorSpan(Ui.TEXT_DIM), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
		sb.append(value);
	}

	/** Two weigh-ins of the same weight this close are one weighing: the scale keeps some twice (seen: 74 s apart). */
	private static final long SAME_WEIGHING_S = 120;

	/** The weigh-ins (oldest first) with each weighing once. */
	private static JSONArray oneWeighing(JSONArray all) {
		JSONArray out = new JSONArray();
		long lastTime = -1;
		int lastWeight = -1;
		try {
			for (int i = 0; i < all.length(); i++) {
				JSONArray w = all.getJSONArray(i);
				if (w.getInt(3) == lastWeight && w.getLong(0) - lastTime <= SAME_WEIGHING_S) {
					continue;
				}
				lastTime = w.getLong(0);
				lastWeight = w.getInt(3);
				out.put(w);
			}
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
		return out;
	}

	/** A group's role guess and what it rests on, as lines for the households screen (see Visits). */
	private static List<String> visitLines(Visits.Profile p) {
		List<String> out = new ArrayList<>();
		String kind;
		switch (p.kind) {
		case RESIDENT:
			kind = String.format(Locale.ROOT, Ui.word("wohnt hier (%d von %d Nächten)", "lives here (%d of %d nights)"),
					p.nights, p.nightsListened);
			break;
		case DAYTIME:
			kind = Ui.word("tagsüber lange hier (wohnt oder arbeitet hier, nachts woanders)",
					"here for long days (lives or works here, nights elsewhere)");
			break;
		case REGULAR:
			kind = Ui.word("regelmäßiger Besuch", "regular visitor");
			break;
		case OCCASIONAL:
			kind = Ui.word("gelegentlicher Besuch", "occasional visitor");
			break;
		default:
			kind = Ui.word("geht vorbei", "passes by");
			break;
		}
		String sure = p.confidence == Visits.Confidence.HIGH ? Ui.word("sicher", "likely")
				: p.confidence == Visits.Confidence.MEDIUM ? Ui.word("wahrscheinlich", "probably")
						: Ui.word("vermutlich, wenig Daten", "a guess, little data");
		out.add(Ui.word("Rolle: ", "Role: ") + kind + " (" + sure + ")");
		if (p.stays.isEmpty()) {
			return out;
		}
		out.add(String.format(Locale.ROOT, Ui.word("an %d von %d Tagen, %d Aufenthalte, meist %s (%s bis %s)",
				"on %d of %d days, %d stays, typically %s (%s to %s)"), p.days, p.daysListened, p.stays.size(),
				duration(p.typical * 60L), duration(p.shortish * 60L), duration(p.longish * 60L)));
		StringBuilder days = new StringBuilder();
		String[] names = Ui.word("Mo Di Mi Do Fr Sa So", "Mon Tue Wed Thu Fri Sat Sun").split(" ");
		for (int d = 0; d < 7; d++) {
			if (p.weekdays[d] > 0) {
				days.append(days.length() > 0 ? ", " : "").append(names[d]);
			}
		}
		StringBuilder hours = new StringBuilder();
		for (int h : Visits.mainHours(p)) {
			hours.append(hours.length() > 0 ? ", " : "").append(String.format(Locale.ROOT, "%02d", h));
		}
		out.add(String.format(Locale.ROOT, Ui.word("kommt meist %02d:%02d, geht %02d:%02d; %s; meist um %s Uhr",
				"usually arrives %02d:%02d, leaves %02d:%02d; %s; mostly at %s h"), p.arrives / 60, p.arrives % 60,
				p.leaves / 60, p.leaves % 60, days, hours));
		String last = new SimpleDateFormat("dd.MM. HH:mm", Locale.ROOT).format(new Date(p.last * 60000));
		StringBuilder when = new StringBuilder(Ui.word("zuletzt da: ", "last here: ") + last);
		// Not for residents: their stays run through the nights, so the distance between them says nothing.
		if (p.everyDays > 0 && p.kind != Visits.Kind.RESIDENT) {
			when.append(p.everyDays <= 1 ? Ui.word("; kommt täglich", "; comes daily")
					: String.format(Locale.ROOT, Ui.word("; kommt etwa alle %.0f Tage", "; comes about every %.0f days"),
							p.everyDays));
		}
		if (p.awayLong) {
			when.append(Ui.word("; jetzt länger weg als üblich", "; away longer than usual now"));
		}
		out.add(when.toString());
		return out;
	}

	private static String duration(long seconds) {
		if (seconds < 3600) {
			return seconds / 60 + " min";
		}
		return String.format(Locale.ROOT, "%d h %02d min", seconds / 3600, seconds % 3600 / 60);
	}

	private CharSequence describe(Device d, long now) {
		SpannableStringBuilder sb = new SpannableStringBuilder();
		String title = String.format(Locale.ROOT, "%s  %d dBm  ×%d  %ds", d.address, Math.round(d.rssi), d.count,
				now - d.seen);
		if (d.decoded.name != null) {
			title += "  " + d.decoded.name;
		}
		if (d.decoded.kind != null) {
			title += "  [" + d.decoded.kind + "]";
		}
		sb.append(title);
		sb.setSpan(new ForegroundColorSpan(now - d.seen > STALE_S ? Ui.TEXT_DIM : d.decoded.category.color), 0,
				d.address.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
		int start = sb.length();
		for (String line : d.decoded.lines) {
			sb.append("\n").append(line);
		}
		sb.append("\n").append(d.hex);
		sb.setSpan(new ForegroundColorSpan(Ui.TEXT_DIM), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
		sb.setSpan(new RelativeSizeSpan(0.8f), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
		return sb;
	}

	private final class Adapter extends BaseAdapter {
		@Override
		public int getCount() {
			return shown.size();
		}

		@Override
		public Object getItem(int position) {
			return shown.get(position);
		}

		@Override
		public long getItemId(int position) {
			return position;
		}

		@Override
		public View getView(int position, View convert, ViewGroup parent) {
			TextView t = (TextView) convert;
			if (t == null) {
				t = Ui.text(MainActivity.this, 1);
				t.setTextSize(TypedValue.COMPLEX_UNIT_PX, textPx);
				t.setShadowLayer(0, 0, 0, 0);
				int pad = Math.round(textPx / 2);
				t.setPadding(0, pad / 2, 0, pad);
			}
			t.setText(describe(shown.get(position), now()));
			return t;
		}
	}
}
