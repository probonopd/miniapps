/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

import java.util.ArrayList;
import java.util.List;

/**
 * Who stood on the scale, told apart by weight alone: a weigh-in belongs to the person whose recent weigh-ins it
 * is closest to on average, and starts a new person when it is more than APART kg from all of them. One person
 * varies by two or three kilograms with the day, clothes and time; people closer than APART count as one.
 */
final class Weighers {
	/** In 0.01 kg, the owner's choice. */
	static final int APART = 1000;
	/** How many of a person's latest weigh-ins make the average a new one is compared with. */
	static final int RECENT = 5;

	private Weighers() {
	}

	/**
	 * The person (0, 1, ...) of each weigh-in, in the given order (oldest first; weights in 0.01 kg). Empty ones
	 * (0.00 kg, nobody on the scale) get -1.
	 */
	static int[] assign(int[] weights) {
		int[] person = new int[weights.length];
		List<List<Integer>> people = new ArrayList<>();
		for (int i = 0; i < weights.length; i++) {
			if (weights[i] <= 0) {
				person[i] = -1;
				continue;
			}
			int best = -1;
			double bestDistance = Double.MAX_VALUE;
			for (int p = 0; p < people.size(); p++) {
				double d = Math.abs(weights[i] - average(people.get(p)));
				if (d <= APART && d < bestDistance) {
					best = p;
					bestDistance = d;
				}
			}
			if (best < 0) {
				best = people.size();
				people.add(new ArrayList<Integer>());
			}
			people.get(best).add(weights[i]);
			person[i] = best;
		}
		return person;
	}

	private static double average(List<Integer> weights) {
		int from = Math.max(0, weights.size() - RECENT);
		double sum = 0;
		for (int i = from; i < weights.size(); i++) {
			sum += weights.get(i);
		}
		return sum / (weights.size() - from);
	}
}
