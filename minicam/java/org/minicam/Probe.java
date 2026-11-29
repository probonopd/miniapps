/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicam;

import android.util.Log;
import java.io.IOException;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.miniapps.ui.Ui;

/** Whether a camera is there: wakes it first when it sleeps on battery, then asks it until it answers. */
final class Probe {
	interface Status {
		void show(String status);
	}

	private static final String TAG = "minicam";
	private static final int TIMEOUT_MS = 10000;
	private static final long POLL_MS = 3000;

	private Probe() {
	}

	/**
	 * Asks the camera for its SD card status until it answers. A camera that answers late is asked again until the
	 * grace runs out; the cloud's "thing is offline" ends the wait at once, except right after a wake-up, because a
	 * camera that is still booting is reported offline too. {@code components} are the camera's cloud components
	 * ({@link Cloud#components}); {@code restarting} says that it was just told to restart its picture.
	 */
	static boolean reachable(Cloud cloud, Cloud.Camera camera, List<String> components, boolean restarting,
			Status status) throws InterruptedException, CloudException {
		// A camera that restarts its picture (after a resolution switch) is reported offline for a while, just like
		// one that is still waking up: both get the longer grace.
		boolean waking = restarting || (Wake.isBattery(components, camera.model) && cloud.preWakeUp(camera.thing));
		status.show(waking ? Ui.word("wird geweckt", "waking up") : Ui.word("verbinde", "connecting"));
		long deadline = System.currentTimeMillis() + (waking ? Wake.WAKE_GRACE_MS : Wake.SLOW_GRACE_MS);
		JSONObject params;
		try {
			params = new JSONObject().put("harddisk_manage", new JSONObject().put("table",
					new JSONArray().put("hd_info")));
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
		for (int attempt = 1;; attempt++) {
			try {
				cloud.request(camera.id, "getSdCardStatus", params, TIMEOUT_MS);
				return true;
			} catch (CloudException e) {
				if (e.unauthorized) {
					throw e;
				}
				// A device error is an answer: the camera is there, it only has no (usable) card.
				if (e.fromDevice) {
					return true;
				}
				if (e.offline() && !waking) {
					Log.i(TAG, camera.name + ": offline");
					return false;
				}
			} catch (IOException e) {
				Log.i(TAG, camera.name + ": no answer yet (" + e.getClass().getSimpleName() + ")");
			}
			if (System.currentTimeMillis() >= deadline) {
				return false;
			}
			if (attempt == 1) {
				status.show(Ui.word("antwortet noch nicht", "not answering yet"));
			}
			Thread.sleep(POLL_MS);
		}
	}
}
