/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicam;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import java.io.InputStream;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.miniapps.ui.ListPanel;
import org.miniapps.ui.Ui;

/**
 * The live view of a Tapo account's cameras, one at a time on the whole screen: first the first one that is online,
 * the others through the list (OK on a remote, a tap on a touch screen) or a swipe. Pinch and double tap zoom, a
 * drag looks around. The first start asks for the account and the code the cloud sends by email; after that the
 * stored session is enough. Logging out is in the list.
 */
public final class MainActivity extends Activity implements CameraTile.Owner {
	private static final String TAG = "minicam";
	private static final long RETRY_MS = 10000;
	private static final long CHOOSE_WAIT_MS = 10000;
	// As minitv's channel list: it closes by itself after this long without a key.
	private static final long LIST_MS = 15000;
	private static final long ARROW_GRACE_MS = 2000;

	private final Handler main = new Handler(Looper.getMainLooper());
	private final ExecutorService background = Executors.newSingleThreadExecutor();
	private final List<Thread> probes = new ArrayList<>();
	private SessionStore store;
	private Tls tls;
	private Cloud cloud;
	private ListPanel list;
	private long listClosedAt;
	// The lists over each other: the cameras and settings, a setting's choices, a confirmation.
	private final List<Level> levels = new ArrayList<>();
	// The account's cameras, what the first round of asking found (null: no answer yet), and the one on the screen.
	private List<Cloud.Camera> cameras;
	private Boolean[] online;
	private long probeStart;
	private FrameLayout holder;
	private CameraTile current;
	private int shown;
	private boolean started;
	private TextView loginInfo;
	private Button loginButton;

	@Override
	protected void onCreate(Bundle state) {
		super.onCreate(state);
		getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
		Diagnostics.init(this);
		store = new SessionStore(this);
		try (InputStream pem = getAssets().open("tplink-ca.pem")) {
			tls = new Tls(pem);
		} catch (IOException | GeneralSecurityException e) {
			// Without TP-Link's CA no cloud host can be verified, and nothing may go out unverified.
			throw new IllegalStateException("TLS setup failed", e);
		}
		cloud = new Cloud(new Http(tls), () -> store.save(cloud.state()));
		cloud.restore(store.load());
	}

	@Override
	protected void onNewIntent(Intent intent) {
		super.onNewIntent(intent);
		Diagnostics.request(intent, cloud, current == null ? null : cameras.get(shown).id, background);
	}

	@Override
	protected void onStart() {
		super.onStart();
		started = true;
		if (cloud.hasSession()) {
			connect();
		} else {
			showLogin("");
		}
	}

	@Override
	protected void onStop() {
		super.onStop();
		// No live view in the background: each one holds a relay session and the camera's upload.
		started = false;
		main.removeCallbacksAndMessages(null);
		stopTiles();
	}

	@Override
	protected void onDestroy() {
		background.shutdownNow();
		super.onDestroy();
	}

	@Override
	public void onBackPressed() {
		if (list != null && list.isOpen()) {
			levels.remove(levels.size() - 1);
			if (levels.isEmpty()) {
				closeList();
			} else {
				showLevel();
			}
			return;
		}
		super.onBackPressed();
	}

	@Override
	public void tapped() {
		if (list != null && list.isOpen()) {
			closeList();
		} else {
			showMenu();
		}
	}

	@Override
	public void swiped(int direction) {
		if (current != null && cameras.size() > 1) {
			show((shown + direction + cameras.size()) % cameras.size());
		}
	}

	@Override
	public boolean onKeyDown(int keyCode, KeyEvent event) {
		boolean ok = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
				|| keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER;
		// An open list takes the remote's keys as minitv's channel list does: Up and Down move, OK chooses; Back
		// comes through onBackPressed, which pairs it with its key-up.
		// Arrows never turn the camera while a list is on the screen (sliding out included), nor just after it closed
		// by itself: a press meant for the list would otherwise move the camera.
		boolean arrow = keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
				|| keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
		if (arrow && list != null && (list.getVisibility() == View.VISIBLE
				|| SystemClock.uptimeMillis() - listClosedAt < ARROW_GRACE_MS)) {
			if (list.isOpen() && (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN)) {
				list.move(keyCode == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1);
				keepListOpen();
			}
			return true;
		}
		if (list != null && list.isOpen()) {
			if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
				list.move(keyCode == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1);
				keepListOpen();
				return true;
			}
			if (ok) {
				chosen(list.cursor());
				return true;
			}
			if (keyCode == KeyEvent.KEYCODE_MENU) {
				closeList();
				return true;
			}
			if (keyCode != KeyEvent.KEYCODE_BACK) {
				return true;
			}
		}
		// The remote's OK or menu key opens the list: most remotes have no menu key, and the arrows turn the camera.
		if ((keyCode == KeyEvent.KEYCODE_MENU || ok) && list != null) {
			showMenu();
			return true;
		}
		// The remote's arrows turn a camera with a motor.
		if (current != null && current.hasPtz()) {
			int dx = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 0;
			int dy = keyCode == KeyEvent.KEYCODE_DPAD_UP ? 1 : keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? -1 : 0;
			if (dx != 0 || dy != 0) {
				current.nudge(dx, dy);
				return true;
			}
		}
		return super.onKeyDown(keyCode, event);
	}

	@Override
	public void loggedOut(String why) {
		stopTiles();
		store.clear();
		cloud.restore(store.load());
		showLogin(why);
	}

	// -- cameras

	private void connect() {
		TextView msg = message(Ui.word("Verbinde ...", "Connecting ..."));
		setContentView(msg);
		background.execute(() -> {
			try {
				// Renewed up front, as the stored token may be old; requests renew it later by themselves too.
				cloud.refresh();
				List<Cloud.Camera> cams = cloud.cameras(cloud.things());
				main.post(() -> showCameras(cams));
			} catch (CloudException e) {
				if (e.unauthorized) {
					main.post(() -> loggedOut(e.getMessage()));
				} else {
					retryLater(msg, e);
				}
			} catch (IOException e) {
				retryLater(msg, e);
			}
		});
	}

	private void retryLater(TextView msg, IOException e) {
		Log.i(TAG, "cloud: " + e.getClass().getSimpleName() + ": " + e.getMessage());
		main.post(() -> {
			msg.setText(Ui.word("Keine Verbindung:\n", "No connection:\n") + e.getMessage()
					+ Ui.word("\n\nNeuer Versuch in 10 Sekunden", "\n\nTrying again in 10 seconds"));
			main.postDelayed(() -> {
				if (started) {
					connect();
				}
			}, RETRY_MS);
		});
	}

	private void showCameras(List<Cloud.Camera> cams) {
		if (!started) {
			return;
		}
		if (cams.isEmpty()) {
			setContentView(message(Ui.word("Keine Kameras in diesem Konto", "No cameras in this account")));
			return;
		}
		stopTiles();
		cameras = cams;
		online = new Boolean[cams.size()];
		probeStart = System.currentTimeMillis();
		holder = new FrameLayout(this);
		holder.addView(message(Ui.word("Suche eine Kamera, die online ist ...", "Looking for a camera that is online ...")));
		FrameLayout screen = new FrameLayout(this);
		screen.setBackgroundColor(Ui.BLACK);
		screen.addView(holder);
		list = new ListPanel(this, this::chosen);
		screen.addView(list, new FrameLayout.LayoutParams(getResources().getDisplayMetrics().widthPixels * 2 / 5,
				ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START));
		setContentView(screen);
		// All cameras are asked at once, so that an offline one in front of the list does not hold up the others.
		for (int i = 0; i < cams.size(); i++) {
			int n = i;
			Thread t = new Thread(() -> {
				try {
					boolean up = Probe.reachable(cloud, cams.get(n), cloud.components(cams.get(n).thing), false, s -> {
					});
					main.post(() -> {
						online[n] = up;
						choose();
					});
				} catch (InterruptedException e) {
					// onStop
				} catch (CloudException e) {
					main.post(() -> loggedOut(e.getMessage()));
				}
			}, "minicam-probe");
			probes.add(t);
			t.start();
		}
		main.postDelayed(this::choose, CHOOSE_WAIT_MS);
	}

	/**
	 * Shows the first camera of the account that is online. A later one that answers sooner waits for the ones in
	 * front of it for a few seconds only; when none is online, the first one is shown and keeps being tried.
	 */
	private void choose() {
		if (cameras == null || current != null) {
			return;
		}
		boolean waited = System.currentTimeMillis() - probeStart >= CHOOSE_WAIT_MS;
		// The camera from last time comes first when the account still has it: shown once it answers online, waited
		// for until then, and only given up on when it is offline or too slow.
		String last = store.lastCamera();
		if (!last.isEmpty()) {
			for (int i = 0; i < cameras.size(); i++) {
				if (cameras.get(i).id.equals(last)) {
					if (online[i] == null) {
						if (!waited) {
							return;
						}
					} else if (online[i]) {
						show(i);
						return;
					}
					break;
				}
			}
		}
		boolean allKnown = true;
		for (int i = 0; i < online.length; i++) {
			if (online[i] == null) {
				allKnown = false;
				if (!waited) {
					return;
				}
			} else if (online[i]) {
				show(i);
				return;
			}
		}
		if (allKnown || waited) {
			show(0);
		}
	}

	private void show(int i) {
		if (current != null) {
			current.stop();
		}
		shown = i;
		store.saveLastCamera(cameras.get(i).id);
		current = new CameraTile(this, cameras.get(i), cloud, tls, this);
		holder.removeAllViews();
		holder.addView(current);
		current.start();
	}

	private void stopTiles() {
		for (Thread t : probes) {
			t.interrupt();
		}
		probes.clear();
		if (current != null) {
			current.stop();
		}
		current = null;
		cameras = null;
		holder = null;
		list = null;
		levels.clear();
	}

	/** One list of the menu: rows, the second line each shows while selected, what each does, where the cursor starts. */
	private static final class Level {
		final List<String> rows = new ArrayList<>();
		final List<String> details = new ArrayList<>();
		final List<Runnable> actions = new ArrayList<>();
		int cursor;

		Level add(String row, String detail, Runnable action) {
			rows.add(row);
			details.add(detail);
			actions.add(action);
			return this;
		}

		/** The row the cursor starts on: the current choice. */
		Level here() {
			cursor = rows.size() - 1;
			return this;
		}
	}

	/** The cameras, the settings of the one on the screen, and logging out. */
	private void showMenu() {
		if (cameras == null || list == null) {
			return;
		}
		Level root = new Level();
		for (int i = 0; i < cameras.size(); i++) {
			int n = i;
			root.add(cameras.get(i).name, Boolean.FALSE.equals(online[i]) ? "offline" : "", () -> {
				closeList();
				show(n);
			});
			if (current != null && i == shown) {
				root.here();
			}
		}
		if (current != null) {
			CameraTile cam = current;
			if (cam.hasPtz()) {
				root.add(Ui.word("Positionen", "Positions"), "", () -> open(positions(cam)));
			}
			List<String> sizes = cam.resolutions();
			if (sizes.size() > 1) {
				Level level = new Level();
				for (String r : sizes) {
					level.add(VideoQuality.label(r), "", () -> {
						closeList();
						cam.setResolution(r);
					});
					if (r.equals(cam.resolution())) {
						level.here();
					}
				}
				root.add(Ui.word("Auflösung", "Resolution"), VideoQuality.label(cam.resolution()),
						() -> open(level));
			}
			List<String> rates = cam.frameRates();
			if (rates.size() > 1) {
				Level level = new Level();
				for (String r : rates) {
					level.add(VideoQuality.frameRateLabel(r), "", () -> {
						closeList();
						cam.setFrameRate(r);
					});
					if (r.equals(cam.frameRate())) {
						level.here();
					}
				}
				root.add(Ui.word("Bildrate", "Frame rate"), VideoQuality.frameRateLabel(cam.frameRate()),
						() -> open(level));
			}
			Microphone mic = cam.microphone();
			if (mic != null && mic.volume >= 0) {
				Level level = new Level();
				for (int v : Microphone.VOLUMES) {
					level.add(Ui.word("Lautstärke ", "Volume ") + v, "", () -> {
						closeList();
						cam.setMicrophone(new Microphone(v, mic.noiseCancelling));
					});
					if (v == mic.volume) {
						level.here();
					}
				}
				level.add(Ui.word("Rauschunterdrückung", "Noise cancelling"),
						mic.noiseCancelling ? Ui.word("An", "On") : Ui.word("Aus", "Off"), () -> {
							closeList();
							cam.setMicrophone(new Microphone(mic.volume, !mic.noiseCancelling));
						});
				root.add(Ui.word("Mikrofon", "Microphone"), Ui.word("Lautstärke ", "Volume ")
						+ mic.volume, () -> open(level));
			}
			String dn = cam.dayNight();
			if (!dn.isEmpty()) {
				Level level = new Level();
				String[][] modes = {{DayNight.AUTO, Ui.word("Automatisch", "Automatic")},
						{DayNight.DAY, Ui.word("Tag (Farbe)", "Day (color)")},
						{DayNight.NIGHT, Ui.word("Nacht (Infrarot)", "Night (infrared)")}};
				String now = "";
				for (String[] m : modes) {
					level.add(m[1], "", () -> {
						closeList();
						cam.setDayNight(m[0]);
					});
					if (m[0].equals(dn)) {
						level.here();
						now = m[1];
					}
				}
				root.add(Ui.word("Tag/Nacht", "Day/night"), now, () -> open(level));
			}
		}
		// Abbrechen comes first, where the cursor starts: OK alone does not log out.
		Level logout = new Level().add(Ui.word("Abbrechen", "Cancel"), "", this::up).add(Ui.word(
				"Vom Tapo-Konto abmelden", "Log out of the Tapo account"), "", () -> {
					closeList();
					loggedOut("");
				});
		root.add(Ui.word("Abmelden", "Log out"), "", () -> open(logout));
		levels.clear();
		open(root);
	}

	/**
	 * Recall, save, delete. A new position is named "Position N" by itself: no keyboard needed.
	 */
	private Level positions(CameraTile cam) {
		List<Ptz.Preset> positions = cam.presets();
		Level level = new Level();
		for (Ptz.Preset p : positions) {
			level.add(p.name, "", () -> {
				closeList();
				cam.goTo(p);
			});
		}
		level.add(Ui.word("Hier speichern", "Save this view"), "Position " + (positions.size() + 1), () -> {
			closeList();
			cam.savePosition("Position " + (positions.size() + 1));
		});
		if (!positions.isEmpty()) {
			Level delete = new Level();
			for (Ptz.Preset p : positions) {
				Level sure = new Level().add(Ui.word("Abbrechen", "Cancel"), "", this::up).add(
						Ui.word("\u201e" + p.name + "\u201c löschen", "Delete \u201c" + p.name + "\u201d"), "", () -> {
							closeList();
							cam.deletePosition(p);
						});
				delete.add(p.name, "", () -> open(sure));
			}
			level.add(Ui.word("Position löschen", "Delete a position"), "", () -> open(delete));
		}
		return level;
	}

	private void open(Level level) {
		levels.add(level);
		showLevel();
	}

	/** One list back: what Back does, and Abbrechen. */
	private void up() {
		onBackPressed();
	}

	private void showLevel() {
		Level level = levels.get(levels.size() - 1);
		list.open(level.rows, level.details, level.cursor);
		keepListOpen();
	}

	private void chosen(int index) {
		if (levels.isEmpty()) {
			return;
		}
		Level level = levels.get(levels.size() - 1);
		level.cursor = index;
		if (index < level.actions.size()) {
			level.actions.get(index).run();
		}
	}

	private void keepListOpen() {
		main.removeCallbacks(closeList);
		main.postDelayed(closeList, LIST_MS);
	}

	private final Runnable closeList = this::closeList;

	private void closeList() {
		main.removeCallbacks(closeList);
		if (list != null && list.isOpen()) {
			listClosedAt = SystemClock.uptimeMillis();
		}
		levels.clear();
		if (list != null) {
			list.close();
		}
	}

	// -- login

	private void showLogin(String why) {
		LinearLayout form = form();
		loginInfo = text(why.isEmpty() ? Ui.word("Anmeldung beim Tapo-Konto", "Log in to the Tapo account") : why);
		EditText email = field(Ui.word("E-Mail", "Email"),
				InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
		EditText password = field(Ui.word("Passwort", "Password"),
				InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
		loginButton = button(Ui.word("Anmelden", "Log in"));
		form.addView(loginInfo);
		form.addView(email);
		form.addView(password);
		form.addView(loginButton);
		loginButton.setOnClickListener(v -> {
			String user = email.getText().toString().trim();
			String pw = password.getText().toString();
			// The password lives only in this field and the one request; it is never stored.
			password.setText("");
			login(user, pw);
		});
		setContentView(form);
	}

	private void login(String user, String pw) {
		if (user.isEmpty() || pw.isEmpty()) {
			loginInfo.setText(Ui.word("E-Mail und Passwort eingeben", "Enter email and password"));
			return;
		}
		loginButton.setEnabled(false);
		loginInfo.setText(Ui.word("Melde an ...", "Logging in ..."));
		background.execute(() -> {
			try {
				boolean needCode = cloud.login(user, pw);
				main.post(() -> {
					if (needCode) {
						showCode();
					} else {
						connect();
					}
				});
			} catch (IOException e) {
				main.post(() -> {
					loginInfo.setText(e.getMessage());
					loginButton.setEnabled(true);
				});
			}
		});
	}

	private void showCode() {
		LinearLayout form = form();
		loginInfo = text(Ui.word("Der Code aus der E-Mail von TP-Link", "The code from TP-Link's email"));
		EditText code = field("Code", InputType.TYPE_CLASS_NUMBER);
		loginButton = button(Ui.word("Bestätigen", "Confirm"));
		form.addView(loginInfo);
		form.addView(code);
		form.addView(loginButton);
		loginButton.setOnClickListener(v -> submitCode(code.getText().toString().trim()));
		setContentView(form);
	}

	private void submitCode(String c) {
		if (c.isEmpty()) {
			return;
		}
		loginButton.setEnabled(false);
		loginInfo.setText(Ui.word("Prüfe den Code ...", "Checking the code ..."));
		background.execute(() -> {
			try {
				cloud.submitCode(c);
				main.post(this::connect);
			} catch (IOException e) {
				main.post(() -> {
					loginInfo.setText(e.getMessage());
					loginButton.setEnabled(true);
				});
			}
		});
	}

	private LinearLayout form() {
		LinearLayout l = new LinearLayout(this);
		l.setOrientation(LinearLayout.VERTICAL);
		l.setGravity(Gravity.CENTER);
		int gap = Math.round(Ui.gap(getResources().getDisplayMetrics().widthPixels,
				getResources().getDisplayMetrics().heightPixels));
		l.setPadding(gap * 2, gap, gap * 2, gap);
		l.setBackgroundColor(Ui.BLACK);
		return l;
	}

	private TextView text(String s) {
		TextView t = Ui.text(this, 28);
		t.setText(s);
		t.setGravity(Gravity.CENTER);
		t.setPadding(0, 0, 0, 24);
		return t;
	}

	private TextView message(String s) {
		TextView t = text(s);
		t.setBackgroundColor(Ui.BLACK);
		return t;
	}

	/** A white field with black text, as minitv's search: the one place where something is typed. */
	private EditText field(String hint, int type) {
		EditText e = new EditText(this);
		e.setHint(hint);
		// setSingleLine() after setInputType() would replace the password dots with plain text: this order keeps
		// them.
		e.setSingleLine(true);
		e.setInputType(type);
		e.setTypeface(Ui.font(this));
		e.setTextColor(Ui.BLACK);
		e.setHintTextColor(Ui.TEXT_DIM);
		e.setTextSize(24);
		e.setBackgroundColor(Ui.TEXT);
		e.setPadding(24, 16, 24, 16);
		// Not in the saved instance state: that would keep a typed password beyond the screen it was typed on.
		e.setSaveEnabled(false);
		e.setLayoutParams(wide());
		return e;
	}

	private Button button(String s) {
		Button b = new Button(this);
		b.setText(s);
		Ui.pill(b, 24);
		b.setLayoutParams(wide());
		return b;
	}

	/** The width of the login's fields and buttons, with a gap below each. */
	private LinearLayout.LayoutParams wide() {
		int w = Math.min(getResources().getDisplayMetrics().widthPixels * 3 / 4,
				getResources().getDisplayMetrics().heightPixels * 3 / 2);
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT);
		lp.setMargins(0, 0, 0, 24);
		return lp;
	}
}
