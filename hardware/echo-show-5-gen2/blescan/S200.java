/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Reads the weigh-ins a Xiaomi scale S200 (MJTZC02YM) has stored, over a short connection: its broadcasts of a
 * finished weigh-in are encrypted and, by the reverse engineering this follows, "not reliably" sent, while the
 * scale keeps every weigh-in until it is deleted. The one exception to the Echo's listen-only rule.
 *
 * Follows github.com/faraga1/xiaomi-scale-s200-ble (scale_reader.py, verified on a real S200) step by step: MTU
 * probe, then the Xiaomi login (miauth with the device's TOKEN: HKDF-SHA256 "mible-login-info", HMAC both ways),
 * then MIoT over AES-CCM: hello, action 6.1 (stored count), event 6.1 (the records), and once they are on flash
 * action 6.2, which acknowledges them and makes the scale delete them, as the Xiaomi app does: the scale keeps
 * asking for a connection while it holds unacknowledged weigh-ins. Deliberately not: action 7.1 (it overwrites
 * the user list) and setting the clock (see session()).
 *
 * When: by events, never on a timer. After a weigh-in the scale asks for a connection: its frames carry the
 * "solicited" bit (frame control 0x0200) for minutes. It does so for some seconds before each status burst too
 * (every few hours, object 0x6623), and then it takes no connection: sessions started then failed every time and
 * one left the scale stuck (2026-12-15). So a session starts once the scale has asked for SOLICITED_MS without a
 * status frame, one per period of asking. A weigh-in broadcast (object 0x4E16, with the final weight) is announced
 * at once and starts a session as well; the scale sent one only once in two weeks (2026-12-04, right after its
 * clock was set), so it cannot be the only trigger. Not the frame counter: it goes up for status bursts too. A
 * session reads everything the scale stored, so a weigh-in nothing was heard of comes with the next. Live readings
 * (5.3) go only to a client already logged in when the weighing ends, and nothing in the broadcasts comes before.
 *
 * Wedging: failed or timed-out connections once left an S200 stuck "connected" for days, sending nothing until
 * its batteries were taken out. So: one attempt per weigh-in, a timeout on every step, the connection always
 * closed after waiting for the disconnect. And a check that only our own connections can trigger:
 * if a connection of ours failed and nothing at all is heard from the scale for SILENT_AFTER_FAILURE_MS afterwards,
 * it is probably stuck (a scale carried away or simply unused goes quiet too, so silence alone means nothing).
 *
 * Tokens come from minible's settings and are kept in TOKENS, root's alone; never in the source or the repository.
 */
final class S200 {
	static final File TOKENS = new File("/data/minible/tokens");
	/** MiBeacon product IDs of the S200, after ESPHome's xiaomi_body_scale. */
	static final int[] PRODUCTS = {0x45C9, 0x4C04, 0x4DCB};
	private static final String TAG = "blescan";
	/** MiBeacon objects: a finished weigh-in, and the scale's status. */
	static final int WEIGH_IN = 0x4E16;
	private static final int STATUS = 0x6623;
	/** Frame control bit: the device asks for a connection. */
	private static final int SOLICITED = 0x0200;
	/** How long the scale must ask without a status frame before a session starts. */
	private static final long SOLICITED_MS = 20_000;
	/** Missing request frames this long end a period of asking (they come about once a second). */
	private static final long SOLICITED_GAP_MS = 10_000;
	/** Bluetooth's own start: a connection attempt into it once crashed Android's Bluetooth process. */
	private static final long AFTER_ENABLE_MS = 60_000;
	private volatile long enabledAt;
	private static final long CONNECT_MS = 20_000;
	private static final long STEP_MS = 4_000;
	private static final long RESULT_MS = 6_000;
	private static final long RECORDS_MS = 8_000;
	/** The battery states (property 7.6) by value, and one for anything else. */
	static final String[] BATTERY = {"ok", "low", "very low", "unknown"};

	private static final UUID SERVICE = uuid(0xFE95);
	private static final UUID LOGIN = uuid(0x0010);
	private static final UUID AUTH = uuid(0x0019);
	private static final UUID CMD = uuid(0x001A);
	private static final UUID PROP = uuid(0x001B);
	private static final UUID CCCD = uuid(0x2902);

	private static final byte[] CMD_LOGIN = {0x24, 0, 0, 0};
	private static final byte[] LOGIN_OK = {0x21, 0, 0, 0};
	private static final byte[] RCV_RDY = {0, 0, 1, 1};
	private static final byte[] RCV_OK = {0, 0, 1, 0};
	private static final byte[] RCV_ACK = {0, 0, 3, 0};
	private static final int TAG_LOGIN_INFO = 0x0A;
	private static final int TAG_RAND_KEY = 0x0B;
	private static final int TAG_REMOTE_INFO = 0x0C;
	private static final int TAG_REMOTE_KEY = 0x0D;
	private static final int OP_SET = 0x00;
	private static final int OP_SET_RESULT = 0x01;
	private static final int OP_GET = 0x02;
	private static final int OP_GET_RESULT = 0x03;
	private static final int OP_ACTION = 0x05;
	private static final int OP_RESULT = 0x06;
	private static final int OP_EVENT = 0x07;
	private static final int OP_HELLO = 0xF0;

	/**
	 * A stored weigh-in: record number, member, user type, weight in 0.01 kg, flag, and its time: the scale's own
	 * (scaleTime) and, as Unix time, either that or, while the scale's clock is not set, derived from it (time).
	 */
	static final class WeighIn {
		final long no;
		final long member;
		final int userType;
		final int weight;
		final int flag;
		final long scaleTime;
		long time;

		WeighIn(long no, long member, int userType, int weight, int flag, long scaleTime) {
			this.no = no;
			this.member = member;
			this.userType = userType;
			this.weight = weight;
			this.flag = flag;
			this.scaleTime = scaleTime;
			this.time = scaleTime;
		}

		/**
		 * From the 9 bytes of a weigh-in broadcast: profile (u8), weight (u32le, 0.01 kg), scale time (u32le). Just
		 * weighed, so with an unset scale clock its time is now.
		 */
		static WeighIn broadcast(byte[] v) {
			int weight = (v[1] & 0xff) | (v[2] & 0xff) << 8 | (v[3] & 0xff) << 16 | (v[4] & 0xff) << 24;
			long t = (v[5] & 0xffL) | (v[6] & 0xffL) << 8 | (v[7] & 0xffL) << 16 | (v[8] & 0xffL) << 24;
			WeighIn w = new WeighIn(-1, 0, v[0] & 0xff, weight, -1, t);
			if (t < PLAUSIBLE_S) {
				w.time = System.currentTimeMillis() / 1000;
			}
			return w;
		}
	}

	/** 2020-01-01: a scale time before that is not a date but seconds since its clock started at 0. */
	static final long PLAUSIBLE_S = 1577836800L;

	/**
	 * Real times for weigh-ins of a scale whose clock was never set (it counts from 0 when its batteries go in;
	 * only the Xiaomi app's action 7.1 sets it, which also overwrites the scale's user profile, so this does not).
	 * A session starts right after the weigh-in that woke the scale, so the newest record is about now: that gives
	 * the clock's offset, right to within the wait before connecting (seconds to a minute). A set clock is kept.
	 */
	static void realTimes(List<WeighIn> records, long now) {
		long newest = -1;
		for (WeighIn w : records) {
			if (w.scaleTime < PLAUSIBLE_S) {
				newest = Math.max(newest, w.scaleTime);
			}
		}
		if (newest < 0) {
			return;
		}
		long offset = now - newest;
		for (WeighIn w : records) {
			if (w.scaleTime < PLAUSIBLE_S) {
				w.time = w.scaleTime + offset;
			}
		}
	}

	/** All on the protocol thread. */
	interface Listener {
		/** Stores weigh-ins read from the scale; returns once they are safely on flash (then they may be deleted). */
		boolean weighIns(List<WeighIn> records);

		/** A live reading while someone stands on the scale: weight in 0.01 kg, and whether it is stable. */
		void live(int weight, boolean stable);

		/** The finished weigh-in, with its real time. */
		void finished(WeighIn w);

		/** A weigh-in broadcast, new: weight and scale time only, announced at once and not logged. */
		void broadcast(WeighIn w);

		/** The battery state the scale reported (property 7.6), raw. */
		void battery(int state);

		/** Scanning off for a session and on again after it; returns when done. */
		void scanning(boolean on);

		/** When Bluetooth was last restarted for the scale (0: never), and to restart it now (see Recovery). */
		long lastBluetoothRestart();

		void restartBluetooth(String why);

		void status(String status);
	}

	private final Context context;
	private final Listener listener;
	private final List<byte[]> tokens = new ArrayList<>();
	/** Per scale (by address, in memory only): the last weigh-in broadcast, so that its repeats count once. */
	private final java.util.Map<String, String> announced = new java.util.HashMap<>();
	/** The current period of asking for a connection: since when, last frame, a status seen, a session started. */
	/**
	 * The frame counter when the last session started: asking with the same counter asks for weigh-ins already
	 * read (the scale keeps asking while they are not deleted on it, which this helper does not do), so it starts
	 * no session; a weigh-in moves the counter on. Seen: a session every 30 s without it (2026-12-15).
	 */
	private int sessionCounter = -1;
	private long askingSince;
	private long askingLast;
	private boolean askingStatus;
	private boolean askingServed;
	/** A weigh-in to read whose session could not start yet (Bluetooth starting, another session running). */
	private BluetoothDevice pending;
	private final Recovery recovery = new Recovery();
	private static final String NO_ANSWER = "no connection: no answer from the stack";

	/** A read was asked for by hand (READ_REQUEST): the next frame of the scale starts a session. */
	private boolean readAsked;
	private volatile boolean busy;
	/** For the wedge check: when the scale was last heard, and how our last connection ended. */
	private volatile long lastHeard;
	private volatile long lastAttemptEnd;
	private volatile boolean lastAttemptFailed;
	/** A healthy S200 sends at least its status frame about every 50 minutes. */
	private static final long SILENT_AFTER_FAILURE_MS = 70 * 60_000;

	S200(Context context, Listener listener) {
		this.context = context;
		this.listener = listener;
		// The helper also starts right after a Bluetooth restart (see Recovery): no connection into that start.
		enabledAt = System.currentTimeMillis();
		load();
	}

	private static UUID uuid(int short16) {
		return UUID.fromString(String.format("%08x-0000-1000-8000-00805f9b34fb", short16));
	}

	static boolean isS200(int product) {
		for (int p : PRODUCTS) {
			if (p == product) {
				return true;
			}
		}
		return false;
	}

	private void load() {
		tokens.clear();
		if (!TOKENS.exists()) {
			return;
		}
		try (FileInputStream in = new FileInputStream(TOKENS)) {
			byte[] b = new byte[(int) TOKENS.length()];
			int n = in.read(b);
			for (String line : new String(b, 0, Math.max(0, n), StandardCharsets.US_ASCII).split("\n")) {
				byte[] t = MiBeacon.hex(line.trim());
				if (t != null && t.length == 12) {
					tokens.add(t);
				}
			}
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	/** Replaces the tokens (from minible); written to TOKENS only when they changed. */
	void setTokens(List<String> hexTokens) {
		List<byte[]> next = new ArrayList<>();
		StringBuilder file = new StringBuilder();
		for (String h : hexTokens) {
			byte[] t = MiBeacon.hex(h.trim().toLowerCase());
			if (t == null || t.length != 12) {
				throw new IllegalArgumentException("a token is 24 hex digits");
			}
			next.add(t);
			file.append(h.trim().toLowerCase()).append('\n');
		}
		boolean same = next.size() == tokens.size();
		for (int i = 0; same && i < next.size(); i++) {
			same = Arrays.equals(next.get(i), tokens.get(i));
		}
		if (same) {
			return;
		}
		try (FileOutputStream out = new FileOutputStream(TOKENS)) {
			out.write(file.toString().getBytes(StandardCharsets.US_ASCII));
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
		if (!TOKENS.setReadable(false, false) || !TOKENS.setReadable(true, true) || !TOKENS.setWritable(true, true)) {
			throw new IllegalStateException("cannot restrict " + TOKENS);
		}
		synchronized (this) {
			tokens.clear();
			tokens.addAll(next);
		}
	}

	/** Bluetooth (re)started: no session for AFTER_ENABLE_MS. */
	void bluetoothStarted() {
		enabledAt = System.currentTimeMillis();
	}

	/** A frame of an S200: a weigh-in broadcast is announced; it, or the scale asking for a connection, starts a session. */
	void frame(BluetoothDevice device, MiBeacon.Beacon b) {
		long now = System.currentTimeMillis();
		lastHeard = now;
		byte[] w = b.object(WEIGH_IN);
		String address = device.getAddress();
		synchronized (this) {
			if (w != null && w.length == 9) {
				WeighIn in = WeighIn.broadcast(w);
				String key = in.scaleTime + "," + in.weight;
				if (!key.equals(announced.put(address, key)) && in.weight >= 100 && in.weight <= 30000) {
					listener.broadcast(in);
					pending = device;
					// The asking that follows is for this weigh-in: no second session for it.
					askingServed = true;
				}
			}
			if ((b.control & SOLICITED) != 0) {
				if (now - askingLast > SOLICITED_GAP_MS) {
					askingSince = now;
					askingStatus = false;
					askingServed = false;
				}
				askingLast = now;
			} else if (b.object(STATUS) != null) {
				// A status burst: the asking before it was for that, and the scale takes no connection now.
				askingStatus = true;
			} else if (w == null) {
				// An idle frame ends the period: weighing again right after is a new period, with its own session
				// (two weigh-ins 30 s apart were taken for one, 2026-12-15).
				askingLast = 0;
			}
			if (readAsked) {
				readAsked = false;
				pending = device;
			}
			if (!askingServed && !askingStatus && askingLast == now && now - askingSince >= SOLICITED_MS
					&& b.counter != sessionCounter) {
				askingServed = true;
				sessionCounter = b.counter;
				pending = device;
			}
		}
		start();
	}

	/** A read by hand: the next frame heard of the scale starts a session (see BleScan's READ_REQUEST). */
	synchronized void askRead() {
		readAsked = true;
	}

	/** null, or a warning when the scale has been silent since a failed connection of ours (see the class). */
	String wedged() {
		long now = System.currentTimeMillis();
		if (!lastAttemptFailed || busy || lastHeard > lastAttemptEnd || now - lastAttemptEnd < SILENT_AFTER_FAILURE_MS) {
			return null;
		}
		// The time, not a running count: the status is logged each time it changes.
		return "scale silent since a failed connection at "
				+ new java.text.SimpleDateFormat("HH:mm", java.util.Locale.ROOT).format(new java.util.Date(lastAttemptEnd))
				+ ": possibly stuck, take its batteries out for 10 s";
	}

	/**
	 * The pending session, once possible: not while one runs, without a token, in Bluetooth's first
	 * AFTER_ENABLE_MS or while the scale seems stuck. Tried once; a failure waits for the next weigh-in.
	 */
	private void start() {
		final BluetoothDevice device;
		final List<byte[]> mine;
		synchronized (this) {
			if (pending == null || busy || tokens.isEmpty() || System.currentTimeMillis() - enabledAt < AFTER_ENABLE_MS
					|| wedged() != null) {
				return;
			}
			device = pending;
			pending = null;
			busy = true;
			mine = new ArrayList<>(tokens);
		}
		Thread t = new Thread("s200") {
			@Override
			public void run() {
				boolean ok = false;
				try {
					String result = session(device, mine);
					listener.status("scale: " + result);
					ok = result.startsWith("read");
					if (recovery.afterSession(result.startsWith(NO_ANSWER), System.currentTimeMillis(),
							listener.lastBluetoothRestart())) {
						listener.restartBluetooth(Recovery.FAILURES + " connections to the scale without an answer");
					}
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				} finally {
					lastAttemptEnd = System.currentTimeMillis();
					lastAttemptFailed = !ok;
					busy = false;
				}
			}
		};
		t.setDaemon(true);
		t.start();
	}

	/** One connection: login with each token in turn until one fits, read the stored weigh-ins. Always closed. */
	private String session(BluetoothDevice device, List<byte[]> mine) throws InterruptedException {
		Link link = new Link(listener);
		listener.scanning(false);
		try {
			return connected(device, link, mine);
		} finally {
			listener.scanning(true);
		}
	}

	private String connected(BluetoothDevice device, Link link, List<byte[]> mine) throws InterruptedException {
		BluetoothGatt gatt = device.connectGatt(context, false, link, BluetoothDevice.TRANSPORT_LE);
		if (gatt == null) {
			return "no connection: connectGatt refused";
		}
		link.gatt = gatt;
		try {
			link.awaitConnected();
			link.setup();
			String last = "no token fits";
			for (byte[] token : mine) {
				try {
					link.login(token);
				} catch (ProtocolException e) {
					last = e.getMessage();
					// A wrong token fails the scale's HMAC check; the session cannot go on after that.
					break;
				}
				List<WeighIn> records = link.readStored();
				realTimes(records, System.currentTimeMillis() / 1000);
				// Acknowledged, as the Xiaomi app does, only once kept for good: the scale then deletes them and stops
				// asking for a connection to hand them over (it asked every 30 s while they stayed, 2026-12-15).
				String acknowledged = "";
				if (!records.isEmpty()) {
					if (!listener.weighIns(records)) {
						throw new ProtocolException("weigh-ins not stored, not acknowledged");
					}
					acknowledged = ", acknowledged " + link.acknowledge(records);
				}
				// The scale's clock is not set: after each set it saved its newest weigh-in again under the new time
				// and asked for a connection to hand it over, a session every 30 s with "new" weigh-ins announced
				// (2026-12-15). Its clock was set once and keeps time; realTimes covers a scale whose clock was never set.
				String battery;
				try {
					Integer b = link.battery();
					battery = b == null ? "not given" : BATTERY[Math.min(b, BATTERY.length - 1)];
					if (b != null) {
						listener.battery(b);
					}
				} catch (ProtocolException e) {
					// Only informative: its failure must not cost the session.
					battery = "unreadable (" + e.getMessage() + ")";
				}
				return "read " + records.size() + " stored weigh-ins" + acknowledged + ", "+ "battery " + battery;
			}
			return last;
		} catch (ProtocolException e) {
			Log.w(TAG, "S200: " + e.getMessage());
			return e.getMessage();
		} finally {
			gatt.disconnect();
			// Closing before the stack reports the disconnect left the link up: seen reconnected a second later
			// and held for minutes with nobody using it, which keeps the scale awake.
			link.awaitDisconnected();
			gatt.close();
		}
	}

	static final class ProtocolException extends Exception {
		private static final long serialVersionUID = 1L;

		ProtocolException(String message) {
			super(message);
		}
	}

	/** The connection: GATT callbacks (binder threads) feed queues; the protocol thread waits on them. */
	private static final class Link extends BluetoothGattCallback {
		BluetoothGatt gatt;
		private final BlockingQueue<Integer> state = new LinkedBlockingQueue<>();
		private final BlockingQueue<Integer> done = new LinkedBlockingQueue<>();
		private final Map<UUID, BlockingQueue<byte[]>> notes = new HashMap<>();
		private final Map<UUID, BluetoothGattCharacteristic> chars = new HashMap<>();
		private int maxValue = 20;
		private byte[] devKey;
		private byte[] appKey;
		private byte[] devIv;
		private byte[] appIv;
		private volatile int lastStatus = -1;
		private volatile int lastState = -1;
		private int outCounter;
		private int tid;
		private final Listener listener;

		Link(Listener listener) {
			this.listener = listener;
			for (UUID u : new UUID[] {LOGIN, AUTH, CMD, PROP}) {
				notes.put(u, new LinkedBlockingQueue<byte[]>());
			}
		}

		@Override
		public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
			// Why a connection failed is in these two (connections failed for days with nothing else to go on).
			lastStatus = status;
			lastState = newState;
			state.add(newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS ? 1 : 0);
		}

		@Override
		public void onServicesDiscovered(BluetoothGatt g, int status) {
			done.add(status);
		}

		@Override
		public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
			done.add(status);
		}

		@Override
		public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
			done.add(status);
		}

		@Override
		public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
			done.add(status);
		}

		@Override
		public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
			BlockingQueue<byte[]> q = notes.get(c.getUuid());
			if (q != null) {
				q.add(c.getValue().clone());
			}
		}

		void awaitConnected() throws ProtocolException, InterruptedException {
			Integer s = state.poll(CONNECT_MS, TimeUnit.MILLISECONDS);
			if (s == null) {
				throw new ProtocolException(NO_ANSWER + " in " + CONNECT_MS / 1000 + " s");
			}
			if (s != 1) {
				throw new ProtocolException("no connection: status " + lastStatus + ", state " + lastState);
			}
		}

		/** Waits up to STEP_MS for the stack to report the link down. */
		void awaitDisconnected() throws InterruptedException {
			long end = System.currentTimeMillis() + STEP_MS;
			while (!dropped() && System.currentTimeMillis() < end) {
				Integer s = state.poll(end - System.currentTimeMillis(), TimeUnit.MILLISECONDS);
				if (s != null && s == 0) {
					return;
				}
			}
		}

		private void await(String what) throws ProtocolException, InterruptedException {
			Integer s = done.poll(STEP_MS, TimeUnit.MILLISECONDS);
			if (s == null) {
				throw new ProtocolException(what + ": no answer");
			}
			if (s != BluetoothGatt.GATT_SUCCESS) {
				throw new ProtocolException(what + ": status " + s);
			}
		}

		/** Services, a larger MTU, then notifications in the Xiaomi app's order around the MTU probe. */
		void setup() throws ProtocolException, InterruptedException {
			if (!gatt.discoverServices()) {
				throw new ProtocolException("discovery refused");
			}
			await("discovery");
			BluetoothGattService s = gatt.getService(SERVICE);
			if (s == null) {
				throw new ProtocolException("no service 0xFE95");
			}
			for (UUID u : new UUID[] {LOGIN, AUTH, CMD, PROP}) {
				BluetoothGattCharacteristic c = s.getCharacteristic(u);
				if (c == null) {
					throw new ProtocolException("no characteristic " + u);
				}
				chars.put(u, c);
			}
			// Android keeps 23 bytes unless asked (BlueZ, which the reference ran on, negotiates by itself); the
			// probe below then tells how much the scale takes.
			if (gatt.requestMtu(247)) {
				await("MTU");
			}
			notify(AUTH);
			notify(CMD);
			notify(PROP);
			write(LOGIN, new byte[] {(byte) 0xA4});
			byte[] small = get(AUTH);
			if (!startsWith(small, new byte[] {0, 0, 4, 0})) {
				throw new ProtocolException("unexpected MTU probe " + MiBeaconHex.of(small));
			}
			write(AUTH, concat(new byte[] {0, 0, 5, 0}, Arrays.copyOfRange(small, 4, small.length)));
			byte[] big = get(AUTH);
			if (!startsWith(big, new byte[] {0, 0, 4, 1})) {
				throw new ProtocolException("unexpected MTU probe " + MiBeaconHex.of(big));
			}
			write(AUTH, concat(new byte[] {0, 0, 5, 1}, Arrays.copyOfRange(big, 4, big.length)));
			maxValue = big.length;
			// Enabling all four up front and logging in right after the probe left about half of the logins
			// unanswered in the reference; the Xiaomi app waits and enables LOGIN last.
			Thread.sleep(200);
			notify(LOGIN);
			Thread.sleep(50);
		}

		private void notify(UUID u) throws ProtocolException, InterruptedException {
			BluetoothGattCharacteristic c = chars.get(u);
			if (!gatt.setCharacteristicNotification(c, true)) {
				throw new ProtocolException("notification refused");
			}
			BluetoothGattDescriptor d = c.getDescriptor(CCCD);
			if (d == null) {
				throw new ProtocolException("no CCCD on " + u);
			}
			d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
			if (!gatt.writeDescriptor(d)) {
				throw new ProtocolException("CCCD write refused");
			}
			await("CCCD");
		}

		private void write(UUID u, byte[] value) throws ProtocolException, InterruptedException {
			BluetoothGattCharacteristic c = chars.get(u);
			c.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
			c.setValue(value);
			if (!gatt.writeCharacteristic(c)) {
				throw new ProtocolException("write refused");
			}
			await("write");
		}

		private byte[] get(UUID u) throws ProtocolException, InterruptedException {
			return get(u, STEP_MS);
		}

		private byte[] get(UUID u, long ms) throws ProtocolException, InterruptedException {
			byte[] v = notes.get(u).poll(ms, TimeUnit.MILLISECONDS);
			if (v == null) {
				throw new ProtocolException("no reply on " + u.toString().substring(4, 8));
			}
			return v;
		}

		private void expect(UUID u, byte[] want) throws ProtocolException, InterruptedException {
			byte[] got = get(u);
			if (!Arrays.equals(got, want)) {
				throw new ProtocolException("expected " + MiBeaconHex.of(want) + ", got " + MiBeaconHex.of(got));
			}
		}

		/** A value as parcels: announce (tag, count), ready, parcels with their number, received. */
		private void send(UUID u, int tag, byte[] data) throws ProtocolException, InterruptedException {
			int chunk = maxValue - 2;
			int parcels = (data.length + chunk - 1) / chunk;
			write(u, new byte[] {0, 0, 0, (byte) tag, (byte) parcels, (byte) (parcels >> 8)});
			expect(u, RCV_RDY);
			for (int no = 1; no <= parcels; no++) {
				byte[] part = Arrays.copyOfRange(data, (no - 1) * chunk, Math.min(data.length, no * chunk));
				write(u, concat(new byte[] {(byte) no, (byte) (no >> 8)}, part));
			}
			expect(u, RCV_OK);
		}

		/** A value from the scale, direct (00 00 02 tag data) or as parcels. Returns tag and data. */
		private Object[] receive(UUID u, byte[] first) throws ProtocolException, InterruptedException {
			byte[] m = first != null ? first : get(u);
			if (m.length >= 4 && m[0] == 0 && m[1] == 0 && m[2] == 2) {
				write(u, RCV_ACK);
				return new Object[] {m[3] & 0xff, Arrays.copyOfRange(m, 4, m.length)};
			}
			if (m.length == 6 && m[0] == 0 && m[1] == 0 && m[2] == 0) {
				int count = (m[4] & 0xff) | (m[5] & 0xff) << 8;
				write(u, RCV_RDY);
				byte[][] parcels = new byte[count][];
				int have = 0;
				while (have < count) {
					byte[] p = get(u);
					int no = (p[0] & 0xff) | (p[1] & 0xff) << 8;
					if (no < 1 || no > count) {
						throw new ProtocolException("parcel " + no + " of " + count);
					}
					if (parcels[no - 1] == null) {
						have++;
					}
					parcels[no - 1] = Arrays.copyOfRange(p, 2, p.length);
				}
				write(u, RCV_OK);
				ByteArrayOutputStream out = new ByteArrayOutputStream();
				for (byte[] p : parcels) {
					out.write(p, 0, p.length);
				}
				return new Object[] {m[3] & 0xff, out.toByteArray()};
			}
			throw new ProtocolException("unexpected value " + MiBeaconHex.of(m));
		}

		void login(byte[] token) throws ProtocolException, InterruptedException {
			byte[] rand = new byte[16];
			new SecureRandom().nextBytes(rand);
			write(LOGIN, CMD_LOGIN);
			send(AUTH, TAG_RAND_KEY, rand);
			Object[] k = receive(AUTH, null);
			byte[] remoteKey = (byte[]) k[1];
			if ((int) k[0] != TAG_REMOTE_KEY || remoteKey.length != 16) {
				throw new ProtocolException("expected remote key, got tag " + k[0]);
			}
			Object[] i = receive(AUTH, null);
			byte[] remoteInfo = (byte[]) i[1];
			if ((int) i[0] != TAG_REMOTE_INFO || remoteInfo.length != 32) {
				throw new ProtocolException("expected remote info, got tag " + i[0]);
			}
			byte[] keys = Crypto.hkdf(token, concat(rand, remoteKey), "mible-login-info", 64);
			devKey = Arrays.copyOfRange(keys, 0, 16);
			appKey = Arrays.copyOfRange(keys, 16, 32);
			devIv = Arrays.copyOfRange(keys, 32, 36);
			appIv = Arrays.copyOfRange(keys, 36, 40);
			if (!MessageDigest.isEqual(Crypto.hmac(devKey, concat(remoteKey, rand)), remoteInfo)) {
				throw new ProtocolException("token does not fit this scale");
			}
			send(AUTH, TAG_LOGIN_INFO, Crypto.hmac(appKey, concat(rand, remoteKey)));
			byte[] confirm = get(LOGIN);
			if (!Arrays.equals(confirm, LOGIN_OK)) {
				throw new ProtocolException("login rejected " + MiBeaconHex.of(confirm));
			}
		}

		/**
		 * Action 6.2 with the record numbers, 20 at a time as the reference does: the scale deletes them. Returns how
		 * many were acknowledged.
		 */
		int acknowledge(List<WeighIn> records) throws ProtocolException, InterruptedException {
			List<Long> numbers = new ArrayList<>();
			for (WeighIn w : records) {
				if (w.no >= 0) {
					numbers.add(w.no);
				}
			}
			for (int i = 0; i < numbers.size(); i += 20) {
				StringBuilder list = new StringBuilder();
				for (long n : numbers.subList(i, Math.min(numbers.size(), i + 20))) {
					list.append(list.length() > 0 ? "," : "").append(n);
				}
				byte[] text = list.toString().getBytes(StandardCharsets.US_ASCII);
				int typeLen = 0xA000 | text.length;
				byte[] body = concat(new byte[] {6, 2, 1, 2, 0, (byte) typeLen, (byte) (typeLen >> 8)}, text);
				Miot.Message r = request(OP_ACTION, body, RESULT_MS);
				if (r.op != OP_RESULT || r.status != 0) {
					throw new ProtocolException("acknowledge refused, status " + r.status);
				}
			}
			return numbers.size();
		}

		/** Battery state, property 7.6 (read only): 0 enough, 1 low, 2 very low; null if the scale did not say. */
		Integer battery() throws ProtocolException, InterruptedException {
			Miot.Message r = request(OP_GET, new byte[] {1, 7, 6, 0}, RESULT_MS);
			Object v = r.params.get(6);
			return v instanceof Long ? (int) (long) (Long) v : null;
		}

		/** hello, action 6.1 (how many stored), then event 6.1 with the records. */
		List<WeighIn> readStored() throws ProtocolException, InterruptedException {
			request(OP_HELLO, new byte[0], RESULT_MS);
			Miot.Message r = request(OP_ACTION, new byte[] {6, 1, 0}, RESULT_MS);
			if (r.status != 0) {
				throw new ProtocolException("action 6.1 failed " + r.status);
			}
			Object count = r.params.get(3);
			int n = count instanceof Long ? (int) (long) (Long) count : 0;
			List<WeighIn> out = new ArrayList<>();
			long deadline = System.currentTimeMillis() + RECORDS_MS;
			while (out.size() < n && System.currentTimeMillis() < deadline) {
				Miot.Message m = next(deadline - System.currentTimeMillis());
				reading(m);
				if (m != null && m.op == OP_EVENT && m.siid == 6 && m.iid == 1 && m.params.get(1) instanceof String) {
					out.addAll(Miot.records((String) m.params.get(1)));
				}
			}
			return out;
		}

		/**
		 * Hands a live (5.3) or finished (5.4) reading to the listener; true if it was one. Called for every
		 * message, also while waiting for results: someone weighing during the login and the read must not be lost.
		 */
		private boolean reading(Miot.Message m) {
			if (m != null && m.op == OP_EVENT) {
				// Which events the scale sends while connected is still being learned. Only the live event's values:
				// the others carry the Mi account ID.
				Log.i(TAG, "S200 event " + m.siid + "." + m.iid + " "
						+ (m.siid == 5 && m.iid == 3 ? m.params : m.params.keySet()));
			}
			if (m == null || m.op != OP_EVENT || m.siid != 5) {
				return false;
			}
			if (m.iid == 3 && m.params.get(3) instanceof Long) {
				Object stable = m.params.get(2);
				listener.live((int) (long) (Long) m.params.get(3), stable instanceof Long && (Long) stable != 0);
			} else if (m.iid == 4 && m.params.get(4) instanceof String) {
				WeighIn w = Miot.finished((String) m.params.get(4));
				if (w != null) {
					// Just weighed: its time is now, whatever the scale's clock says.
					if (w.scaleTime < PLAUSIBLE_S) {
						w.time = System.currentTimeMillis() / 1000;
					}
					listener.finished(w);
				}
			}
			return true;
		}

		private boolean dropped() {
			Integer s = state.peek();
			return s != null && s == 0;
		}

		/** Sends an encrypted request and waits for its result; readings that come meanwhile go to the listener. */
		private Miot.Message request(int op, byte[] body, long ms) throws ProtocolException, InterruptedException {
			tid++;
			byte[] plain = Miot.encode(tid, op, body);
			byte[] ct = Crypto.ccmEncrypt(appKey, nonce(appIv, outCounter), plain);
			byte[] payload = concat(new byte[] {(byte) outCounter, (byte) (outCounter >> 8)}, ct);
			outCounter++;
			send(CMD, 0, payload);
			long deadline = System.currentTimeMillis() + ms;
			while (System.currentTimeMillis() < deadline) {
				Miot.Message m = next(deadline - System.currentTimeMillis());
				reading(m);
				if (m != null && m.tid == tid && (m.op == OP_RESULT || m.op == OP_SET_RESULT || m.op == OP_GET_RESULT
						|| m.op == OP_HELLO)) {
					return m;
				}
			}
			throw new ProtocolException("no result for " + op);
		}

		/** The next decrypted message from the scale, or null if what came could not be read. */
		private Miot.Message next(long ms) throws ProtocolException, InterruptedException {
			Object[] v = receive(PROP, get(PROP, Math.max(1, ms)));
			byte[] data = (byte[]) v[1];
			if (data.length < 6) {
				return null;
			}
			int counter = (data[0] & 0xff) | (data[1] & 0xff) << 8;
			byte[] plain = Crypto.ccmDecrypt(devKey, nonce(devIv, counter), Arrays.copyOfRange(data, 2, data.length));
			return plain == null ? null : Miot.decode(plain);
		}

		private static byte[] nonce(byte[] iv, int counter) {
			return concat(iv, new byte[] {0, 0, 0, 0, (byte) counter, (byte) (counter >> 8), (byte) (counter >> 16),
				(byte) (counter >> 24)});
		}
	}

	static byte[] concat(byte[] a, byte[] b) {
		byte[] c = Arrays.copyOf(a, a.length + b.length);
		System.arraycopy(b, 0, c, a.length, b.length);
		return c;
	}

	static boolean startsWith(byte[] v, byte[] head) {
		return v.length >= head.length && Arrays.equals(Arrays.copyOf(v, head.length), head);
	}

	/** For messages: hex of some bytes. */
	static final class MiBeaconHex {
		private MiBeaconHex() {
		}

		static String of(byte[] b) {
			StringBuilder sb = new StringBuilder();
			for (byte x : b) {
				sb.append(String.format("%02x", x));
			}
			return sb.toString();
		}
	}

	/** HKDF and HMAC (SHA-256) and the session's AES-CCM without associated data. */
	static final class Crypto {
		private Crypto() {
		}

		static byte[] hmac(byte[] key, byte[] data) {
			try {
				Mac mac = Mac.getInstance("HmacSHA256");
				mac.init(new SecretKeySpec(key, "HmacSHA256"));
				return mac.doFinal(data);
			} catch (GeneralSecurityException e) {
				throw new IllegalStateException(e);
			}
		}

		/** RFC 5869. */
		static byte[] hkdf(byte[] ikm, byte[] salt, String info, int length) {
			byte[] prk = hmac(salt, ikm);
			ByteArrayOutputStream okm = new ByteArrayOutputStream();
			byte[] t = new byte[0];
			for (int i = 1; okm.size() < length; i++) {
				t = hmac(prk, concat(concat(t, info.getBytes(StandardCharsets.US_ASCII)), new byte[] {(byte) i}));
				okm.write(t, 0, t.length);
			}
			return Arrays.copyOf(okm.toByteArray(), length);
		}

		static byte[] ccmEncrypt(byte[] key, byte[] nonce, byte[] plain) {
			return MiBeacon.Ccm.encrypt(key, nonce, new byte[0], plain, 4);
		}

		/** Plaintext, or null if the 4-byte tag at the end does not fit. */
		static byte[] ccmDecrypt(byte[] key, byte[] nonce, byte[] cipherAndTag) {
			if (cipherAndTag.length < 4) {
				return null;
			}
			int n = cipherAndTag.length - 4;
			return MiBeacon.Ccm.decrypt(key, nonce, new byte[0], Arrays.copyOf(cipherAndTag, n),
					Arrays.copyOfRange(cipherAndTag, n, cipherAndTag.length));
		}
	}

	/** MIoT messages: <0x2000 | length le16><tid le16><op><body>; parameters <piid le16><type << 12 | len le16>. */
	static final class Miot {
		static final class Message {
			int tid;
			int op;
			int siid;
			int iid;
			int status;
			final Map<Integer, Object> params = new HashMap<>();
		}

		private Miot() {
		}

		static byte[] encode(int tid, int op, byte[] body) {
			int len = 0x2000 | (5 + body.length);
			return concat(new byte[] {(byte) len, (byte) (len >> 8), (byte) tid, (byte) (tid >> 8), (byte) op}, body);
		}

		/** Strings as String, numbers as Long, other values as bytes. */
		static Message decode(byte[] pt) throws ProtocolException {
			if (pt.length < 5) {
				throw new ProtocolException("message too short");
			}
			Message m = new Message();
			m.tid = (pt[2] & 0xff) | (pt[3] & 0xff) << 8;
			m.op = pt[4] & 0xff;
			byte[] body = Arrays.copyOfRange(pt, 5, pt.length);
			if (m.op == OP_RESULT && body.length >= 2) {
				m.status = (body[0] & 0xff) | (body[1] & 0xff) << 8;
				if (body.length > 2) {
					params(m, body, 3, body[2] & 0xff);
				}
			} else if (m.op == OP_SET_RESULT && body.length >= 1) {
				// Count, then per property siid (u8), piid (le16), status (le16); the first failure is kept.
				for (int i = 0, pos = 1; i < (body[0] & 0xff) && pos + 5 <= body.length; i++, pos += 5) {
					m.siid = body[pos] & 0xff;
					int status = (body[pos + 3] & 0xff) | (body[pos + 4] & 0xff) << 8;
					if (m.status == 0) {
						m.status = status;
					}
				}
			} else if (m.op == OP_GET_RESULT && body.length >= 1) {
				gotten(m, body);
			} else if (m.op == OP_EVENT && body.length >= 4) {
				m.siid = body[0] & 0xff;
				m.iid = body[1] & 0xff;
				params(m, body, 4, body[3] & 0xff);
			} else if (m.op == OP_ACTION && body.length >= 3) {
				m.siid = body[0] & 0xff;
				m.iid = body[1] & 0xff;
				params(m, body, 3, body[2] & 0xff);
			}
			return m;
		}

		/**
		 * Get result: count, then per property siid (u8), piid (le16), status (le16) and, if 0, type/length and value.
		 * Only one siid is read at a time here, so values are kept by piid; a failed one is left out.
		 */
		private static void gotten(Message m, byte[] b) throws ProtocolException {
			int count = b[0] & 0xff;
			int pos = 1;
			for (int i = 0; i < count; i++) {
				if (pos + 5 > b.length) {
					throw new ProtocolException("truncated get result");
				}
				m.siid = b[pos] & 0xff;
				int status = (b[pos + 3] & 0xff) | (b[pos + 4] & 0xff) << 8;
				if (status != 0) {
					m.status = status;
					pos += 5;
					continue;
				}
				if (pos + 7 > b.length) {
					throw new ProtocolException("truncated get result");
				}
				int typeLen = (b[pos + 5] & 0xff) | (b[pos + 6] & 0xff) << 8;
				int end = pos + 7 + (typeLen & 0xFFF);
				// Without the status in between, piid and value have the parameter layout.
				byte[] param = concat(Arrays.copyOfRange(b, pos + 1, pos + 3),
						Arrays.copyOfRange(b, pos + 5, Math.min(end, b.length)));
				params(m, param, 0, 1);
				pos = end;
			}
		}

		private static void params(Message m, byte[] b, int pos, int count) throws ProtocolException {
			for (int i = 0; i < count; i++) {
				if (pos + 4 > b.length) {
					throw new ProtocolException("truncated parameters");
				}
				int piid = (b[pos] & 0xff) | (b[pos + 1] & 0xff) << 8;
				int typeLen = (b[pos + 2] & 0xff) | (b[pos + 3] & 0xff) << 8;
				int type = typeLen >> 12;
				int len = typeLen & 0xFFF;
				if (pos + 4 + len > b.length) {
					throw new ProtocolException("truncated parameter " + piid);
				}
				byte[] raw = Arrays.copyOfRange(b, pos + 4, pos + 4 + len);
				pos += 4 + len;
				if (type == 0xA) {
					m.params.put(piid, new String(raw, StandardCharsets.US_ASCII));
				} else if (len == 1 || len == 2 || len == 4 || len == 8) {
					long v = 0;
					for (int k = len - 1; k >= 0; k--) {
						v = v << 8 | (raw[k] & 0xff);
					}
					m.params.put(piid, v);
				} else {
					m.params.put(piid, raw);
				}
			}
		}

		/** A finished weigh-in (event 5.4): "member,user type,weight,flag,time", or null. */
		static WeighIn finished(String text) {
			String[] f = text.split(",");
			if (f.length != 5) {
				return null;
			}
			try {
				return new WeighIn(-1, Long.parseLong(f[0]), Integer.parseInt(f[1]), Integer.parseInt(f[2]),
						Integer.parseInt(f[3]), Long.parseLong(f[4]));
			} catch (NumberFormatException e) {
				return null;
			}
		}

		/** "no,member,user type,weight,flag,time" records joined by "_"; unreadable ones are skipped. */
		static List<WeighIn> records(String text) {
			List<WeighIn> out = new ArrayList<>();
			for (String part : text.split("_")) {
				String[] f = part.split(",");
				if (f.length != 6) {
					continue;
				}
				try {
					out.add(new WeighIn(Long.parseLong(f[0]), Long.parseLong(f[1]), Integer.parseInt(f[2]),
							Integer.parseInt(f[3]), Integer.parseInt(f[4]), Long.parseLong(f[5])));
				} catch (NumberFormatException e) {
					// Not a record: skipped, as in the reference.
				}
			}
			return out;
		}
	}
}
