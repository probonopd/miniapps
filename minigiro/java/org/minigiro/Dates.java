/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/** German dates ("12.12.2026"). java.time would be nicer, but needs API 26 and minigiro runs from API 24. */
final class Dates {
	private Dates() {
	}

	private static SimpleDateFormat format() {
		SimpleDateFormat f = new SimpleDateFormat("dd.MM.yyyy", Locale.GERMANY);
		f.setLenient(false);
		return f;
	}

	/** The date, or null when it is none. */
	static Date parse(String s) {
		if (s == null || s.isEmpty()) {
			return null;
		}
		try {
			return format().parse(s);
		} catch (ParseException e) {
			return null;
		}
	}

	static String plusDays(String date, int days) {
		Date d = parse(date);
		if (d == null) {
			return null;
		}
		Calendar c = Calendar.getInstance(Locale.GERMANY);
		c.setTime(d);
		c.add(Calendar.DAY_OF_MONTH, days);
		return format().format(c.getTime());
	}

	/** Whether the date lies before today. */
	static boolean past(String date, long now) {
		Date d = parse(date);
		if (d == null) {
			return false;
		}
		Calendar c = Calendar.getInstance(Locale.GERMANY);
		c.setTimeInMillis(now);
		c.set(Calendar.HOUR_OF_DAY, 0);
		c.set(Calendar.MINUTE, 0);
		c.set(Calendar.SECOND, 0);
		c.set(Calendar.MILLISECOND, 0);
		return d.before(c.getTime());
	}
}
