package org.minitv.tuner;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.media.tv.TvContentRating;
import android.media.tv.TvInputManager;
import android.media.tv.TvView;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateFormat;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.AccelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A live broadcast viewer that reaches the device's built-in DVB-C/S/T tuner through the TV input framework, with the
 * same on-screen look as minitv: a black shutter while tuning, a red/yellow screen when there is no picture, a
 * slide-in channel list opened with OK, number entry in a top banner, and the current programme on the INFO key.
 *
 * It owns no tuner hardware: it enumerates the system tuner inputs, reads their scanned channels from the TvProvider
 * and asks a TvView to tune them, so the privileged system input service does the tuning. When no channels have been
 * scanned yet it launches the input's own setup activity to run a scan. This is the only path open to an app that
 * is installed by the user on a locked device, where the signature|privileged tuner permissions are out of reach.
 */
public final class MainActivity extends Activity {

	private static final int REQUEST_LISTINGS = 1;
	private static final int REQUEST_SETUP = 2;

	// The same measures and colors minitv uses, so the two apps look like one.
	private static final int BAR_COLOR = 0xB3000000;
	private static final int LIST_MS = 15000;
	private static final int NUMBER_MS = 2000;
	private static final int OUT_MS = 400;
	private static final int BANNER_MS = 6000;
	// How long a channel may stay black before the red no-picture screen and its reason appear. Long enough that a
	// normal channel switch, which is black for a second or two, never shows red.
	private static final int NO_PICTURE_MS = 8000;

	// How long OK must be held to open the app launcher instead of the channel list, as in minitv.
	private static final int HOLD_MS = 2500;

	private final Handler handler = new Handler(Looper.getMainLooper());
	// A separate handler for the OK hold timer, so cancelling it never touches the other posted work.
	private final Handler holds = new Handler(Looper.getMainLooper());
	private final NumberEntry typed = new NumberEntry();
	// What the remote keys do here, the same remapping minitv uses (/sdcard/minitv-keys.conf, identity without it).
	private KeyMap keys = new KeyMap();

	private FrameLayout root;
	private TvView tvView;
	private View shutter;
	private View notice;
	private FrameLayout footer;
	private TextView guide;
	private TextView clock;
	private TextView channelLabel;
	private TextView status;
	private ChannelList list;
	private TunerGuide epg;
	private SharedPreferences prefs;

	private final List<TunerChannels.Input> inputs = new ArrayList<>();
	private final List<TunerChannels.Channel> channels = new ArrayList<>();
	private int current = -1;
	private boolean listForScan;
	// Non-null while the open list shows other apps (held OK) rather than channels: then a pick launches an app.
	private List<ActivityInfo> launchers;
	// Set when a held OK already opened the launcher, so the release does not then also act as a short press.
	private boolean holdFired;
	private int pendingReason;
	private boolean pendingConnFail;

	@Override
	protected void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
		prefs = getPreferences(MODE_PRIVATE);
		epg = new TunerGuide(this);
		loadKeys();

		root = new FrameLayout(this);
		root.setBackgroundColor(Color.BLACK);

		tvView = new TvView(this);
		tvView.setCallback(new TvView.TvInputCallback() {
			@Override
			public void onVideoAvailable(String inputId) {
				picture();
			}

			@Override
			public void onVideoUnavailable(String inputId, int reason) {
				noPicture(reason);
			}

			@Override
			public void onConnectionFailed(String inputId) {
				// Can happen for a moment when the tuner is still held by another app, so wait like for no picture.
				pendingConnFail = true;
				backdrop(false);
				status.setVisibility(View.GONE);
				scheduleNoPicture();
			}

			@Override
			public void onContentBlocked(String inputId, TvContentRating rating) {
				// A definite state, not a switching moment: say so at once.
				handler.removeCallbacks(noPictureTimeout);
				backdrop(true);
				show(status, "This channel is blocked by parental controls.");
			}
		});
		// Once a channel is playing, the tuner input's session takes key focus, so the remote no longer reaches the
		// activity's dispatchKeyEvent. The session hands the keys it does not use to this listener, so the remote keeps
		// working while watching (this is why OK only worked right after a switch before, with the session not yet up).
		tvView.setOnUnhandledInputEventListener(this::onUnhandledKey);
		root.addView(tvView, new FrameLayout.LayoutParams(-1, -1));

		// Opaque black on top of the picture while a channel is tuning, like the blank screen of an analog set; the
		// red/yellow no-picture screen sits on it.
		shutter = new View(this);
		shutter.setBackgroundColor(0xFF000000);
		root.addView(shutter, new FrameLayout.LayoutParams(-1, -1));
		notice = new View(this);
		notice.setVisibility(View.GONE);
		root.addView(notice, new FrameLayout.LayoutParams(-1, -1));

		// One black bar behind the programme text and the clock, shown on the INFO key.
		guide = label(28, 6);
		guide.setPadding(80, 40, 80, 60);
		guide.setVisibility(View.GONE);
		clock = label(28, 6);
		clock.setPadding(80, 40, 80, 60);
		clock.setVisibility(View.GONE);
		footer = new FrameLayout(this);
		footer.setBackgroundColor(BAR_COLOR);
		footer.addView(guide, new FrameLayout.LayoutParams(-1, -2));
		footer.addView(clock, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END));
		root.addView(footer, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

		// The channel number and name while a number is being typed, at the top like minitv's header.
		channelLabel = label(44, 8);
		channelLabel.setPadding(80, 50, 80, 40);
		channelLabel.setBackgroundColor(BAR_COLOR);
		channelLabel.setVisibility(View.GONE);
		root.addView(channelLabel, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

		// Centered text for the states minitv does not have: no tuner, no channels, the scan prompt, and the reason a
		// channel has no picture.
		status = label(34, 8);
		status.setGravity(Gravity.CENTER);
		status.setVisibility(View.GONE);
		root.addView(status, new FrameLayout.LayoutParams(-1, -1));

		list = new ChannelList(this);
		root.addView(list, new FrameLayout.LayoutParams(getResources().getDisplayMetrics().widthPixels * 2 / 5, -1,
				Gravity.START));

		setContentView(root);
		immersive();
		requestListingsThenLoad();
	}

	/** A white FreeSansBold label with a shadow, minitv's one typeface for every text. */
	private TextView label(int size, int shadow) {
		TextView view = new TextView(this);
		view.setTypeface(Font.bold(this));
		view.setTextColor(Color.WHITE);
		view.setTextSize(size);
		view.setShadowLayer(shadow, 0, 0, Color.BLACK);
		return view;
	}

	// The system-bar flags are the API for immersive full screen up to this app's target; the WindowInsetsController
	// replacement needs API 30, above what a tuner app installed on this box can rely on.
	@SuppressWarnings("deprecation")
	private void immersive() {
		root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
				| View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
				| View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
				| View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
				| View.SYSTEM_UI_FLAG_FULLSCREEN
				| View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
	}

	@Override
	public void onWindowFocusChanged(boolean hasFocus) {
		super.onWindowFocusChanged(hasFocus);
		if (hasFocus) {
			immersive();
		}
	}

	/** The remote remapping, read from /sdcard/minitv-keys.conf like minitv; without the file every key keeps its own. */
	private void loadKeys() {
		keys = new KeyMap();
		File file = new File("/sdcard", KeyMap.FILE);
		if (!file.exists()) {
			return;
		}
		try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(file), "UTF-8"))) {
			keys = KeyMap.parse(r, KeyEvent::keyCodeFromString);
			for (String problem : keys.problems) {
				Log.w("minitvtuner", KeyMap.FILE + ": " + problem);
			}
		} catch (IOException e) {
			Log.w("minitvtuner", KeyMap.FILE + " unreadable: " + e);
		}
	}

	// The tuner is released while the app is away (onStop), so another app, minitv included, gets the screen back at
	// full size; the channel is tuned again when the app returns.
	@Override
	protected void onStart() {
		super.onStart();
		if (!channels.isEmpty() && current >= 0) {
			tuneTo(current);
		}
	}

	@Override
	protected void onStop() {
		handler.removeCallbacks(noPictureTimeout);
		tvView.reset();
		super.onStop();
	}

	private void requestListingsThenLoad() {
		String permission = "android.permission.READ_TV_LISTINGS";
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
				&& checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
			requestPermissions(new String[] {permission}, REQUEST_LISTINGS);
			return;
		}
		load();
	}

	@Override
	public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
		super.onRequestPermissionsResult(requestCode, permissions, grantResults);
		if (requestCode == REQUEST_LISTINGS) {
			load();
		}
	}

	/** Reads the tuner inputs and their channels, then shows the last channel or offers a scan. */
	private void load() {
		inputs.clear();
		inputs.addAll(TunerChannels.inputs(this));
		channels.clear();
		channels.addAll(TunerChannels.channels(this, inputs));

		if (inputs.isEmpty()) {
			backdrop(true);
			show(status, "This device has no broadcast tuner input.");
			return;
		}
		if (channels.isEmpty()) {
			openScanList();
			return;
		}
		closeList.run();
		if (current < 0 || current >= channels.size()) {
			current = indexForUri(prefs.getString("channel", null));
			if (current < 0) {
				current = 0;
			}
		}
		tuneTo(current);
	}

	private int indexForUri(String uri) {
		if (uri == null) {
			return -1;
		}
		for (int i = 0; i < channels.size(); i++) {
			if (channels.get(i).uri.toString().equals(uri)) {
				return i;
			}
		}
		return -1;
	}

	private void tuneTo(int index) {
		if (index < 0 || index >= channels.size()) {
			return;
		}
		current = index;
		TunerChannels.Channel channel = channels.get(index);
		// Only the black shutter while the channel comes up; the red screen and its words wait for the timeout, so a
		// normal switch never flashes "no picture".
		backdrop(false);
		status.setVisibility(View.GONE);
		pendingConnFail = false;
		pendingReason = TvInputManager.VIDEO_UNAVAILABLE_REASON_UNKNOWN;
		scheduleNoPicture();
		// The position and name at the top, drawn on the black shutter before the picture, so you see which channel
		// is coming up; it goes when the first picture is up (as minitv's header does), or stays if none arrives.
		showChannelName();
		tvView.tune(channel.inputId, channel.uri);
		prefs.edit().putString("channel", channel.uri.toString()).apply();
	}

	private void showChannelName() {
		if (current < 0 || current >= channels.size() || typed.pending()) {
			return;
		}
		channelLabel.setText((current + 1) + "  " + channels.get(current).name);
		channelLabel.animate().cancel();
		channelLabel.setAlpha(1f);
		channelLabel.setTranslationY(0f);
		channelLabel.setVisibility(View.VISIBLE);
	}

	private void zap(int step) {
		if (channels.isEmpty()) {
			return;
		}
		tuneTo((current + step + channels.size()) % channels.size());
	}

	/** The first picture is up: away with every backdrop, message and pending no-picture screen. */
	private void picture() {
		handler.removeCallbacks(noPictureTimeout);
		shutter.setVisibility(View.GONE);
		notice.setVisibility(View.GONE);
		status.setVisibility(View.GONE);
		// The channel name did its job once the picture is up; a number still being typed keeps the top bar.
		if (!typed.pending()) {
			channelLabel.animate().cancel();
			channelLabel.setAlpha(1f);
			channelLabel.setTranslationY(0f);
			channelLabel.setVisibility(View.GONE);
		}
	}

	/**
	 * No picture yet. While a channel is coming up (or just switching) this only keeps the black shutter; the red
	 * screen and the reason appear only if NO_PICTURE_MS passes with still no picture.
	 */
	private void noPicture(int reason) {
		backdrop(false);
		status.setVisibility(View.GONE);
		if (reason == TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING
				|| reason == TvInputManager.VIDEO_UNAVAILABLE_REASON_BUFFERING) {
			// Expected during a switch; the timer from the tune decides if it never arrives.
			return;
		}
		pendingConnFail = false;
		pendingReason = reason;
		scheduleNoPicture();
	}

	private void scheduleNoPicture() {
		handler.removeCallbacks(noPictureTimeout);
		handler.postDelayed(noPictureTimeout, NO_PICTURE_MS);
	}

	/** After the wait with no picture: now the red screen and what is wrong. */
	private final Runnable noPictureTimeout = new Runnable() {
		@Override
		public void run() {
			backdrop(true);
			show(status, pendingConnFail ? "Could not connect to the tuner input." : reasonText(pendingReason));
		}
	};

	/** The black shutter, and over it the red no-picture screen when asked for. */
	private void backdrop(boolean red) {
		shutter.setVisibility(View.VISIBLE);
		notice.setBackgroundColor(0xFFC00000);
		notice.setVisibility(red ? View.VISIBLE : View.GONE);
	}

	// Number entry: the typed number is the position in the channel list, counted from 1 (1 is the first channel).
	// The broadcast's own display numbers are not always present or sequential, so the list order the viewer sees is
	// what the numbers follow. The channel list index is the number minus one.

	private void numberKey(int digit) {
		int count = channels.size();
		if (count == 0) {
			return;
		}
		if (list.isOpen()) {
			closeList.run();
		}
		// One past the last number, so NumberEntry treats 1..count as in range and restarts above that.
		typed.add(digit, count + 1);
		int number = typed.number();
		boolean exists = number >= 1 && number <= count;
		// Shown even without a header: without it nobody sees what was typed.
		channelLabel.setText(typed + (exists ? "  " + channels.get(number - 1).name : ""));
		channelLabel.animate().cancel();
		channelLabel.setAlpha(1f);
		channelLabel.setTranslationY(0f);
		channelLabel.setVisibility(View.VISIBLE);
		channelLabel.removeCallbacks(tuneTyped);
		// Tune at once when no further digit could name a channel, else wait a moment for more digits.
		if (exists && typed.complete(count + 1)) {
			tuneTyped.run();
		} else {
			channelLabel.postDelayed(tuneTyped, NUMBER_MS);
		}
	}

	private final Runnable tuneTyped = new Runnable() {
		@Override
		public void run() {
			int index = typed.number() - 1;
			hideChannelLabelNow();
			if (index >= 0 && index < channels.size() && index != current) {
				tuneTo(index);
			}
		}
	};

	/** Away with the number banner at once, and the number being typed. */
	private void hideChannelLabelNow() {
		typed.clear();
		channelLabel.removeCallbacks(tuneTyped);
		channelLabel.animate().cancel();
		channelLabel.setAlpha(1f);
		channelLabel.setTranslationY(0f);
		channelLabel.setVisibility(View.GONE);
	}

	// The channel list, opened with OK, and the scan list shown when nothing is scanned yet.

	private void openChannelList() {
		listForScan = false;
		launchers = null;
		List<String> rows = new ArrayList<>();
		for (TunerChannels.Channel channel : channels) {
			rows.add(channel.name);
		}
		list.open(rows, current);
		// The time stays in the bottom bar the whole time the menu is open, as minitv does.
		showClock(false);
		list.removeCallbacks(closeList);
		list.postDelayed(closeList, LIST_MS);
		fetchSelected.run();
	}

	private void openScanList() {
		listForScan = true;
		launchers = null;
		backdrop(false);
		show(status, "No channels scanned yet. Pick a tuner to scan.");
		List<String> rows = new ArrayList<>();
		for (TunerChannels.Input input : inputs) {
			rows.add((input.canSetup ? "Scan: " : "(no scan) ") + input.name);
		}
		list.open(rows, 0);
	}

	private void moveList(int step) {
		list.move(step);
		if (listForScan || launchers != null) {
			list.removeCallbacks(closeList);
			list.postDelayed(closeList, LIST_MS);
			return;
		}
		list.removeCallbacks(closeList);
		list.postDelayed(closeList, LIST_MS);
		list.removeCallbacks(fetchSelected);
		list.postDelayed(fetchSelected, 300);
	}

	private final Runnable closeList = new Runnable() {
		@Override
		public void run() {
			list.removeCallbacks(closeList);
			list.removeCallbacks(fetchSelected);
			launchers = null;
			// The time showed only to accompany the open menu; take it away as the menu goes.
			handler.removeCallbacks(hideBanner);
			clock.setVisibility(View.GONE);
			list.close();
		}
	};

	private final Runnable fetchSelected = new Runnable() {
		@Override
		public void run() {
			if (listForScan) {
				return;
			}
			int index = list.cursor();
			if (index < 0 || index >= channels.size()) {
				return;
			}
			epg.now(channels.get(index).uri, show -> {
				if (list.isOpen()) {
					list.setDetail(index, show.line());
				}
			});
		}
	};

	private void chooseListed() {
		int index = list.cursor();
		if (launchers != null) {
			ActivityInfo app = index >= 0 && index < launchers.size() ? launchers.get(index) : null;
			closeList.run();
			if (app != null) {
				launch(app);
			}
			return;
		}
		if (listForScan) {
			if (index < 0 || index >= inputs.size()) {
				return;
			}
			Intent intent = TunerChannels.setupIntent(this, inputs.get(index).id);
			if (intent == null) {
				show(status, "This tuner has no scan screen that an app may open.");
				return;
			}
			closeList.run();
			startActivityForResult(intent, REQUEST_SETUP);
			return;
		}
		closeList.run();
		if (index != current) {
			tuneTo(index);
		}
	}

	/**
	 * Holding OK opens the list filled with the other apps on the system, the user's own first, so this viewer can
	 * reach them without a separate launcher. The default home app is not changed; this only starts one.
	 */
	private void chooseApps() {
		holdFired = true;
		listForScan = false;
		launchers = appsForMenu();
		if (launchers.isEmpty()) {
			launchers = null;
			return;
		}
		List<String> labels = new ArrayList<>();
		for (ActivityInfo app : launchers) {
			labels.add(String.valueOf(app.loadLabel(getPackageManager())));
		}
		list.open(labels, 0);
		list.removeCallbacks(closeList);
		list.postDelayed(closeList, LIST_MS);
	}

	/** Every launchable app on the system, this one left out, the user's own first and then the system's, by name. */
	private List<ActivityInfo> appsForMenu() {
		PackageManager pm = getPackageManager();
		Map<String, ActivityInfo> byPackage = new LinkedHashMap<>();
		for (String category : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
			Intent query = new Intent(Intent.ACTION_MAIN).addCategory(category);
			for (ResolveInfo r : pm.queryIntentActivities(query, 0)) {
				ActivityInfo app = r.activityInfo;
				if (app.packageName.equals(getPackageName())) {
					continue;
				}
				if (!byPackage.containsKey(app.packageName)) {
					byPackage.put(app.packageName, app);
				}
			}
		}
		List<ActivityInfo> apps = new ArrayList<>(byPackage.values());
		Collections.sort(apps, (x, y) -> {
			boolean systemX = (x.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
			boolean systemY = (y.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
			if (systemX != systemY) {
				return systemX ? 1 : -1;
			}
			return String.valueOf(x.loadLabel(pm)).compareToIgnoreCase(String.valueOf(y.loadLabel(pm)));
		});
		return apps;
	}

	private void launch(ActivityInfo app) {
		PackageManager pm = getPackageManager();
		Intent intent = pm.getLeanbackLaunchIntentForPackage(app.packageName);
		if (intent == null) {
			intent = pm.getLaunchIntentForPackage(app.packageName);
		}
		if (intent == null) {
			intent = new Intent(Intent.ACTION_MAIN).setComponent(new ComponentName(app.packageName, app.name));
		}
		intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
		startActivity(intent);
	}

	/** The current programme, on the INFO key: time, title and subtitle in the bottom bar for a few seconds. */
	private void showProgramme() {
		if (channels.isEmpty() || current < 0) {
			return;
		}
		showClock(true);
		int shown = current;
		epg.now(channels.get(shown).uri, show -> {
			if (shown != current) {
				return;
			}
			guide.setText(show.full());
			resetFooter();
			guide.setVisibility(View.VISIBLE);
			handler.removeCallbacks(hideBanner);
			handler.postDelayed(hideBanner, BANNER_MS);
		});
	}

	/**
	 * The time in the bottom bar. While the channel list (the menu) is open it stays until the list closes; on the
	 * INFO key it is temporary and fades with the programme banner after a few seconds.
	 */
	private void showClock(boolean temporary) {
		clock.setText(DateFormat.format("EEE dd.MM.  HH:mm", new Date()).toString());
		resetFooter();
		clock.setVisibility(View.VISIBLE);
		handler.removeCallbacks(hideBanner);
		if (temporary) {
			handler.postDelayed(hideBanner, BANNER_MS);
		}
	}

	private final Runnable hideBanner = new Runnable() {
		@Override
		public void run() {
			footer.animate().cancel();
			footer.animate().alpha(0f).translationY(footer.getHeight()).setDuration(OUT_MS)
					.setInterpolator(new AccelerateInterpolator()).withEndAction(() -> {
						guide.setVisibility(View.GONE);
						clock.setVisibility(View.GONE);
						footer.setAlpha(1f);
						footer.setTranslationY(0f);
					}).start();
		}
	};

	private void resetFooter() {
		footer.animate().cancel();
		footer.setAlpha(1f);
		footer.setTranslationY(0f);
	}

	@Override
	protected void onActivityResult(int requestCode, int resultCode, Intent data) {
		super.onActivityResult(requestCode, resultCode, data);
		if (requestCode == REQUEST_SETUP) {
			// A scan may have added channels; read them again.
			load();
		}
	}

	@Override
	public boolean dispatchKeyEvent(KeyEvent event) {
		// The activity sees the key while nothing else holds focus; once a channel plays the tuner session does, and
		// the keys arrive through the unhandled-input listener instead. Both go through handleKey.
		return handleKey(event) || super.dispatchKeyEvent(event);
	}

	/**
	 * Keys the tuner session did not use, handed back while a channel plays. The work is posted onto the UI message
	 * queue so opening the list schedules a normal redraw (handling it inline here left the list open but undrawn
	 * until the next key). Only keys this app uses are consumed, so volume and the rest still reach the system.
	 */
	private boolean onUnhandledKey(android.view.InputEvent event) {
		if (!(event instanceof KeyEvent)) {
			return false;
		}
		KeyEvent key = (KeyEvent) event;
		if (!handles(keys.of(key.getKeyCode(), key.getScanCode()))) {
			return false;
		}
		handler.post(() -> handleKey(key));
		return true;
	}

	/** Whether handleKey would act on this (already remapped) key, so the listener knows what to consume. */
	private boolean handles(int code) {
		if (digitOf(code) >= 0) {
			return true;
		}
		switch (code) {
			case KeyEvent.KEYCODE_DPAD_CENTER:
			case KeyEvent.KEYCODE_ENTER:
			case KeyEvent.KEYCODE_CHANNEL_UP:
			case KeyEvent.KEYCODE_PAGE_UP:
			case KeyEvent.KEYCODE_DPAD_UP:
			case KeyEvent.KEYCODE_CHANNEL_DOWN:
			case KeyEvent.KEYCODE_PAGE_DOWN:
			case KeyEvent.KEYCODE_DPAD_DOWN:
			case KeyMap.CHANNEL_LIST:
			case KeyMap.INFO:
			case KeyEvent.KEYCODE_INFO:
			case KeyEvent.KEYCODE_GUIDE:
			case KeyMap.RADIO:
			case KeyMap.NOTHING:
				return true;
			case KeyEvent.KEYCODE_BACK:
				return list.isOpen();
			default:
				return false;
		}
	}

	/** The remote, handled like minitv. Returns whether the key was used (false lets the system have it, e.g. volume). */
	private boolean handleKey(KeyEvent event) {
		// What the key does here, after the same remapping minitv applies; this remote's vendor drops some key-down
		// events, so OK and Back act on release, as in minitv.
		int code = keys.of(event.getKeyCode(), event.getScanCode());
		boolean down = event.getAction() == KeyEvent.ACTION_DOWN;

		int digit = digitOf(code);
		if (digit >= 0) {
			if (down && event.getRepeatCount() == 0) {
				numberKey(digit);
			}
			return true;
		}
		// While a number is being typed, OK tunes it, Back cancels it, any other key cancels then does its own job.
		if (down && typed.pending()) {
			if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
				tuneTyped.run();
				return true;
			}
			if (code == KeyEvent.KEYCODE_BACK) {
				hideChannelLabelNow();
				return true;
			}
			hideChannelLabelNow();
		}

		switch (code) {
			case KeyEvent.KEYCODE_DPAD_CENTER:
			case KeyEvent.KEYCODE_ENTER:
				if (down) {
					// A hold opens the app launcher. The timer is armed on the first down and disarmed on release;
					// if it has already fired, the release below is ignored so OK does not also act as a short press.
					if (event.getRepeatCount() == 0) {
						holdFired = false;
						holds.removeCallbacksAndMessages(null);
						holds.postDelayed(this::chooseApps, HOLD_MS);
					}
				} else {
					// On release: the vendor swallows the OK key-down, so the short press acts here, as in minitv.
					holds.removeCallbacksAndMessages(null);
					if (!holdFired) {
						if (list.isOpen()) {
							chooseListed();
						} else if (!channels.isEmpty()) {
							openChannelList();
						} else if (!inputs.isEmpty()) {
							openScanList();
						}
					}
				}
				return true;
			case KeyEvent.KEYCODE_CHANNEL_UP:
			case KeyEvent.KEYCODE_PAGE_UP:
			case KeyEvent.KEYCODE_DPAD_UP:
				channelKey(event, true);
				return true;
			case KeyEvent.KEYCODE_CHANNEL_DOWN:
			case KeyEvent.KEYCODE_PAGE_DOWN:
			case KeyEvent.KEYCODE_DPAD_DOWN:
				channelKey(event, false);
				return true;
			case KeyMap.CHANNEL_LIST:
				if (down && event.getRepeatCount() == 0) {
					if (list.isOpen()) {
						closeList.run();
					} else if (!channels.isEmpty()) {
						openChannelList();
					}
				}
				return true;
			case KeyMap.INFO:
			case KeyEvent.KEYCODE_INFO:
			case KeyEvent.KEYCODE_GUIDE:
				if (down && event.getRepeatCount() == 0 && !list.isOpen()) {
					showProgramme();
				}
				return true;
			case KeyEvent.KEYCODE_BACK:
				if (list.isOpen()) {
					// Consume both down and up so the system does not leave the app; close on release.
					if (!down) {
						closeList.run();
					}
					return true;
				}
				// With the list closed there is nothing to go back to; let the system leave the app.
				return false;
			case KeyMap.RADIO:
			case KeyMap.NOTHING:
				// Functions this app has no use for: consume them so they do nothing unexpected.
				return true;
			default:
				// Volume and anything else: let the system handle it.
				return false;
		}
	}

	/** A channel key (and Up/Down): through the open list, else to the next or previous channel. */
	private void channelKey(KeyEvent event, boolean up) {
		if (event.getAction() != KeyEvent.ACTION_DOWN) {
			return;
		}
		if (list.isOpen()) {
			moveList(up ? -1 : 1);
		} else if (event.getRepeatCount() == 0) {
			zap(up ? 1 : -1);
		}
	}

	private static int digitOf(int key) {
		if (key >= KeyEvent.KEYCODE_0 && key <= KeyEvent.KEYCODE_9) {
			return key - KeyEvent.KEYCODE_0;
		}
		if (key >= KeyEvent.KEYCODE_NUMPAD_0 && key <= KeyEvent.KEYCODE_NUMPAD_9) {
			return key - KeyEvent.KEYCODE_NUMPAD_0;
		}
		return -1;
	}

	private void show(TextView view, String text) {
		view.setText(text);
		view.setVisibility(View.VISIBLE);
	}

	private static String reasonText(int reason) {
		switch (reason) {
			case TvInputManager.VIDEO_UNAVAILABLE_REASON_WEAK_SIGNAL:
				return "Weak or no signal. Check the aerial or cable.";
			case TvInputManager.VIDEO_UNAVAILABLE_REASON_AUDIO_ONLY:
				return "Audio only.";
			default:
				return "No picture from the tuner.";
		}
	}

	@Override
	protected void onDestroy() {
		handler.removeCallbacksAndMessages(null);
		epg.close();
		tvView.reset();
		super.onDestroy();
	}
}
