/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.File;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Receives the BLE advertisements around the Echo all the time, keeps a week of them in a database (BleLog) and hands
 * them to minible while it is connected. Root, because an app only gets scan results with the location setting on,
 * which this device keeps off. Runs with app_process in the su domain (see blescan.sh): apps may connect to su's
 * sockets there (jdwpallow), and the server is the abstract socket "minible".
 *
 * One JSON object per line: {"k": key, "a": short address, "c": address type, "r": RSSI, "d": advertisement in hex}
 * or {"s": status}. The address type is the two top bits of the address (3 static random, 1 resolvable and 0
 * non-resolvable private, which rotate; a public address can look like any of them): it tells devices that change
 * their address apart. A client may ask for the log with {"q": "sessions", "since": Unix seconds} and gets one line
 * {"sessions": [[key, short address, type, first, last, strongest RSSI, count, latest advertisement, mean RSSI of
 * the first two minutes, of the last two, median of the minutes], ...]}, and
 * for the details of some devices with {"q": "payloads", "keys": [key, ...]} one line
 * {"payloads": [[key, advertisement, first, last, count, strongest RSSI], ...]}: every distinct advertisement and
 * run of them in the log. {"q": "coverage", "since": Unix seconds} answers {"coverage": [[minute, devices], ...]}:
 * how many devices were heard in each minute the log has, so that minutes without data (an outage, a crash, a
 * restart) can be told from minutes without devices. {"q": "keys", "keys": [32 hex digits, ...]} hands over the
 * MiBeacon keys from minible's settings, "tokens": [24 hex digits, ...] the S200's login tokens (no answer); see
 * MiBeacon and S200. {"q": "weighins", "since": Unix seconds} answers {"weighins": [[time, member, user type,
 * weight in 0.01 kg, flag], ...]}: what the scale stored, read over a connection; {"q": "scalebattery", "since":
 * Unix seconds} answers {"scalebattery": [[time, state], ...]}: its battery as read in each session. While connected to it, live
 * readings come as {"scale": {"w": weight in 0.01 kg, "s": stable, "f": final}}; when a session stored new
 * weigh-ins, all of them come unasked, as the answer to {"q": "weighins", "since": 0}.
 * No full device address is ever stored or leaves this process: "a" is its last two bytes, "k" a checksum of five
 * characters (the same for a device at every start, so that its history can be followed), and the address bytes
 * inside the advertisement (some devices repeat their address there) are replaced by "xx".
 *
 * In the background the scan runs at the balanced duty cycle, which still catches a device that sends for a few
 * seconds only (a scale after weighing); while minible is on the screen it runs at full speed.
 */
// BluetoothAdapter.getDefaultAdapter() is deprecated from API 31 on; this runs on API 25, without a Context.
@SuppressWarnings("deprecation")
public final class BleScan {
	private static final String SOCKET = "minible";
	/** Created by install-blescan.sh before it stops the helper: write everything now (init stops with SIGKILL). */
	private static final File FLUSH_REQUEST = new File("/data/minible/flush");
	private static final File DATABASE = new File("/data/minible/ble.db");
	private static final long CHECK_MS = 5000;
	/**
	 * Android 7 turns a scan that runs 30 minutes into an opportunistic one, which gets results only while another
	 * app scans (ScanManager's scan timeout): restarted before that, it keeps receiving.
	 */
	private static final long RESTART_MS = 25 * 60 * 1000;
	private static final String BASE32 = "abcdefghijklmnopqrstuvwxyz234567";

	private final Handler main = new Handler(Looper.getMainLooper());
	private final List<OutputStream> clients = new ArrayList<>();
	private final BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
	private final BleLog log = new BleLog(DATABASE, main);
	/** MQTT through minitunnel: the scale's newest weigh-ins and battery (see publishScale). */
	private final Gateway gateway = new Gateway();
	private final MiBeacon miBeacon = new MiBeacon();
	/** The S200 object of a finished weigh-in (after ESPHome's xiaomi_body_scale). */
	private S200 scale;
	private ToneGenerator quietTone;
	/** The scale time of the weigh-in announced last: a live 5.4 and the stored record of it are one weigh-in. */
	private long announced = -1;
	/** A weigh-in this recent is the one just made. */
	private static final long ANNOUNCE_S = 180;
	private ToneGenerator loudTone;
	private final Runnable checker = new Runnable() {
		@Override
		public void run() {
			check();
		}
	};
	private BluetoothLeScanner scanner;
	private int mode = -1;
	private long started;
	private boolean off = true;
	/** After a failed start, the next not before RETRY_MS. */
	private long retryAt;
	private static final long RETRY_MS = 60_000;
	private boolean shuttingDown;
	private String status = "";

	/**
	 * A new one for every start: restarting with the callback of a scan Android still runs is refused as "already
	 * started", which looked like a failure and was retried every few seconds.
	 */
	private ScanCallback callback;

	private ScanCallback newCallback() {
		return new ScanCallback() {
			@Override
			public void onScanResult(int type, ScanResult result) {
				result(result);
			}

			@Override
			public void onScanFailed(int code) {
				if (code == SCAN_FAILED_ALREADY_STARTED) {
					// Still running: nothing to do.
					return;
				}
				scanner = null;
				retryAt = SystemClock.elapsedRealtime() + RETRY_MS;
				setStatus("scan failed " + code);
			}
		};
	}

	private void result(ScanResult result) {
		ScanRecord record = result.getScanRecord();
		if (record == null) {
			return;
		}
		byte[] address = parseAddress(result.getDevice().getAddress());
		String key = key(address);
		String shortAddress = String.format("%02X:%02X", address[4], address[5]);
		// Decrypted here, with the full address the nonce needs, before the address is masked.
		byte[] plain = miBeacon.decrypt(trim(record.getBytes()), address);
		MiBeacon.Beacon beacon = MiBeacon.beacon(plain);
		if (scale != null && beacon != null && S200.isS200(beacon.product)) {
			scale.frame(result.getDevice(), beacon);
		}
		String hex = maskedHex(plain, address);
		int addressType = (address[0] & 0xff) >> 6;
		log.advertisement(key, shortAddress, addressType, result.getRssi(), hex);
		if (clients.isEmpty()) {
			return;
		}
		try {
			JSONObject o = new JSONObject();
			o.put("k", key);
			o.put("a", shortAddress);
			o.put("c", addressType);
			o.put("r", result.getRssi());
			o.put("d", hex);
			send(o.toString());
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	private BleScan() {
	}

	public static void main(String[] args) throws Exception {
		Looper.prepareMainLooper();
		// Without an ActivityThread the scanner hands the Bluetooth service a null package name, which it refuses.
		Object thread = Class.forName("android.app.ActivityThread").getMethod("systemMain").invoke(null);
		final BleScan scan = new BleScan();
		scan.log.open();
		// connectGatt wants a Context; the system context is the one an app_process program has.
		Context context = (Context) thread.getClass().getMethod("getSystemContext").invoke(thread);
		scan.scale = new S200(context, new S200.Listener() {
			@Override
			public void weighIns(final List<S200.WeighIn> records) {
				scan.main.post(new Runnable() {
					@Override
					public void run() {
						// A weigh-in new to the log and from the last minutes is the one that woke the scale: the
						// session usually comes after it finished, too late for the live readings, so this is
						// where its final weight is announced.
						S200.WeighIn newest = null;
						List<S200.WeighIn> added = scan.log.weighIns(records);
						if (!added.isEmpty()) {
							// minible's tile: the announcement came from the broadcast, before this was stored.
							scan.pushWeighIns();
							scan.publishScale();
						}
						for (S200.WeighIn w : added) {
							// 0.00 kg: nobody stood on it long enough; nothing to say.
							if (w.weight > 0 && (newest == null || w.scaleTime > newest.scaleTime)) {
								newest = w;
							}
						}
						if (newest != null && System.currentTimeMillis() / 1000 - newest.time <= ANNOUNCE_S) {
							scan.announce(newest);
						}
					}
				});
			}

			@Override
			public void live(final int weight, final boolean stable) {
				scan.main.post(new Runnable() {
					@Override
					public void run() {
						scan.beep(false);
						scan.scaleReading(weight, stable, false);
					}
				});
			}

			@Override
			public void finished(final S200.WeighIn w) {
				scan.main.post(new Runnable() {
					@Override
					public void run() {
						scan.log.weighIns(java.util.Collections.singletonList(w));
						scan.announce(w);
					}
				});
			}

			@Override
			public void broadcast(final S200.WeighIn w) {
				scan.main.post(new Runnable() {
					@Override
					public void run() {
						// The earliest the final weight is known; the session that follows logs it from the
						// scale's memory, with its member, and does not announce it again.
						scan.announce(w);
					}
				});
			}

			@Override
			public void battery(final int state) {
				scan.main.post(new Runnable() {
					@Override
					public void run() {
						scan.log.scaleBattery(System.currentTimeMillis() / 1000, state);
						scan.publishScale();
					}
				});
			}

			@Override
			public void status(final String s) {
				scan.main.post(new Runnable() {
					@Override
					public void run() {
						scan.setStatus(s);
					}
				});
			}
		});
		scan.publishScale();
		scan.gateway.start();
		scan.listen();
		scan.check();
		Looper.loop();
	}

	private void listen() throws IOException {
		final LocalServerSocket server = new LocalServerSocket(SOCKET);
		Thread t = new Thread("accept") {
			@Override
			public void run() {
				while (true) {
					try {
						final LocalSocket s = server.accept();
						main.post(new Runnable() {
							@Override
							public void run() {
								add(s);
							}
						});
					} catch (IOException e) {
						throw new IllegalStateException(e);
					}
				}
			}
		};
		t.setDaemon(true);
		t.start();
	}

	private void add(LocalSocket s) {
		try {
			final OutputStream out = s.getOutputStream();
			clients.add(out);
			final BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(),
					StandardCharsets.UTF_8));
			Thread t = new Thread("client") {
				@Override
				public void run() {
					try {
						String line;
						while ((line = in.readLine()) != null) {
							final JSONObject q = new JSONObject(line);
							main.post(new Runnable() {
								@Override
								public void run() {
									answer(out, q);
								}
							});
						}
					} catch (IOException | JSONException e) {
						// The client is gone or confused; its writes fail and drop it.
					}
				}
			};
			t.setDaemon(true);
			t.start();
			if (!status.isEmpty()) {
				write(out, statusLine(status));
			}
		} catch (IOException e) {
			return;
		}
		check();
	}

	/**
	 * A beep on the Echo's speaker, so that the person on the scale hears it was read: quiet for each live reading,
	 * loud for the final weight. From here, as the helper runs whether minible is open or not.
	 */
	private void beep(boolean loud) {
		if (loud) {
			if (loudTone == null) {
				loudTone = new ToneGenerator(AudioManager.STREAM_MUSIC, 100);
			}
			loudTone.startTone(ToneGenerator.TONE_PROP_BEEP2, 400);
		} else {
			if (quietTone == null) {
				quietTone = new ToneGenerator(AudioManager.STREAM_MUSIC, 15);
			}
			quietTone.startTone(ToneGenerator.TONE_PROP_BEEP, 80);
		}
	}

	/** The final weight: loud beep, spoken, and to minible. Once per weigh-in, however it was learned. */
	private void announce(S200.WeighIn w) {
		if (w.scaleTime == announced) {
			return;
		}
		announced = w.scaleTime;
		beep(true);
		say(w.weight);
		scaleReading(w.weight, true, true);
	}

	/**
	 * Says the final weight after the loud beep, through minible's SpeakService (speech engines serve only apps).
	 * In the device's language: German says "86,95 Kilogramm".
	 */
	private void say(int weight) {
		boolean german = "de".equals(Locale.getDefault().getLanguage());
		final String text = String.format(german ? Locale.GERMANY : Locale.US, german ? "%.2f Kilogramm" : "%.2f kilograms",
				weight / 100.0);
		main.postDelayed(new Runnable() {
			@Override
			public void run() {
				// am waits for the activity manager: off the main thread, which receives the scan results.
				Thread t = new Thread("say") {
					@Override
					public void run() {
						try {
							Process p = new ProcessBuilder("am", "startservice", "-n", "org.minible/.SpeakService", "--es",
									"text", text).redirectErrorStream(true).start();
							p.getInputStream().close();
							p.waitFor();
						} catch (IOException e) {
							throw new IllegalStateException(e);
						} catch (InterruptedException e) {
							Thread.currentThread().interrupt();
						}
					}
				};
				t.setDaemon(true);
				t.start();
			}
		}, 600);
	}

	/** A scale reading to minible: {"scale": {"w": weight in 0.01 kg, "s": stable, "f": final}}. */
	/** The scale's 10 newest weigh-ins and its battery, retained on MQTT below the device topic as "scale". */
	private void publishScale() {
		try {
			gateway.publish("scale", log.scaleState(10).toString());
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	/** All weigh-ins to the clients, as the answer to "weighins" with since 0 is. */
	private void pushWeighIns() {
		try {
			send(new JSONObject().put("weighins", log.weighIns(0)).toString());
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	private void scaleReading(int weight, boolean stable, boolean last) {
		try {
			JSONObject r = new JSONObject().put("w", weight).put("s", stable).put("f", last);
			send(new JSONObject().put("scale", r).toString());
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	/** Answers on the main thread, which also writes the live lines, so that they never interleave. */
	private void answer(OutputStream out, JSONObject q) {
		if (!clients.contains(out)) {
			return;
		}
		try {
			JSONObject a;
			switch (q.optString("q")) {
			case "sessions":
				a = new JSONObject().put("sessions", log.sessions(q.optLong("since")));
				break;
			case "payloads":
				a = new JSONObject().put("payloads", log.payloads(q.getJSONArray("keys")));
				break;
			case "coverage":
				a = new JSONObject().put("coverage", log.coverage(q.optLong("since")));
				break;
			case "keys":
				List<String> keys = new ArrayList<>();
				JSONArray k = q.getJSONArray("keys");
				for (int i = 0; i < k.length(); i++) {
					keys.add(k.getString(i));
				}
				miBeacon.setKeys(keys);
				List<String> tokens = new ArrayList<>();
				JSONArray t = q.optJSONArray("tokens");
				for (int i = 0; t != null && i < t.length(); i++) {
					tokens.add(t.getString(i));
				}
				scale.setTokens(tokens);
				return;
			case "weighins":
				a = new JSONObject().put("weighins", log.weighIns(q.optLong("since")));
				break;
			case "scalebattery":
				a = new JSONObject().put("scalebattery", log.scaleBattery(q.optLong("since")));
				break;
			default:
				return;
			}
			write(out, a.toString());
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	/** Follows the radio (it can be switched at any time) and the clients, which want the full scan speed. */
	private void check() {
		main.removeCallbacks(checker);
		// Android sets sys.shutdown.requested when a shutdown or reboot begins, many seconds before the processes are
		// killed (app_process is no app and gets no ACTION_SHUTDOWN broadcast); write once, as it stays set.
		if (!shuttingDown && !shutdownRequested().isEmpty()) {
			shuttingDown = true;
			log.flushNow();
		}
		String stuck = scale.wedged();
		if (stuck != null) {
			setStatus(stuck);
		}
		if (FLUSH_REQUEST.exists()) {
			log.flushNow();
			if (!FLUSH_REQUEST.delete()) {
				throw new IllegalStateException("cannot remove " + FLUSH_REQUEST);
			}
		}
		int want = clients.isEmpty() ? ScanSettings.SCAN_MODE_BALANCED : ScanSettings.SCAN_MODE_LOW_LATENCY;
		boolean wasOff = off;
		off = !adapter.isEnabled();
		if (off) {
			scanner = null;
			setStatus("bluetooth off");
		} else if (wasOff) {
			scale.bluetoothStarted();
		}
		if (off) {
			// Waits for the radio.
		} else if (SystemClock.elapsedRealtime() < retryAt) {
			// After a failed start: retrying every few seconds kept the Bluetooth stack in the state that failed.
		} else if (scanner == null || mode != want || SystemClock.elapsedRealtime() - started > RESTART_MS) {
			if (scanner != null) {
				scanner.stopScan(callback);
			}
			scanner = adapter.getBluetoothLeScanner();
			mode = want;
			callback = newCallback();
			scanner.startScan(null, new ScanSettings.Builder().setScanMode(want).build(), callback);
			started = SystemClock.elapsedRealtime();
			setStatus(clients.isEmpty() ? "scanning (background)" : "scanning");
		}
		main.postDelayed(checker, CHECK_MS);
	}

	private void setStatus(String s) {
		if (s.equals(status)) {
			return;
		}
		status = s;
		log.status(s);
		send(statusLine(s));
	}

	private static String statusLine(String s) {
		try {
			return new JSONObject().put("s", s).toString();
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	private void send(String line) {
		boolean lost = false;
		for (int i = clients.size() - 1; i >= 0; i--) {
			if (!write(clients.get(i), line)) {
				clients.remove(i);
				lost = true;
			}
		}
		if (lost) {
			main.post(checker);
		}
	}

	private static boolean write(OutputStream out, String line) {
		try {
			out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
			return true;
		} catch (IOException e) {
			try {
				out.close();
			} catch (IOException ignored) {
				// Gone either way.
			}
			return false;
		}
	}

	private static String shutdownRequested() {
		try {
			return (String) Class.forName("android.os.SystemProperties").getMethod("get", String.class)
					.invoke(null, "sys.shutdown.requested");
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException(e);
		}
	}

	/** Five base32 characters (25 bits) of the address's SHA-256: enough to tell the devices around apart. */
	static String key(byte[] address) {
		try {
			byte[] h = MessageDigest.getInstance("SHA-256").digest(address);
			long bits = ((h[0] & 0xffL) << 24) | ((h[1] & 0xffL) << 16) | ((h[2] & 0xffL) << 8) | (h[3] & 0xffL);
			StringBuilder sb = new StringBuilder();
			for (int i = 0; i < 5; i++) {
				sb.append(BASE32.charAt((int) (bits >> (27 - 5 * i)) & 31));
			}
			return sb.toString();
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static byte[] parseAddress(String s) {
		String[] parts = s.split(":");
		byte[] b = new byte[6];
		for (int i = 0; i < 6; i++) {
			b[i] = (byte) Integer.parseInt(parts[i], 16);
		}
		return b;
	}

	/** The advertisement without the zeros the stack pads it with: up to the first AD structure of length 0. */
	private static byte[] trim(byte[] b) {
		int n = 0;
		while (n < b.length && b[n] != 0 && n + 1 + (b[n] & 0xff) <= b.length) {
			n += 1 + (b[n] & 0xff);
		}
		byte[] t = new byte[n];
		System.arraycopy(b, 0, t, 0, n);
		return t;
	}

	/** Hex of the advertisement with every copy of the address, in either byte order, as "xx". */
	private static String maskedHex(byte[] b, byte[] address) {
		boolean[] masked = new boolean[b.length];
		for (int i = 0; i + 6 <= b.length; i++) {
			boolean forward = true;
			boolean reverse = true;
			for (int j = 0; j < 6; j++) {
				forward &= b[i + j] == address[j];
				reverse &= b[i + j] == address[5 - j];
			}
			if (forward || reverse) {
				for (int j = 0; j < 6; j++) {
					masked[i + j] = true;
				}
			}
		}
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < b.length; i++) {
			sb.append(masked[i] ? "xx" : String.format("%02x", b[i]));
		}
		return sb.toString();
	}
}
