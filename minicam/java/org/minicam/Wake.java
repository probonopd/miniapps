/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicam;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Which cameras sleep on battery and can be woken through the cloud (preWakeUp): the camera's component list says so
 * with "noHubBatteryCam"; only a camera that reports no components at all is judged by its model. Mains-powered and
 * hub-attached cameras are never asked: the cloud does not take the call for them.
 */
final class Wake {
	static final String BATTERY_COMPONENT = "noHubBatteryCam";
	// The battery models; TC60 and TC70 run on mains.
	static final Set<String> LOW_ENERGY_MODELS = new HashSet<>(Arrays.asList("C402", "C410", "C425", "TC82", "TC85",
			"D235", "TD25", "D210"));
	/** How long a camera may take to answer before it counts as offline, without and with a wake-up. */
	static final long SLOW_GRACE_MS = 60000;
	static final long WAKE_GRACE_MS = 90000;

	private Wake() {
	}

	static boolean isBattery(List<String> components, String model) {
		if (components.isEmpty()) {
			return LOW_ENERGY_MODELS.contains(model);
		}
		return components.contains(BATTERY_COMPONENT);
	}
}
