package org.minitv;

/** Run with test.sh. Which channel the number keys mean, and when no further digit can follow. */
public class NumberEntryTest {
	static int failures;

	/** Types the digits on a TV with {@code channels} channels (0 to channels - 1). */
	static void check(String digits, int channels, int number, boolean complete) {
		NumberEntry e = new NumberEntry();
		for (char c : digits.toCharArray()) e.add(c - '0', channels);
		boolean ok = e.pending() && e.number() == number && e.complete(channels) == complete;
		System.out.println((ok ? "ok   " : "FAIL ") + digits + " of " + channels + " -> " + e.number() + " " + e.complete(channels));
		if (!ok) failures++;
	}

	public static void main(String[] args) {
		// 1 can still become 12, 5 cannot become anything on a TV with 44 channels.
		check("1", 44, 1, false);
		check("4", 44, 4, false);
		check("5", 44, 5, true);
		check("12", 44, 12, true);
		check("12", 200, 12, false);
		check("120", 200, 120, true);
		// 0 is HDMI, and 07 is 7.
		check("0", 44, 0, false);
		check("07", 44, 7, true);
		check("000", 44, 0, true);
		// The last channel exists, the one after it does not: the next digit starts a new number.
		check("43", 44, 43, true);
		check("44", 44, 44, true);
		check("443", 44, 3, false);
		check("5", 5, 5, true);
		NumberEntry e = new NumberEntry();
		if (e.pending()) failures++;
		e.add(3, 44);
		e.clear();
		if (e.pending()) failures++;
		System.out.println(failures == 0 ? "all passed" : failures + " failed");
		if (failures != 0) System.exit(1);
	}
}
