/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minitunnel;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Collections;

/** Runs minitunnel on a device without root, and keeps adb reachable for it. See ../README.md. */
public final class TunnelService extends Service {
	static final String TAG = "minitunnel";
	private static final String ACTION_RESTART = "restart";
	// What the binary prints when a tunnel finds adb not running.
	private static final String START_ADB = "@start-adb";
	private static final long MAX_BACKOFF_MS = 60000;
	private static final long STABLE_MS = 60000;

	private final Handler handler = new Handler(Looper.getMainLooper());
	private WirelessDebugging wireless;
	private AdbPort adbPort;
	private volatile boolean stopping;
	private volatile Process process;

	private final ConnectivityManager.NetworkCallback dns = new ConnectivityManager.NetworkCallback() {
		@Override
		public void onLinkPropertiesChanged(Network network, LinkProperties link) {
			StringBuilder text = new StringBuilder();
			for (InetAddress server : link.getDnsServers()) {
				text.append(server.getHostAddress()).append('\n');
			}
			write("dns", text.toString());
			write("interfaces", interfaces());
		}
	};

	@Override
	public void onCreate() {
		super.onCreate();
		startForeground(1, notification());
		getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(dns, handler);
		wireless = new WirelessDebugging(this, handler);
		wireless.start();
		adbPort = new AdbPort(this, handler, port -> {
			Log.i(TAG, "adb is at port " + port);
			write("adb.port", port + "\n");
		});
		adbPort.start();
		new Thread(this::runLoop, "minitunnel-runner").start();
	}

	@Override
	public int onStartCommand(Intent intent, int flags, int startId) {
		// Provisioning wrote a new configuration, which the binary reads only when it starts.
		Process p = process;
		if (intent != null && ACTION_RESTART.equals(intent.getAction()) && p != null) {
			p.destroy();
		}
		return START_STICKY;
	}

	@Override
	public void onDestroy() {
		stopping = true;
		Process p = process;
		if (p != null) {
			p.destroy();
		}
		adbPort.stop();
		wireless.stop();
		getSystemService(ConnectivityManager.class).unregisterNetworkCallback(dns);
		super.onDestroy();
	}

	@Override
	public IBinder onBind(Intent intent) {
		return null;
	}

	// The binary may not ask the kernel itself: Android denies that to an app's own programs.
	private static String interfaces() {
		StringBuilder text = new StringBuilder();
		try {
			for (NetworkInterface i : Collections.list(NetworkInterface.getNetworkInterfaces())) {
				if (!i.isUp() || i.isLoopback()) {
					continue;
				}
				for (InterfaceAddress a : i.getInterfaceAddresses()) {
					// Without the zone ("%wlan0") of link-local addresses.
					String address = a.getAddress().getHostAddress().replaceFirst("%.*", "");
					text.append(i.getIndex()).append(' ').append(i.getName()).append(' ').append(address)
							.append('/').append(a.getNetworkPrefixLength()).append('\n');
				}
			}
		} catch (SocketException e) {
			Log.e(TAG, "network interfaces", e);
		}
		return text.toString();
	}

	// Android's own list is for root only. Only apps signed like this one: any app can call itself org.minitv.
	private String packages() {
		StringBuilder text = new StringBuilder();
		PackageManager pm = getPackageManager();
		for (ApplicationInfo a : pm.getInstalledApplications(0)) {
			if (pm.checkSignatures(getPackageName(), a.packageName) == PackageManager.SIGNATURE_MATCH) {
				text.append(a.packageName).append(' ').append(a.uid).append('\n');
			}
		}
		return text.toString();
	}

	// Under a new name first: the binary may read the file at any moment.
	private void write(String name, String text) {
		File file = new File(ConfigProvider.dir(this), name);
		File next = new File(file.getPath() + ".new");
		try {
			Files.write(next.toPath(), text.getBytes(StandardCharsets.UTF_8));
			Files.move(next.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException e) {
			Log.e(TAG, "writing " + name, e);
		}
	}

	private void runLoop() {
		File dir = ConfigProvider.dir(this);
		long backoff = 1000;
		try {
			while (!stopping) {
				long start = System.currentTimeMillis();
				write("packages.list", packages());
				Process p = new ProcessBuilder(getApplicationInfo().nativeLibraryDir + "/libminitunnel.so",
						"serve", "--dir", dir.getPath(), "--app").redirectErrorStream(true).start();
				process = p;
				// The binary logs to logcat itself; only its requests and what it says when it fails come here. Its stdin stays open:
				// it ends when that closes.
				try (BufferedReader in = new BufferedReader(
						new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
					for (String line; (line = in.readLine()) != null; ) {
						if (line.equals(START_ADB)) {
							Log.i(TAG, "a tunnel needs adb");
							handler.post(wireless::ensure);
						} else {
							Log.w(TAG, line);
						}
					}
				} catch (IOException e) {
					// destroy() closes the stream under the read: the process was asked to end, for a restart.
					Log.i(TAG, "restarting: " + e.getMessage());
				}
				Log.w(TAG, "ended with " + p.waitFor());
				backoff = System.currentTimeMillis() - start > STABLE_MS ? 1000 : Math.min(backoff * 2, MAX_BACKOFF_MS);
				Thread.sleep(backoff);
			}
		} catch (IOException | InterruptedException e) {
			Log.e(TAG, "cannot run minitunnel", e);
		}
	}

	private Notification notification() {
		getSystemService(NotificationManager.class).createNotificationChannel(
				new NotificationChannel("tunnel", "minitunnel", NotificationManager.IMPORTANCE_LOW));
		return new Notification.Builder(this, "tunnel").setContentTitle("minitunnel")
				.setSmallIcon(android.R.drawable.stat_sys_download_done).setOngoing(true).build();
	}
}
