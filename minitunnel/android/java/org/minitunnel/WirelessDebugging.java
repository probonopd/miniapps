/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minitunnel;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Handler;
import android.provider.Settings;
import android.util.Log;

/**
 * Turns Wireless debugging on whenever the device joins a WLAN. Android turns it off at every boot and whenever the
 * WLAN goes away, so doing it once at boot would not be enough.
 */
final class WirelessDebugging extends ConnectivityManager.NetworkCallback {
	// Settings.Global.ADB_WIFI_ENABLED, which is hidden from apps.
	private static final String ADB_WIFI_ENABLED = "adb_wifi_enabled";
	private static final int CHECKS = 6;
	private static final long CHECK_INTERVAL_MS = 5000;

	private final Context ctx;
	private final Handler handler;
	private int checksLeft;

	private final Runnable check = new Runnable() {
		@Override
		public void run() {
			enable();
			if (--checksLeft > 0) {
				handler.postDelayed(this, CHECK_INTERVAL_MS);
			}
		}
	};

	WirelessDebugging(Context ctx, Handler handler) {
		this.ctx = ctx;
		this.handler = handler;
	}

	void start() {
		// A request, not just a callback: with Ethernet there, Android sees no need for WLAN and does not join one
		// at boot, and Wireless debugging works only while on a WLAN. Ethernet stays the default network.
		ctx.getSystemService(ConnectivityManager.class).requestNetwork(
				new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), this, handler);
	}

	void stop() {
		ctx.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(this);
		handler.removeCallbacks(check);
	}

	@Override
	public void onAvailable(Network network) {
		Log.i(TunnelService.TAG, "WLAN connected");
		ensure();
	}

	void ensure() {
		// Android resets the setting on its own when the WLAN changes, a moment before or after this call: hence
		// several checks. They end: switched off by hand later, it stays off until a tunnel needs it.
		handler.removeCallbacks(check);
		checksLeft = CHECKS;
		handler.post(check);
	}

	@Override
	public void onLost(Network network) {
		Log.i(TunnelService.TAG, "WLAN lost");
		handler.removeCallbacks(check);
	}

	private void enable() {
		if (Settings.Global.getInt(ctx.getContentResolver(), ADB_WIFI_ENABLED, 0) == 1) {
			return;
		}
		try {
			Settings.Global.putInt(ctx.getContentResolver(), ADB_WIFI_ENABLED, 1);
			Log.i(TunnelService.TAG, "Wireless debugging turned on");
		} catch (SecurityException e) {
			Log.e(TunnelService.TAG,
					"not allowed: adb shell pm grant org.minitunnel android.permission.WRITE_SECURE_SETTINGS", e);
		}
	}
}
