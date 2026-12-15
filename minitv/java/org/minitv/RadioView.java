/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minitv;

import android.content.Context;
import android.graphics.Canvas;
import android.media.AudioManager;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The radio channel, made for older people: only touching, no gestures, one large text size, few things at a time.
 * At the top five tabs: the stations with a heart, local stations, music, countries, and more (the other categories
 * of TuneIn, the search and the settings); the top right corner stays free for the power button (where there is one). Below them a page:
 * on the heart and local pages its stations as logos (twelve at a time); further down the tree and in a search one
 * station per row, its logo and its name (four at a time); links as wide buttons (six at a time). At the bottom, only when
 * there is somewhere to go, big buttons go back up and to the next or previous screen. A station plays when it is
 * touched and gets or loses its heart when it is held for three seconds (not on the heart page, the home of the
 * radio); the one playing is framed, the ones with a heart carry one (except on the heart page, where all have one). The settings are rows of their own: a name, and
 * minus and plus or on and off.
 */
final class RadioView extends View {
	interface Listener {
		void onStation(Radio.Item station);

		/** The TV button: back to television. */
		void onTv();
	}

	interface Loaded {
		void done(boolean ok);
	}

	private static final int LOGOS = 12, LOGO_ROWS = 2, LOGO_COLS = 6, STATION_ROWS = 4;
	private static final int LINKS = 6, LINK_ROWS = 3, LINK_COLS = 2;
	static final int ACCENT = 0xFF2F7BEA;
	private static final int BUTTON = 0xFF24344D, DIMMED = 0xFF1A1A1A;
	// The settings: a number with minus and plus, or on and off; three to a screen.
	private static final String[] SETTING_KEYS = { "volume", "bass", "treble", "speak_channel", "clock" };
	// All five on a TV set, whose remote has no page buttons to press; three to a screen on a touch screen.
	private static final int SETTING_ROWS = 5;
	// The heart page while a new heart waits for a place: which station gives its heart up.
	private static final String REPLACE = "replace";
	private static final String[] TAB_LINKS = { Radio.FAVORITES, Radio.LOCAL_KEY, Radio.MUSIC, Radio.COUNTRIES, Radio.MORE };
	private static final String[] TAB_WORDS = { null, "local", "music", "countries", "more" };
	private static final boolean GERMAN = "de".equals(Locale.getDefault().getLanguage());
	// The search keyboard: three rows of letters, then space, delete and search.
	private static final String[] KEY_ROWS = GERMAN ? new String[] { "QWERTZUIOPÜ", "ASDFGHJKLÖÄ", "YXCVBNM" }
			: new String[] { "QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM" };
	private static final int KEY_COLS = KEY_ROWS[0].length();

	/** What fits on the screen at once: a run of stations (logos) or of links (buttons) of a page. */
	private static final class Screen {
		final int first, count;
		final boolean stations;

		Screen(int first, int count, boolean stations) {
			this.first = first;
			this.count = count;
			this.stations = stations;
		}
	}

	/** A page: what it shows, the screen of it shown, and whether it is still wanted (for its logos). */
	private final class Page {
		final String link;
		final List<Radio.Item> items;
		final List<Screen> screens = new ArrayList<>();
		// Stations as a grid of logos (the heart and local pages, chosen from at a glance) or as rows of logo and name
		// (further down and in a search, where names tell the many unknown stations apart).
		final boolean grid;
		int screen;
		// On a TV set a list is one column that scrolls: the first item shown.
		int offset;
		volatile boolean alive = true;

		Page(String link, List<Radio.Item> items) {
			this.link = link;
			this.items = items;
			grid = Radio.FAVORITES.equals(link) || Radio.LOCAL_KEY.equals(link) || REPLACE.equals(link);
			// Stations and links each in runs of their own, so that a screen is all logos or all buttons.
			for (int i = 0; i < items.size();) {
				boolean station = items.get(i).isStation();
				int start = i, max = station ? (grid ? LOGOS : STATION_ROWS)
						: Radio.SETTINGS.equals(link) ? (tvSet ? SETTING_ROWS : 3) : LINKS;
				while (i < items.size() && i - start < max && items.get(i).isStation() == station) i++;
				screens.add(new Screen(start, i - start, station));
			}
		}

		Screen current() {
			return screens.isEmpty() ? null : screens.get(screen);
		}
	}

	private final Listener listener;
	private final Favorites favorites;
	private final AudioManager audio;
	// The pages opened, the current one last; the first is the one of a tab.
	private final List<Page> pages = new ArrayList<>();
	private String tabLink = Radio.FAVORITES;
	private String playing;
	private boolean loading;
	// A TV set, run with a remote: the TV button has the top right corner. Elsewhere the power button (a view of its
	// own over this one) has it and the TV button is left of it, so that a touch screen can go back to the TV too.
	private boolean tvSet;
	private final RectF tv = new RectF();
	// The remote: a white frame on what OK presses, moved with the arrow keys; shown once an arrow key or OK was used,
	// and always on a TV set.
	private boolean remote;
	private RectF focused;
	private final RectF ring = new RectF();
	private final StringBuilder query = new StringBuilder();
	// The station that gets a heart once the one to give it up is chosen (on the REPLACE page).
	private Radio.Item waiting;

	private final RectF[] logoRects = new RectF[LOGOS];
	private final RectF[] rowRects = new RectF[STATION_ROWS];
	// A TV set's list: one column of rows, as many as fit, scrolled with Up and Down.
	private final List<RectF> listRects = new ArrayList<>();
	private final RectF scrollbar = new RectF();
	private final RectF[] linkRects = new RectF[LINKS];
	private final RectF[] tabs = new RectF[TAB_LINKS.length];
	private final List<RectF> keys = new ArrayList<>();
	private final List<String> keyLabels = new ArrayList<>();
	private final RectF field = new RectF();
	// Per settings row: the row, its minus (or on/off) button and its plus button.
	private final RectF[][] settingRects = new RectF[SETTING_ROWS][3];
	private final RectF back = new RectF(), previous = new RectF(), next = new RectF();
	private float barHeight, navHeight, gap;
	private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
	// The one text size of the radio, set in layoutAll.
	private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
	private final Rect source = new Rect();
	private final RectF framed = new RectF(), label = new RectF();
	private final Path shape = new Path();

	RadioView(Context context, Favorites favorites, Listener listener) {
		super(context);
		this.favorites = favorites;
		this.listener = listener;
		audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
		setBackgroundColor(Color.BLACK);
		frame.setColor(ACCENT);
		frame.setStyle(Paint.Style.STROKE);
		stroke.setColor(Color.WHITE);
		stroke.setStyle(Paint.Style.STROKE);
		stroke.setStrokeCap(Paint.Cap.ROUND);
		stroke.setStrokeJoin(Paint.Join.ROUND);
		text.setTypeface(Font.bold(context));
		text.setColor(Color.WHITE);
		text.setTextAlign(Paint.Align.CENTER);
		for (int i = 0; i < LOGOS; i++) logoRects[i] = new RectF();
		for (int i = 0; i < STATION_ROWS; i++) rowRects[i] = new RectF();
		for (int i = 0; i < LINKS; i++) linkRects[i] = new RectF();
		for (int i = 0; i < tabs.length; i++) tabs[i] = new RectF();
		for (RectF[] row : settingRects) for (int i = 0; i < row.length; i++) row[i] = new RectF();
		setVisibility(GONE);
	}

	/** The app has no translations; the categories and pages come from TuneIn in the language of the device. */
	private static String word(String key) {
		switch (key) {
		case "local":
			return GERMAN ? "Lokal" : "Local";
		case "music":
			return GERMAN ? "Musik" : "Music";
		case "countries":
			return GERMAN ? "Länder" : "Countries";
		case "more":
			return GERMAN ? "Mehr" : "More";
		case "search":
			return GERMAN ? "Suche" : "Search";
		case "find":
			return GERMAN ? "Suchen" : "Search";
		case "settings":
			return GERMAN ? "Einstellungen" : "Settings";
		case "volume":
			return GERMAN ? "Lautst\u00e4rke" : "Volume";
		case "bass":
			return "Bass";
		case "treble":
			return GERMAN ? "H\u00f6hen" : "Treble";
		case "speak_channel":
			return GERMAN ? "Sender ansagen" : "Say the station";
		case "clock":
			return GERMAN ? "Uhrzeit zeigen" : "Show the time";
		case "on":
			return GERMAN ? "Ein" : "On";
		case "off":
			return GERMAN ? "Aus" : "Off";
		case "which":
			return GERMAN ? "Welcher Sender soll raus?" : "Which station goes?";
		case "space":
			return GERMAN ? "Leertaste" : "Space";
		case "delete":
			return GERMAN ? "Löschen" : "Delete";
		case "back":
			return GERMAN ? "Zurück" : "Back";
		case "no-hearts":
			return GERMAN ? "Ein Senderlogo 3 Sekunden lang drücken: Dann kommt der Sender hierher."
					: "Hold a station logo for 3 seconds to put the station here.";
		case "nothing":
			return GERMAN ? "Nichts gefunden." : "Nothing found.";
		default:
			throw new IllegalArgumentException(key);
		}
	}

	void setTvSet(boolean tvSet) {
		this.tvSet = tvSet;
		remote = tvSet;
		layoutAll();
		invalidate();
	}

	/** What the remote can reach now, in no particular order: everything a tap would do something with. */
	private List<RectF> targets() {
		List<RectF> t = new ArrayList<>();
		for (RectF r : tabs) t.add(r);
		t.add(tv);
		Page p = current();
		if (p == null) return t;
		Screen s = p.current();
		if (Radio.SEARCH.equals(p.link)) {
			t.addAll(keys);
		} else if (Radio.SETTINGS.equals(p.link)) {
			for (int i = 0; i < s.count; i++) {
				t.add(settingRects[i][1]);
				// A switch is one button.
				if (!isSwitch(p.items.get(s.first + i).id)) t.add(settingRects[i][2]);
			}
		} else if (listMode(p)) {
			for (int i = 0; i < visibleRows(p); i++) t.add(listRects.get(i));
		} else if (s != null) {
			RectF[] rects = !s.stations ? linkRects : p.grid ? logoRects : rowRects;
			for (int i = 0; i < s.count; i++) t.add(rects[i]);
		}
		if (navHeight > 0) {
			if (pages.size() > 1) t.add(back);
			if (!listMode(p) && p.screen > 0) t.add(previous);
			if (!listMode(p) && p.screen < p.screens.size() - 1) t.add(next);
		}
		return t;
	}

	/** Where the frame goes when it has no place (yet) on this page: the first station or link, else the first tab. */
	private RectF focusTarget() {
		List<RectF> t = targets();
		if (focused != null && t.contains(focused)) return focused;
		int content = tabs.length + 1;
		return t.size() > content ? t.get(content) : t.get(0);
	}

	/** An arrow key: the frame to the nearest thing in that direction (dx, dy: -1, 0 or 1). */
	void arrow(int dx, int dy) {
		RectF from = focusTarget();
		if (!remote) {
			// The first key only shows where the frame is.
			remote = true;
			focused = from;
			invalidate();
			return;
		}
		Page p = current();
		int slot = listMode(p) && dy != 0 ? listRects.indexOf(from) : -1;
		if (slot >= 0) {
			int index = p.offset + slot + dy;
			// Within the list the frame moves, and at its edge the list moves under it; past the first and the last
			// item the frame leaves the list (to the tabs, to Zurück).
			if (index >= 0 && index < p.items.size()) {
				if (slot + dy >= visibleRows(p)) p.offset++;
				else if (slot + dy < 0) p.offset--;
				else focused = listRects.get(slot + dy);
				invalidate();
				return;
			}
		}
		RectF best = null;
		float bestScore = Float.MAX_VALUE;
		for (RectF r : targets()) {
			float primary = dx != 0 ? (r.centerX() - from.centerX()) * dx : (r.centerY() - from.centerY()) * dy;
			if (r == from || primary <= 1) continue;
			// Off to the side counts three times, so that the frame goes straight on rather than across.
			float side = dx != 0 ? apart(r.top, r.bottom, from.top, from.bottom) : apart(r.left, r.right, from.left, from.right);
			float score = primary + 3 * side;
			if (score < bestScore) {
				bestScore = score;
				best = r;
			}
		}
		if (best != null) focused = best;
		invalidate();
	}

	private static float apart(float a1, float a2, float b1, float b2) {
		return Math.max(0, Math.max(a1, b1) - Math.min(a2, b2));
	}

	/** OK on the remote: what is framed is pressed, as by a touch. */
	void okKey() {
		RectF r = focusTarget();
		if (!remote) {
			remote = true;
			focused = r;
			invalidate();
			return;
		}
		focused = r;
		tap(r.centerX(), r.centerY());
	}

	/** OK held for three seconds: the framed station gets or loses its heart. */
	void holdOkKey() {
		RectF r = focusTarget();
		hold(r.centerX(), r.centerY());
	}

	/**
	 * On a TV set the pages of stations and links further down are one scrolling column (no page buttons, which a
	 * remote reaches only the long way round); the logo grids, the search and the settings are as everywhere.
	 */
	private boolean listMode(Page p) {
		return tvSet && p != null && !p.grid && !Radio.SEARCH.equals(p.link) && !Radio.SETTINGS.equals(p.link);
	}

	private int visibleRows(Page p) {
		return Math.max(0, Math.min(listRects.size(), p.items.size() - p.offset));
	}

	/** Whether a page is there, so that stations can be shown and played. */
	boolean loaded() {
		return !pages.isEmpty();
	}

	/**
	 * Shows the hearts; the first time ever they are filled with the local stations first. done comes on the main
	 * thread.
	 */
	void start(Loaded done) {
		if (favorites.seeded()) {
			showFavorites();
			post(() -> done.done(true));
			return;
		}
		loading = true;
		invalidate();
		Radio.page(Radio.LOCAL_KEY, items -> post(() -> {
			loading = false;
			if (items == null || items.isEmpty()) {
				invalidate();
				done.done(false);
				return;
			}
			favorites.seed(items);
			showFavorites();
			done.done(true);
		}));
	}

	void setPlaying(String id) {
		playing = id;
		invalidate();
	}

	/** A tap at this point: true when it hit something of the radio (a button, a tile), false for the TV to zap. */
	boolean tap(float x, float y) {
		Page p = current();
		if (tv.contains(x, y)) {
			listener.onTv();
			return true;
		}
		if (navHeight > 0 && y >= getHeight() - navHeight) {
			if (pages.size() > 1 && back.contains(x, y)) back();
			else if (previous.contains(x, y)) turn(-1);
			else if (next.contains(x, y)) turn(1);
			// The bar is never a place to zap from: a button just missed must not change the channel.
			return true;
		}
		if (y < barHeight) {
			for (int i = 0; i < tabs.length; i++) {
				if (!tabs[i].contains(x, y)) continue;
				if (Radio.FAVORITES.equals(TAB_LINKS[i])) showFavorites();
				else open(TAB_LINKS[i], true);
				return true;
			}
			return false;
		}
		if (p == null) return false;
		if (listMode(p)) {
			int index = itemAt(x, y);
			if (index >= 0) choose(index);
			return index >= 0;
		}
		if (Radio.SETTINGS.equals(p.link)) {
			Screen s = p.current();
			for (int i = 0; i < s.count; i++) {
				String key = p.items.get(s.first + i).id;
				if (settingRects[i][1].contains(x, y)) change(key, -1);
				else if (settingRects[i][2].contains(x, y)) change(key, 1);
				// A switch is one button over both places.
				else if (isSwitch(key) && settingRects[i][1].top <= y && y <= settingRects[i][1].bottom
						&& x >= settingRects[i][1].left) change(key, 1);
			}
			invalidate();
			return true;
		}
		if (Radio.SEARCH.equals(p.link)) {
			for (int i = 0; i < keys.size(); i++) {
				if (keys.get(i).contains(x, y)) {
					typed(keyLabels.get(i));
					return true;
				}
			}
			return true;
		}
		int index = itemAt(x, y);
		if (index >= 0) choose(index);
		return index >= 0;
	}

	/**
	 * Held for three seconds: a station gets its heart, or loses it. True when it hit a station. Not on the heart page:
	 * that is the home of the radio, where a long touch by mistake must not take a station away.
	 */
	boolean hold(float x, float y) {
		if (current() == null || Radio.FAVORITES.equals(current().link) || REPLACE.equals(current().link)) return false;
		int index = y < barHeight || (navHeight > 0 && y >= getHeight() - navHeight) ? -1 : itemAt(x, y);
		if (index < 0 || !current().items.get(index).isStation()) return false;
		Radio.Item station = current().items.get(index);
		if (!favorites.contains(station.id) && favorites.full()) {
			// No room on the heart page: it opens and asks which station makes room for this one.
			waiting = station;
			show(new Page(REPLACE, favorites.list()), false);
			return true;
		}
		favorites.toggle(station);
		invalidate();
		return true;
	}

	private int itemAt(float x, float y) {
		Page p = current();
		if (listMode(p)) {
			for (int i = 0; i < visibleRows(p); i++) {
				if (listRects.get(i).contains(x, y)) return p.offset + i;
			}
			return -1;
		}
		Screen s = p == null || Radio.SEARCH.equals(p.link) || Radio.SETTINGS.equals(p.link) ? null : p.current();
		if (s == null) return -1;
		RectF[] rects = !s.stations ? linkRects : p.grid ? logoRects : rowRects;
		for (int i = 0; i < s.count; i++) {
			if (rects[i].contains(x, y)) return s.first + i;
		}
		return -1;
	}

	private static boolean isSwitch(String key) {
		return key.equals("speak_channel") || key.equals("clock");
	}

	/** The value of a setting as shown: the volume step, the bass or treble with its sign, on or off. */
	private String settingValue(String key) {
		switch (key) {
		case "volume":
			return String.valueOf(audio.getStreamVolume(AudioManager.STREAM_MUSIC));
		case "speak_channel":
			return word(Settings.speakChannel() ? "on" : "off");
		case "clock":
			return word(Settings.clock() ? "on" : "off");
		default:
			int n = Settings.numberValue(key);
			return n > 0 ? "+" + n : String.valueOf(n);
		}
	}

	/** Minus (-1) or plus (1); a switch turns over either way. */
	private void change(String key, int step) {
		String problem;
		switch (key) {
		case "volume":
			int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
			int volume = Math.max(0, Math.min(max, audio.getStreamVolume(AudioManager.STREAM_MUSIC) + step));
			audio.setStreamVolume(AudioManager.STREAM_MUSIC, volume, 0);
			return;
		case "speak_channel":
			problem = Settings.set(key, Settings.speakChannel() ? "off" : "on");
			break;
		case "clock":
			problem = Settings.set(key, Settings.clock() ? "off" : "on");
			break;
		default:
			int n = Math.max(Settings.numberMin(key), Math.min(Settings.numberMax(key), Settings.numberValue(key) + step));
			problem = Settings.set(key, String.valueOf(n));
			break;
		}
		// The values come from the rows themselves, so a refusal would be a bug here.
		if (problem != null) throw new IllegalStateException(problem);
	}

	private void typed(String key) {
		if (key.equals(word("space"))) {
			if (query.length() > 0 && query.charAt(query.length() - 1) != ' ') query.append(' ');
		} else if (key.equals(word("delete"))) {
			if (query.length() > 0) query.setLength(query.length() - 1);
		} else if (key.equals(word("find"))) {
			if (query.toString().trim().isEmpty()) return;
			open(Radio.search(query.toString().trim()), false);
		} else {
			query.append(key);
		}
		invalidate();
	}

	/** Back: up one page; false on the first one. */
	boolean back() {
		if (pages.size() < 2) return false;
		pages.remove(pages.size() - 1).alive = false;
		layoutAll();
		invalidate();
		return true;
	}

	private void turn(int step) {
		Page p = current();
		int screen = p.screen + step;
		if (screen < 0 || screen >= p.screens.size()) return;
		p.screen = screen;
		layoutAll();
		invalidate();
	}

	private void choose(int index) {
		Radio.Item item = current().items.get(index);
		if (REPLACE.equals(current().link)) {
			favorites.replace(item.id, waiting);
			waiting = null;
			back();
		} else if (item.isStation()) {
			listener.onStation(item);
		} else if (Radio.SEARCH.equals(item.link)) {
			query.setLength(0);
			show(new Page(Radio.SEARCH, Collections.emptyList()), false);
		} else if (Radio.SETTINGS.equals(item.link)) {
			List<Radio.Item> rows = new ArrayList<>();
			for (String key : SETTING_KEYS) rows.add(new Radio.Item(key, word(key), null, Radio.SETTINGS));
			show(new Page(Radio.SETTINGS, rows), false);
		} else {
			open(item.link, false);
		}
	}

	private void showFavorites() {
		show(new Page(Radio.FAVORITES, favorites.list()), true);
	}

	/** Opens a page, from a tab (fresh) or a link (on top); the old page stays, dimmed, until the new one is there. */
	private void open(String link, boolean fresh) {
		loading = true;
		invalidate();
		Radio.page(link, items -> post(() -> {
			loading = false;
			if (items == null) {
				MqttService.error("radio", "radio page not available: " + link, "radio-page");
				invalidate();
				return;
			}
			if (Radio.MORE.equals(link)) {
				// The search and the settings are this app's own: after TuneIn's categories.
				items.add(new Radio.Item(Radio.SEARCH, word("search"), null, Radio.SEARCH));
				items.add(new Radio.Item(Radio.SETTINGS, word("settings"), null, Radio.SETTINGS));
			}
			show(new Page(link, items), fresh);
		}));
	}

	private void show(Page page, boolean fresh) {
		if (fresh) {
			for (Page p : pages) p.alive = false;
			pages.clear();
			tabLink = page.link;
		}
		pages.add(page);
		// A new page: the frame starts on its first station or link.
		focused = null;
		layoutAll();
		invalidate();
		Radio.logos(page.items, this::postInvalidate, () -> page.alive);
	}

	private Page current() {
		return pages.isEmpty() ? null : pages.get(pages.size() - 1);
	}

	@Override
	protected void onSizeChanged(int w, int h, int oldw, int oldh) {
		layoutAll();
	}

	private void layoutAll() {
		int w = getWidth(), h = getHeight();
		if (w == 0 || h == 0) return;
		gap = Math.min(w, h) / 32f;
		barHeight = PowerButton.height(h);
		text.setTextSize(barHeight * 0.4f);
		// Tabs of the same width; then the TV button, and on a touch screen the power button in the corner.
		float corner = PowerButton.width(h) * (tvSet ? 1 : 2);
		float tabWidth = (w - corner) / (float) tabs.length;
		float m = barHeight * 0.1f;
		tv.set(w - corner + m, m, w - corner + PowerButton.width(h) - m, barHeight - m);
		for (int i = 0; i < tabs.length; i++) tabs[i].set(i * tabWidth, 0, (i + 1) * tabWidth, barHeight);
		// The bottom bar: back at the left, previous and next at the right, wide apart so that they are not mixed up.
		Page p = current();
		navHeight = p != null && (pages.size() > 1 || (!listMode(p) && p.screens.size() > 1)) ? barHeight : 0;
		float top = h - navHeight + gap / 2, bottom = h - gap / 2, unit = navHeight;
		back.set(gap, top, gap + 3.2f * unit, bottom);
		next.set(w - gap - 1.6f * unit, top, w - gap, bottom);
		previous.set(next.left - 3.4f * unit, top, next.left - 1.8f * unit, bottom);
		layoutContent(w, h);
	}

	private void layoutContent(int w, int h) {
		float top = barHeight, height = h - barHeight - navHeight;
		// Logos: square, the biggest that the grid allows.
		float size = Math.min((w - (LOGO_COLS + 1) * gap) / LOGO_COLS, (height - (LOGO_ROWS + 1) * gap) / LOGO_ROWS);
		float left = (w - LOGO_COLS * size - (LOGO_COLS - 1) * gap) / 2;
		float y0 = top + (height - LOGO_ROWS * size - (LOGO_ROWS - 1) * gap) / 2;
		for (int i = 0; i < LOGOS; i++) {
			float x = left + (i % LOGO_COLS) * (size + gap), y = y0 + (i / LOGO_COLS) * (size + gap);
			logoRects[i].set(x, y, x + size, y + size);
		}
		// Station rows: across the width, the logo square at the left.
		float stationRow = Math.min((height - (STATION_ROWS + 1) * gap / 2) / STATION_ROWS, barHeight);
		float sy0 = top + (height - STATION_ROWS * stationRow - (STATION_ROWS - 1) * gap / 2) / 2;
		for (int i = 0; i < STATION_ROWS; i++) {
			float y = sy0 + i * (stationRow + gap / 2);
			rowRects[i].set(2 * gap, y, w - 2 * gap, y + stationRow);
		}
		// Links: wide buttons in two columns, filled down the first column, then the second, as one reads a list.
		float bw = (w - (LINK_COLS + 1) * gap * 2) / LINK_COLS;
		float bh = Math.min((height - (LINK_ROWS + 1) * gap) / LINK_ROWS, barHeight);
		float ly0 = top + (height - LINK_ROWS * bh - (LINK_ROWS - 1) * gap) / 2;
		for (int i = 0; i < LINKS; i++) {
			int col = i / LINK_ROWS, row = i % LINK_ROWS;
			float x = 2 * gap + col * (bw + 2 * gap), y = ly0 + row * (bh + gap);
			linkRects[i].set(x, y, x + bw, y + bh);
		}
		layoutKeyboard(w, top, height);
		// Settings: rows across the width, the name at the left, the buttons at the right.
		int settingRows = tvSet ? SETTING_ROWS : 3;
		float rh = Math.min((height - (settingRows + 1) * gap) / settingRows, barHeight * 1.1f);
		float ry0 = top + (height - settingRows * rh - (settingRows - 1) * gap) / 2;
		for (int i = 0; i < settingRows; i++) {
			float y = ry0 + i * (rh + gap), right = w - 2 * gap;
			settingRects[i][0].set(2 * gap, y, right, y + rh);
			settingRects[i][2].set(right - 1.6f * rh, y, right, y + rh);
			settingRects[i][1].set(right - 5.2f * rh, y, right - 3.6f * rh, y + rh);
		}
		// The TV set's list: rows as high as most of a tab, as many as fit, a narrow scroll bar at the right.
		listRects.clear();
		float listRow = barHeight * 0.8f;
		int n = (int) ((height - gap) / (listRow + gap));
		float ly = top + (height - n * listRow - (n - 1) * gap) / 2;
		for (int i = 0; i < n; i++) {
			float y = ly + i * (listRow + gap);
			listRects.add(new RectF(2 * gap, y, w - 3 * gap, y + listRow));
		}
		scrollbar.set(w - 2 * gap, ly, w - 1.4f * gap, ly + n * listRow + (n - 1) * gap);
		frame.setStrokeWidth(gap / 1.5f);
	}

	/** The search: the text typed in a field, the letter keys below it, space, delete and search in the last row. */
	private void layoutKeyboard(int w, float top, float height) {
		keys.clear();
		keyLabels.clear();
		float small = gap / 2, rowHeight = (height - 6 * small) / 5;
		field.set(gap, top + small, w - gap, top + small + rowHeight);
		float keyWidth = (w - 2 * gap - (KEY_COLS - 1) * small) / KEY_COLS;
		for (int r = 0; r < KEY_ROWS.length; r++) {
			String row = KEY_ROWS[r];
			float y = top + small + (r + 1) * (rowHeight + small);
			float x = (w - row.length() * keyWidth - (row.length() - 1) * small) / 2;
			for (int i = 0; i < row.length(); i++) {
				keys.add(new RectF(x, y, x + keyWidth, y + rowHeight));
				keyLabels.add(row.substring(i, i + 1));
				x += keyWidth + small;
			}
		}
		float y = top + small + 4 * (rowHeight + small), third = (w - 2 * gap - 2 * small) / 3;
		String[] last = { word("space"), word("delete"), word("find") };
		for (int i = 0; i < last.length; i++) {
			float x = gap + i * (third + small);
			keys.add(new RectF(x, y, x + third, y + rowHeight));
			keyLabels.add(last[i]);
		}
	}

	@Override
	protected void onDraw(Canvas canvas) {
		drawTabs(canvas);
		Page p = current();
		if (p != null) {
			if (Radio.SEARCH.equals(p.link)) {
				drawKeyboard(canvas);
			} else if (Radio.SETTINGS.equals(p.link)) {
				drawSettings(canvas, p);
			} else if (p.items.isEmpty()) {
				label.set(2 * gap, barHeight, getWidth() - 2 * gap, getHeight() - navHeight);
				drawLines(canvas, word(Radio.FAVORITES.equals(p.link) ? "no-hearts" : "nothing"), label, 4);
			} else if (listMode(p)) {
				drawList(canvas, p);
			} else {
				Screen s = p.current();
				for (int i = 0; i < s.count; i++) {
					Radio.Item item = p.items.get(s.first + i);
					boolean chosen = item.isStation() && item.id.equals(playing);
					if (s.stations && p.grid) drawLogo(canvas, item, logoRects[i], chosen);
					else if (s.stations) drawRow(canvas, item, rowRects[i], chosen);
					else drawLink(canvas, item, linkRects[i]);
				}
			}
			drawNav(canvas, p);
		}
		fill.setColor(ACCENT);
		canvas.drawRoundRect(tv, tv.height() / 2, tv.height() / 2, fill);
		canvas.drawText("TV", tv.centerX(), tv.centerY() - (text.ascent() + text.descent()) / 2, text);
		if (loading) {
			// Something happens: the page dims until the new one is there.
			fill.setColor(0x99000000);
			canvas.drawRect(0, barHeight, getWidth(), getHeight(), fill);
		}
		if (remote && current() != null) {
			focused = focusTarget();
			float out = gap / 2;
			ring.set(focused.left - out, focused.top - out, focused.right + out, focused.bottom + out);
			stroke.setStrokeWidth(gap / 2);
			canvas.drawRect(ring, stroke);
		}
	}

	private void drawTabs(Canvas canvas) {
		float baseline = barHeight / 2 - (text.ascent() + text.descent()) / 2;
		for (int i = 0; i < tabs.length; i++) {
			RectF t = tabs[i];
			boolean active = TAB_LINKS[i].equals(tabLink);
			if (i == 0) {
				heart(canvas, t.centerX(), t.centerY(), text.getTextSize() * 1.4f);
			} else {
				text.setColor(active ? Color.WHITE : 0xFFA0A0A0);
				canvas.drawText(word(TAB_WORDS[i]), t.centerX(), baseline, text);
				text.setColor(Color.WHITE);
			}
			if (active) {
				fill.setColor(ACCENT);
				canvas.drawRect(t.left + 2 * gap, barHeight - gap / 1.2f, t.right - 2 * gap, barHeight - gap / 4, fill);
			}
		}
	}

	/** A logo as it is, square; the name instead while it loads or when there is none; a heart when it has one. */
	private void drawLogo(Canvas canvas, Radio.Item item, RectF r, boolean chosen) {
		if (item.bitmap != null) {
			source.set(0, 0, item.bitmap.getWidth(), item.bitmap.getHeight());
			canvas.drawBitmap(item.bitmap, source, r, bitmapPaint);
		} else {
			fill.setColor(0xFF303030);
			canvas.drawRect(r, fill);
			drawLines(canvas, item.name, r, 3);
		}
		if (chosen) {
			float in = frame.getStrokeWidth() / 2;
			framed.set(r.left - in, r.top - in, r.right + in, r.bottom + in);
			canvas.drawRect(framed, frame);
		}
		// Logos show on the heart, replace and local pages; only the local one mixes stations with and without one.
		if (Radio.LOCAL_KEY.equals(current().link) && favorites.contains(item.id)) {
			float s = r.width() / 4;
			heart(canvas, r.right - s * 0.55f, r.top + s * 0.55f, s);
		}
	}

	private void drawList(Canvas canvas, Page p) {
		for (int i = 0; i < visibleRows(p); i++) {
			Radio.Item item = p.items.get(p.offset + i);
			if (item.isStation()) drawRow(canvas, item, listRects.get(i), item.id.equals(playing));
			else drawLink(canvas, item, listRects.get(i));
		}
		if (p.items.size() > listRects.size()) {
			// Where in the list the rows are: a light thumb on a dark track.
			fill.setColor(0xFF303030);
			canvas.drawRect(scrollbar, fill);
			float n = p.items.size(), top = scrollbar.top + scrollbar.height() * p.offset / n;
			fill.setColor(0xFFA0A0A0);
			canvas.drawRect(scrollbar.left, top, scrollbar.right, top + scrollbar.height() * listRects.size() / n, fill);
		}
	}

	/** A station in a row: its logo square at the left, its name beside it, its heart at the right end. */
	private void drawRow(Canvas canvas, Radio.Item item, RectF r, boolean chosen) {
		fill.setColor(chosen ? ACCENT : 0xFF1C1C1C);
		canvas.drawRect(r, fill);
		framed.set(r.left, r.top, r.left + r.height(), r.bottom);
		if (item.bitmap != null) {
			source.set(0, 0, item.bitmap.getWidth(), item.bitmap.getHeight());
			canvas.drawBitmap(item.bitmap, source, framed, bitmapPaint);
		}
		boolean heart = favorites.contains(item.id);
		float end = heart ? r.right - r.height() : r.right - gap;
		label.set(framed.right + gap, r.top, end, r.bottom);
		text.setTextAlign(Paint.Align.LEFT);
		String name = TextUtils.ellipsize(item.name, text, label.width(), TextUtils.TruncateAt.END).toString();
		canvas.drawText(name, label.left, r.centerY() - (text.ascent() + text.descent()) / 2, text);
		text.setTextAlign(Paint.Align.CENTER);
		if (heart) heart(canvas, r.right - r.height() / 2, r.centerY(), r.height() * 0.55f);
	}

	/** A link: a wide, rounded button with its name and an arrow that says it leads further. */
	private void drawLink(Canvas canvas, Radio.Item item, RectF r) {
		float radius = r.height() / 2;
		fill.setColor(BUTTON);
		canvas.drawRoundRect(r, radius, radius, fill);
		chevron(canvas, r.right - radius * 0.9f, r.centerY(), r.height() * 0.3f, false);
		label.set(r.left + radius / 2, r.top, r.right - radius * 1.6f, r.bottom);
		drawLines(canvas, item.name, label, 1);
	}

	private void drawSettings(Canvas canvas, Page p) {
		Screen s = p.current();
		float baseline0 = -(text.ascent() + text.descent()) / 2;
		for (int i = 0; i < s.count; i++) {
			String key = p.items.get(s.first + i).id;
			RectF[] r = settingRects[i];
			text.setTextAlign(Paint.Align.LEFT);
			canvas.drawText(word(key), r[0].left, r[0].centerY() + baseline0, text);
			text.setTextAlign(Paint.Align.CENTER);
			if (isSwitch(key)) {
				// One wide button over minus and plus, blue when on.
				label.set(r[1].left, r[1].top, r[2].right, r[2].bottom);
				boolean on = settingValue(key).equals(word("on"));
				fill.setColor(on ? ACCENT : BUTTON);
				canvas.drawRoundRect(label, label.height() / 2, label.height() / 2, fill);
				canvas.drawText(settingValue(key), label.centerX(), label.centerY() + baseline0, text);
			} else {
				drawButton(canvas, r[1], "", true, 0);
				drawButton(canvas, r[2], "", true, 0);
				// Drawn, not typed: the font's minus and plus are too small to see from afar.
				float arm = r[1].height() * 0.2f;
				stroke.setStrokeWidth(arm / 2.5f);
				canvas.drawLine(r[1].centerX() - arm, r[1].centerY(), r[1].centerX() + arm, r[1].centerY(), stroke);
				canvas.drawLine(r[2].centerX() - arm, r[2].centerY(), r[2].centerX() + arm, r[2].centerY(), stroke);
				canvas.drawLine(r[2].centerX(), r[2].centerY() - arm, r[2].centerX(), r[2].centerY() + arm, stroke);
				canvas.drawText(settingValue(key), (r[1].right + r[2].left) / 2, r[1].centerY() + baseline0, text);
			}
		}
	}

	private void drawKeyboard(Canvas canvas) {
		fill.setColor(Color.WHITE);
		canvas.drawRect(field, fill);
		text.setColor(Color.BLACK);
		label.set(field);
		drawLines(canvas, query + "|", label, 1);
		text.setColor(Color.WHITE);
		for (int i = 0; i < keys.size(); i++) {
			RectF k = keys.get(i);
			boolean find = keyLabels.get(i).equals(word("find"));
			fill.setColor(find ? ACCENT : BUTTON);
			canvas.drawRoundRect(k, gap / 2, gap / 2, fill);
			label.set(k);
			drawLines(canvas, keyLabels.get(i), label, 1);
		}
	}

	/** Back, and previous / screen of screens / next; a button that leads nowhere is dimmed. */
	private void drawNav(Canvas canvas, Page p) {
		if (navHeight == 0) return;
		float baseline = getHeight() - navHeight / 2 - (text.ascent() + text.descent()) / 2;
		if (REPLACE.equals(p.link)) {
			// The question where the screen numbers would be: the heart page has only one screen.
			text.setTextAlign(Paint.Align.LEFT);
			canvas.drawText(word("which"), back.right + 2 * gap, baseline, text);
			text.setTextAlign(Paint.Align.CENTER);
		}
		if (pages.size() > 1) {
			float labelWidth = text.measureText(word("back")), size = navHeight * 0.28f;
			// The arrow and the word together centered in the button.
			float start = back.centerX() - (labelWidth + size * 1.4f) / 2;
			drawButton(canvas, back, "", true, baseline);
			chevron(canvas, start + size / 2, back.centerY(), size, true);
			text.setTextAlign(Paint.Align.LEFT);
			canvas.drawText(word("back"), start + size * 1.4f, baseline, text);
			text.setTextAlign(Paint.Align.CENTER);
		}
		int count = p.screens.size();
		if (count < 2 || listMode(p)) return;
		drawButton(canvas, previous, "◀", p.screen > 0, baseline);
		drawButton(canvas, next, "▶", p.screen < count - 1, baseline);
		canvas.drawText((p.screen + 1) + " / " + count, (previous.right + next.left) / 2, baseline, text);
	}

	private void drawButton(Canvas canvas, RectF b, String label, boolean enabled, float baseline) {
		float radius = b.height() / 2;
		fill.setColor(enabled ? BUTTON : DIMMED);
		canvas.drawRoundRect(b, radius, radius, fill);
		text.setColor(enabled ? Color.WHITE : 0xFF505050);
		canvas.drawText(label, b.centerX(), baseline, text);
		text.setColor(Color.WHITE);
	}

	/** An arrow head pointing left or right, size high, centered at x, y, in white. */
	private void chevron(Canvas canvas, float x, float y, float size, boolean left) {
		float half = size / 2, dx = (left ? -1 : 1) * size / 4;
		stroke.setStrokeWidth(size / 5);
		shape.reset();
		shape.moveTo(x - dx, y - half);
		shape.lineTo(x + dx, y);
		shape.lineTo(x - dx, y + half);
		canvas.drawPath(shape, stroke);
	}

	/** A white heart on a dark disc, size wide, centered at x, y. */
	private void heart(Canvas canvas, float x, float y, float size) {
		float s = size;
		// On a dark disc, so that it shows on a white logo as well (a white heart there looked empty).
		fill.setColor(0xCC000000);
		canvas.drawCircle(x, y + 0.04f * s, 0.58f * s, fill);
		shape.reset();
		shape.moveTo(x, y + 0.38f * s);
		shape.cubicTo(x - 0.62f * s, y - 0.02f * s, x - 0.38f * s, y - 0.6f * s, x, y - 0.22f * s);
		shape.cubicTo(x + 0.38f * s, y - 0.6f * s, x + 0.62f * s, y - 0.02f * s, x, y + 0.38f * s);
		shape.close();
		fill.setColor(Color.WHITE);
		canvas.drawPath(shape, fill);
	}

	/** The text on up to max lines, broken between words, centered in r; the last line ends in ... if need be. */
	private void drawLines(Canvas canvas, String name, RectF r, int max) {
		float width = r.width() * 0.9f;
		List<String> lines = new ArrayList<>();
		String rest = name.trim();
		while (!rest.isEmpty() && lines.size() < max) {
			int fit = text.breakText(rest, true, width, null);
			if (lines.size() == max - 1 && fit < rest.length()) {
				lines.add(TextUtils.ellipsize(rest, text, width, TextUtils.TruncateAt.END).toString());
				break;
			}
			if (fit < rest.length()) {
				int space = rest.lastIndexOf(' ', fit);
				if (space > 0) fit = space;
			}
			lines.add(rest.substring(0, fit).trim());
			rest = rest.substring(fit).trim();
		}
		float lineHeight = text.getFontSpacing();
		float y = r.centerY() - lineHeight * (lines.size() - 1) / 2 - (text.ascent() + text.descent()) / 2;
		for (String line : lines) {
			canvas.drawText(line, r.centerX(), y, text);
			y += lineHeight;
		}
	}
}
