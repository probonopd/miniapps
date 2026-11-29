/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minimirror;

import java.util.ArrayList;
import java.util.List;

/**
 * The decisions about the picture that need no device: which of the camera's sizes and frame rates, and how the
 * camera's frames are placed on the screen. Plain Java, so that the host tests can check them.
 */
public final class Picture {
	/** Below this a picture no longer looks fluid; a larger size that only manages fewer frames loses against it. */
	static final int FLUID_FPS = 25;

	/** One output size of the camera and the most frames per second it delivers at that size. */
	public static final class Size {
		public final int width;
		public final int height;
		public final int fps;

		public Size(int width, int height, int fps) {
			this.width = width;
			this.height = height;
			this.fps = fps;
		}

		long area() {
			return (long) width * height;
		}

		/** As the menu shows it and the settings keep it. */
		public String key() {
			return width + "x" + height;
		}

		@Override
		public String toString() {
			return width + " x " + height + " (" + fps + " fps)";
		}
	}

	private Picture() {
	}

	/** Frames per second from the shortest frame duration in nanoseconds (0: the camera does not say, so 30). */
	public static int fps(long minFrameDurationNs) {
		return minFrameDurationNs <= 0 ? 30 : (int) Math.round(1e9 / minFrameDurationNs);
	}

	/**
	 * The sizes largest first; of sizes with the same pixels the one with more frames. What the menu offers, the
	 * best one at the top.
	 */
	public static List<Size> sorted(List<Size> sizes) {
		List<Size> out = new ArrayList<>(sizes);
		out.sort((a, b) -> a.area() != b.area() ? Long.compare(b.area(), a.area()) : Integer.compare(b.fps, a.fps));
		return out;
	}

	/**
	 * The best size: the one with the most pixels that still runs fluidly (a USB camera often gives its largest size
	 * at a few frames per second only), or the most pixels when none does. {@code wanted} (a {@link Size#key()},
	 * or null) wins when the camera has it.
	 */
	public static Size best(List<Size> sizes, String wanted) {
		if (sizes.isEmpty()) {
			throw new IllegalArgumentException("the camera offers no size");
		}
		List<Size> all = sorted(sizes);
		for (Size s : all) {
			if (s.key().equals(wanted)) {
				return s;
			}
		}
		for (Size s : all) {
			if (s.fps >= FLUID_FPS) {
				return s;
			}
		}
		return all.get(0);
	}

	/**
	 * For a small picture {@code width} pixels wide: the smallest fluid size at least that wide, so that the camera
	 * and the decoder do no more work than the picture shows; the best size when none is wide enough.
	 */
	public static Size small(List<Size> sizes, int width) {
		Size out = null;
		for (Size s : sorted(sizes)) {
			if (s.width >= width && s.fps >= FLUID_FPS) {
				out = s;
			}
		}
		return out != null ? out : best(sizes, null);
	}

	/**
	 * The frame rate range to ask for, as {lower, upper}, out of the camera's {@code ranges}: the highest upper
	 * end that the size reaches, and of those the highest lower end, so that the exposure does not drop the frame
	 * rate in a dim room more than it must.
	 */
	public static int[] fpsRange(int[][] ranges, int sizeFps) {
		int[] best = null;
		for (int[] r : ranges) {
			if (r[1] > sizeFps) {
				continue;
			}
			if (best == null || r[1] > best[1] || (r[1] == best[1] && r[0] > best[0])) {
				best = r;
			}
		}
		return best;
	}

	/**
	 * How far the frames are to be turned clockwise to stand upright on the screen: {@code sensor} is the camera's
	 * sensor orientation, {@code display} the screen's rotation, both in degrees.
	 */
	public static int rotation(int sensor, int display, boolean front) {
		return front ? (sensor + display) % 360 : (sensor - display + 360) % 360;
	}

	/**
	 * A TextureView stretches the frames over the whole view. These are the factors {sx, sy} that shrink the
	 * stretched frame, before it is turned by {@code rotation}, back to the frame's own proportions, as large as
	 * the view holds it turned (black bars, nothing cut off).
	 */
	public static float[] fit(int viewWidth, int viewHeight, int frameWidth, int frameHeight, int rotation) {
		boolean sideways = rotation % 180 != 0;
		float shownWidth = sideways ? frameHeight : frameWidth;
		float shownHeight = sideways ? frameWidth : frameHeight;
		float scale = Math.min(viewWidth / shownWidth, viewHeight / shownHeight);
		return new float[] {frameWidth * scale / viewWidth, frameHeight * scale / viewHeight};
	}
}
