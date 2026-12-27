/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minitv;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.util.Log;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Finds the port of this device's own adbd, which Android wireless debugging advertises over mDNS as
 * _adb-tls-connect._tcp. The port changes whenever wireless debugging restarts, so it is looked up fresh.
 *
 * More than one device on the network may advertise the service, and an app may not read the serial that would
 * tell them apart (SELinux denies ro.serialno). So each advertisement is resolved and the one whose port answers
 * on the loopback address is ours: only this device's adbd listens locally. NsdManager drives the system's own
 * mDNS responder, so there is no multicast socket to bind and no clash on port 5353.
 */
final class AdbMdns {
	private static final String TAG = "minitv.adbmdns";
	private static final String TYPE = "_adb-tls-connect._tcp";
	private static final int LOOPBACK_TIMEOUT_MS = 700;

	/** Returns the local adbd port, or -1 if it is not found within the timeout. */
	static int find(Context ctx, int timeoutMs) {
		NsdManager nsd = (NsdManager) ctx.getSystemService(Context.NSD_SERVICE);
		if (nsd == null) {
			return -1;
		}
		final AtomicInteger port = new AtomicInteger(-1);
		final CountDownLatch latch = new CountDownLatch(1);
		// Resolve one service at a time: NsdManager before API 31 refuses a resolve while another is in progress.
		final ConcurrentLinkedQueue<NsdServiceInfo> queue = new ConcurrentLinkedQueue<>();
		final AtomicBoolean busy = new AtomicBoolean(false);
		final Runnable[] pump = new Runnable[1];
		pump[0] = () -> {
			if (!busy.compareAndSet(false, true)) {
				return;
			}
			NsdServiceInfo next = queue.poll();
			if (next == null) {
				busy.set(false);
				return;
			}
			nsd.resolveService(next, new NsdManager.ResolveListener() {
				public void onServiceResolved(NsdServiceInfo r) {
					int p = r.getPort();
					if (loopbackOpen(p)) {
						port.set(p);
						latch.countDown();
					} else {
						busy.set(false);
						pump[0].run();
					}
				}

				public void onResolveFailed(NsdServiceInfo r, int err) {
					Log.w(TAG, "resolve failed: " + err);
					busy.set(false);
					pump[0].run();
				}
			});
		};
		NsdManager.DiscoveryListener dl = new NsdManager.DiscoveryListener() {
			public void onServiceFound(NsdServiceInfo info) {
				Log.i(TAG, "found: " + info.getServiceName());
				queue.add(info);
				pump[0].run();
			}

			public void onServiceLost(NsdServiceInfo info) {
			}

			public void onDiscoveryStarted(String type) {
				Log.i(TAG, "discovery started");
			}

			public void onDiscoveryStopped(String type) {
			}

			public void onStartDiscoveryFailed(String type, int err) {
				Log.w(TAG, "discovery start failed: " + err);
				latch.countDown();
			}

			public void onStopDiscoveryFailed(String type, int err) {
			}
		};
		try {
			nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, dl);
		} catch (Exception e) {
			Log.w(TAG, "discoverServices: " + e);
			return -1;
		}
		try {
			latch.await(timeoutMs, TimeUnit.MILLISECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		try {
			nsd.stopServiceDiscovery(dl);
		} catch (Exception ignored) {
		}
		return port.get();
	}

	// Our own adbd listens on the loopback address; another device's advertised port does not answer here.
	private static boolean loopbackOpen(int port) {
		try (Socket s = new Socket()) {
			s.connect(new InetSocketAddress("127.0.0.1", port), LOOPBACK_TIMEOUT_MS);
			return true;
		} catch (IOException e) {
			return false;
		}
	}
}
