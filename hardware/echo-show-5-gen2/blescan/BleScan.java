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
 * restart) can be told from minutes without devices.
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
	private final Runnable checker = new Runnable() {
		@Override
		public void run() {
			check();
		}
	};
	private BluetoothLeScanner scanner;
	private int mode = -1;
	private long started;
	private String status = "";

	private final ScanCallback callback = new ScanCallback() {
		@Override
		public void onScanResult(int type, ScanResult result) {
			ScanRecord record = result.getScanRecord();
			if (record == null) {
				return;
			}
			byte[] address = parseAddress(result.getDevice().getAddress());
			String key = key(address);
			String shortAddress = String.format("%02X:%02X", address[4], address[5]);
			String hex = maskedHex(trim(record.getBytes()), address);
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

		@Override
		public void onScanFailed(int code) {
			scanner = null;
			setStatus("scan failed " + code);
		}
	};

	private BleScan() {
	}

	public static void main(String[] args) throws Exception {
		Looper.prepareMainLooper();
		// Without an ActivityThread the scanner hands the Bluetooth service a null package name, which it refuses.
		Class.forName("android.app.ActivityThread").getMethod("systemMain").invoke(null);
		BleScan scan = new BleScan();
		scan.log.open();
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
		int want = clients.isEmpty() ? ScanSettings.SCAN_MODE_BALANCED : ScanSettings.SCAN_MODE_LOW_LATENCY;
		if (!adapter.isEnabled()) {
			scanner = null;
			setStatus("bluetooth off");
		} else if (scanner == null || mode != want || SystemClock.elapsedRealtime() - started > RESTART_MS) {
			if (scanner != null) {
				scanner.stopScan(callback);
			}
			scanner = adapter.getBluetoothLeScanner();
			mode = want;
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
