/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicam;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.TextureView;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.TimestampAdjuster;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.extractor.ts.TsExtractor;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.miniapps.ui.Ui;

/**
 * One camera on the screen: wakes it when it sleeps on battery, waits until it answers, then shows its live view with
 * sound and starts over whenever the view breaks off (relay sessions end after an hour, cameras drop out and come
 * back). Pinch and double tap zoom, a drag looks around, a swipe goes to another camera.
 */
final class CameraTile extends FrameLayout implements Player.Listener {
	interface Owner {
		/** The session is no longer valid: back to the login. */
		void loggedOut(String why);

		/** A swipe on the picture while it is not zoomed: to the next (+1) or previous (-1) camera. */
		void swiped(int direction);

		/** A tap on the picture: opens the list on a touch screen, as OK does on a remote. */
		void tapped();
	}

	private static final String TAG = "minicam";
	private static final long RETRY_MS = 5000;
	private static final long OFFLINE_RETRY_MS = 60000;
	private static final float MAX_ZOOM = 4f;
	// One step of the pad or the remote, in the motor's units; positive x turns the view right (seen live, TC70).
	private static final int PAN_STEP = 20;
	private static final int TILT_STEP = 15;
	private static final int SETTINGS_TRIES = 4;
	private static final String H264 = "H264";
	private static final String H265 = "H265";
	// Ticks of one second kept for the bandwidth: the slot about to be overwritten is 5 s old.
	private static final int METER_SLOTS = 5;
	private static final long SETTINGS_RETRY_MS = 5000;

	final Cloud.Camera camera;
	private final Cloud cloud;
	// Push-to-talk is written and working at the protocol level but still too choppy to ship; kept off until smooth.
	private static final boolean TALK = false;
	private final Tls tls;
	private final Owner owner;
	private final Handler main = new Handler(Looper.getMainLooper());
	// A TextureView, not a SurfaceView: only a TextureView follows the scale and offset of pinch and double tap.
	private final TextureView video;
	private final TextView label;
	private final Semaphore ended = new Semaphore(0);
	private Thread worker;
	private ExoPlayer player;
	private float aspect = 16f / 9f;
	// Pan and tilt, for a camera with a motor: one request at a time, steps while one is under way are dropped.
	private volatile Ptz ptz;
	private volatile List<Ptz.Preset> presets = Collections.emptyList();
	private volatile String dayNight = "";
	private volatile List<String> resolutions = Collections.emptyList();
	private volatile String resolution = "";
	private volatile List<String> frameRates = Collections.emptyList();
	private volatile String frameRate = "";
	private volatile Microphone microphone;
	// The label: what is going on (main thread only), and the bandwidth while the picture runs.
	private String state = "";
	private String rate = "";
	private final AtomicLong received = new AtomicLong();
	private final long[] meterAt = new long[METER_SLOTS];
	private final long[] meterBytes = new long[METER_SLOTS];
	private int meterTicks;
	// Set after a resolution switch: the camera restarts its picture and drops off the cloud for a minute or two.
	private volatile boolean switching;
	private boolean codecChosen;
	// This device cannot decode the camera's main stream: the relay sends the small sub stream.
	private volatile boolean subStream;
	private final PtzPad pad;
	private final Talk talk;
	private Button talkButton;
	private final ExecutorService motor = Executors.newSingleThreadExecutor();
	private final AtomicBoolean moving = new AtomicBoolean();
	private final GestureDetector gestures;
	private final ScaleGestureDetector pinch;
	// Zoom: pinch or double tap, drag to look around.
	private float scale = 1f;
	private float panX;
	private float panY;

	CameraTile(Context context, Cloud.Camera camera, Cloud cloud, Tls tls, Owner owner) {
		super(context);
		this.camera = camera;
		this.cloud = cloud;
		this.tls = tls;
		this.owner = owner;
		setBackgroundColor(Ui.BLACK);
		video = new TextureView(context);
		addView(video);
		gestures = new GestureDetector(context, new Gestures());
		pinch = new ScaleGestureDetector(context, new Pinch());
		label = Ui.text(context, 24);
		int inset = Math.round(Ui.gap(getResources().getDisplayMetrics().widthPixels,
				getResources().getDisplayMetrics().heightPixels));
		label.setPadding(inset, inset / 2, inset, inset / 2);
		addView(label, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
				Gravity.BOTTOM | Gravity.START));
		pad = new PtzPad(context, this::nudge);
		pad.setVisibility(GONE);
		int size = Math.round(Ui.bar(getResources().getDisplayMetrics().heightPixels) * 1.5f);
		LayoutParams lp = new LayoutParams(size, size, Gravity.BOTTOM | Gravity.END);
		lp.setMargins(0, 0, size / 6, size / 6);
		addView(pad, lp);
		talk = new Talk(cloud, tls, camera.id);
		// Hold to talk: the microphone's sound goes to the camera's speaker. A touch gesture, so only where there is
		// a touch screen; on a TV the remote has no press-and-hold.
		// Off for now: the voice reaches the camera's speaker, but choppy; smooth sound needs a full-duplex,
		// echo-cancelling pipeline. The relay, muxing and streaming work (see Talk.java); set TALK to true to bring
		// the button back once the audio is smooth.
		if (TALK && !Ui.isTv(context)) {
			talkButton = new Button(context);
			talkButton.setText(Ui.word("Sprechen", "Talk"));
			talkButton.setAllCaps(false);
			talkButton.setOnTouchListener((v, e) -> {
				switch (e.getActionMasked()) {
					case MotionEvent.ACTION_DOWN:
						startTalk();
						return true;
					case MotionEvent.ACTION_UP:
					case MotionEvent.ACTION_CANCEL:
						stopTalk();
						return true;
					default:
						return false;
				}
			});
			// Top-centre, clear of the pan pad (bottom-right) and the status text (bottom-left).
			LayoutParams tlp = new LayoutParams(LayoutParams.WRAP_CONTENT, size, Gravity.TOP
					| Gravity.CENTER_HORIZONTAL);
			tlp.setMargins(0, size / 6, 0, 0);
			addView(talkButton, tlp);
		}
		status("");
	}

	private void startTalk() {
		if (talk.active()) {
			return;
		}
		if (getContext().checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
			if (getContext() instanceof Activity) {
				((Activity) getContext()).requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, 1);
			}
			Toast.makeText(getContext(), Ui.word("Mikrofon erlauben, dann halten", "Allow the microphone, then hold"),
					Toast.LENGTH_SHORT).show();
			return;
		}
		// Do not play the camera's own sound here while talking into its microphone.
		if (player != null) {
			player.setVolume(0f);
		}
		talk.start();
		talkButton.setText(Ui.word("Spricht ...", "Talking ..."));
	}

	private void stopTalk() {
		talk.stop();
		if (player != null) {
			player.setVolume(1f);
		}
		if (talkButton != null) {
			talkButton.setText(Ui.word("Sprechen", "Talk"));
		}
	}

	void start() {
		if (worker != null) {
			return;
		}
		main.post(meter);
		worker = new Thread(this::run, "minicam-" + camera.model);
		worker.start();
	}

	void stop() {
		main.removeCallbacks(meter);
		motor.shutdownNow();
		talk.stop();
		if (worker != null) {
			worker.interrupt();
			worker = null;
		}
		releasePlayer();
	}

	private void run() {
		try {
			while (!Thread.currentThread().isInterrupted()) {
				List<String> components = cloud.components(camera.thing);
				if (ptz == null && components.contains(Ptz.COMPONENT)) {
					ptz = new Ptz(cloud, camera.id);
					// On a TV the remote's arrows turn the camera; the pad is for touch screens.
					if (!Ui.isTv(getContext())) {
						main.post(() -> pad.setVisibility(VISIBLE));
					}
				}
				boolean restarting = switching;
				switching = false;
				if (!Probe.reachable(cloud, camera, components, restarting, this::status)) {
					status("offline");
					Thread.sleep(OFFLINE_RETRY_MS);
					continue;
				}
				// Which stream this device can play, decided before playing: a failed decoder costs a round trip.
				if (chooseStream()) {
					switching = true;
					Thread.sleep(RETRY_MS);
					continue;
				}
				loadSettings();
				ended.drainPermits();
				main.post(this::play);
				ended.acquire();
				Thread.sleep(RETRY_MS);
			}
		} catch (InterruptedException e) {
			// stop(): the activity has gone to the background
		} catch (CloudException e) {
			main.post(() -> owner.loggedOut(e.getMessage()));
		}
	}

	private void play() {
		if (worker == null) {
			ended.release();
			return;
		}
		releasePlayer();
		// A short buffer: this is a live view, every second of buffer is a second of delay.
		player = new ExoPlayer.Builder(getContext())
				.setLoadControl(new DefaultLoadControl.Builder().setBufferDurationsMs(1000, 3000, 500, 1000).build())
				.build();
		player.addListener(this);
		player.setVideoTextureView(video);
		// The relay's profiles: the camera's main stream, or its small sub stream.
		String resolution = subStream ? "VGA" : "HD";
		ProgressiveMediaSource source = new ProgressiveMediaSource.Factory(
				() -> new RelaySource(cloud, tls, camera.id, resolution, received),
				() -> new Extractor[] {new TsExtractor(TsExtractor.MODE_SINGLE_PMT, 0, SubtitleParser.Factory.UNSUPPORTED,
						new TimestampAdjuster(0), new G711.Payloads(), TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES)})
				// No retries inside the player: a failed relay session is reported at once and this tile opens a
				// new one, with the camera asked first.
				.setLoadErrorHandlingPolicy(new DefaultLoadErrorHandlingPolicy(0))
				.createMediaSource(MediaItem.fromUri(Uri.parse("minicam://camera/" + Uri.encode(camera.id))));
		player.setMediaSource(source);
		player.prepare();
		player.setPlayWhenReady(true);
		status(Ui.word("verbinde", "connecting"));
	}

	private void releasePlayer() {
		if (player != null) {
			player.removeListener(this);
			player.release();
			player = null;
		}
	}

	@Override
	public void onPlaybackStateChanged(int state) {
		if (state == Player.STATE_READY) {
			status("");
		} else if (state == Player.STATE_ENDED) {
			restart(Ui.word("Verbindung beendet", "connection ended"));
		}
	}

	@Override
	public void onPlayerError(PlaybackException e) {
		// The backstop for what the decoder list did not tell: a device that cannot open the main stream gets the
		// sub stream from now on (seen live: an Echo Show's decoder and a C212 at 2304x1296).
		if (e.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED && !subStream) {
			Log.i(TAG, camera.name + ": the decoder cannot open the main stream, using the sub stream");
			subStream = true;
		}
		Throwable cause = e.getCause();
		restart(cause != null && cause.getMessage() != null ? cause.getMessage() : e.getErrorCodeName());
	}

	@Override
	public void onVideoSizeChanged(VideoSize size) {
		if (size.width > 0 && size.height > 0) {
			aspect = size.width * size.pixelWidthHeightRatio / size.height;
			requestLayout();
		}
	}

	private void restart(String why) {
		Log.i(TAG, camera.name + ": " + why);
		status(why);
		releasePlayer();
		ended.release();
	}

	private void status(String s) {
		main.post(() -> {
			state = s;
			showLabel();
		});
	}

	/** The name, then what is going on, or while the picture runs the bandwidth it takes. */
	private void showLabel() {
		String extra = !state.isEmpty() ? state : rate.isEmpty() ? "" : rate;
		label.setText(extra.isEmpty() ? camera.name : camera.name + " - " + extra);
	}

	/**
	 * Every second: the bandwidth of the live view, averaged over the last 5 s so that the figure stays steady. A
	 * ring of the byte count at each tick: one subtraction per second, whatever the stream's rate.
	 */
	private final Runnable meter = new Runnable() {
		@Override
		public void run() {
			long now = System.nanoTime(), bytes = received.get();
			if (player == null) {
				meterTicks = 0;
				rate = "";
			} else {
				int slot = meterTicks % METER_SLOTS;
				// The oldest tick in the ring, or the first one while it is still filling.
				int oldest = meterTicks < METER_SLOTS ? 0 : slot;
				if (meterTicks > 0) {
					double bits = (bytes - meterBytes[oldest]) * 8e9 / (now - meterAt[oldest]);
					rate = bits >= 1e6 ? String.format(Locale.getDefault(), "%.1f Mbit/s", bits / 1e6)
							: String.format(Locale.getDefault(), "%.0f kbit/s", bits / 1e3);
				}
				meterAt[slot] = now;
				meterBytes[slot] = bytes;
				meterTicks++;
			}
			showLabel();
			main.postDelayed(this, 1000);
		}
	};

	@Override
	protected void onLayout(boolean changed, int l, int t, int r, int b) {
		super.onLayout(changed, l, t, r, b);
		// The picture in its own proportions, centered: no stretching, black bars where the cell has other ones.
		int w = r - l, h = b - t;
		int vw = w, vh = Math.round(w / aspect);
		if (vh > h) {
			vh = h;
			vw = Math.round(h * aspect);
		}
		int x = (w - vw) / 2, y = (h - vh) / 2;
		video.layout(x, y, x + vw, y + vh);
	}

	@Override
	public boolean onTouchEvent(MotionEvent e) {
		pinch.onTouchEvent(e);
		gestures.onTouchEvent(e);
		return true;
	}

	private final class Gestures extends GestureDetector.SimpleOnGestureListener {
		private static final float SWIPE_VELOCITY = 1000f;

		@Override
		public boolean onDown(MotionEvent e) {
			return true;
		}

		@Override
		public boolean onSingleTapConfirmed(MotionEvent e) {
			owner.tapped();
			return true;
		}

		@Override
		public boolean onDoubleTap(MotionEvent e) {
			if (scale > 1f) {
				setZoom(1f, 0f, 0f);
			} else {
				zoomAround(2.5f, e.getX(), e.getY());
			}
			return true;
		}

		@Override
		public boolean onScroll(MotionEvent first, MotionEvent e, float dx, float dy) {
			if (scale > 1f && !pinch.isInProgress()) {
				setZoom(scale, panX - dx, panY - dy);
			}
			return true;
		}

		@Override
		public boolean onFling(MotionEvent first, MotionEvent e, float vx, float vy) {
			if (scale == 1f && Math.abs(vx) > SWIPE_VELOCITY && Math.abs(vx) > 2 * Math.abs(vy)) {
				owner.swiped(vx < 0 ? 1 : -1);
			}
			return true;
		}
	}

	private final class Pinch extends ScaleGestureDetector.SimpleOnScaleGestureListener {
		@Override
		public boolean onScale(ScaleGestureDetector d) {
			zoomAround(scale * d.getScaleFactor(), d.getFocusX(), d.getFocusY());
			return true;
		}
	}

	/** Zooms to {@code to}, keeping the picture point under (fx, fy) where it is. */
	private void zoomAround(float to, float fx, float fy) {
		float s2 = Math.max(1f, Math.min(MAX_ZOOM, to));
		// Offsets are from the tile's center, where the picture's center sits unzoomed.
		float cx = fx - getWidth() / 2f, cy = fy - getHeight() / 2f;
		setZoom(s2, cx - s2 * (cx - panX) / scale, cy - s2 * (cy - panY) / scale);
	}

	/** Applies a zoom, with the offset limited so that no edge of the picture comes into the tile. */
	private void setZoom(float s, float x, float y) {
		scale = s;
		float maxX = Math.max(0f, (s * video.getWidth() - getWidth()) / 2f);
		float maxY = Math.max(0f, (s * video.getHeight() - getHeight()) / 2f);
		panX = Math.max(-maxX, Math.min(maxX, x));
		panY = Math.max(-maxY, Math.min(maxY, y));
		video.setScaleX(s);
		video.setScaleY(s);
		video.setTranslationX(panX);
		video.setTranslationY(panY);
	}

	boolean hasPtz() {
		return ptz != null;
	}

	List<Ptz.Preset> presets() {
		return presets;
	}

	/** One step of the motor; dx and dy are -1, 0 or +1 (right and up positive). */
	void nudge(int dx, int dy) {
		Ptz p = ptz;
		if (p == null || !moving.compareAndSet(false, true)) {
			return;
		}
		motor.execute(() -> {
			try {
				p.move(dx * PAN_STEP, dy * TILT_STEP);
				status("");
			} catch (IOException e) {
				Log.i(TAG, camera.name + ": motor: " + e.getMessage());
				status(Ui.word("Schwenken: ", "Turning: ") + e.getMessage());
			} finally {
				moving.set(false);
			}
		});
	}

	void goTo(Ptz.Preset preset) {
		Ptz p = ptz;
		if (p == null) {
			return;
		}
		motor.execute(() -> {
			try {
				p.goTo(preset);
			} catch (IOException e) {
				status(Ui.word("Position: ", "Position: ") + e.getMessage());
			}
		});
	}

	/** The day/night mode, "" when the camera has none or it could not be read. */
	String dayNight() {
		return dayNight;
	}

	void setDayNight(String mode) {
		motor.execute(() -> {
			try {
				DayNight.write(cloud, camera.id, mode);
				dayNight = mode;
				status("");
			} catch (IOException e) {
				status(Ui.word("Tag/Nacht: ", "Day/night: ") + e.getMessage());
			}
		});
	}

	List<String> resolutions() {
		return resolutions;
	}

	String resolution() {
		return resolution;
	}

	/**
	 * Switches the camera's main stream. Seen live (TC70): the camera takes the switch, restarts its picture and is
	 * off the cloud for a minute or two, so the cloud answers "Thing is offline" or "Device Request Timeout" although
	 * the switch happens. Those answers count as sent; the live view then waits for the camera to come back.
	 */
	void setResolution(String r) {
		motor.execute(() -> {
			try {
				VideoQuality.set(cloud, camera.id, r);
			} catch (CloudException e) {
				if (e.unauthorized || e.fromDevice || !(e.offline() || e.timedOut())) {
					status(Ui.word("Auflösung: ", "Resolution: ") + e.getMessage());
					return;
				}
			} catch (SocketTimeoutException e) {
				// the request is out; see above
			} catch (IOException e) {
				status(Ui.word("Auflösung: ", "Resolution: ") + e.getMessage());
				return;
			}
			// Unknown until the camera is back and is asked again.
			resolution = "";
			switching = true;
			main.post(() -> restart(Ui.word("Auflösung wird umgestellt, die Kamera startet ihr Bild neu",
					"Switching the resolution, the camera restarts its picture")));
		});
	}

	/** The camera's microphone, null until it has been read. */
	Microphone microphone() {
		return microphone;
	}

	void setMicrophone(Microphone m) {
		motor.execute(() -> {
			try {
				Microphone.write(cloud, camera.id, m);
				microphone = m;
				status("");
			} catch (IOException e) {
				status(Ui.word("Mikrofon: ", "Microphone: ") + e.getMessage());
			}
		});
	}

	/** The frame rates the camera lets be chosen; empty when it does not. */
	List<String> frameRates() {
		return frameRates;
	}

	String frameRate() {
		return frameRate;
	}

	/** Seen live (C212): the camera takes it at once and keeps the picture running. */
	void setFrameRate(String rate) {
		motor.execute(() -> {
			try {
				VideoQuality.setFrameRate(cloud, camera.id, rate);
				frameRate = rate;
				status("");
			} catch (IOException e) {
				status(Ui.word("Bildrate: ", "Frame rate: ") + e.getMessage());
			}
		});
	}

	void savePosition(String name) {
		Ptz p = ptz;
		if (p == null) {
			return;
		}
		motor.execute(() -> {
			try {
				p.save(name);
				presets = p.presets();
				status(Ui.word("Position gespeichert", "Position saved"));
			} catch (IOException e) {
				status(Ui.word("Position: ", "Position: ") + e.getMessage());
			}
		});
	}

	void deletePosition(Ptz.Preset preset) {
		Ptz p = ptz;
		if (p == null) {
			return;
		}
		motor.execute(() -> {
			try {
				p.delete(preset);
				presets = p.presets();
				status(Ui.word("Position gelöscht", "Position deleted"));
			} catch (IOException e) {
				status(Ui.word("Position: ", "Position: ") + e.getMessage());
			}
		});
	}

	/**
	 * The stream this device plays. H.265 where both ends can: the camera offers it and lets it be switched, and this
	 * device decodes it in hardware at the stream's size (about a third less bandwidth for the same picture); else
	 * H.264 again, so that no device gets a stream it could only decode in software. A device that cannot decode the
	 * main stream in hardware at all (an Echo Show and a C212 at 2304x1296) plays the camera's sub stream instead and
	 * leaves the camera's codec alone: it does not watch the main stream, others may. The codec is chosen once per
	 * camera on the screen. True when the codec was just switched: the camera restarts its picture.
	 */
	private boolean chooseStream() throws CloudException {
		VideoQuality.Offer offer;
		VideoQuality.Stream stream;
		try {
			offer = VideoQuality.offer(cloud, camera.id);
			stream = VideoQuality.stream(cloud, camera.id);
		} catch (CloudException e) {
			if (e.unauthorized) {
				throw e;
			}
			Log.i(TAG, camera.name + ": stream: " + e.getMessage());
			return false;
		} catch (IOException e) {
			Log.i(TAG, camera.name + ": stream: " + e.getMessage());
			return false;
		}
		if (stream.resolution.isEmpty() || stream.codec.isEmpty()) {
			return false;
		}
		boolean can265 = offer.codecs.contains(H265) && VideoQuality.hardwareDecoder("video/hevc", stream.resolution);
		boolean can264 = VideoQuality.hardwareDecoder("video/avc", stream.resolution);
		String want = null;
		if (!codecChosen && offer.codecSwitch) {
			codecChosen = true;
			want = can265 ? H265 : can264 ? H264 : null;
		}
		if (want != null && !want.equals(stream.codec)) {
			Log.i(TAG, camera.name + ": switching to " + want);
			try {
				VideoQuality.setCodec(cloud, camera.id, want);
			} catch (CloudException e) {
				// As with the resolution: the camera restarts its picture and drops off the cloud while it switches.
				if (e.unauthorized || e.fromDevice || !(e.offline() || e.timedOut())) {
					Log.i(TAG, camera.name + ": codec: " + e.getMessage());
					return false;
				}
			} catch (IOException e) {
				if (!(e instanceof SocketTimeoutException)) {
					Log.i(TAG, camera.name + ": codec: " + e.getMessage());
					return false;
				}
			}
			status(Ui.word("Stelle auf ", "Switching to ") + (H265.equals(want) ? "H.265" : "H.264")
					+ Ui.word(" um", ""));
			return true;
		}
		subStream = !(H265.equals(stream.codec) ? can265 : can264);
		if (subStream) {
			Log.i(TAG, camera.name + ": no hardware decoder for " + stream.codec + " at " + stream.resolution
					+ ", using the sub stream");
		}
		return false;
	}

	/** What the menu offers for this camera, read once it answers. */
	private void loadSettings() {
		motor.execute(() -> {
			// Single requests to a camera get lost now and then (seen live: TC70); a few tries keep the menu whole.
			for (int attempt = 0; attempt < SETTINGS_TRIES; attempt++) {
				if (attempt > 0) {
					try {
						Thread.sleep(SETTINGS_RETRY_MS);
					} catch (InterruptedException e) {
						return;
					}
				}
				if (dayNight.isEmpty()) {
					try {
						dayNight = DayNight.read(cloud, camera.id);
					} catch (IOException e) {
						Log.i(TAG, camera.name + ": day/night: " + e.getMessage());
					}
				}
				if (resolutions.isEmpty() || resolution.isEmpty()) {
					try {
						VideoQuality.Offer offer = VideoQuality.offer(cloud, camera.id);
						VideoQuality.Stream stream = VideoQuality.stream(cloud, camera.id);
						resolutions = offer.resolutions;
						resolution = stream.resolution;
						frameRates = offer.frameRateChange ? offer.frameRates : Collections.emptyList();
						frameRate = stream.frameRate;
					} catch (IOException e) {
						Log.i(TAG, camera.name + ": resolution: " + e.getMessage());
					}
				}
				if (microphone == null) {
					try {
						microphone = Microphone.read(cloud, camera.id);
					} catch (IOException e) {
						Log.i(TAG, camera.name + ": microphone: " + e.getMessage());
					}
				}
				if (ptz != null && presets.isEmpty()) {
					try {
						presets = ptz.presets();
					} catch (IOException e) {
						Log.i(TAG, camera.name + ": presets: " + e.getMessage());
					}
				}
				if (!dayNight.isEmpty() && !resolutions.isEmpty() && !resolution.isEmpty() && microphone != null
						&& (ptz == null || !presets.isEmpty())) {
					return;
				}
			}
		});
	}
}
