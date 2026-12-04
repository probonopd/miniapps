/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

/**
 * Check-digit methods for German account numbers (Pruefzifferberechnungsmethoden of the
 * Deutsche Bundesbank).
 *
 * Ported from bav (https://github.com/bav-php/bav, WTFPL) by Markus Malkusch, checked against the Bundesbank's method document.
 *
 * Every Bundesbank method is one private method (mXX) built from a few shared primitives, so
 * the table of methods stays reviewable against the method document.
 */
final class AccountCheck {
	enum Result { VALID, INVALID, UNCHECKED }

	private static final int[] W21 = {2, 1};
	private static final int[] W371 = {3, 7, 1};
	private static final int[] W2_6 = {2, 3, 4, 5, 6};
	private static final int[] W2_7 = {2, 3, 4, 5, 6, 7};
	private static final int[] W2_8 = {2, 3, 4, 5, 6, 7, 8};
	private static final int[] W2_9 = {2, 3, 4, 5, 6, 7, 8, 9};
	private static final int[] W2_10 = {2, 3, 4, 5, 6, 7, 8, 9, 10};

	/* Rows of the iterated transformation of methods 27, 29 and 69 (second part). */
	private static final int[][] TRANSFORM = {
		{0, 1, 5, 9, 3, 7, 4, 8, 2, 6},
		{0, 1, 7, 6, 9, 8, 3, 2, 5, 4},
		{0, 1, 8, 4, 6, 2, 9, 5, 7, 3},
		{0, 1, 2, 3, 4, 5, 6, 7, 8, 9}
	};

	private AccountCheck() {
	}

	/**
	 * @param method two-character Bundesbank method code ("00" to "E4")
	 * @param bankCode eight-digit bank code; only the ESER methods (52, 53, B6, C0) read it
	 * @param account up to ten digits, padded on the left with zeros like the Bundesbank does
	 */
	static Result check(String method, String bankCode, String account) {
		if (method == null || account == null || method.equals("09")) {
			return Result.UNCHECKED;
		}
		if (!knownMethod(method)) {
			return Result.UNCHECKED;
		}
		if (account.length() == 0 || account.length() > 10) {
			return Result.INVALID;
		}
		int[] a = new int[10];
		int pad = 10 - account.length();
		boolean nonZero = false;
		for (int i = 0; i < account.length(); i++) {
			char c = account.charAt(i);
			if (c < '0' || c > '9') {
				return Result.INVALID;
			}
			a[pad + i] = c - '0';
			nonZero |= c != '0';
		}
		if (!nonZero) {
			return Result.INVALID;
		}
		return dispatch(method, bankCode, a) ? Result.VALID : Result.INVALID;
	}

	private static boolean knownMethod(String method) {
		return KNOWN.contains(method);
	}

	/* Bundesbank has no method 12; keep this list in sync with dispatch(). */
	private static final java.util.Set<String> KNOWN = new java.util.HashSet<>(java.util.Arrays.asList((
		"00 01 02 03 04 05 06 07 08 10 11 13 14 15 16 17 18 19 20 21 22 23 24 25 26 27 28 29 30 31 32 33 34 35 36 37 38 39 "
		+ "40 41 42 43 44 45 46 47 48 49 50 51 52 53 54 55 56 57 58 59 60 61 62 63 64 65 66 67 68 69 70 71 72 73 74 75 76 77 "
		+ "78 79 80 81 82 83 84 85 86 87 88 89 90 91 92 93 94 95 96 97 98 99 "
		+ "A0 A1 A2 A3 A4 A5 A6 A7 A8 A9 B0 B1 B2 B3 B4 B5 B6 B7 B8 B9 C0 C1 C2 C3 C4 C5 C6 C7 C8 C9 "
		+ "D0 D1 D2 D3 D4 D5 D6 D7 D8 D9 E0 E1 E2 E3 E4").split(" ")));

	private static boolean dispatch(String method, String bank, int[] a) {
		switch (method) {
			case "00": return m00(a);
			case "01": return m01(a);
			case "02": return m02(a);
			case "03": return m03(a);
			case "04": return m04(a);
			case "05": return m05(a);
			case "06": return m06(a);
			case "07": return m07(a);
			case "08": return m08(a);
			case "10": return m10(a);
			case "11": return m11(a);
			case "13": return m13(a);
			case "14": return m14(a);
			case "15": return m15(a);
			case "16": return m16(a);
			case "17": return m17(a);
			case "18": return m18(a);
			case "19": return m19(a);
			case "20": return m20(a);
			case "21": return m21(a);
			case "22": return m22(a);
			case "23": return m23(a);
			case "24": return m24(a);
			case "25": return m25(a);
			case "26": return m26(a);
			case "27": return m27(a);
			case "28": return m28(a);
			case "29": return m29(a);
			case "30": return m30(a);
			case "31": return m31(a);
			case "32": return m32(a);
			case "33": return m33(a);
			case "34": return m34(a);
			case "35": return m35(a);
			case "36": return m36(a);
			case "37": return m37(a);
			case "38": return m38(a);
			case "39": return m39(a);
			case "40": return m40(a);
			case "41": return m41(a);
			case "42": return m42(a);
			case "43": return m43(a);
			case "44": return m44(a);
			case "45": return m45(a);
			case "46": return m46(a);
			case "47": return m47(a);
			case "48": return m48(a);
			case "49": return m49(a);
			case "50": return m50(a);
			case "51": return m51(a);
			case "52": return m52(bank, a, false);
			case "53": return m52(bank, a, true);
			case "54": return m54(a);
			case "55": return m55(a);
			case "56": return m56(a);
			case "57": return m57(a);
			case "58": return m58(a);
			case "59": return m59(a);
			case "60": return m60(a);
			case "61": return m61(a);
			case "62": return m62(a);
			case "63": return m63(a);
			case "64": return m64(a);
			case "65": return m65(a);
			case "66": return m66(a);
			case "67": return m67(a);
			case "68": return m68(a);
			case "69": return m69(a);
			case "70": return m70(a);
			case "71": return m71(a);
			case "72": return m72(a);
			case "73": return m73(a);
			case "74": return m74(a);
			case "75": return m75(a);
			case "76": return m76(a);
			case "77": return m77(a);
			case "78": return m78(a);
			case "79": return m79(a);
			case "80": return m80(a);
			case "81": return m81(a);
			case "82": return m82(a);
			case "83": return m83(a);
			case "84": return m84(a);
			case "85": return m85(a);
			case "86": return m86(a);
			case "87": return m87(a);
			case "88": return m88(a);
			case "89": return m89(a);
			case "90": return m90(a);
			case "91": return m91(a);
			case "92": return m92(a);
			case "93": return m93(a);
			case "94": return m94(a);
			case "95": return m95(a);
			case "96": return m96(a);
			case "97": return m97(a);
			case "98": return m98(a);
			case "99": return m99(a);
			case "A0": return mA0(a);
			case "A1": return mA1(a);
			case "A2": return mA2(a);
			case "A3": return mA3(a);
			case "A4": return mA4(a);
			case "A5": return mA5(a);
			case "A6": return mA6(a);
			case "A7": return mA7(a);
			case "A8": return mA8(a);
			case "A9": return mA9(a);
			case "B0": return mB0(a);
			case "B1": return mB1(a);
			case "B2": return mB2(a);
			case "B3": return mB3(a);
			case "B4": return mB4(a);
			case "B5": return mB5(a);
			case "B6": return mB6(bank, a);
			case "B7": return mB7(a);
			case "B8": return mB8(a);
			case "B9": return mB9(a);
			case "C0": return mC0(bank, a);
			case "C1": return mC1(a);
			case "C2": return mC2(a);
			case "C3": return mC3(a);
			case "C4": return mC4(a);
			case "C5": return mC5(a);
			case "C6": return mC6(a);
			case "C7": return mC7(a);
			case "C8": return mC8(a);
			case "C9": return mC9(a);
			case "D0": return mD0(a);
			case "D1": return mD1(a);
			case "D2": return mD2(a);
			case "D3": return mD3(a);
			case "D4": return mD4(a);
			case "D5": return mD5(a);
			case "D6": return mD6(a);
			case "D7": return mD7(a);
			case "D8": return mD8(a);
			case "D9": return mD9(a);
			case "E0": return mE0(a);
			case "E1": return mE1(a);
			case "E2": return mE2(a);
			case "E3": return mE3(a);
			case "E4": return mE4(a);
			default: return false;
		}
	}

	/* ---- primitives ---- */

	private static int[] w(int... weights) {
		return weights;
	}

	private static int crossSum(int n) {
		int sum = 0;
		for (int v = n; v > 0; v /= 10) {
			sum += v % 10;
		}
		return sum;
	}

	/* Walks from start to end (either direction); weights repeat from the first one at start. */
	private static int weightedSum(int[] a, int start, int end, int[] weights, boolean cross) {
		int step = end >= start ? 1 : -1;
		int sum = 0;
		int i = 0;
		for (int p = start; ; p += step, i++) {
			int term = a[p] * weights[i % weights.length];
			sum += cross ? crossSum(term) : term;
			if (p == end) {
				break;
			}
		}
		return sum;
	}

	/* Remainder complement as a single digit; a complement equal to the divisor or 10 gives 0. */
	private static int complementDigit(int sum, int divisor) {
		int r = divisor - sum % divisor;
		return (r == divisor ? 0 : r) % 10;
	}

	private static boolean mod(int[] a, int start, int end, int[] weights, boolean cross, int divisor, int check) {
		return complementDigit(weightedSum(a, start, end, weights, cross), divisor) == a[check];
	}

	/* Modulus 10 with cross sums (method 00 family), positions 8 down to end. */
	private static boolean c10(int[] a, int[] weights, int end) {
		return mod(a, 8, end, weights, true, 10, 9);
	}

	/* Modulus 10 without cross sums (method 01 family). */
	private static boolean p10(int[] a, int[] weights, int end) {
		return mod(a, 8, end, weights, false, 10, 9);
	}

	/* Modulus 11, a complement of 10 becomes 0 (method 06 family). */
	private static boolean n11(int[] a, int[] weights, int end) {
		return mod(a, 8, end, weights, false, 11, 9);
	}

	/* Modulus 7 (variants of several chained methods). */
	private static boolean n7(int[] a, int[] weights, int end) {
		return mod(a, 8, end, weights, false, 7, 9);
	}

	/* Modulus 11 where a complement of 10 makes the number unusable (method 02 family). */
	private static boolean s11(int[] a, int[] weights, int end) {
		int r = 11 - weightedSum(a, 8, end, weights, false) % 11;
		if (r == 11) {
			r = 0;
		}
		return r != 10 && r == a[9];
	}

	private static String trimmed(int[] a) {
		StringBuilder sb = new StringBuilder();
		for (int d : a) {
			if (sb.length() > 0 || d != 0) {
				sb.append(d);
			}
		}
		return sb.toString();
	}

	private static int length(int[] a) {
		return trimmed(a).length();
	}

	private static long value(int[] a) {
		long v = 0;
		for (int d : a) {
			v = v * 10 + d;
		}
		return v;
	}

	private static boolean between(int[] a, long lo, long hi) {
		long v = value(a);
		return v >= lo && v <= hi;
	}

	private static int[] digits(String s) {
		int[] r = new int[s.length()];
		for (int i = 0; i < r.length; i++) {
			r[i] = s.charAt(i) - '0';
		}
		return r;
	}

	/* Left-pads digit text with zeros to ten positions; null when it does not fit. */
	private static int[] padded(String s) {
		if (s.length() > 10) {
			return null;
		}
		StringBuilder sb = new StringBuilder();
		for (int i = s.length(); i < 10; i++) {
			sb.append('0');
		}
		return digits(sb.append(s).toString());
	}

	/* Some methods retry with the account number shifted left by trailing zeros (short old accounts). */
	private static int[] shifted(int[] a, String suffix) {
		return padded(trimmed(a) + suffix);
	}

	private static boolean transformation(int[] a) {
		int sum = 0;
		int i = 0;
		for (int p = 8; p >= 0; p--, i++) {
			sum += TRANSFORM[i % 4][a[p]];
		}
		return (10 - sum % 10) % 10 == a[9];
	}

	/* Method 00 over a number with a prefix constant, so it is longer than ten digits. */
	private static boolean longC10(int[] prefix, int[] a) {
		int[] b = new int[prefix.length + 9];
		System.arraycopy(prefix, 0, b, 0, prefix.length);
		System.arraycopy(a, 1, b, prefix.length, 9);
		return mod(b, b.length - 2, 0, W21, true, 10, b.length - 1);
	}

	/* ---- the methods ---- */

	private static boolean m00(int[] a) {
		return c10(a, W21, 0);
	}

	private static boolean m01(int[] a) {
		return p10(a, W371, 0);
	}

	private static boolean m02(int[] a) {
		return s11(a, W2_9, 0);
	}

	private static boolean m03(int[] a) {
		return p10(a, W21, 0);
	}

	private static boolean m04(int[] a) {
		return s11(a, W2_7, 0);
	}

	private static boolean m05(int[] a) {
		return p10(a, w(7, 3, 1), 0);
	}

	private static boolean m06(int[] a) {
		return n11(a, W2_7, 0);
	}

	private static boolean m07(int[] a) {
		return s11(a, W2_10, 0);
	}

	private static boolean m08(int[] a) {
		return value(a) < 60000 || c10(a, W21, 0);
	}

	private static boolean m10(int[] a) {
		return n11(a, W2_10, 0);
	}

	private static boolean m11(int[] a) {
		int r = 11 - weightedSum(a, 8, 0, W2_10, false) % 11;
		if (r == 11) {
			r = 0;
		} else if (r == 10) {
			r = 9;
		}
		return r == a[9];
	}

	private static boolean m13(int[] a) {
		if (mod(a, 6, 1, W21, true, 10, 7)) {
			return true;
		}
		int[] b = shifted(a, "00");
		return b != null && mod(b, 6, 1, W21, true, 10, 7);
	}

	private static boolean m14(int[] a) {
		return s11(a, W2_7, 3);
	}

	private static boolean m15(int[] a) {
		return n11(a, w(2, 3, 4, 5), 5);
	}

	/* A remainder of 1 is valid when the check digit equals the digit before it. */
	private static boolean mod11Equal(int[] a, int start, int end, int[] weights, int check) {
		int sum = weightedSum(a, start, end, weights, false);
		if (sum % 11 == 1) {
			return a[check] == a[check - 1];
		}
		return complementDigit(sum, 11) == a[check];
	}

	private static boolean m16(int[] a) {
		return mod11Equal(a, 8, 0, W2_7, 9);
	}

	private static boolean m17(int[] a) {
		int sum = weightedSum(a, 1, 6, w(1, 2), true);
		return sum != 0 && (10 - (sum - 1) % 11) % 10 == a[7];
	}

	private static boolean m18(int[] a) {
		return p10(a, w(3, 9, 7, 1), 0);
	}

	private static boolean m19(int[] a) {
		return n11(a, w(2, 3, 4, 5, 6, 7, 8, 9, 1), 0);
	}

	private static boolean m20(int[] a) {
		return n11(a, w(2, 3, 4, 5, 6, 7, 8, 9, 3), 0);
	}

	private static boolean m21(int[] a) {
		int sum = weightedSum(a, 8, 0, W21, true);
		while (sum >= 10) {
			sum = crossSum(sum);
		}
		return 10 - sum == a[9];
	}

	private static boolean m22(int[] a) {
		int sum = 0;
		int i = 0;
		for (int p = 8; p >= 0; p--, i++) {
			sum += (a[p] * (i % 2 == 0 ? 3 : 1)) % 10;
		}
		return (10 - sum % 10) % 10 == a[9];
	}

	private static boolean m23(int[] a) {
		return mod11Equal(a, 5, 0, W2_7, 6);
	}

	private static boolean m24(int[] a) {
		int p = 0;
		if (a[0] >= 3 && a[0] <= 6) {
			p = 1;
		} else if (a[0] == 9) {
			p = 3;
		}
		while (p < 10 && a[p] == 0) {
			p++;
		}
		int len = 10 - p;
		if (len < 2) {
			return false;
		}
		int sum = 0;
		int[] weights = w(1, 2, 3);
		for (int i = 0; i < len - 1; i++) {
			int wt = weights[i % 3];
			sum += (a[p + i] * wt + wt) % 11;
		}
		return sum % 10 == a[9];
	}

	private static boolean m25(int[] a) {
		int r = 11 - weightedSum(a, 8, 0, W2_9, false) % 11;
		if (r == 10) {
			r = 0;
			if (a[1] != 8 && a[1] != 9) {
				return false;
			}
		} else if (r == 11) {
			r = 0;
		}
		return r == a[9];
	}

	private static boolean m26(int[] a) {
		int[] b = a;
		if (a[0] == 0 && a[1] == 0) {
			/* The two leading zeros are dropped without re-padding, so the digits move left. */
			b = new int[] {a[2], a[3], a[4], a[5], a[6], a[7], a[8], a[9], 0, 0};
		}
		return mod(b, 6, 0, W2_7, false, 11, 7);
	}

	private static boolean m27(int[] a) {
		return value(a) <= 999999999L ? c10(a, W21, 0) : transformation(a);
	}

	private static boolean m28(int[] a) {
		return mod(a, 6, 0, W2_8, false, 11, 7);
	}

	private static boolean m29(int[] a) {
		return transformation(a);
	}

	private static boolean m30(int[] a) {
		return mod(a, 0, 8, w(2, 0, 0, 0, 0, 1, 2, 1, 2), false, 10, 9);
	}

	private static boolean m31(int[] a) {
		int r = weightedSum(a, 8, 0, w(9, 8, 7, 6, 5, 4, 3, 2, 1), false) % 11;
		return r != 10 && r == a[9];
	}

	private static boolean m32(int[] a) {
		return n11(a, W2_7, 3);
	}

	private static boolean m33(int[] a) {
		return n11(a, W2_6, 4);
	}

	private static boolean m34(int[] a) {
		return mod(a, 6, 0, w(2, 4, 8, 5, 10, 9, 7), false, 11, 7);
	}

	private static boolean m35(int[] a) {
		int r = weightedSum(a, 8, 0, W2_10, false) % 11;
		if (r == 10) {
			return a[9] == a[8];
		}
		return r == a[9];
	}

	private static boolean m36(int[] a) {
		return n11(a, w(2, 4, 8, 5), 5);
	}

	private static boolean m37(int[] a) {
		return n11(a, w(2, 4, 8, 5, 10), 4);
	}

	private static boolean m38(int[] a) {
		return n11(a, w(2, 4, 8, 5, 10, 9), 3);
	}

	private static boolean m39(int[] a) {
		return n11(a, w(2, 4, 8, 5, 10, 9, 7), 2);
	}

	private static boolean m40(int[] a) {
		return n11(a, w(2, 4, 8, 5, 10, 9, 7, 3, 6), 0);
	}

	private static boolean m41(int[] a) {
		return c10(a, W21, a[3] == 9 ? 3 : 0);
	}

	private static boolean m42(int[] a) {
		return n11(a, W2_9, 1);
	}

	private static boolean m43(int[] a) {
		return p10(a, w(1, 2, 3, 4, 5, 6, 7, 8, 9), 0);
	}

	private static boolean m44(int[] a) {
		return n11(a, w(2, 4, 8, 5, 10), 4);
	}

	/* Numbers with a 0 first, a 1 fifth or 48 first carry no check digit (48 added by the Bundesbank in 2018). */
	private static boolean m45(int[] a) {
		return a[0] == 0 || a[4] == 1 || (a[0] == 4 && a[1] == 8) || c10(a, W21, 0);
	}

	private static boolean m46(int[] a) {
		return mod(a, 6, 2, W2_6, false, 11, 7);
	}

	private static boolean m47(int[] a) {
		return mod(a, 7, 3, W2_6, false, 11, 8);
	}

	private static boolean m48(int[] a) {
		return mod(a, 7, 2, W2_7, false, 11, 8);
	}

	private static boolean m49(int[] a) {
		return m00(a) || m01(a);
	}

	private static boolean m50(int[] a) {
		if (mod(a, 5, 0, W2_7, false, 11, 6)) {
			return true;
		}
		int[] b = shifted(a, "000");
		return b != null && mod(b, 5, 0, W2_7, false, 11, 6);
	}

	/* The 51 variant for account numbers with a 9 in the third position; shared by several chains. */
	private static boolean exception51(int[] a) {
		return n11(a, W2_8, 2) || n11(a, W2_10, 0);
	}

	private static boolean m51(int[] a) {
		if (a[2] == 9) {
			return exception51(a);
		}
		return n11(a, W2_7, 3)
			|| n11(a, W2_6, 4)
			|| c10(a, W21, 3)
			|| (a[9] < 7 && n7(a, W2_6, 4));
	}

	/*
	 * Methods 52 and 53 turn the account number plus the bank code into an ESER number, which
	 * the Bundesbank describes for the former East German savings banks.
	 */
	private static boolean m52(String bank, int[] a, boolean nine) {
		if (a[0] == 9) {
			return m20(a);
		}
		if (bank == null || bank.length() != 8 || bank.charAt(3) != '5') {
			return false;
		}
		String t = trimmed(a);
		String eser;
		int checkPos = 5;
		if (!nine) {
			if (t.length() != 8) {
				return false;
			}
			String blzPart = stripZeros(bank.substring(4));
			if (blzPart.isEmpty()) {
				return false;
			}
			checkPos = 5 - (4 - blzPart.length());
			eser = blzPart + t.charAt(0) + t.charAt(1) + stripZeros(t.substring(2));
		} else {
			if (t.length() != 9) {
				return false;
			}
			eser = bank.substring(4, 6) + t.charAt(1) + bank.charAt(7) + t.charAt(0) + t.charAt(2)
				+ stripZeros(t.substring(3));
		}
		int[] e = digits(eser);
		for (int d : e) {
			if (d < 0 || d > 9) {
				return false;
			}
		}
		if (checkPos >= e.length) {
			return false;
		}
		int[] weights = w(2, 4, 8, 5, 10, 9, 7, 3, 6, 1, 2, 4);
		int sum = 0;
		int checkWeight = 0;
		for (int p = e.length - 1, i = 0; p >= 0; p--, i++) {
			if (p == checkPos) {
				checkWeight = weights[i % weights.length];
			} else {
				sum += e[p] * weights[i % weights.length];
			}
		}
		return (sum % 11 + checkWeight * e[checkPos]) % 11 == 10;
	}

	private static String stripZeros(String s) {
		int i = 0;
		while (i < s.length() && s.charAt(i) == '0') {
			i++;
		}
		return s.substring(i);
	}

	private static boolean m54(int[] a) {
		int r = 11 - weightedSum(a, 8, 2, w(2, 3, 4, 5, 6, 7, 2), false) % 11;
		return a[0] == 4 && a[1] == 9 && r == a[9];
	}

	private static boolean m55(int[] a) {
		return n11(a, w(2, 3, 4, 5, 6, 7, 8, 7, 8), 0);
	}

	private static boolean m56(int[] a) {
		int r = 11 - weightedSum(a, 8, 0, W2_7, false) % 11;
		if (a[0] == 9 && r >= 10) {
			r -= 3;
		}
		return r == a[9];
	}

	private static boolean m57(int[] a) {
		int first = a[0] * 10 + a[1];
		int mode;
		if (first == 0) {
			mode = 0;
		} else if (first == 51 || first == 55 || first == 61 || first == 64 || first == 65 || first == 66
			|| first == 70 || first == 88 || first == 94 || first == 95 || (first >= 73 && first <= 82)) {
			mode = 1;
		} else if (first == 40 || first == 50 || first == 91 || first == 99) {
			mode = 3;
		} else if (first >= 1 && first <= 31) {
			mode = 4;
		} else {
			mode = 2;
		}
		switch (mode) {
			case 1: {
				int six = (int) (value(a) / 10000);
				if (six == 777777 || six == 888888) {
					return true;
				}
				return mod(a, 0, 8, w(1, 2), true, 10, 9);
			}
			case 2:
				return mod(a, 0, 9, w(1, 2, 0, 1, 2, 1, 2, 1, 2, 1), true, 10, 2);
			case 3:
				return true;
			case 4: {
				int month = a[2] * 10 + a[3];
				int tail = a[6] * 100 + a[7] * 10 + a[8];
				return value(a) == 185125434L || (month >= 1 && month <= 12 && tail <= 500);
			}
			default:
				return false;
		}
	}

	private static boolean m58(int[] a) {
		return length(a) >= 6 && s11(a, w(2, 3, 4, 5, 6), 4);
	}

	private static boolean m59(int[] a) {
		return length(a) < 9 || c10(a, W21, 0);
	}

	private static boolean m60(int[] a) {
		return c10(a, W21, 2);
	}

	private static boolean m61(int[] a) {
		if (a[8] == 8) {
			return mod(a, 0, 9, w(2, 1, 2, 1, 2, 1, 2, 0, 1, 2), true, 10, 7);
		}
		return mod(a, 0, 6, W21, true, 10, 7);
	}

	private static boolean m62(int[] a) {
		return mod(a, 6, 2, W21, true, 10, 7);
	}

	private static boolean m63(int[] a) {
		if (a[0] == 0 && mod(a, 6, 1, W21, true, 10, 7)) {
			return true;
		}
		if (a[0] != 0 || a[1] != 0 || a[2] != 0) {
			return false;
		}
		int[] b = shifted(a, "00");
		return b != null && b[0] == 0 && mod(b, 6, 1, W21, true, 10, 7);
	}

	private static boolean m64(int[] a) {
		return mod(a, 0, 5, w(9, 10, 5, 8, 4, 2), false, 11, 6);
	}

	private static boolean m65(int[] a) {
		return mod(a, 0, a[8] == 9 ? 9 : 6, w(2, 1, 2, 1, 2, 1, 2, 0, 1, 2), true, 10, 7);
	}

	private static boolean m66(int[] a) {
		int sum = weightedSum(a, 8, 1, w(2, 3, 4, 5, 6, 0, 0, 7), false);
		if (a[1] == 9) {
			return true;
		}
		return a[0] == 0 && (11 - sum % 11) % 10 == a[9];
	}

	private static boolean m67(int[] a) {
		return mod(a, 6, 0, W21, true, 10, 7);
	}

	private static boolean m68(int[] a) {
		int len = length(a);
		switch (len) {
			case 10:
				return a[3] == 9 && c10(a, W21, 3);
			case 9:
				if (value(a) >= 400000000L && value(a) <= 499999999L) {
					return false;
				}
				return m68Chain(a);
			case 6:
			case 7:
			case 8:
				return m68Chain(a);
			default:
				return false;
		}
	}

	private static boolean m68Chain(int[] a) {
		return c10(a, W21, 0) || mod(a, 8, 0, w(2, 1, 2, 1, 2, 0, 0, 1), true, 10, 9);
	}

	private static boolean m69(int[] a) {
		if (between(a, 9300000000L, 9399999999L)) {
			return true;
		}
		return (!between(a, 9700000000L, 9799999999L) && m28(a)) || transformation(a);
	}

	private static boolean m70(int[] a) {
		boolean skip = a[3] == 5 || a[3] * 10 + a[4] == 69;
		int sum = 0;
		int i = 0;
		for (int p = 8; p >= 0; p--, i++) {
			if (p <= 2 && skip) {
				continue;
			}
			sum += a[p] * W2_7[i % 6];
		}
		return complementDigit(sum, 11) == a[9];
	}

	private static boolean m71(int[] a) {
		int r = 11 - weightedSum(a, 1, 6, w(6, 5, 4, 3, 2, 1), false) % 11;
		if (r >= 10) {
			r = 11 - r;
		}
		return r == a[9];
	}

	private static boolean m72(int[] a) {
		return c10(a, W21, 3);
	}

	private static boolean m73(int[] a) {
		if (a[2] == 9) {
			return exception51(a);
		}
		return c10(a, W21, 3) || c10(a, W21, 4) || mod(a, 8, 4, W21, true, 7, 9);
	}

	/* The Bundesbank's variant 2 (method 04) is missing in bav; its documented test numbers need it. */
	private static boolean m74(int[] a) {
		if (c10(a, W21, 0)) {
			return true;
		}
		if (length(a) == 6) {
			int sum = weightedSum(a, 8, 0, W21, true);
			int nextHalfDecade = (sum + 5) / 10 * 10 + 5;
			if ((nextHalfDecade - sum) % 10 == a[9]) {
				return true;
			}
		}
		return m04(a);
	}

	private static boolean m75(int[] a) {
		String t = trimmed(a);
		if (t.length() < 6 || t.length() > 9) {
			return false;
		}
		if (t.length() == 9) {
			t = t.charAt(0) == '9' ? t.substring(1, 7) : t.substring(0, 6);
		}
		int[] b = padded(t);
		return length(b) > 0 && mod(b, 4, 8, W21, true, 10, 9);
	}

	private static boolean m76(int[] a) {
		return m76Base(a) || (shifted(a, "00") != null && m76Base(shifted(a, "00")));
	}

	private static boolean m76Base(int[] a) {
		int sum = 0;
		for (int p = 6, i = 0; p >= 1; p--, i++) {
			sum += a[p] * (i + 2);
		}
		int first = a[0];
		boolean firstOk = first == 0 || first == 4 || first == 6 || first == 7 || first == 8 || first == 9;
		int r = sum % 11;
		return firstOk && r != 10 && r == a[7];
	}

	private static boolean m77(int[] a) {
		return weightedSum(a, 9, 5, w(1, 2, 3, 4, 5), false) % 11 == 0
			|| weightedSum(a, 9, 5, w(5, 4, 3, 4, 5), false) % 11 == 0;
	}

	private static boolean m78(int[] a) {
		return length(a) == 8 || c10(a, W21, 0);
	}

	private static boolean m79(int[] a) {
		if (a[0] == 1 || a[0] == 2 || a[0] == 9) {
			return mod(a, 7, 0, W21, true, 10, 8);
		}
		if (a[0] == 0) {
			return false;
		}
		return c10(a, W21, 0);
	}

	private static boolean m80(int[] a) {
		if (a[2] == 9) {
			return exception51(a);
		}
		return c10(a, W21, 4) || mod(a, 8, 4, W21, true, 7, 9);
	}

	private static boolean m81(int[] a) {
		if (a[2] == 9) {
			return exception51(a);
		}
		return n11(a, W2_7, 3);
	}

	private static boolean m82(int[] a) {
		if (a[2] == 9 && a[3] == 9) {
			return n11(a, W2_10, 0);
		}
		return n11(a, W2_6, 4);
	}

	private static boolean m83(int[] a) {
		if (a[2] == 9 && a[3] == 9) {
			return n11(a, W2_8, 2);
		}
		return n11(a, W2_7, 3)
			|| n11(a, W2_6, 4)
			|| (a[9] < 7 && n7(a, W2_6, 4));
	}

	private static boolean m84(int[] a) {
		if (a[2] == 9) {
			return exception51(a);
		}
		return n11(a, W2_6, 4)
			|| n7(a, W2_6, 4)
			|| mod(a, 8, 4, W21, false, 10, 9);
	}

	private static boolean m85(int[] a) {
		if (a[2] == 9 && a[3] == 9) {
			return s11(a, W2_8, 2);
		}
		return n11(a, W2_7, 3)
			|| n11(a, W2_6, 4)
			|| (a[9] < 7 && n7(a, W2_6, 4));
	}

	private static boolean m86(int[] a) {
		if (a[2] == 9) {
			return exception51(a);
		}
		return c10(a, W21, 3) || n11(a, W2_7, 3);
	}

	private static boolean m87(int[] a) {
		if (a[2] == 9) {
			return exception51(a);
		}
		return m87a(a)
			|| n11(a, W2_6, 4)
			|| n7(a, W2_6, 4)
			|| n11(a, W2_7, 3);
	}

	/* Method 87 variant A: a table-driven walk, kept step by step as the Bundesbank describes it. */
	private static boolean m87a(int[] a) {
		int[] tab1 = {0, 4, 3, 2, 6};
		int[] tab2 = {7, 1, 5, 9, 8};
		int[] k = new int[11];
		for (int i = 0; i < 10; i++) {
			k[i + 1] = a[i];
		}
		int i = 4;
		while (i < 10 && k[i] == 0) {
			i++;
		}
		int c2 = i % 2;
		int d2 = 0;
		int a5 = 0;
		while (i < 10) {
			switch (k[i]) {
				case 0:
					k[i] = 5;
					break;
				case 1:
					k[i] = 6;
					break;
				case 5:
					k[i] = 10;
					break;
				case 6:
					k[i] = 1;
					break;
				default:
					break;
			}
			if (c2 == d2) {
				if (k[i] > 5) {
					if (c2 == 0 && d2 == 0) {
						c2 = 1;
						d2 = 1;
						a5 = a5 + 6 - (k[i] - 6);
					} else {
						c2 = 0;
						d2 = 0;
						a5 = a5 + k[i];
					}
				} else {
					if (c2 == 0 && d2 == 0) {
						c2 = 1;
					} else {
						c2 = 0;
					}
					a5 = a5 + k[i];
				}
			} else {
				if (k[i] > 5) {
					if (c2 == 0) {
						c2 = 1;
						d2 = 0;
						a5 = a5 - 6 + (k[i] - 6);
					} else {
						c2 = 0;
						d2 = 1;
						a5 = a5 - k[i];
					}
				} else {
					c2 = c2 == 0 ? 1 : 0;
					a5 = a5 - k[i];
				}
			}
			i++;
		}
		while (a5 < 0 || a5 > 4) {
			a5 += a5 > 4 ? -5 : 5;
		}
		int p = d2 == 0 ? tab1[a5] : tab2[a5];
		if (p == k[10]) {
			return true;
		}
		if (k[4] == 0) {
			p += p > 4 ? -5 : 5;
			return p == k[10];
		}
		return false;
	}

	private static boolean m88(int[] a) {
		return n11(a, W2_8, a[2] == 9 ? 2 : 3);
	}

	private static boolean m89(int[] a) {
		int len = length(a);
		if (len == 8 || len == 9) {
			return m10(a);
		}
		return len == 7 && mod(a, 8, 3, W2_7, true, 11, 9);
	}

	private static boolean m90(int[] a) {
		if (a[2] == 9) {
			return n11(a, W2_8, 2);
		}
		return n11(a, W2_7, 3)
			|| n11(a, W2_6, 4)
			|| (a[9] < 7 && n7(a, W2_6, 4))
			|| (a[9] != 9 && mod(a, 8, 4, W2_6, false, 9, 9))
			|| p10(a, W21, 4)
			|| n7(a, W21, 3);
	}

	private static boolean m91(int[] a) {
		return mod(a, 5, 0, W2_7, false, 11, 6)
			|| mod(a, 5, 0, w(7, 6, 5, 4, 3, 2), false, 11, 6)
			|| mod(a, 9, 0, w(2, 3, 4, 0, 5, 6, 7, 8, 9, 10), false, 11, 6)
			|| mod(a, 5, 0, w(2, 4, 8, 5, 10, 9), false, 11, 6);
	}

	private static boolean m92(int[] a) {
		return p10(a, W371, 3);
	}

	private static boolean m93(int[] a) {
		int[] b = a;
		if (a[0] != 0 || a[1] != 0 || a[2] != 0 || a[3] != 0) {
			b = new int[] {0, 0, 0, 0, a[0], a[1], a[2], a[3], a[4], a[5]};
		}
		return n11(b, W2_6, 4) || n7(b, W2_6, 4);
	}

	private static boolean m94(int[] a) {
		return c10(a, w(1, 2), 0);
	}

	private static boolean m95(int[] a) {
		return n11(a, W2_7, 0)
			|| between(a, 1, 1999999)
			|| between(a, 9000000, 25999999)
			|| between(a, 396000000, 499999999)
			|| between(a, 700000000, 799999999)
			|| between(a, 910000000, 989999999);
	}

	private static boolean m96(int[] a) {
		return m19(a) || c10(a, W21, 0) || between(a, 1300000, 99399999);
	}

	private static boolean m97(int[] a) {
		long n = value(a) / 10;
		return length(a) >= 5 && n % 11 == a[9];
	}

	private static boolean m98(int[] a) {
		return mod(a, 8, 2, w(3, 1, 7), false, 10, 9) || m32(a);
	}

	private static boolean m99(int[] a) {
		return n11(a, W2_7, 0) || between(a, 396000000, 499999999);
	}

	private static boolean mA0(int[] a) {
		return (a[0] == 0 && a[1] == 0 && a[2] == 0 && a[3] == 0 && a[4] == 0 && a[5] == 0 && a[6] == 0)
			|| n11(a, w(2, 4, 8, 5, 10, 0, 0, 0, 0), 0);
	}

	private static boolean mA1(int[] a) {
		int len = length(a);
		return (len == 8 || len == 10) && c10(a, w(2, 1, 2, 1, 2, 1, 2, 0, 0), 0);
	}

	private static boolean mA2(int[] a) {
		return m00(a) || m04(a);
	}

	private static boolean mA3(int[] a) {
		return m00(a) || m10(a);
	}

	private static boolean mA4(int[] a) {
		if (a[2] == 9 && a[3] == 9) {
			return n11(a, w(2, 3, 4, 5, 6, 0, 0, 0, 0), 4) || m93(a);
		}
		return n11(a, w(2, 3, 4, 5, 6, 7, 0, 0, 0), 3)
			|| n7(a, w(2, 3, 4, 5, 6, 7, 0, 0, 0), 3)
			|| m93(a);
	}

	private static boolean mA5(int[] a) {
		return m00(a) || (a[0] != 9 && m10(a));
	}

	private static boolean mA6(int[] a) {
		return a[1] == 8 ? m00(a) : m01(a);
	}

	private static boolean mA7(int[] a) {
		return m00(a) || m03(a);
	}

	private static boolean mA8(int[] a) {
		if (a[2] == 9) {
			return exception51(a);
		}
		return n11(a, W2_7, 3) || c10(a, W21, 3);
	}

	private static boolean mA9(int[] a) {
		return m01(a) || m06(a);
	}

	private static boolean mB0(int[] a) {
		if (length(a) != 10 || a[0] == 8) {
			return false;
		}
		int d = a[7];
		if (d == 1 || d == 2 || d == 3 || d == 6) {
			return true;
		}
		return m06(a);
	}

	/* The third variant (method 00) is missing in bav but required by the Bundesbank's test numbers. */
	private static boolean mB1(int[] a) {
		return m05(a) || m01(a) || m00(a);
	}

	private static boolean mB2(int[] a) {
		return a[0] <= 7 ? m02(a) : m00(a);
	}

	private static boolean mB3(int[] a) {
		return a[0] != 9 ? m32(a) : m06(a);
	}

	private static boolean mB4(int[] a) {
		return a[0] == 9 ? m00(a) : s11(a, W2_10, 0);
	}

	private static boolean mB5(int[] a) {
		return m05(a) || (a[0] < 8 && m00(a));
	}

	private static boolean mB6(String bank, int[] a) {
		boolean mode1 = a[0] != 0 || (a[1] == 2 && a[2] == 6 && a[3] == 9 && a[4] >= 1);
		return mode1 ? m20(a) : m52(bank, a, true);
	}

	private static boolean mB7(int[] a) {
		if (between(a, 1000000, 5999999) || between(a, 700000000, 899999999)) {
			return m01(a);
		}
		return true;
	}

	private static boolean mB8(int[] a) {
		if (m20(a) || m29(a)) {
			return true;
		}
		int two = a[0] * 10 + a[1];
		int three = two * 10 + a[2];
		return (two >= 51 && two <= 59) || (three >= 901 && three <= 910);
	}

	private static boolean mB9(int[] a) {
		if (a[0] != 0 || a[1] != 0) {
			return false;
		}
		if (a[2] != 0) {
			/* eight-digit number: weights 1, 3, 2 over positions 8 to 2 */
			int sum = 0;
			int[] weights = w(1, 3, 2);
			for (int p = 8, i = 0; p >= 2; p--, i++) {
				int wt = weights[i % 3];
				sum += (a[p] * wt + wt) % 11;
			}
			int r = sum % 10;
			return r == a[9] || (r + 5) % 10 == a[9];
		}
		if (a[3] == 0) {
			return false;
		}
		int r = weightedSum(a, 8, 3, w(1, 2, 3, 4, 5, 6), false) % 11;
		if (r == a[9]) {
			return true;
		}
		r += 5;
		if (r >= 10) {
			r -= 10;
		}
		return r == a[9];
	}

	private static boolean mC0(String bank, int[] a) {
		return (a[0] == 0 && a[1] == 0 && a[2] != 0 && m52(bank, a, false)) || m20(a);
	}

	private static boolean mC1(int[] a) {
		if (a[0] != 5) {
			return m17(a);
		}
		int sum = weightedSum(a, 0, 8, w(1, 2), true);
		return (10 - (sum - 1) % 11) % 10 == a[9];
	}

	/* The third variant (method 04) is missing in bav but required by the Bundesbank's test numbers. */
	private static boolean mC2(int[] a) {
		return m22(a) || m00(a) || m04(a);
	}

	private static boolean mC3(int[] a) {
		return a[0] != 9 ? m00(a) : m58(a);
	}

	private static boolean mC4(int[] a) {
		return a[0] != 9 ? m15(a) : m58(a);
	}

	private static boolean mC5(int[] a) {
		String t = trimmed(a);
		int first = t.isEmpty() ? 0 : t.charAt(0) - '0';
		switch (t.length()) {
			case 6:
			case 9:
				return first < 9 && m75(a);
			case 8:
				return first >= 3 && first <= 5;
			case 10:
				if (first == 1 || (first >= 4 && first <= 6) || first == 9) {
					return m29(a);
				}
				if (first == 3) {
					return m00(a);
				}
				return (a[0] == 7 && a[1] == 0) || (a[0] == 8 && a[1] == 5);
			default:
				return false;
		}
	}

	private static boolean mC6(int[] a) {
		int[][] prefixes = {
			{4, 4, 5, 1, 9, 7, 0}, {4, 4, 5, 1, 9, 8, 1}, {4, 4, 5, 1, 9, 9, 2},
			{4, 4, 5, 1, 9, 9, 3}, {4, 3, 4, 4, 9, 9, 2}, {4, 3, 4, 4, 9, 9, 0},
			{4, 3, 4, 4, 9, 9, 1}, {5, 4, 9, 9, 5, 7, 0}, {4, 4, 5, 1, 9, 9, 4},
			{5, 4, 9, 9, 5, 7, 9}
		};
		return longC10(prefixes[a[0]], a);
	}

	private static boolean mC7(int[] a) {
		return m63(a) || m06(a);
	}

	private static boolean mC8(int[] a) {
		return m00(a) || m04(a) || m07(a);
	}

	private static boolean mC9(int[] a) {
		return m00(a) || m07(a);
	}

	private static boolean mD0(int[] a) {
		return (a[0] == 5 && a[1] == 7) || m20(a);
	}

	private static boolean mD1(int[] a) {
		if (a[0] == 8) {
			return false;
		}
		return longC10(new int[] {4, 3, 6, 3, 3, 8, a[0]}, a);
	}

	private static boolean mD2(int[] a) {
		return m95(a) || m00(a) || m68(a);
	}

	private static boolean mD3(int[] a) {
		return m00(a) || m27(a);
	}

	private static boolean mD4(int[] a) {
		if (a[0] == 0) {
			return false;
		}
		int[] b = new int[16];
		int[] prefix = {4, 2, 8, 2, 5, 9};
		System.arraycopy(prefix, 0, b, 0, 6);
		System.arraycopy(a, 0, b, 6, 10);
		return mod(b, 14, 0, W21, true, 10, 15);
	}

	private static boolean mD5(int[] a) {
		if (a[2] == 9 && a[3] == 9) {
			return n11(a, w(2, 3, 4, 5, 6, 7, 8, 0, 0), 0);
		}
		int[] weights = w(2, 3, 4, 5, 6, 7, 0, 0, 0);
		return n11(a, weights, 0) || n7(a, weights, 0) || mod(a, 8, 0, weights, false, 10, 9);
	}

	private static boolean mD6(int[] a) {
		return m07(a) || m03(a) || m00(a);
	}

	private static boolean mD7(int[] a) {
		return weightedSum(a, 8, 0, W21, true) % 10 == a[9];
	}

	private static boolean mD8(int[] a) {
		if (a[0] != 0) {
			return m00(a);
		}
		return a[1] == 0 && a[2] >= 1;
	}

	private static boolean mD9(int[] a) {
		return m00(a) || m10(a) || m18(a);
	}

	private static boolean mE0(int[] a) {
		int sum = weightedSum(a, 8, 0, W21, true) + 7;
		return complementDigit(sum, 10) == a[9];
	}

	private static boolean mE1(int[] a) {
		int[] weights = w(1, 2, 3, 4, 5, 6, 11, 10, 9);
		int sum = 0;
		for (int p = 8, i = 0; p >= 0; p--, i++) {
			sum += (48 + a[p]) * weights[i % weights.length];
		}
		int r = sum % 11;
		return r != 10 && r == a[9];
	}

	private static boolean mE2(int[] a) {
		if (a[0] >= 6) {
			return false;
		}
		return longC10(new int[] {4, 3, 8, 3, 2, 0, a[0]}, a);
	}

	/* Variant 1 is method 00, variant 2 is method 21. */
	private static boolean mE3(int[] a) {
		return m00(a) || m21(a);
	}

	/* Variant 1 is method 02, variant 2 is method 00. */
	private static boolean mE4(int[] a) {
		return m02(a) || m00(a);
	}
}
