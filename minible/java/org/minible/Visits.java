/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TimeZone;

/**
 * How a group is here: its stays (minutes present, joined across short gaps), on how many of the days the log listened
 * in, how long, from when to when, on which weekdays and in which hours, and from that a guess at its role: lives here
 * (nights), here for long days (works or lives here by day), comes regularly for shorter stays (a regular visitor),
 * came once or twice (an occasional visitor), or only passes by. Everything counts only in listened minutes: the
 * caller passes the group's minutes already cut to them. The thresholds are starting points.
 */
public final class Visits {
	/** Minutes apart that still count as one stay (a phone that sleeps for a while). */
	static final int GAP_MIN = 15;
	/** A stay this short or shorter is passing by. */
	static final int PASS_MIN = 10;
	/** A typical stay this long or longer is a long day here, not a visit. */
	static final int LONG_MIN = 180;
	/** Here on this share of the listened days at least: regular. */
	static final double REGULAR_SHARE = 0.4;
	/** Nights here on this share of the listened nights: lives here (Interpret.SLEEPS). */
	static final double SLEEPS = 0.7;

	public enum Kind {
		RESIDENT, DAYTIME, REGULAR, OCCASIONAL, PASSER
	}

	public enum Confidence {
		LOW, MEDIUM, HIGH
	}

	/** One stay: first and last minute present (Unix minutes). */
	public static final class Stay {
		public final long first;
		public final long last;

		Stay(long first, long last) {
			this.first = first;
			this.last = last;
		}

		public int minutes() {
			return (int) (last - first + 1);
		}
	}

	/** What the stays of a group say. */
	public static final class Profile {
		public final List<Stay> stays = new ArrayList<>();
		/** Days with a stay (any day, also a partly listened one), and days listened in (12 h and more). */
		public int days;
		public int daysListened;
		public int nights;
		public int nightsListened;
		/** Stay length in minutes: median and the middle half. */
		public int typical;
		public int shortish;
		public int longish;
		/** Local minute of the day: median arrival and departure. */
		public int arrives;
		public int leaves;
		/** Stays per weekday, Monday first. */
		public final int[] weekdays = new int[7];
		/** Minutes present per hour of the day. */
		public final int[] hours = new int[24];
		/** Last minute present (Unix minutes). */
		public long last;
		/** Median days between the starts of stays on different days; 0 when there are fewer than three. */
		public double everyDays;
		/** Away now for longer than its usual distance between visit days, twice over. */
		public boolean awayLong;
		public Kind kind;
		public Confidence confidence;
	}

	private Visits() {
	}

	static long day(long minute, TimeZone zone) {
		long ms = minute * 60000;
		return (ms + zone.getOffset(ms)) / 86400000;
	}

	static int minuteOfDay(long minute, TimeZone zone) {
		long ms = minute * 60000;
		return (int) (((ms + zone.getOffset(ms)) / 60000) % 1440);
	}

	/**
	 * The profile of a group: its listened minutes present, the local days the log listened in (as day numbers, see
	 * day()), its nights here and the nights listened, and now (Unix minutes).
	 */
	public static Profile of(Set<Long> minutes, Set<Long> listenedDays, int nights, int nightsListened, long now,
			TimeZone zone) {
		Profile p = new Profile();
		p.daysListened = listenedDays.size();
		p.nights = nights;
		p.nightsListened = nightsListened;
		if (minutes.isEmpty()) {
			p.kind = Kind.PASSER;
			p.confidence = Confidence.LOW;
			return p;
		}
		List<Long> sorted = new ArrayList<>(minutes);
		Collections.sort(sorted);
		long first = sorted.get(0);
		long prev = first;
		for (long m : sorted) {
			if (m - prev > GAP_MIN) {
				p.stays.add(new Stay(first, prev));
				first = m;
			}
			prev = m;
			p.hours[minuteOfDay(m, zone) / 60]++;
		}
		p.stays.add(new Stay(first, prev));
		p.last = prev;

		Set<Long> days = new HashSet<>();
		List<Integer> lengths = new ArrayList<>();
		List<Integer> arrivals = new ArrayList<>();
		List<Integer> departures = new ArrayList<>();
		List<Long> startDays = new ArrayList<>();
		for (Stay s : p.stays) {
			long d = day(s.first, zone);
			days.add(d);
			lengths.add(s.minutes());
			arrivals.add(minuteOfDay(s.first, zone));
			departures.add(minuteOfDay(s.last, zone));
			java.util.Calendar c = java.util.Calendar.getInstance(zone);
			c.setTimeInMillis(s.first * 60000);
			p.weekdays[(c.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7]++;
			if (startDays.isEmpty() || startDays.get(startDays.size() - 1) != d) {
				startDays.add(d);
			}
		}
		p.days = days.size();
		Collections.sort(lengths);
		p.typical = lengths.get(lengths.size() / 2);
		p.shortish = lengths.get(lengths.size() / 4);
		p.longish = lengths.get(lengths.size() * 3 / 4);
		Collections.sort(arrivals);
		Collections.sort(departures);
		p.arrives = arrivals.get(arrivals.size() / 2);
		p.leaves = departures.get(departures.size() / 2);
		if (startDays.size() >= 3) {
			List<Long> gaps = new ArrayList<>();
			for (int i = 1; i < startDays.size(); i++) {
				gaps.add(startDays.get(i) - startDays.get(i - 1));
			}
			Collections.sort(gaps);
			p.everyDays = gaps.get(gaps.size() / 2);
			long awayDays = day(now, zone) - day(p.last, zone);
			p.awayLong = awayDays > 2 * p.everyDays && awayDays >= 2;
		}

		double share = p.daysListened == 0 ? 0 : Math.min(1, (double) p.days / p.daysListened);
		if (nightsListened >= Household.MIN_NIGHTS && nights >= SLEEPS * nightsListened) {
			p.kind = Kind.RESIDENT;
		} else if (p.longish <= PASS_MIN) {
			p.kind = Kind.PASSER;
		} else if (p.typical >= LONG_MIN && share >= REGULAR_SHARE) {
			p.kind = Kind.DAYTIME;
		} else if (p.days >= 3 && share >= REGULAR_SHARE) {
			p.kind = Kind.REGULAR;
		} else {
			p.kind = Kind.OCCASIONAL;
		}
		// Evidence: listened days (nights for residents) and stays; a guess on one or two days stays a guess.
		int evidence = p.kind == Kind.RESIDENT ? nightsListened : Math.min(p.daysListened, p.stays.size());
		p.confidence = evidence >= 7 ? Confidence.HIGH : evidence >= 3 ? Confidence.MEDIUM : Confidence.LOW;
		return p;
	}

	/** The hours of the day with the most minutes present, at most three, in clock order. */
	public static List<Integer> mainHours(Profile p) {
		List<Integer> order = new ArrayList<>();
		for (int h = 0; h < 24; h++) {
			if (p.hours[h] > 0) {
				order.add(h);
			}
		}
		order.sort((a, b) -> Integer.compare(p.hours[b], p.hours[a]));
		List<Integer> top = new ArrayList<>(order.subList(0, Math.min(3, order.size())));
		Collections.sort(top);
		return top;
	}
}
