/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minimirror;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Host tests of the choice of size and frame rate and of the placement on the screen. */
public final class MinimirrorTest {
	private static int failed;

	private static void check(boolean ok, String what) {
		System.out.println((ok ? "ok   " : "FAIL ") + what);
		if (!ok) {
			failed++;
		}
	}

	private static boolean near(float a, float b) {
		return Math.abs(a - b) < 1e-4f;
	}

	public static void main(String[] args) {
		// What a Logitech C920 reports through the external camera HAL (MJPEG up to 1080p30, 2304x1536 at 2 fps).
		List<Picture.Size> c920 = Arrays.asList(new Picture.Size(640, 480, 30), new Picture.Size(2304, 1536, 2),
				new Picture.Size(1280, 720, 30), new Picture.Size(1920, 1080, 30), new Picture.Size(1920, 1080, 15));
		Picture.Size best = Picture.best(c920, null);
		check(best.width == 1920 && best.height == 1080 && best.fps == 30, "largest fluid size wins: " + best);
		check(Picture.best(c920, "1280x720").width == 1280, "a chosen size wins when the camera has it");
		check(Picture.best(c920, "800x600").width == 1920, "an unknown chosen size falls back to the best");
		check(Picture.best(Collections.singletonList(new Picture.Size(2304, 1536, 2)), null).width == 2304,
				"no fluid size: the largest");
		List<Picture.Size> sorted = Picture.sorted(c920);
		check(sorted.get(0).width == 2304 && sorted.get(1).fps == 30 && sorted.get(2).fps == 15,
				"menu order: pixels, then frames");
		boolean thrown = false;
		try {
			Picture.best(Collections.emptyList(), null);
		} catch (IllegalArgumentException e) {
			thrown = true;
		}
		check(thrown, "no size at all is an error, not a guess");

		check(Picture.fps(33_333_333L) == 30 && Picture.fps(0) == 30, "frames per second from the frame duration");

		int[][] ranges = {{5, 30}, {30, 30}, {15, 15}, {5, 60}};
		check(Arrays.equals(Picture.fpsRange(ranges, 30), new int[] {30, 30}), "fixed 30 fps preferred");
		check(Arrays.equals(Picture.fpsRange(ranges, 15), new int[] {15, 15}), "range within the size's rate");
		check(Picture.fpsRange(ranges, 2) == null, "no range fits: none is set");

		check(Picture.rotation(0, 0, false) == 0, "USB camera on a TV: upright");
		check(Picture.rotation(270, 0, true) == 270 && Picture.rotation(90, 90, false) == 0, "phone cameras");

		float[] f = Picture.fit(1280, 720, 1920, 1080, 0);
		check(near(f[0], 1f) && near(f[1], 1f), "16:9 on 16:9 fills the screen");
		f = Picture.fit(1280, 720, 640, 480, 0);
		check(near(f[0], 0.75f) && near(f[1], 1f), "4:3 on 16:9: bars left and right");
		f = Picture.fit(1280, 720, 1920, 1080, 90);
		// Turned, 1080 wide by 1920 high on a 720 high screen: scale 0.375, so 720x405 before turning.
		check(near(f[0], 720f / 1280) && near(f[1], 405f / 720), "turned frame keeps its proportions");

		if (failed > 0) {
			System.out.println(failed + " failed");
			System.exit(1);
		}
		System.out.println("all passed");
	}
}
