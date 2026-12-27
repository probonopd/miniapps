package org.minitv;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.audiofx.Equalizer;
import android.media.audiofx.LoudnessEnhancer;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.media.tv.TvView;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;
import android.animation.ValueAnimator;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.animation.AccelerateInterpolator;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A TV set and home screen: full-screen picture, channel up/down, volume up/down, nothing else. */
public class MainActivity extends Activity implements Player.Listener, VideoCall.Listener {
	// After a failed attempt the stream is tried again after these delays, then every RETRY_MS, as long as it is selected.
	private static final int[] BACKOFF_MS = { 500, 1500, 3000 };
	private static final int RETRY_MS = 5000;
	// An attempt without a first frame after this long has failed.
	private static final int ATTEMPT_MS = 7000;
	private static final int BOOST_MB = 1000;
	private static final int HOLD_MS = 2500;
	private static final int HOME_PRESSES = 2;
	private static final int HOME_WINDOW_MS = 3000;
	private static final int LIST_MS = 15000;
	private static final int NUMBER_MS = 2000;
	// Last row of the channel list on a tuner device: opens the full list of scanned channels.
	private static final String MORE = "Mehr...";
	private static final int OUT_MS = 400;
	// 70% black behind the texts at the top and the bottom.
	private static final int BAR_COLOR = 0xB3000000;
	// A stream that buffers this long without a picture is tuned again (a dropped WLAN connection leaves it so).
	private static final int STALL_MS = 15000;
	// An answer is kept until its programme ends, but never longer than this (schedules change).
	private static final int GUIDE_MAX_AGE_MS = 15 * 60000;
	// After a failed request the guide stays quiet for this long instead of asking on every channel change.
	private static final int GUIDE_BACKOFF_MS = 30000;
	private static final int FETCH_DELAY_MS = 300;

	private final Handler handler = new Handler(Looper.getMainLooper());
	// Own handler so that tuning, which clears the retry messages, never cancels a key being held.
	private final Handler holds = new Handler(Looper.getMainLooper());
	private Playlist playlist = new Playlist();
	private FrameLayout root;
	private float touchX;
	private float touchY;
	private boolean touchEndedMessage;
	private SurfaceView video;
	private View shutter;
	// The optional programme guide: time, title and subtitle after a channel change.
	private TextView guide;
	// Date and time at the bottom right: with the banner after a channel change, and in the channel list.
	private TextView clock;
	// The time at the top right, permanently, when the setting clock is on.
	private TextView timeLabel;
	// Holds the programme text and the clock on one bar at the bottom.
	private FrameLayout footer;
	// The number and name of the channel, shown at once when it is switched to (before anything is loaded).
	private TextView channelLabel;
	private final NumberEntry typed = new NumberEntry();
	private KeyMap keys = new KeyMap();
	// The screen part of a message (pushed or scheduled): the picture dimmed, the text centered.
	private TextView message;
	private Announcer announcer;
	// Whether the TV is in front: messages come here then, else on a screen of their own (MessageActivity).
	static volatile boolean running;
	// The key that ended the message: its repeats and its release do nothing either.
	private int swallowedKey = KeyEvent.KEYCODE_UNKNOWN;
	private boolean holdFired;
	// An address played on request over MQTT, instead of the channel of the playlist; null otherwise.
	private String transientUrl;
	// True while the current channel is a tuner: address whose name no scanned channel matches: a hard, visible error
	// (red screen plus a message), never a stream retry and never the no-picture clock.
	private boolean tunerUnresolved;
	// The internet fallback of the current tuner channel (its fallback="..."), or null: used when the tuner cannot
	// deliver the channel.
	private String tunerFallback;
	// Set to the fallback address once a tuner channel has fallen back to the internet; the channel then plays this
	// stream (not the tuner) until the next channel change. Null while the tuner itself is playing.
	private String fallbackUrl;
	// A video call over everything but a message; the TV is stopped while it is open.
	private VideoCall call;
	// The HDMI input is shown by the system's TV input framework in a TvView, inside this app.
	private TvView tvView;
	// The radio channel: TuneIn's stations to touch. A newer tune raises radioRequest, so that the answer of an
	// older request (a station list, a stream address) is dropped.
	private RadioView radio;
	// Shared with the radio view so a station picked from a phone (cmd/radio-next/prev) steps the same hearts.
	private Favorites favorites;
	private int radioRequest;
	// Ends the TV with one touch: always on the radio and with the channel list, for a few seconds after a touch on
	// the picture (it would cover the picture otherwise). Not on a TV set: see showPower.
	private PowerButton power;
	// Beside the power button whenever it is there on the TV: to the radio, as the radio's TV button goes back.
	private RadioSwitchButton toRadio;
	private static final int POWER_MS = 5000;
	private static final int HOLD_TOUCH_MS = 3000;
	// Set when a touch held for HOLD_TOUCH_MS did its thing (a heart): its release does nothing more.
	private boolean touchHeld;
	// A plain screen, no text, when there is no picture: red if the channel does not come up (10 s after switching),
	// yellow if there is no internet (20 s); nothing before that.
	private View notice;
	private final Handler notices = new Handler(Looper.getMainLooper());
	private final Handler booting = new Handler(Looper.getMainLooper());
	/** Started too early in the boot: only a black screen, until recreate(). */
	private boolean waiting;
	private boolean pictureUp;
	private boolean buffering;
	// The channel list opened with OK, and what the guide said recently: zapp-id -> show and when it was fetched.
	private ChannelList list;
	// Set while the list shows the other home apps instead of the channels.
	private List<ActivityInfo> launchers;
	// Non-null while the "Mehr..." browser of all scanned tuner channels is open; selecting one tunes it transiently.
	private List<Tuner.Listing> scanned;
	private final java.util.Map<String, Guide.Show> shows = new java.util.HashMap<>();
	private final java.util.Map<String, Long> fetched = new java.util.HashMap<>();
	private long guideQuietUntil;
	// Set by a channel change; the banner is requested when the first picture is up, so that the request never
	// competes with the stream for the start.
	private boolean bannerPending;
	/**
	 * The device's power/display mode, the one explicit state here. PLAYING is the TV running; STANDBY is soft-off
	 * (program stopped, screen dark, device still on), entered by "Ausschalten" or the AUS button and left by a touch
	 * or voice. A real power-down is not a mode: the device stops publishing and MQTT shows it offline. A video call,
	 * a message and the channel list are overlays on top of a mode, not modes of their own - a call needs the player,
	 * so it only exists while PLAYING. All mode changes go through {@link #enterMode}.
	 */
	private enum Mode { PLAYING, STANDBY }
	private Mode mode = Mode.PLAYING;

	/**
	 * What is on screen behind the message and the controls when there is no live picture. NONE is a real picture (a
	 * TV stream, HDMI, or the radio view); BLACK is solid black while tuning or in standby; RED means a wanted stream
	 * has no picture; YELLOW means there is no internet either. All of it goes through {@link #setBackdrop}.
	 */
	private enum Backdrop { NONE, BLACK, RED, YELLOW }
	private Backdrop backdrop = Backdrop.BLACK;
	private ExoPlayer player;
	private AudioManager audio;
	private SharedPreferences prefs;
	private int channel;
	private boolean asHls;
	private boolean noAudio;
	private VideoSize size = VideoSize.UNKNOWN;
	private boolean volumeWatched;
	private boolean networkWatched;
	private boolean voicePreloaded;
	private boolean retryPending;
	// Failed attempts in a row for the selected channel, and the error code of the last one (for the state topic).
	private int attempts;
	private String streamError = "";
	private LoudnessEnhancer boost;
	// Bass and treble (settings bass, treble) on the player's sound.
	private Equalizer equalizer;
	private int homePresses;
	private long lastHomePress;

	private final BroadcastReceiver volumeChanged = new BroadcastReceiver() {
		@Override
		public void onReceive(Context context, Intent intent) {
			applyVolume();
		}
	};

	private final AudioDeviceCallback devicesChanged = new AudioDeviceCallback() {
		@Override
		public void onAudioDevicesAdded(AudioDeviceInfo[] devices) {
			applyVolume();
		}

		@Override
		public void onAudioDevicesRemoved(AudioDeviceInfo[] devices) {
			applyVolume();
		}
	};

	// Tune again the moment a network comes up, instead of waiting for the retry timer: at boot the first
	// attempts fail until WLAN has connected.
	private final ConnectivityManager.NetworkCallback networkUp = new ConnectivityManager.NetworkCallback() {
		@Override
		public void onAvailable(Network network) {
			handler.post(() -> {
				if ((retryPending || buffering) && player != null) tune();
			});
		}
	};

	/**
	 * As the home screen this is started while the TV still boots. Until the user is unlocked the app's own files are
	 * encrypted, and the card with the playlist is mounted a moment later still: without it start() would look for
	 * another launcher, and where there is none the screen would stay black.
	 */
	private boolean storageReady() {
		return (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || getSystemService(UserManager.class).isUserUnlocked())
				&& Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState());
	}

	private void startWhenReady() {
		if (!storageReady()) {
			booting.postDelayed(this::startWhenReady, 250);
			return;
		}
		Log.i("minitv", "storage ready");
		recreate();
	}

	@Override
	protected void onCreate(Bundle state) {
		super.onCreate(state);
		waiting = !storageReady();
		if (waiting) {
			Log.i("minitv", "started before the storage is ready, waiting");
			booting.postDelayed(this::startWhenReady, 250);
			return;
		}
		MqttService.installCrashHandler(this);
		Settings.init(this);
		Playlist.init(this);
		Radio.init(getCacheDir());
		Settings.onChange = () -> runOnUiThread(this::applySettings);
		Speech.init(this);
		Speech.listeners.add(speechChanged);
		getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
		audio = (AudioManager) getSystemService(AUDIO_SERVICE);
		prefs = getPreferences(MODE_PRIVATE);
		// Created anew (the process was gone) for a channel chosen by voice: start() tunes it.
		if (getIntent().hasExtra("channel")) remember(getIntent().getIntExtra("channel", -1));

		root = new FrameLayout(this);
		video = new SurfaceView(this);
		// Opaque black on top of the picture while a channel is tuning, like the blank screen of an analog set.
		shutter = new View(this);
		shutter.setBackgroundColor(0xFF000000);
		root.setBackgroundColor(0xFF000000);
		root.addView(video, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
		root.addView(shutter, new FrameLayout.LayoutParams(-1, -1));
		guide = new TextView(this);
		guide.setTypeface(Font.bold(this));
		guide.setTextColor(0xFFFFFFFF);
		guide.setTextSize(28);
		guide.setShadowLayer(6, 0, 0, 0xFF000000);
		guide.setPadding(80, 40, 80, 60);
		guide.setVisibility(View.GONE);
		// One black bar behind the programme text and the clock, for contrast; it is as high as what is shown
		// in it, and gone when nothing is.
		footer = new FrameLayout(this);
		footer.setBackgroundColor(BAR_COLOR);
		footer.addView(guide, new FrameLayout.LayoutParams(-1, -2));
		root.addView(footer, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
		tvView = new TvView(this);
		tvView.setVisibility(View.GONE);
		tvView.setCallback(new TvView.TvInputCallback() {
			@Override
			public void onVideoAvailable(String inputId) {
				// The tuner has a picture: cancel the fallback watchdog and keep the tuner.
				handler.removeCallbacks(tunerFallbackWatchdog);
				pictureShown();
			}
		});
		root.addView(tvView, 1, new FrameLayout.LayoutParams(-1, -1));
		favorites = new Favorites(this);
		radio = new RadioView(this, favorites, new RadioView.Listener() {
			@Override
			public void onStation(Radio.Item station) {
				chooseStation(station);
			}

			@Override
			public void onTv() {
				backToTv();
			}
		});
		radio.setTvSet(Playlist.tvDevice());
		root.addView(radio, new FrameLayout.LayoutParams(-1, -1));
		notice = new View(this);
		notice.setVisibility(View.GONE);
		root.addView(notice, new FrameLayout.LayoutParams(-1, -1));
		channelLabel = new TextView(this);
		channelLabel.setTypeface(Font.bold(this));
		channelLabel.setTextColor(0xFFFFFFFF);
		channelLabel.setTextSize(44);
		channelLabel.setShadowLayer(8, 0, 0, 0xFF000000);
		channelLabel.setPadding(80, 50, 80, 40);
		channelLabel.setVisibility(View.GONE);
		channelLabel.setBackgroundColor(BAR_COLOR);
		root.addView(channelLabel, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
		timeLabel = new TextView(this);
		timeLabel.setTypeface(Font.bold(this));
		timeLabel.setTextColor(0xFFFFFFFF);
		timeLabel.setTextSize(32);
		timeLabel.setShadowLayer(8, 0, 0, 0xFF000000);
		timeLabel.setPadding(80, 40, 80, 40);
		timeLabel.setVisibility(View.GONE);
		root.addView(timeLabel, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END));
		clock = new TextView(this);
		clock.setTypeface(Font.bold(this));
		clock.setTextColor(0xFFFFFFFF);
		clock.setTextSize(28);
		clock.setShadowLayer(6, 0, 0, 0xFF000000);
		clock.setPadding(80, 40, 80, 60);
		clock.setVisibility(View.GONE);
		footer.addView(clock, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END));
		list = new ChannelList(this);
		root.addView(list, new FrameLayout.LayoutParams(getResources().getDisplayMetrics().widthPixels * 2 / 5, -1,
				Gravity.START));
		message = Announcer.createView(this);
		message.setBackgroundColor(0xB3000000);
		root.addView(message, new FrameLayout.LayoutParams(-1, -1));
		announcer = new Announcer(message, new Announcer.Host() {
			@Override
			public void shown() {
				closeList();
			}

			@Override
			public void gone() {
				// A message shown in standby lit the screen for itself; when it ends, go dark again (back to standby).
				if (mode == Mode.STANDBY) {
					darken();
				}
			}
		});
		int screenHeight = getResources().getDisplayMetrics().heightPixels;
		power = new PowerButton(this);
		root.addView(power, new FrameLayout.LayoutParams(PowerButton.width(screenHeight), PowerButton.height(screenHeight),
				Gravity.TOP | Gravity.END));
		toRadio = new RadioSwitchButton(this);
		FrameLayout.LayoutParams toRadioLayout = new FrameLayout.LayoutParams(PowerButton.width(screenHeight),
				PowerButton.height(screenHeight), Gravity.TOP | Gravity.END);
		toRadioLayout.rightMargin = PowerButton.width(screenHeight);
		root.addView(toRadio, toRadioLayout);
		call = new VideoCall(this, root, this);
		root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> fit());
		setContentView(root);
		applySettings();
	}

	@Override
	protected void onStart() {
		super.onStart();
		if (waiting) return;
		running = true;
		MqttService.tvChanged();
		// READ_TV_LISTINGS is needed only to read the scanned channels a tuner: playlist entry names; a tuner channel
		// fails hard and visibly without it, so it never gates start(). Both are only asked when the app was installed
		// without "adb install -g".
		java.util.List<String> need = new java.util.ArrayList<>();
		if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
			need.add(Manifest.permission.READ_EXTERNAL_STORAGE);
		}
		// The constant is not in this build's android.jar, so the permission name is written out; it is the same value.
		String readTvListings = "android.permission.READ_TV_LISTINGS";
		if (Playlist.tvDevice() && checkSelfPermission(readTvListings) != PackageManager.PERMISSION_GRANTED) {
			need.add(readTvListings);
		}
		if (need.isEmpty()) {
			start();
		} else {
			requestPermissions(need.toArray(new String[0]), 0);
		}
	}

	@Override
	public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
		// Start as soon as the one permission start() needs is granted, whatever the tuner listings permission did.
		if (player == null && checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) {
			start();
		}
	}

	private void start() {
		loadKeys();
		dumpTunerChannels();
		playlist = Playlist.load();
		// Without a playlist this home screen would be a black screen nobody can leave.
		if (playlist.urls.isEmpty()) {
			otherLauncher();
			return;
		}
		// The channel is remembered by name: the numbers change when the playlist does.
		channel = playlist.names.indexOf(prefs.getString("name", null));
		// Never start on the HDMI input by default.
		if (channel < 0) channel = Playlist.HDMI.equals(playlist.urls.get(0)) && playlist.urls.size() > 1 ? 1 : 0;
		// In standby the TV stays off when this screen comes back (another app was in front); a touch turns it on.
		if (mode == Mode.PLAYING) {
			lightScreen();
			createPlayer();
		}
		watchVolume();
		((ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE)).registerNetworkCallback(
				new NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), networkUp);
		networkWatched = true;
		tune();
		scheduleNotice();
		prefetchSpeech();
		// Starts the optional MQTT remote control; the service ends itself when there is no /sdcard/mqtt.conf.
		startService(new Intent(this, MqttService.class));
	}

	private void loadKeys() {
		keys = new KeyMap();
		File file = new File(Playlist.file().getParentFile(), KeyMap.FILE);
		if (!file.exists()) return;
		try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(file), "UTF-8"))) {
			keys = KeyMap.parse(r, KeyEvent::keyCodeFromString);
			for (String problem : keys.problems) Log.w("minitv", KeyMap.FILE + ": " + problem);
			Log.i("minitv", KeyMap.FILE + ": " + keys.size() + " keys");
		} catch (IOException e) {
			Log.w("minitv", KeyMap.FILE + " unreadable: " + e);
		}
	}

	private void createPlayer() {
		// 3 s per address instead of 8: where IPv6 is advertised but does not get through (seen on the Echo), the
		// IPv6 address of a stream is tried first and would use up the whole attempt before IPv4 gets its turn.
		DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
				.setConnectTimeoutMs(3000);
		// Start playing after 1 s of media instead of 2.5 s; live TV does not need a big buffer, and a short
		// one makes every channel change faster.
		player = new ExoPlayer.Builder(this)
				.setLoadControl(new DefaultLoadControl.Builder().setBufferDurationsMs(15000, 30000, 1000, 2500).build())
				.setMediaSourceFactory(new DefaultMediaSourceFactory(new DefaultDataSource.Factory(this, http)))
				// Hold the audio focus: coming back to the TV then silences a YouTube video still playing in another
				// app (SmartTube), and the TV pauses rather than talks over a call or an alarm.
				.setAudioAttributes(new androidx.media3.common.AudioAttributes.Builder()
						.setUsage(androidx.media3.common.C.USAGE_MEDIA)
						.setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
				.build();
		player.addListener(this);
		player.setVideoSurfaceView(video);
		attachBoost(player.getAudioSessionId());
		applyVolume();
	}

	/** A player that keeps failing may be stuck (seen after long runs under memory pressure): a new one starts clean. */
	private void recreatePlayer() {
		Log.i("minitv", "player: recreated before attempt " + (attempts + 1));
		releaseBoost();
		player.removeListener(this);
		player.release();
		createPlayer();
	}

	@Override
	protected void onStop() {
		if (waiting) {
			super.onStop();
			return;
		}
		running = false;
		MqttService.tvChanged();
		// The TV goes away with a text on it: the text with it, and a display lit for it dark again.
		announcer.leave();
		handler.removeCallbacksAndMessages(null);
		holds.removeCallbacksAndMessages(null);
		hideChannelLabelNow();
		if (volumeWatched) {
			unregisterReceiver(volumeChanged);
			audio.unregisterAudioDeviceCallback(devicesChanged);
			volumeWatched = false;
		}
		if (networkWatched) {
			((ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE)).unregisterNetworkCallback(networkUp);
			networkWatched = false;
		}
		releaseBoost();
		notices.removeCallbacksAndMessages(null);
		tvView.reset();
		if (player != null) {
			player.release();
			player = null;
		}
		// No call goes on unseen (and the WebView is too big to keep); without a player nothing is tuned again.
		call.hangup("app stopped");
		super.onStop();
	}

	/** Pressing Home while this is already the home screen arrives here. */
	@Override
	protected void onNewIntent(Intent intent) {
		super.onNewIntent(intent);
		if (waiting) {
			setIntent(intent);
			return;
		}
		// "Ausschalten" from the voice side arrives here; anything else asks for the TV, so it comes back on first.
		if (intent.hasExtra("off")) {
			turnOff();
			return;
		}
		// cmd/off: the power button, pressed from afar.
		if (intent.hasExtra("power_off")) {
			powerOff();
			return;
		}
		// A message is shown even in standby, on the dark screen and without starting the TV; the screen goes dark
		// again when it ends (the "gone" callback). Everything else asks for the TV, so it comes on first.
		boolean message = intent.hasExtra("message_json") || intent.hasExtra("message");
		if (mode == Mode.STANDBY && !message) {
			turnOn();
		}
		if (intent.hasExtra("channel")) {
			channelTo(intent.getIntExtra("channel", -1));
			return;
		}
		if (intent.hasExtra("message_json")) {
			if (mode == Mode.STANDBY) {
				lightScreen();
			}
			try {
				presentMessage(MessageSpec.of(new org.json.JSONObject(intent.getStringExtra("message_json"))));
			} catch (org.json.JSONException e) {
				// MqttService only sends what it parsed and checked.
				Log.w("minitv", "message: " + e);
			}
			return;
		}
		if (intent.hasExtra("message")) {
			if (mode == Mode.STANDBY) {
				lightScreen();
			}
			presentMessage(MessageSpec.of(intent.getStringExtra("message")));
			return;
		}
		if (intent.hasExtra("channel_name")) {
			channelTo(playlist.indexOfName(intent.getStringExtra("channel_name")));
			return;
		}
		if (intent.hasExtra("url")) {
			playUrl(intent.getStringExtra("url"));
			return;
		}
		if (intent.hasExtra("jitsi")) {
			// Only the MQTT service of this process may open a call: this activity can be started by any app.
			if (VideoCall.TOKEN.equals(intent.getStringExtra("token"))) joinCall(intent.getStringExtra("jitsi"));
			return;
		}
		if (intent.hasExtra("reload")) {
			reloadPlaylist();
			return;
		}
		if (intent.hasExtra("radio")) {
			toRadio();
			return;
		}
		if (intent.hasExtra("radio_step")) {
			radioStep(intent.getIntExtra("radio_step", 1));
			return;
		}
		if (intent.hasExtra("radio_station")) {
			// MqttService only sends a station that has a heart; it can have lost it since.
			Radio.Item station = Radio.station(favorites.list(), intent.getStringExtra("radio_station"));
			if (station != null) {
				if (!radioOn()) toRadio();
				chooseStation(station);
			}
			return;
		}
		if (!intent.hasCategory(Intent.CATEGORY_HOME)) return;
		announcer.end();
		long now = SystemClock.uptimeMillis();
		homePresses = now - lastHomePress < HOME_WINDOW_MS ? homePresses + 1 : 1;
		lastHomePress = now;
		// A long hold of Home is swallowed by the system before it reaches an app, so the apps menu opens on a
		// second Home press instead: the one reliable Home gesture an app on this box can see.
		if (homePresses >= HOME_PRESSES) {
			homePresses = 0;
			if (list.isOpen()) {
				closeList();
			} else {
				chooseHome();
			}
		}
	}

	/**
	 * Shows a message, dimming what is behind it to the bar color only when there is really a picture or radio behind
	 * it; otherwise (standby, or a blank, red or yellow screen) it sits on solid black, so no stale frame and no error
	 * color shows through.
	 */
	private void presentMessage(MessageSpec m) {
		// Dim to the bar color only over a real picture (NONE backdrop); on black, red or yellow the message sits on
		// solid black, so no stale frame or error color shows through.
		boolean behind = mode == Mode.PLAYING && backdrop == Backdrop.NONE;
		message.setBackgroundColor(behind ? BAR_COLOR : 0xFF000000);
		announcer.present(m);
	}

	@Override
	public void onWindowFocusChanged(boolean focus) {
		super.onWindowFocusChanged(focus);
		if (focus) {
			getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
					| View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
					| View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN
					| View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
		}
	}

	/**
	 * A click or tap on the left third of the screen zaps down, on the right third up (the remote's channel keys for a
	 * mouse or a touch screen), and in the middle opens the channel list (the Menu key), which is then used by touch. A touch while a message is shown ends the message and does nothing else; in a call the touches go to the call page, and a
	 * movement of more than a few dozen pixels is not a click.
	 */
	@Override
	public boolean dispatchTouchEvent(MotionEvent e) {
		// In a call the page of the call gets every touch, as in a browser.
		if (call.active()) return super.dispatchTouchEvent(e);
		switch (e.getActionMasked()) {
		case MotionEvent.ACTION_DOWN:
			touchX = e.getX();
			touchY = e.getY();
			// A click or tap ends a message (its screen and its voice) just as a key does, and does nothing else.
			touchEndedMessage = announcer.busy();
			if (touchEndedMessage) {
				Log.i("minitv", "message: ended by touch");
				announcer.end();
			}
			touchHeld = false;
			if (radioOn() && !touchEndedMessage) root.postDelayed(holdTouch, HOLD_TOUCH_MS);
			return true;
		case MotionEvent.ACTION_MOVE:
			if (Math.abs(e.getX() - touchX) > 48 || Math.abs(e.getY() - touchY) > 48) root.removeCallbacks(holdTouch);
			return true;
		case MotionEvent.ACTION_UP:
			root.removeCallbacks(holdTouch);
			if (touchEndedMessage) {
				touchEndedMessage = false;
				return true;
			}
			if (touchHeld) return true;
			boolean moved = Math.abs(e.getX() - touchX) > 48 || Math.abs(e.getY() - touchY) > 48;
			// A drag only moves through the open channel list; elsewhere it is not a click.
			if (moved && !list.isOpen()) return true;
			MqttService.keyPressed();
			// Standby after Ausschalten: a touch anywhere turns the TV on again, nothing else.
			if (mode == Mode.STANDBY) {
				turnOn();
				return true;
			}
			if (!moved && power.getVisibility() == View.VISIBLE && e.getX() >= power.getLeft() && e.getY() < power.getBottom()) {
				powerOff();
				return true;
			}
			if (!moved && toRadio.getVisibility() == View.VISIBLE && e.getX() >= toRadio.getLeft()
					&& e.getX() < toRadio.getRight() && e.getY() < toRadio.getBottom()) {
				toRadio();
				return true;
			}
			if (list.isOpen()) {
				touchList(e.getX(), e.getY(), moved);
				return true;
			}
			if (radioOn() && radio.tap(e.getX(), e.getY())) return true;
			// The middle third opens the channel list (the Menu key), the thirds left and right of it zap.
			float third = root.getWidth() / 3f;
			if (e.getX() >= third && e.getX() < 2 * third) {
				openList();
				return true;
			}
			zap(e.getX() < third ? -1 : 1);
			// After the zap, whose tune hides it.
			if (!radioOn()) showPower(POWER_MS);
			return true;
		default:
			return true;
		}
	}

	/**
	 * The open channel list on a touch screen, which has no keys for it: a drag up or down moves through it, a tap on a
	 * row tunes that channel, a tap beside the list closes it.
	 */
	private void touchList(float x, float y, boolean moved) {
		if (moved) {
			View row = list.getChildAt(0);
			int steps = row == null ? 0 : Math.round((touchY - y) / row.getHeight());
			if (steps != 0) moveList(steps);
			return;
		}
		if (x < list.getLeft() || x >= list.getRight() || y < list.getTop() || y >= list.getBottom()) {
			closeList();
			return;
		}
		int index = list.pointToPosition((int) (x - list.getLeft()), (int) (y - list.getTop()));
		if (index == android.widget.AdapterView.INVALID_POSITION) return;
		list.select(index);
		chooseListed();
	}

	private final Runnable holdTouch = () -> touchHeld = radioOn() && radio.hold(touchX, touchY);
	private final Runnable holdOk = () -> {
		holdFired = true;
		radio.holdOkKey();
	};

	/** The power button for this long (0: as long as the radio or the channel list is there). */
	private void showPower(int ms) {
		// A TV set is run with a remote, which cannot press it; its radio has the TV button there instead.
		if (Playlist.tvDevice()) return;
		power.removeCallbacks(hidePower);
		power.setVisibility(View.VISIBLE);
		toRadio.setVisibility(radioOn() ? View.GONE : View.VISIBLE);
		if (ms > 0) power.postDelayed(hidePower, ms);
	}

	private final Runnable hidePower = () -> {
		if (!radioOn() && !list.isOpen()) power.setVisibility(View.GONE);
		if (power.getVisibility() != View.VISIBLE) toRadio.setVisibility(View.GONE);
	};

	/**
	 * The power button: the TV ends and the device's own home screen comes (where this app is the home screen, the
	 * next other one, as with three presses of Home). Leaving stops the player (onStop).
	 */
	private void powerOff() {
		Log.i("minitv", "power button");
		closeList();
		// The same as the voice command "Ausschalten": stop any apps a voice command opened, then turn the TV off -
		// the program stops and the display darkens, so nothing plays on behind a dark screen.
		Screen.quitApps(Screen.requests());
		turnOff();
	}

	/**
	 * Turns the TV off: the program stops (the player goes) and the display darkens, while this stays the home
	 * screen (there is no other on the Echo Show). A touch or a voice command turns it on again.
	 */
	private void turnOff() {
		enterMode(Mode.STANDBY);
	}

	/** Turns the TV back on after {@link #turnOff}: the display lights and the last channel plays again. */
	private void turnOn() {
		enterMode(Mode.PLAYING);
	}

	/**
	 * The single place the mode changes: it applies the side effects of entering {@code target} and tells MQTT once.
	 * STANDBY stops the program and darkens the display while the device stays on; PLAYING lights it and resumes the
	 * last channel.
	 */
	private void enterMode(Mode target) {
		if (mode == target) {
			return;
		}
		mode = target;
		Log.i("minitv", "mode " + target);
		MqttService.standbyChanged(target == Mode.STANDBY);
		switch (target) {
		case STANDBY:
			announcer.leave();
			releaseBoost();
			if (player != null) {
				player.release();
				player = null;
			}
			pictureUp = false;
			// No stream is wanted now, so cancel any pending red/yellow screen and drop to black behind the message.
			notices.removeCallbacksAndMessages(null);
			setBackdrop(Backdrop.BLACK);
			power.setVisibility(View.GONE);
			toRadio.setVisibility(View.GONE);
			darken();
			break;
		case PLAYING:
			lightScreen();
			// While another app is in front (onNewIntent comes before onStart) start() creates the player when this
			// screen comes back; a player made here as well would be lost and play on, unstoppable, under the next.
			if (player == null && running) {
				createPlayer();
				tune();
			}
			break;
		}
	}

	/** Darkens the display for standby; a device without the root screen-off service simply keeps it lit. */
	private void darken() {
		try {
			Screen.setOff(true);
		} catch (java.io.IOException e) {
			Log.w("minitv", "cannot darken the display: " + e.getMessage());
		}
	}

	/**
	 * The one place the black shutter and the red/yellow no-signal screen are shown or hidden, so what is behind a
	 * message is always a single known state. The shutter is the black base under everything but a real picture; the
	 * red/yellow screen sits on it.
	 */
	private void setBackdrop(Backdrop b) {
		backdrop = b;
		shutter.setVisibility(b == Backdrop.NONE ? View.GONE : View.VISIBLE);
		if (b == Backdrop.RED || b == Backdrop.YELLOW) {
			notice.setBackgroundColor(b == Backdrop.RED ? 0xFFC00000 : 0xFFE0C000);
			notice.setVisibility(View.VISIBLE);
		} else {
			notice.setVisibility(View.GONE);
		}
	}

	/**
	 * Every key is swallowed, so the only things that do anything are the channel, number and volume keys and the
	 * ways out: hold Back, Menu or OK for 2.5 s to open the apps menu (Home opens it too, see onNewIntent).
	 */
	@Override
	public boolean dispatchKeyEvent(KeyEvent pressed) {
		if (waiting) return super.dispatchKeyEvent(pressed);
		int function = keys.of(pressed.getKeyCode(), pressed.getScanCode());
		KeyEvent e = function == pressed.getKeyCode() ? pressed : new KeyEvent(pressed.getDownTime(), pressed.getEventTime(),
				pressed.getAction(), function, pressed.getRepeatCount());
		MqttService.keyPressed();
		// Any key ends a message (its screen and its voice: the key is the acknowledgement), and does nothing else: not
		// even when it is released (OK would open the list then).
		if (swallowedKey == e.getKeyCode()) {
			if (e.getAction() == KeyEvent.ACTION_UP) swallowedKey = KeyEvent.KEYCODE_UNKNOWN;
			return true;
		}
		if (announcer.busy()) {
			if (e.getAction() == KeyEvent.ACTION_DOWN) {
				swallowedKey = e.getKeyCode();
				Log.i("minitv", "message: ended by key " + KeyEvent.keyCodeToString(e.getKeyCode()));
				announcer.end();
			}
			return true;
		}
		boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
		// In a call only Back (hang up) and the volume do anything.
		if (call.active()) {
			if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
				if (down && e.getRepeatCount() == 0) {
					swallowedKey = KeyEvent.KEYCODE_BACK;
					call.hangup("Back key");
				}
			} else {
				volumeKey(e);
			}
			return true;
		}
		int digit = digitOf(e.getKeyCode());
		if (digit >= 0) {
			if (down && e.getRepeatCount() == 0) numberKey(digit);
			return true;
		}
		if (down && typed.pending()) {
			boolean chosen = e.getKeyCode() == KeyEvent.KEYCODE_DPAD_CENTER || e.getKeyCode() == KeyEvent.KEYCODE_ENTER;
			if (chosen) tuneTyped();
			else hideChannelLabelNow();
			if (chosen || e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
				swallowedKey = e.getKeyCode();
				return true;
			}
		}
		switch (e.getKeyCode()) {
		case KeyEvent.KEYCODE_BACK:
		case KeyEvent.KEYCODE_MENU:
		// The remote's Menu button: remapped to this key (see README), because the vendor window manager swallows
		// the Menu and Settings keys.
		case KeyEvent.KEYCODE_PROG_RED:
		case KeyEvent.KEYCODE_DPAD_CENTER:
		case KeyEvent.KEYCODE_ENTER:
			boolean ok = e.getKeyCode() == KeyEvent.KEYCODE_DPAD_CENTER || e.getKeyCode() == KeyEvent.KEYCODE_ENTER;
			if (!down) {
				holds.removeCallbacksAndMessages(null);
				if (!holdFired) {
					if (ok) {
						if (list.isOpen()) chooseListed();
						else if (radioOn() && radio.loaded()) radio.okKey();
						else if (!guideOn() && launchers == null) break;
						else openList();
					} else if (e.getKeyCode() == KeyEvent.KEYCODE_BACK && list.isOpen()) {
						closeList();
					} else if (e.getKeyCode() == KeyEvent.KEYCODE_BACK && radioOn()) {
						radio.back();
					}
				}
			} else if (e.getRepeatCount() == 0) {
				holdFired = false;
				holds.removeCallbacksAndMessages(null);
				// On the radio holding OK is the heart, as holding a logo on a touch screen; Back and Menu still lead out.
				if (ok && radioOn() && radio.loaded() && !list.isOpen()) holds.postDelayed(holdOk, HOLD_TOUCH_MS);
				else holds.postDelayed(this::chooseHome, HOLD_MS);
			}
			break;
		// On the radio the arrow keys move the frame over its buttons and stations; the channel keys still zap.
		case KeyEvent.KEYCODE_DPAD_UP:
		case KeyEvent.KEYCODE_DPAD_DOWN:
			if (radioOn() && radio.loaded() && !list.isOpen()) {
				if (down) radio.arrow(0, e.getKeyCode() == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1);
			} else {
				channelKey(e, e.getKeyCode() == KeyEvent.KEYCODE_DPAD_UP);
			}
			break;
		case KeyEvent.KEYCODE_CHANNEL_UP:
		case KeyEvent.KEYCODE_PAGE_UP:
			channelKey(e, true);
			break;
		case KeyEvent.KEYCODE_CHANNEL_DOWN:
		case KeyEvent.KEYCODE_PAGE_DOWN:
			channelKey(e, false);
			break;
		case KeyEvent.KEYCODE_DPAD_LEFT:
		case KeyEvent.KEYCODE_DPAD_RIGHT:
			if (!radioOn() || !radio.loaded() || list.isOpen()) volumeKey(e);
			else if (down) radio.arrow(e.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1, 0);
			break;
		// The family's room (setting jitsi_room), to call back with one key; nothing when it is not set.
		case KeyEvent.KEYCODE_PROG_GREEN:
			if (down && e.getRepeatCount() == 0 && !Settings.jitsiRoom().isEmpty()) joinCall(Settings.jitsiRoom());
			break;
		case KeyMap.CHANNEL_LIST:
			if (!down || e.getRepeatCount() > 0) break;
			if (list.isOpen()) closeList();
			else openList();
			break;
		case KeyMap.RADIO:
			if (!down || e.getRepeatCount() > 0) break;
			if (radioOn()) backToTv();
			else toRadio();
			break;
		case KeyMap.INFO:
			if (down && e.getRepeatCount() == 0 && transientUrl == null && !list.isOpen()) showProgramme();
			break;
		default:
			volumeKey(e);
			break;
		}
		return true;
	}

	/** A channel key (and Up and Down outside the radio): through the open list, else to the next channel. */
	private void channelKey(KeyEvent e, boolean up) {
		if (e.getAction() != KeyEvent.ACTION_DOWN) return;
		if (list.isOpen()) moveList(up ? -1 : 1);
		else if (e.getRepeatCount() == 0) zap(up ? 1 : -1);
	}

	private static int digitOf(int key) {
		if (key >= KeyEvent.KEYCODE_0 && key <= KeyEvent.KEYCODE_9) return key - KeyEvent.KEYCODE_0;
		if (key >= KeyEvent.KEYCODE_NUMPAD_0 && key <= KeyEvent.KEYCODE_NUMPAD_9) return key - KeyEvent.KEYCODE_NUMPAD_0;
		return -1;
	}

	/** The number typed so far, with the name of its channel; tuned as soon as no further digit can follow. */
	private void numberKey(int digit) {
		if (launchers != null) return;
		if (list.isOpen()) closeList();
		int channels = playlist.urls.size();
		typed.add(digit, channels);
		boolean exists = typed.number() < channels;
		// Shown even when the header is off: without it nobody sees what was typed.
		channelLabel.setText(typed + (exists ? "  " + playlist.names.get(typed.number()) : ""));
		resetAnimation(channelLabel);
		channelLabel.removeCallbacks(hideChannelLabel);
		channelLabel.setVisibility(View.VISIBLE);
		channelLabel.removeCallbacks(tuneTyped);
		if (exists && typed.complete(channels)) tuneTyped();
		// Not on handler: a retry of the stream on screen clears that.
		else channelLabel.postDelayed(tuneTyped, NUMBER_MS);
	}

	private void tuneTyped() {
		int number = typed.number();
		hideChannelLabelNow();
		if (number < playlist.urls.size() && (number != channel || transientUrl != null)) channelTo(number);
	}

	private final Runnable tuneTyped = this::tuneTyped;

	private void volumeKey(KeyEvent e) {
		if (e.getAction() != KeyEvent.ACTION_DOWN) return;
		switch (e.getKeyCode()) {
		case KeyEvent.KEYCODE_VOLUME_UP:
		case KeyEvent.KEYCODE_DPAD_RIGHT:
			audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0);
			break;
		case KeyEvent.KEYCODE_VOLUME_DOWN:
		case KeyEvent.KEYCODE_DPAD_LEFT:
			audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0);
			break;
		default:
			break;
		}
	}

	/**
	 * Opens the video call for a room name or room address (checked against the configured server here as well), or
	 * ends it for an empty text or "hangup". The TV stops while the call is open and is tuned again after it.
	 */
	private void joinCall(String payload) {
		String text = payload == null ? "" : payload.trim();
		if (text.isEmpty() || text.equalsIgnoreCase("hangup")) {
			call.hangup("hung up remotely");
			return;
		}
		if (player == null) return;
		MqttConfig cfg = MqttConfig.loadOrDefaults(this);
		String url = cfg.jitsi ? VideoCall.roomUrl(text, cfg.jitsiServer, cfg.jitsiAllowed) : null;
		if (url == null) {
			MqttService.error("jitsi", cfg.jitsi ? VideoCall.rejection(text, cfg.jitsiAllowed) : "video calls are off (jitsi=off)", "rejected");
			return;
		}
		closeList();
		hideChannelLabelNow();
		boolean unspoken = announcer.unspoken();
		if (!call.start(url, Settings.deviceName(), root.indexOfChild(message), Settings.jitsiMaxMinutes())) return;
		// The call stops the speech: a message that was to be heard only is shown, so that it is not lost.
		if (unspoken) announcer.showActive();
		handler.removeCallbacksAndMessages(null);
		notices.removeCallbacksAndMessages(null);
		setBackdrop(Backdrop.NONE);
		player.stop();
		tvView.reset();
		applyVolume();
	}

	@Override
	public void onCallEnded() {
		if (player == null) return;
		scheduleNotice();
		tune();
	}

	/** Broadcast audio is mastered around -24 LUFS, about 10 dB below what other apps play (YouTube: -14), so lift it. */
	private void attachBoost(int session) {
		releaseBoost();
		if (session == C.AUDIO_SESSION_ID_UNSET) return;
		try {
			boost = new LoudnessEnhancer(session);
			boost.setTargetGain(BOOST_MB);
			boost.setEnabled(true);
		} catch (RuntimeException e) {
			// No effect engine: play without the lift rather than lose the picture.
			boost = null;
		}
		try {
			equalizer = new Equalizer(0, session);
			applyEqualizer();
		} catch (RuntimeException e) {
			// No equalizer: the sound as broadcast rather than no sound.
			MqttService.error("sound", "no equalizer for bass and treble: " + e, "no-equalizer");
			equalizer = null;
		}
	}

	// The most a step of 5 lifts or lowers, in millibels: more distorts on small speakers.
	private static final int TONE_MAX_MB = 1200;

	/** Bass on the bands up to 250 Hz, treble on those from 3 kHz; the middle stays. */
	private void applyEqualizer() {
		if (equalizer == null) return;
		short[] range = equalizer.getBandLevelRange();
		int bass = Settings.numberValue("bass"), treble = Settings.numberValue("treble");
		for (short band = 0; band < equalizer.getNumberOfBands(); band++) {
			int hz = equalizer.getCenterFreq(band) / 1000;
			int steps = hz <= 250 ? bass : hz >= 3000 ? treble : 0;
			int level = Math.max(range[0], Math.min(range[1], steps * TONE_MAX_MB / 5));
			equalizer.setBandLevel(band, (short) level);
		}
		equalizer.setEnabled(bass != 0 || treble != 0);
	}

	private void releaseBoost() {
		if (boost != null) {
			boost.release();
			boost = null;
		}
		if (equalizer != null) {
			equalizer.release();
			equalizer = null;
		}
	}

	private void watchVolume() {
		IntentFilter volumeActions = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
		// Mute is not a volume change: it has its own broadcasts.
		volumeActions.addAction("android.media.STREAM_MUTE_CHANGED_ACTION");
		volumeActions.addAction("android.media.MASTER_MUTE_CHANGED_ACTION");
		registerReceiver(volumeChanged, volumeActions);
		audio.registerAudioDeviceCallback(devicesChanged, handler);
		volumeWatched = true;
		applyVolume();
	}

	/** The TV (and the speech) follow the system volume, see Volume. */
	private void applyVolume() {
		Speech.applyVolume();
		if (player == null) return;
		float gain = Volume.gain(audio);
		float tv = gain * duck;
		if (duckFade == null || !duckFade.isRunning()) Log.i("minitv", "volume: gain " + gain + ", TV " + tv);
		player.setVolume(tv);
		call.setVolume(gain);
		// The HDMI input is played by the system, not by the player: the same gain applies there.
		tvView.setStreamVolume(tv);
	}

	// The share of its gain the TV keeps: speech_duck_percent while speech plays, so the words are understood over the
	// programme. A quick fade down and a slower one back up sound less abrupt than a jump.
	private float duck = 1f;
	private ValueAnimator duckFade;

	private boolean ducking;

	private final Runnable speechChanged = () -> {
		followSpeech();
		announcer.report();
	};

	@Override
	protected void onDestroy() {
		booting.removeCallbacksAndMessages(null);
		if (!waiting) Speech.listeners.remove(speechChanged);
		super.onDestroy();
	}

	private void followSpeech() {
		boolean on = Speech.ducked();
		if (on == ducking) return;
		ducking = on;
		if (duckFade != null) duckFade.cancel();
		duckFade = ValueAnimator.ofFloat(duck, on ? Settings.speechDuckPercent() / 100f : 1f).setDuration(on ? 150 : 500);
		duckFade.addUpdateListener(a -> {
			duck = (float) a.getAnimatedValue();
			applyVolume();
			if (a.getAnimatedFraction() >= 1f) Log.i("minitv", "volume: TV at " + Math.round(duck * 100) + "% of its gain");
		});
		duckFade.start();
	}

	/** The other home apps on the system (not this one, not the placeholder shown while the system boots). */
	private List<ActivityInfo> otherLaunchers() {
		Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
		List<ActivityInfo> others = new ArrayList<>();
		for (ResolveInfo r : getPackageManager().queryIntentActivities(home, 0)) {
			ActivityInfo a = r.activityInfo;
			if (!a.packageName.equals(getPackageName()) && !a.name.endsWith(".FallbackHome")) others.add(a);
		}
		return others;
	}

	private void launch(ActivityInfo a) {
		PackageManager pm = getPackageManager();
		// An app is reached through its own launch door; the home-door form is only for a home app that has no
		// launcher entry of its own, so that the "other home app" escape still works when the playlist is empty.
		Intent intent = pm.getLeanbackLaunchIntentForPackage(a.packageName);
		if (intent == null) {
			intent = pm.getLaunchIntentForPackage(a.packageName);
		}
		if (intent == null) {
			intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
					.setComponent(new ComponentName(a.packageName, a.name));
		}
		intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
		startActivity(intent);
	}

	/**
	 * Every app on the system that can be launched, the user's own first and then the system's, each group ordered by
	 * name; this one is left out. The box the long hold and the Home key open, so it reaches more than channels.
	 */
	private List<ActivityInfo> appsForMenu() {
		PackageManager pm = getPackageManager();
		Map<String, ActivityInfo> byPackage = new LinkedHashMap<>();
		for (String category : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_HOME}) {
			Intent query = new Intent(Intent.ACTION_MAIN).addCategory(category);
			for (ResolveInfo r : pm.queryIntentActivities(query, 0)) {
				ActivityInfo a = r.activityInfo;
				if (a.packageName.equals(getPackageName())) {
					continue;
				}
				if (a.name.endsWith(".FallbackHome")) {
					continue;
				}
				if (!byPackage.containsKey(a.packageName)) {
					byPackage.put(a.packageName, a);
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

	/** Opens the next home app that is not this one; every call picks the following one. */
	private void otherLauncher() {
		List<ActivityInfo> others = otherLaunchers();
		if (others.isEmpty()) return;
		int next = prefs.getInt("other", 0);
		prefs.edit().putInt("other", next + 1).apply();
		launch(others.get(next % others.size()));
	}

	/**
	 * Holding Back, Menu or OK, or two presses of Home: the apps on the system, the user's own first, to start one.
	 * The default home app stays this one; nothing here changes it.
	 */
	private void chooseHome() {
		holdFired = true;
		launchers = appsForMenu();
		if (launchers.isEmpty()) return;
		List<String> labels = new ArrayList<>();
		for (ActivityInfo a : launchers) labels.add(String.valueOf(a.loadLabel(getPackageManager())));
		Log.i("minitv", "apps menu: " + labels);
		list.open(labels, 0);
		clock.setVisibility(View.GONE);
		list.removeCallbacks(closeList);
		list.postDelayed(closeList, LIST_MS);
	}

	/** Short press of OK: all channels, to move through with up and down; OK tunes the selected one. */
	private void openList() {
		List<String> names = playlist.names;
		// On a tuner device, a last "Mehr..." row opens the full list of scanned channels.
		if (Playlist.tvDevice()) {
			names = new ArrayList<>(playlist.names);
			names.add(MORE);
		}
		list.open(names, channel);
		showPower(0);
		showClock(false);
		list.removeCallbacks(closeList);
		list.postDelayed(closeList, LIST_MS);
		fetchSelected();
	}

	/** The "Mehr..." row: replace the channel list with every scanned tuner channel, number and name. */
	private void openScannedList() {
		scanned = Tuner.all(this);
		if (scanned.isEmpty()) {
			closeList();
			presentMessage(MessageSpec.of("Keine Sender gefunden"));
			return;
		}
		List<String> names = new ArrayList<>();
		for (Tuner.Listing c : scanned) {
			names.add((c.number == null || c.number.isEmpty() ? "" : c.number + "  ") + c.name);
		}
		list.open(names, 0);
		showClock(false);
		list.removeCallbacks(closeList);
		list.postDelayed(closeList, LIST_MS);
	}

	private void moveList(int step) {
		list.move(step);
		// The apps menu and the scanned-channel browser have no programme guide to fetch for the selected row.
		if (launchers != null || scanned != null) {
			list.removeCallbacks(closeList);
			list.postDelayed(closeList, LIST_MS);
			return;
		}
		showClock(false);
		list.removeCallbacks(closeList);
		list.postDelayed(closeList, LIST_MS);
		list.removeCallbacks(fetchSelected);
		list.postDelayed(fetchSelected, FETCH_DELAY_MS);
	}

	private void closeList() {
		list.removeCallbacks(closeList);
		list.removeCallbacks(fetchSelected);
		list.close();
		launchers = null;
		scanned = null;
		clock.setVisibility(View.GONE);
		hidePower.run();
	}

	private void chooseListed() {
		int index = list.cursor();
		if (launchers != null) {
			ActivityInfo other = launchers.get(index);
			closeList();
			launch(other);
			return;
		}
		if (scanned != null) {
			Tuner.Listing c = index >= 0 && index < scanned.size() ? scanned.get(index) : null;
			closeList();
			if (c != null) {
				playUrl(c.tunerAddress());
				showTransientLabel(c.name);
			}
			return;
		}
		if (index == playlist.names.size()) {
			openScannedList();
			return;
		}
		closeList();
		if (index != channel) channelTo(index);
	}

	private final Runnable closeList = this::closeList;
	private final Runnable fetchSelected = this::fetchSelected;

	/**
	 * What is on, from memory while the programme is still running, else from the guide. Never shows a programme
	 * that is over, and shows nothing, silently, when the guide has nothing.
	 */
	private void whatIsOn(int index, Guide.Callback callback) {
		String id = guideOn() && index < playlist.zappIds.size() ? playlist.zappIds.get(index) : null;
		if (id == null) return;
		long age = SystemClock.elapsedRealtime();
		Guide.Show known = shows.get(id);
		if (known != null && System.currentTimeMillis() < known.endMs && age - fetched.get(id) < GUIDE_MAX_AGE_MS) {
			callback.onShow(known);
			return;
		}
		if (age < guideQuietUntil) return;
		Guide.now(id, show -> handler.post(() -> {
			if (show == null || show.endMs <= System.currentTimeMillis()) {
				MqttService.error("guide", show == null ? "programme guide not available" : "programme guide out of date", "guide");
				guideQuietUntil = SystemClock.elapsedRealtime() + GUIDE_BACKOFF_MS;
				return;
			}
			shows.put(id, show);
			fetched.put(id, SystemClock.elapsedRealtime());
			callback.onShow(show);
		}));
	}

	private void fetchSelected() {
		if (scanned != null) return;
		int index = list.cursor();
		whatIsOn(index, show -> {
			if (list.isOpen()) list.setDetail(index, show.line());
		});
	}

	/** After a channel change: time, title and subtitle for a few seconds. */
	private void showBanner() {
		if (transientUrl == null && Settings.footer()) showProgramme();
	}

	private void showProgramme() {
		showClock(true);
		int shown = channel;
		whatIsOn(shown, show -> {
			// The answer may arrive after the channel was changed again.
			if (shown != channel) return;
			guide.setText(show.full());
			resetAnimation(footer);
			guide.setVisibility(View.VISIBLE);
			handler.removeCallbacks(hideGuide);
			handler.postDelayed(hideGuide, Settings.footerSeconds() * 1000L);
		});
	}

	// The header slides up and fades, the footer slides down and fades (bar and text together); when the other
	// text of the footer is still shown, only this one fades.
	private final Runnable hideGuide = () -> {
		if (clock.getVisibility() == View.VISIBLE) guide.setVisibility(View.GONE);
		else animateOut(footer, footer.getHeight(), () -> guide.setVisibility(View.GONE));
	};
	private final Runnable hideClock = () -> {
		if (guide.getVisibility() == View.VISIBLE) animateOut(clock, 0, () -> clock.setVisibility(View.GONE));
		else animateOut(footer, footer.getHeight(), () -> clock.setVisibility(View.GONE));
	};

	private void animateOut(View view, float dy, Runnable done) {
		view.animate().cancel();
		view.animate().alpha(0f).translationY(dy).setDuration(OUT_MS).setInterpolator(new AccelerateInterpolator())
				.withEndAction(() -> {
					done.run();
					resetAnimation(view);
				}).start();
	}

	/** Cancels a running fade and puts the view back where it is shown. */
	private void resetAnimation(View view) {
		view.animate().cancel();
		view.setAlpha(1f);
		view.setTranslationY(0f);
	}

	/** Shows the date and time; for a few seconds only when it comes with the banner of a channel change. */
	private final Runnable tickTime = new Runnable() {
		@Override
		public void run() {
			timeLabel.setText(new java.text.SimpleDateFormat("HH:mm", java.util.Locale.GERMANY).format(new java.util.Date()));
			timeLabel.postDelayed(this, 10000);
		}
	};

	/** Follows the settings that change the screen at once: the permanent time. */
	private void applySettings() {
		applyEqualizer();
		if (!Settings.speech()) Speech.stop();
		Speech.trim();
		prefetchSpeech();
		timeLabel.removeCallbacks(tickTime);
		if (Settings.clock()) {
			timeLabel.setVisibility(View.VISIBLE);
			tickTime.run();
		} else {
			timeLabel.setVisibility(View.GONE);
		}
	}

	private void showClock(boolean temporary) {
		clock.setText(new java.text.SimpleDateFormat("EEE dd.MM.  HH:mm", java.util.Locale.GERMANY).format(new java.util.Date()));
		resetAnimation(footer);
		resetAnimation(clock);
		clock.setVisibility(View.VISIBLE);
		handler.removeCallbacks(hideClock);
		if (temporary) handler.postDelayed(hideClock, Settings.footerSeconds() * 1000L);
	}

	private void zap(int step) {
		channelTo((channel + step + playlist.urls.size()) % playlist.urls.size());
	}

	/**
	 * The channel number (0 is HDMI) and name, drawn before the new channel is even tuned. It stays until the first
	 * picture is up, so that a stream that never starts keeps showing which channel it is.
	 */
	private void showChannelLabel() {
		if (!Settings.header()) return;
		channelLabel.setText((Settings.headerNumber() ? channel + "  " : "") + playlist.names.get(channel));
		resetAnimation(channelLabel);
		channelLabel.removeCallbacks(hideChannelLabel);
		channelLabel.setVisibility(View.VISIBLE);
		if (!Settings.headerUntilPicture()) channelLabel.postDelayed(hideChannelLabel, Settings.headerSeconds() * 1000L);
	}

	/** The name of a channel that is not in the playlist (a scanned channel picked from "Mehr..."), shown like a zap. */
	private void showTransientLabel(String name) {
		if (!Settings.header() || name == null) return;
		channelLabel.setText(name);
		resetAnimation(channelLabel);
		channelLabel.removeCallbacks(hideChannelLabel);
		channelLabel.setVisibility(View.VISIBLE);
		if (!Settings.headerUntilPicture()) channelLabel.postDelayed(hideChannelLabel, Settings.headerSeconds() * 1000L);
	}

	private final Runnable hideChannelLabel = () ->
			animateOut(channelLabel, -channelLabel.getHeight(), () -> channelLabel.setVisibility(View.GONE));

	/** The first picture is up: the name has done its job, unless a number is being typed there. */
	private void pictureShown() {
		if (Settings.headerUntilPicture() && !typed.pending()) hideChannelLabelNow();
	}

	/** Away with the name at once, without animation, and with a number that was being typed. */
	private void hideChannelLabelNow() {
		typed.clear();
		channelLabel.removeCallbacks(tuneTyped);
		channelLabel.removeCallbacks(hideChannelLabel);
		resetAnimation(channelLabel);
		channelLabel.setVisibility(View.GONE);
	}


	/** The programme guide (channel list, programme texts): the setting, else the playlist header. */
	private boolean guideOn() {
		return Settings.guide(playlist.guide);
	}

	private String currentUrl() {
		if (transientUrl != null) {
			return transientUrl;
		}
		// A tuner channel that has fallen back plays its internet address, so every path (stream vs tuner, reports,
		// the no-picture clock) treats it as that stream until the next channel change restores the tuner.
		if (fallbackUrl != null) {
			return fallbackUrl;
		}
		return playlist.urls.get(channel);
	}

	/**
	 * A diagnostic for writing tuner: playlist entries: when a file named dump-tuner-channels sits next to the playlist,
	 * the scanned channels are written to tuner-channels.txt, one per line, as the stable tuner:#onid.tsid.sid address,
	 * a tab, the display number, a tab and the name. Off unless that flag file is present.
	 */
	private void dumpTunerChannels() {
		if (!Playlist.tvDevice()) {
			return;
		}
		java.io.File dir = Playlist.file().getParentFile();
		if (dir == null || !new java.io.File(dir, "dump-tuner-channels").exists()) {
			return;
		}
		StringBuilder sb = new StringBuilder();
		for (Tuner.Listing c : Tuner.all(this)) {
			sb.append(c.tunerAddress()).append('\t').append(c.number == null ? "" : c.number).append('\t')
					.append(c.name == null ? "" : c.name).append('\n');
		}
		try (java.io.FileWriter w = new java.io.FileWriter(new java.io.File(dir, "tuner-channels.txt"))) {
			w.write(sb.toString());
			Log.i("minitv", "tuner channels dumped to tuner-channels.txt");
		} catch (java.io.IOException e) {
			Log.w("minitv", "cannot write tuner-channels.txt: " + e);
		}
	}

	/** Plays an address that is not in the playlist (asked for over MQTT); the next channel change ends it. */
	private void playUrl(String url) {
		if (player == null || url == null) return;
		transientUrl = url;
		lightScreen();
		asHls = false;
		noAudio = false;
		closeList();
		hideChannelLabelNow();
		tune();
		scheduleNotice();
	}

	private void reloadPlaylist() {
		Playlist fresh = Playlist.load();
		if (player == null || fresh.urls.isEmpty()) return;
		String name = playlist.names.get(channel);
		playlist = fresh;
		MqttService.playlistChanged();
		prefetchSpeech();
		int index = playlist.names.indexOf(name);
		channel = index < 0 ? 0 : index;
		transientUrl = null;
		fallbackUrl = null;
		tunerFallback = null;
		closeList();
		hideChannelLabelNow();
		tune();
		scheduleNotice();
	}

	private void channelTo(int index) {
		if (player == null) {
			// Stopped (the display asleep, another screen in front): start() tunes the channel remembered by name
			// when this screen comes back, which would otherwise be the last one, not the one asked for.
			remember(index);
			return;
		}
		if (index < 0 || index >= playlist.urls.size()) return;
		if (index != channel || transientUrl != null) announceChannel();
		// The TV button of the radio comes back here.
		if (Playlist.RADIO.equals(playlist.urls.get(index)) && !Playlist.RADIO.equals(playlist.urls.get(channel))) {
			prefs.edit().putString("tv_name", playlist.names.get(channel)).apply();
		}
		transientUrl = null;
		// A new channel: drop any tuner-to-internet fallback so the tuner is tried first again.
		fallbackUrl = null;
		tunerFallback = null;
		channel = index;
		lightScreen();
		hideChannelLabelNow();
		showChannelLabel();
		asHls = false;
		noAudio = false;
		list.close();
		prefs.edit().putString("name", playlist.names.get(channel)).apply();
		tune();
		scheduleNotice();
		bannerPending = true;
	}

	/** Channel {@code index} of the playlist on file, for start() to tune. */
	private void remember(int index) {
		Playlist onFile = Playlist.load();
		if (index >= 0 && index < onFile.names.size()) prefs.edit().putString("name", onFile.names.get(index)).apply();
	}

	// The station name is spoken only once the channel has stayed this long, so that zapping does not queue speech.
	private static final int ANNOUNCE_DELAY_MS = 600;
	private final Runnable announce = () -> {
		// Never over a message or a call, and never for an address played by cmd/play.
		if (call.active() || transientUrl != null || announcer.busy()) return;
		Speech.announce(playlist.spoken.get(channel));
	};

	private void announceChannel() {
		Speech.stopAnnouncement();
		// Not on handler: tune() clears that right after.
		message.removeCallbacks(announce);
		if (Settings.speakChannel()) message.postDelayed(announce, ANNOUNCE_DELAY_MS);
	}

	/**
	 * Renders ahead what will be spoken: scheduled reminders (so that they work when the network is down at night) and,
	 * with speak_channel, the names of the visible channels (so that they come at once and offline).
	 */
	private void prefetchSpeech() {
		// A set/config changes its keys one by one, each reporting a change: ask once, after the last of them.
		message.removeCallbacks(prefetch);
		message.postDelayed(prefetch, PREFETCH_DELAY_MS);
	}

	private static final int PREFETCH_DELAY_MS = 500;
	private final Runnable prefetch = this::prefetchNow;

	private void prefetchNow() {
		List<String> texts = new ArrayList<>(Settings.spokenSchedule());
		if (Settings.speakChannel() && playlist != null) {
			texts.addAll(playlist.spoken.subList(0, Math.min(playlist.spoken.size(), CHANNEL_NAMES_PREFETCH_MAX)));
		}
		if (!texts.isEmpty()) Speech.prefetch(texts, null);
	}

	private static final int CHANNEL_NAMES_PREFETCH_MAX = 50;

	private void tune() {
		// A retry can still be on its way when the player was released in onStop.
		if (player == null) return;
		handler.removeCallbacksAndMessages(null);
		// A channel chosen during a call (over MQTT) is remembered and tuned when the call ends.
		if (call.active()) return;
		retryPending = false;
		tunerUnresolved = false;
		guide.setVisibility(View.GONE);
		if (!list.isOpen()) clock.setVisibility(View.GONE);
		resetAnimation(footer);
		Log.i("minitv", "tune channel " + channel + " at " + SystemClock.elapsedRealtime() + " ms since boot");
		radio.setVisibility(radioOn() ? View.VISIBLE : View.GONE);
		MqttService.stationChanged(radioOn() ? prefs.getString("radio", null) : null, radioOn() ? stationName() : null);
		if (radioOn()) showPower(0);
		else hidePower.run();
		if (radioOn()) {
			tuneRadio();
			return;
		}
		if (Playlist.HDMI.equals(currentUrl())) {
			tuneHdmi();
			return;
		}
		if (fallbackUrl == null && Playlist.tunerName(currentUrl()) != null) {
			tunerFallback = transientUrl == null && channel < playlist.fallbacks.size() ? playlist.fallbacks.get(channel) : null;
			tuneTuner(Playlist.tunerName(currentUrl()));
			return;
		}
		handler.postDelayed(attemptTimeout, ATTEMPT_MS);
		if (tvView.getVisibility() == View.VISIBLE) {
			tvView.reset();
			tvView.setVisibility(View.GONE);
		}
		// Always on, not only when the TvView was up: an unresolved tuner channel hides both surfaces, so a stream
		// after it would otherwise have none to draw on.
		video.setVisibility(View.VISIBLE);
		setBackdrop(Backdrop.BLACK);
		size = VideoSize.UNKNOWN;
		MediaItem.Builder item = new MediaItem.Builder().setUri(currentUrl());
		// Many IPTV lists have HLS URLs without a .m3u8 suffix; onPlayerError flips this on a parse error.
		if (asHls) item.setMimeType(MimeTypes.APPLICATION_M3U8);
		player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
				.setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, noAudio).build());
		player.setMediaItem(item.build());
		player.prepare();
		player.play();
	}

	private boolean radioOn() {
		return Playlist.RADIO.equals(currentUrl());
	}

	/**
	 * The radio channel: the stations with a heart first, and the station chosen last playing (none until one is
	 * chosen). The first page is loaded once; a failure is retried like a stream that does not start.
	 */
	private void tuneRadio() {
		if (tvView.getVisibility() == View.VISIBLE) {
			tvView.reset();
			tvView.setVisibility(View.GONE);
			video.setVisibility(View.VISIBLE);
		}
		// The radio view is the picture here: no black shutter and no red or yellow screen over the stations.
		setBackdrop(Backdrop.NONE);
		player.stop();
		player.clearMediaItems();
		int request = ++radioRequest;
		radio.setPlaying(prefs.getString("radio", null));
		if (radio.loaded()) {
			playStation(request);
			return;
		}
		radio.start(ok -> {
			if (request != radioRequest || player == null) return;
			if (ok) playStation(request);
			else failed("no radio stations", "radio-list");
		});
	}

	private void playStation(int request) {
		String id = prefs.getString("radio", null);
		if (id == null) {
			// Nothing chosen yet: the logos are the picture. Posted, because channelTo starts the clock of the red
			// screen right after tune.
			handler.post(this::streamUp);
			return;
		}
		Radio.stream(id, url -> runOnUiThread(() -> {
			if (request != radioRequest || player == null) return;
			if (url == null) {
				failed("no stream for this station", "radio-stream");
				return;
			}
			handler.postDelayed(attemptTimeout, ATTEMPT_MS);
			MediaItem.Builder item = new MediaItem.Builder().setUri(url);
			if (asHls) item.setMimeType(MimeTypes.APPLICATION_M3U8);
			player.setMediaItem(item.build());
			player.prepare();
			player.play();
		}));
	}

	/** The radio's TV button: the TV channel watched before the radio, else the first stream of the playlist. */
	/** The RADIO button: the radio channel, which every playlist has. */
	private void toRadio() {
		closeList();
		channelTo(playlist.urls.indexOf(Playlist.RADIO));
	}

	private void backToTv() {
		int index = playlist.names.indexOf(prefs.getString("tv_name", null));
		for (int i = 0; index < 0 && i < playlist.urls.size(); i++) {
			String url = playlist.urls.get(i);
			if (!Playlist.HDMI.equals(url) && !Playlist.RADIO.equals(url)) index = i;
		}
		channelTo(index);
	}

	/** The name of the station chosen last; one chosen before names were kept is looked up among the hearts. */
	private String stationName() {
		String name = prefs.getString("radio_name", null);
		if (name != null) return name;
		Radio.Item station = Radio.station(favorites.list(), prefs.getString("radio", null));
		return station == null ? null : station.name;
	}

	private void chooseStation(Radio.Item station) {
		// The name too: MQTT tells which station plays, and a station need not have a heart to be chosen.
		prefs.edit().putString("radio", station.id).putString("radio_name", station.name).apply();
		asHls = false;
		lightScreen();
		tune();
		scheduleNotice();
	}

	/** Steps to the next (+1) or previous (-1) favorite station, for a phone's station buttons; switches to the radio first. */
	private void radioStep(int step) {
		List<Radio.Item> list = favorites.list();
		if (list.isEmpty()) {
			return;
		}
		if (!radioOn()) {
			toRadio();
		}
		String current = prefs.getString("radio", null);
		int index = -1;
		for (int i = 0; i < list.size(); i++) {
			if (list.get(i).id.equals(current)) {
				index = i;
				break;
			}
		}
		int next = ((index + step) % list.size() + list.size()) % list.size();
		chooseStation(list.get(next));
	}

	/**
	 * Someone wants to watch or listen (the TV started, a channel or station chosen): a display darkened by voice or
	 * MQTT comes back on. Retries of a stream do not count, so a dark display stays dark while it plays on.
	 */
	private void lightScreen() {
		if (!Screen.isOff()) return;
		try {
			Screen.setOff(false);
		} catch (java.io.IOException e) {
			MqttService.error("screen", "cannot switch the display on: " + e.getMessage(), "screen");
		}
	}

	/**
	 * The HDMI channel: the first HDMI input of the TV input framework (HW1, the only one wired on this projector),
	 * shown in a TvView. Without a signal the input service draws its own "no signal" screen there.
	 */
	private void tuneHdmi() {
		player.stop();
		player.clearMediaItems();
		video.setVisibility(View.GONE);
		tvView.setVisibility(View.VISIBLE);
		String best = null;
		// A device without the TV input framework (a smart display) has no manager service and getTvInputList throws.
		java.util.List<TvInputInfo> inputs;
		try {
			inputs = ((TvInputManager) getSystemService(TV_INPUT_SERVICE)).getTvInputList();
		} catch (NullPointerException e) {
			inputs = java.util.Collections.emptyList();
		}
		for (TvInputInfo info : inputs) {
			if (info.getType() == TvInputInfo.TYPE_HDMI && (best == null || info.getId().compareTo(best) < 0)) {
				best = info.getId();
			}
		}
		pictureUp = true;
		setBackdrop(Backdrop.NONE);
		report(true, "hdmi");
		if (Settings.footer()) showClock(true);
		if (best == null) MqttService.error("hdmi", "no HDMI input found", "no-hdmi-input");
		if (best != null) tvView.tune(best, TvContract.buildChannelUriForPassthroughInput(best));
	}

	/**
	 * A tuner channel of the playlist (tuner:&lt;name&gt;): the scanned channel of that display name, tuned in the
	 * TvView so the system's privileged tuner input service does the tuning, exactly as the HDMI channel is shown. The
	 * channels are those scanned in Android's TV settings (an app cannot scan); the name is matched case-insensitively.
	 * When no scanned channel has the name, or the tuner cannot deliver a picture, the channel falls back to its
	 * internet address (fallback="..."); without one it fails hard: a red screen and a message say so, with no
	 * guessing, because the only honest outcome is then to show that the channel is not there.
	 */
	private void tuneTuner(String name) {
		player.stop();
		player.clearMediaItems();
		video.setVisibility(View.GONE);
		Tuner.Channel found = Tuner.resolve(this, name);
		if (found == null) {
			// Not scanned: the internet stream stands in for it if there is one, else this is a hard, visible error.
			if (tunerFallback != null) {
				fallBack("not scanned");
				return;
			}
			tunerUnresolved = true;
			if (tvView.getVisibility() == View.VISIBLE) {
				tvView.reset();
				tvView.setVisibility(View.GONE);
			}
			pictureUp = false;
			setBackdrop(Backdrop.RED);
			report(false, "tuner-not-found");
			MqttService.error("tuner", "no scanned channel named \"" + name + "\"", "tuner-not-found");
			presentMessage(MessageSpec.of("Channel not found on the TV tuner:\n" + name
					+ "\n\nScan the channels in the Android TV settings, or correct the name in the playlist."));
			return;
		}
		tvView.setVisibility(View.VISIBLE);
		pictureUp = true;
		setBackdrop(Backdrop.NONE);
		report(true, "tuner");
		if (Settings.footer()) showClock(true);
		tvView.tune(found.inputId, found.uri);
		// With a fallback, wait a short while for a picture; no picture (no signal, weak signal, tuner busy) switches
		// to the internet stream. onVideoAvailable cancels this. Without a fallback the tuner input shows its own
		// no-signal screen and we wait indefinitely, as before.
		if (tunerFallback != null) {
			handler.postDelayed(tunerFallbackWatchdog, TUNER_PICTURE_MS);
		}
	}

	// How long a tuner channel that has a fallback waits for a picture before falling back to the internet.
	private static final int TUNER_PICTURE_MS = 8000;

	private final Runnable tunerFallbackWatchdog = () -> {
		if (player == null) {
			return;
		}
		fallBack("no picture within " + TUNER_PICTURE_MS / 1000 + " s");
	};

	/** Leaves the tuner for the current channel's internet address and plays it like any stream, until the channel is
	 *  changed. The reason is only for the log and the MQTT state. */
	private void fallBack(String why) {
		if (tunerFallback == null) {
			return;
		}
		Log.i("minitv", "tuner channel " + channel + " falls back to the internet (" + why + ")");
		MqttService.error("tuner", "tuner channel \"" + playlist.names.get(channel) + "\" " + why
				+ ", playing the internet fallback", "tuner-fallback");
		if (tvView.getVisibility() == View.VISIBLE) {
			tvView.reset();
			tvView.setVisibility(View.GONE);
		}
		fallbackUrl = tunerFallback;
		asHls = false;
		noAudio = false;
		// currentUrl() now returns the fallback address, so tune() takes the ordinary stream path (with its retries
		// and red screen), and scheduleNotice() restarts the no-picture clock for it.
		tune();
		scheduleNotice();
	}

	/** What the MQTT service publishes as the state of the TV; on the red or yellow screen with the code of the last stream error. */
	private void report(boolean hasPicture, String screenKind) {
		boolean notice = screenKind.startsWith("red") || screenKind.startsWith("yellow");
		MqttService.report(transientUrl != null ? "URL" : playlist.names.get(channel), currentUrl(), hasPicture, screenKind,
				notice ? streamError : "");
	}

	/** A channel (or address) was selected: its attempts start from zero, and so does the clock of the red screen. */
	private void scheduleNotice() {
		attempts = 0;
		streamError = "";
		startNoticeClock();
	}

	/**
	 * The red screen comes when there is no picture no_picture_seconds after the clock started, the yellow one after
	 * twice that without internet; the attempts go on in the background either way.
	 */
	private void startNoticeClock() {
		notices.removeCallbacksAndMessages(null);
		pictureUp = false;
		if (Playlist.HDMI.equals(currentUrl())) {
			report(true, "hdmi");
			return;
		}
		// A tuner channel, like HDMI, is shown by the input service, which draws its own "no signal" screen when there
		// is none: minitv does not run its own no-picture clock over it. An unresolved tuner name keeps its red screen.
		if (Playlist.tunerName(currentUrl()) != null) {
			report(!tunerUnresolved, tunerUnresolved ? "tuner-not-found" : "tuner");
			return;
		}
		// The radio has no picture to wait for, and its stations stay on the screen: never a red or yellow screen
		// over them. A station that does not start is tried again all the same (failed).
		if (radioOn()) {
			report(false, "radio");
			return;
		}
		// Black while waiting for the picture; the clock turns it red or yellow if none comes.
		setBackdrop(Backdrop.BLACK);
		report(false, "no-picture-yet");
		long ms = Settings.noPictureSeconds() * 1000L;
		notices.postDelayed(() -> showNotice(false), ms);
		notices.postDelayed(() -> showNotice(true), 2 * ms);
	}

	private void showNotice(boolean late) {
		// Red means "we want to watch a stream but it errored", yellow "...and there is no internet"; neither has any
		// meaning unless we are actually trying to watch, so there is none of it in standby.
		if (mode != Mode.PLAYING) return;
		if (pictureUp || call.active() || radioOn()) return;
		boolean online = isOnline();
		if (!online && !late) return;
		setBackdrop(online ? Backdrop.RED : Backdrop.YELLOW);
		report(false, online ? "red-no-picture" : "yellow-no-internet");
		int seconds = Settings.noPictureSeconds() * (late ? 2 : 1);
		MqttService.error(online ? "no-picture" : "no-internet", online ? "no picture after " + seconds + " s" : "no internet connection", online ? "no-picture" : "no-internet");
	}

	private boolean isOnline() {
		ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
		NetworkCapabilities caps = cm.getNetworkCapabilities(cm.getActiveNetwork());
		return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
	}

	private final Runnable stallRetry = () -> failed("the stream stalled (buffering for " + STALL_MS / 1000 + " s)", "stall");
	private final Runnable attemptTimeout = () -> failed("no picture within " + ATTEMPT_MS / 1000 + " s", "no-first-frame");
	private final Runnable nextAttempt = () -> {
		if (player == null) return;
		if (attempts % 2 == 0) recreatePlayer();
		tune();
	};

	/**
	 * An attempt failed: the stream is tried again, like a set that keeps looking for its signal, sooner at first and
	 * then every RETRY_MS, never giving up while the channel is selected; every second time with a new player. The
	 * pending attempt is on handler, which every tune and channel change clears, so an old channel is never tried again.
	 */
	private void failed(String message, String code) {
		// Released in onStop: a late error or stall report (sent home by "Ausschalten" while a stream was
		// failing) must not schedule an attempt that would run without a player.
		if (player == null) return;
		attempts++;
		streamError = code;
		if (radioOn()) {
			// Nothing about TV while the radio plays: a station that does not start is the radio's own error.
			boolean silent = code.equals("no-first-frame");
			MqttService.error("radio", (silent ? "the station did not start within " + ATTEMPT_MS / 1000 + " s" : message)
					+ ", attempt " + attempts, silent ? "radio-no-sound" : code, attempts);
		} else {
			MqttService.error("stream", message + ", attempt " + attempts, code, attempts);
		}
		handler.removeCallbacks(attemptTimeout);
		handler.removeCallbacks(stallRetry);
		handler.removeCallbacks(nextAttempt);
		// A stream that had a picture and lost it starts the clock of the red screen again.
		if (pictureUp && !Playlist.HDMI.equals(currentUrl())) startNoticeClock();
		long delay = attempts <= BACKOFF_MS.length ? BACKOFF_MS[attempts - 1] : RETRY_MS;
		Log.i("minitv", "attempt " + attempts + " failed (" + code + "), next in " + delay + " ms");
		retryPending = true;
		handler.postDelayed(nextAttempt, delay);
	}

	private void fit() {
		int w = root.getWidth(), h = root.getHeight();
		if (w == 0 || h == 0 || size.width == 0 || size.height == 0) return;
		float aspect = size.width * size.pixelWidthHeightRatio / size.height;
		int vw = w, vh = Math.round(w / aspect);
		if (vh > h) {
			vh = h;
			vw = Math.round(h * aspect);
		}
		video.setLayoutParams(new FrameLayout.LayoutParams(vw, vh, Gravity.CENTER));
	}

	@Override
	public void onVideoSizeChanged(VideoSize s) {
		size = s;
		fit();
	}

	@Override
	public void onAudioSessionIdChanged(int sessionId) {
		attachBoost(sessionId);
	}

	@Override
	public void onRenderedFirstFrame() {
		streamUp();
	}

	/** The first picture is up, or for the radio the sound (it has no picture) or the logos alone. */
	private void streamUp() {
		// The picture is up; now is a good time to load the speech model for the voice button.
		if (!voicePreloaded) {
			voicePreloaded = true;
			startService(new Intent(this, VoiceService.class));
		}
		Log.i("minitv", "first frame at " + SystemClock.elapsedRealtime() + " ms since boot");
		handler.removeCallbacks(attemptTimeout);
		// A late picture (the timeout of this attempt had already struck) must not be torn down by the retry it
		// scheduled: a slow connection would otherwise never keep its picture.
		handler.removeCallbacks(nextAttempt);
		retryPending = false;
		attempts = 0;
		pictureUp = true;
		setBackdrop(Backdrop.NONE);
		pictureShown();
		report(true, "ok");
		if (bannerPending) {
			bannerPending = false;
			showBanner();
		}
	}

	@Override
	public void onPlayerError(PlaybackException e) {
		// E.g. AC-3 that this projector's audio output cannot play: keep the picture, drop the sound.
		if (e.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED) noAudio = true;
		if (e.errorCode / 1000 == 3) asHls = !asHls;
		failed(e.getErrorCodeName() + (e.getCause() == null ? "" : ": " + e.getCause()), e.getErrorCodeName());
	}

	@Override
	public void onPlaybackStateChanged(int state) {
		buffering = state == Player.STATE_BUFFERING;
		handler.removeCallbacks(stallRetry);
		if (buffering) handler.postDelayed(stallRetry, STALL_MS);
		if (state == Player.STATE_ENDED) failed("the stream ended", "ended");
		if (state == Player.STATE_READY && radioOn() && !pictureUp) streamUp();
	}
}
