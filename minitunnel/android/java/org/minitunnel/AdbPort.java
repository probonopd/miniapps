/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minitunnel;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.util.Log;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketException;
import java.util.ArrayDeque;
import java.util.function.IntConsumer;

/**
 * Finds the port of Wireless debugging, a new one each time it is turned on. An app cannot read adbd's property with
 * the port, but adbd announces it over mDNS, for the computers in the LAN.
 */
final class AdbPort implements NsdManager.DiscoveryListener {
	private static final String TYPE = "_adb-tls-connect._tcp";
	private static final int CONNECT_TIMEOUT_MS = 2000;

	private final NsdManager nsd;
	private final Handler handler;
	private final IntConsumer found;
	// NsdManager resolves one service at a time and fails any other request meanwhile.
	private final ArrayDeque<NsdServiceInfo> queue = new ArrayDeque<>();
	private boolean resolving;

	AdbPort(Context ctx, Handler handler, IntConsumer found) {
		this.nsd = ctx.getSystemService(NsdManager.class);
		this.handler = handler;
		this.found = found;
	}

	void start() {
		nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, this);
	}

	void stop() {
		nsd.stopServiceDiscovery(this);
	}

	@Override
	public void onServiceFound(NsdServiceInfo service) {
		handler.post(() -> {
			queue.add(service);
			next();
		});
	}

	@SuppressWarnings("deprecation") // the replacement needs Android 14
	private void next() {
		if (resolving || queue.isEmpty()) {
			return;
		}
		resolving = true;
		nsd.resolveService(queue.remove(), new NsdManager.ResolveListener() {
			@Override
			public void onServiceResolved(NsdServiceInfo s) {
				InetAddress host = s.getHost();
				int port = s.getPort();
				new Thread(() -> check(host, port), "adb-port").start();
				handler.post(AdbPort.this::resolved);
			}

			@Override
			public void onResolveFailed(NsdServiceInfo s, int error) {
				Log.w(TunnelService.TAG, "resolving " + s.getServiceName() + " failed: " + error);
				handler.post(AdbPort.this::resolved);
			}
		});
	}

	private void resolved() {
		resolving = false;
		next();
	}

	// Other devices in the LAN announce theirs too, and an announcement can outlive its port.
	private void check(InetAddress host, int port) {
		try {
			if (host == null || NetworkInterface.getByInetAddress(host) == null) {
				return;
			}
		} catch (SocketException e) {
			Log.w(TunnelService.TAG, "network interfaces: " + e);
			return;
		}
		try (Socket s = new Socket()) {
			s.connect(new InetSocketAddress("127.0.0.1", port), CONNECT_TIMEOUT_MS);
		} catch (IOException e) {
			Log.i(TunnelService.TAG, "adb port " + port + " is gone");
			return;
		}
		handler.post(() -> found.accept(port));
	}

	@Override
	public void onServiceLost(NsdServiceInfo service) {
	}

	@Override
	public void onDiscoveryStarted(String type) {
	}

	@Override
	public void onDiscoveryStopped(String type) {
	}

	@Override
	public void onStartDiscoveryFailed(String type, int error) {
		Log.e(TunnelService.TAG, "looking for the adb port failed: " + error);
	}

	@Override
	public void onStopDiscoveryFailed(String type, int error) {
		Log.w(TunnelService.TAG, "stopping the search for the adb port failed: " + error);
	}
}
