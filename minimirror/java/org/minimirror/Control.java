/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minimirror;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One setting of the camera, from the camera itself (a V4L2 control of a USB camera) or from Android's camera
 * stack: what the menu shows and changes. Plain Java, so that the host tests can check the parsing and the steps.
 */
public final class Control {
	// The V4L2 control types (linux/videodev2.h) that the menu offers; Android's ones use the same.
	public static final int INTEGER = 1;
	public static final int BOOLEAN = 2;
	public static final int MENU = 3;
	public static final int BUTTON = 4;
	public static final int INTEGER_MENU = 9;
	/** V4L2_CTRL_FLAG_INACTIVE: it has no effect now, as an automatic sets it (focus while autofocus is on). */
	static final int FLAG_INACTIVE = 0x10;
	/** V4L2_CTRL_FLAG_READ_ONLY */
	static final int FLAG_READ_ONLY = 0x04;
	/** Pressing Left or Right goes through an integer's range in about this many steps. */
	static final int STEPS = 20;

	/** "v4l2:<id>" for a control of the camera's driver, "c2:<name>" for one of Android's camera stack. */
	public final String key;
	public final int id;
	public final int type;
	public final int min;
	public final int max;
	public final int step;
	public final int def;
	public final int flags;
	/** As the camera or the driver names it (English); the menu translates the known ones. */
	public final String name;
	/** The entries of a menu, value to label, in the camera's order. */
	public final Map<Integer, String> items = new LinkedHashMap<>();
	public int value;

	public Control(String key, int id, int type, int min, int max, int step, int def, int value, int flags,
			String name) {
		this.key = key;
		this.id = id;
		this.type = type;
		this.min = min;
		this.max = max;
		this.step = Math.max(1, step);
		this.def = def;
		this.value = value;
		this.flags = flags;
		this.name = name;
	}

	public boolean inactive() {
		return (flags & FLAG_INACTIVE) != 0;
	}

	public boolean readOnly() {
		return (flags & FLAG_READ_ONLY) != 0;
	}

	public boolean isMenu() {
		return type == MENU || type == INTEGER_MENU;
	}

	/**
	 * The value one press of Left ({@code direction} -1) or Right (+1) leads to: an integer by a twentieth of its
	 * range on the control's own step grid, a switch flips, a menu goes to its next entry; at the ends it stays.
	 */
	public int next(int direction) {
		switch (type) {
		case BOOLEAN:
			return value == 0 ? 1 : 0;
		case MENU:
		case INTEGER_MENU: {
			List<Integer> keys = new ArrayList<>(items.keySet());
			int i = keys.indexOf(value);
			if (i < 0) {
				return keys.isEmpty() ? value : keys.get(0);
			}
			return keys.get(Math.max(0, Math.min(keys.size() - 1, i + direction)));
		}
		case INTEGER: {
			int range = max - min;
			int stride = Math.max(step, (range / STEPS) / step * step);
			return snap(value + direction * stride);
		}
		default:
			return value;
		}
	}

	/** {@code v} within the range and on the step grid that starts at the minimum. */
	public int snap(int v) {
		long clamped = Math.max(min, Math.min(max, (long) v));
		long snapped = min + Math.round((clamped - min) / (double) step) * step;
		return (int) Math.min(max, snapped);
	}

	/**
	 * Values to pick from for an integer: the range in even parts, the default and the current value among them, at
	 * most {@code count} plus those two.
	 */
	public List<Integer> choices(int count) {
		List<Integer> out = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			int v = snap(min + (int) Math.round((max - min) * (double) i / (count - 1)));
			if (!out.contains(v)) {
				out.add(v);
			}
		}
		for (int v : new int[] {def, value}) {
			if (!out.contains(v)) {
				out.add(v);
			}
		}
		out.sort(null);
		return out;
	}

	/**
	 * The controls in the helper's answer to "list" (see helper/v4l2ctl.c), in its order. Lines it does not know
	 * are an error: the helper and the app come in the same APK, so they always speak the same protocol.
	 */
	public static List<Control> parse(List<String> lines) {
		List<Control> out = new ArrayList<>();
		Map<Integer, Control> byId = new LinkedHashMap<>();
		for (String line : lines) {
			String[] f = line.split(" ", 10);
			if (f[0].equals("ctrl") && f.length == 10) {
				int id = (int) Long.parseLong(f[1]);
				Control c = new Control("v4l2:" + Long.parseLong(f[1]), id, Integer.parseInt(f[2]),
						Integer.parseInt(f[3]), Integer.parseInt(f[4]), Integer.parseInt(f[5]), Integer.parseInt(f[6]),
						Integer.parseInt(f[7]), (int) Long.parseLong(f[8]), f[9]);
				out.add(c);
				byId.put(id, c);
			} else if (f[0].equals("class")) {
				// A heading of the driver's groups; the menu lists the controls in the driver's order anyway.
				continue;
			} else if (f[0].equals("item") && f.length >= 3) {
				Control c = byId.get((int) Long.parseLong(f[1]));
				if (c == null) {
					throw new IllegalArgumentException("menu entry before its control: " + line);
				}
				String[] g = line.split(" ", 4);
				c.items.put(Integer.parseInt(g[2]), g.length == 4 ? g[3] : "");
			} else {
				throw new IllegalArgumentException("unexpected answer: " + line);
			}
		}
		return out;
	}
}
