/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.util.List;

/** IBAN structure per country: validation, lookalike reading, repair and group fixing. */
public final class IbanCountryTest {
	private static int passed;
	private static int failed;

	private static void check(boolean ok, String what) {
		if (ok) {
			passed++;
		} else {
			failed++;
			System.out.println("FAIL: " + what);
		}
	}

	/** Registry examples, one per country. */
	private static final String[] SAMPLES = { "AD1200012030200359100100", "AT611904300234573201",
			"BE68539007547034", "BG80BNBG96611020345678", "CH9300762011623852957", "CY17002001280000001200527600",
			"CZ6508000000192000145399", "DE89370400440532013000", "DK5000400440116243", "EE382200221020145685",
			"ES9121000418450200051332", "FI2112345600000785", "FO6264600001631634", "FR1420041010050500013M02606",
			"GB29NWBK60161331926819", "GB82WEST12345698765432", "GI75NWBK000000007099453", "GL8964710001000206",
			"GR1601101250000000012300695", "HR1210010051863000160", "HU42117730161111101800000000",
			"IE29AIBK93115212345678", "IS140159260076545510730339", "IT60X0542811101000000123456",
			"LI21088100002324013AA", "LT121000011101001000", "LU280019400644750000", "LV80BANK0000435195001",
			"MC5811222000010123456789030", "MT84MALT011000012345MTLCAST001S", "NL91ABNA0417164300",
			"NO9386011117947", "PL61109010140000071219812874", "PT50000201231234567890154",
			"RO49AAAA1B31007593840000", "SE4550000000058398257466", "SI56263300012039086",
			"SK3112000000198742637541", "SM86U0322509800000000270100", "VA59001123000012345678" };

	/** The lengths the SEPA countries had before the structure table: both must agree. */
	private static final String[] LENGTHS = { "AD24", "AT20", "BE16", "BG22", "CH21", "CY28", "CZ24", "DE22", "DK18",
			"EE20", "ES24", "FI18", "FR27", "GB22", "GI23", "GR27", "HR21", "HU28", "IE22", "IS26", "IT27", "LI21",
			"LT20", "LU20", "LV21", "MC27", "MT31", "NL18", "NO15", "PL28", "PT25", "RO24", "SE24", "SI19", "SK24",
			"SM27", "VA22" };

	/** The one IBAN found in the text, or null if not exactly one. */
	private static Iban.Found one(String text) {
		List<Iban.Found> l = Iban.find(text);
		return l.size() == 1 ? l.get(0) : null;
	}

	private static void expect(String text, String iban, boolean repaired) {
		Iban.Found f = one(text);
		check(f != null && f.iban.equals(iban) && f.repaired == repaired, "find(\"" + text + "\") = "
				+ (f == null ? "none/several" : f.iban + (f.repaired ? " repaired" : "")) + ", want " + iban
				+ (repaired ? " repaired" : ""));
	}

	private static void expectNone(String text, String forbidden) {
		for (Iban.Found f : Iban.find(text)) {
			check(!f.iban.equals(forbidden), "find(\"" + text + "\") accepted as read: " + f.iban);
		}
		check(true, "none");
	}

	/** The sample with the character at k replaced. */
	private static String with(String iban, int k, char c) {
		return iban.substring(0, k) + c + iban.substring(k + 1);
	}

	public static void main(String[] args) {
		for (String l : LENGTHS) {
			check(Iban.length(l.substring(0, 2)) == Integer.parseInt(l.substring(2)), "length " + l);
		}
		for (String s : SAMPLES) {
			check(Iban.valid(s), "valid " + s);
			check(Iban.valid(Iban.format(s).toLowerCase()), "valid formatted " + s);
			check(Iban.length(s.substring(0, 2)) == s.length(), "length of " + s);
			// A different check digit pair is never right; a letter where the structure wants a digit neither.
			check(!Iban.valid(with(s, 2, s.charAt(2) == '9' ? '8' : (char) (s.charAt(2) + 1))), "bad checksum " + s);
			expect("IBAN: " + Iban.format(s), s, false);
			expect(s, s, false);
		}
		check(!Iban.valid("AT61 1904 3002 3457 320"), "too short");
		check(!Iban.valid("AT61 19O4 3002 3457 3201"), "letter in digit position is not valid as is");
		check(!Iban.valid("NL91 4BNA 0417 1643 00"), "digit in letter position is not valid as is");

		// Digit positions: letters read as the digits they look like.
		expect("AT61 19O4 3002 3457 3201", "AT611904300234573201", false);
		expect("AT61 l9O4 3OO2 3457 32Ol", "AT611904300234573201", false);
		expect("BE68 5390 O754 7O34", "BE68539007547034", false);
		expect("ES91 2lOO O418 45O2 OOO5 l332", "ES9121000418450200051332", false);
		expect("PL61 1090 1O14 OOOO 0712 1981 2874", "PL61109010140000071219812874", false);
		// Letter positions: digits read as the letters they look like.
		expect("NL91 A8NA 0417 1643 00", "NL91ABNA0417164300", false);
		expect("NL91 ABNA O417 l643 OO", "NL91ABNA0417164300", false);
		expect("GB29 NW8K 6O16 1331 9268 19", "GB29NWBK60161331926819", false);
		expect("GB82 WEST 1234 5698 7654 32", "GB82WEST12345698765432", false);
		expect("IE29 A1BK 9311 5212 3456 78".replace("A1BK", "AIBK"), "IE29AIBK93115212345678", false);
		expect("IE29 A1BK 9311 5212 3456 78", "IE29AIBK93115212345678", false);
		expect("IT60 X054 28l1 1O10 0000 0123 456", "IT60X0542811101000000123456", false);
		// Alphanumeric positions are taken as read: a letter O there stays a letter.
		expect("FR14 2OO4 1O1O 0505 0001 3M02 6O6", "FR1420041010050500013M02606", false);
		// A letter O in an alphanumeric position stays a letter, so such a misread is repaired at most (flagged).
		for (Iban.Found g : Iban.find("FR14 2004 1010 0505 OOO1 3M02 606")) {
			check(g.repaired, "c position misread is not taken as read: " + g.iban);
		}
		// Not inside a longer word.
		check(Iban.find("XXAT611904300234573201").isEmpty(), "inside a word");

		// One wrong digit: repaired to the right one, or rejected; never accepted as read.
		String at = "AT611904300234573201";
		String wrong = with(at, 8, '8'); // 0 read as 8
		Iban.Found f = one(wrong);
		check(f != null && f.iban.equals(at) && f.repaired, "repairs 0 read as 8: " + (f == null ? null : f.iban));
		String bad = with(at, 8, '2'); // 0 read as 2 looks like nothing
		expectNone(bad, bad);
		check(!Iban.valid(bad), "bad is invalid");
		String nl = "NL91ABNA0417164300";
		f = one(with(nl, 8, '8').replace("NL91ABNA", "NL91ABNA")); // 0 as 8 inside the account number
		check(f != null && f.iban.equals(nl) && f.repaired, "repairs NL account digit: " + (f == null ? null : f.iban));
		String gb = "GB29NWBK60161331926819";
		f = one(Iban.format(with(gb, 9, '8'))); // 0 read as 8
		check(f != null && f.iban.equals(gb) && f.repaired, "repairs GB account digit: " + (f == null ? null : f.iban));
		// A letter position misread as another letter that looks alike.
		f = one(Iban.format(with(nl, 5, 'R'))); // B read as R
		check(f != null && f.iban.equals(nl) && f.repaired, "repairs NL bank letter: " + (f == null ? null : f.iban));

		// Groups of four with one stray or one lost character.
		expect("AT61 1904 3x002 3457 3201", at, true);
		expect("AT61 1904 3002 34X57 3201", at, true);
		expect("AT61 1904 3002 3457 320", at, true);
		expect("NL91 ABNA 0417 1643 0", nl, true);
		expect("NL91 ABNA 04x17 1643 00", nl, true);
		expect("NL91 ABNA 0417 1643 00", nl, false);

		// German behavior as before.
		expect("IBAN: DE89 37O4 OO44 O532 Ol3O OO", "DE89370400440532013000", false);
		expect("DEO89 3704 0044 0532 0130 00", "DE89370400440532013000", true);
		expect("IBAN: DF89 3704 0044 0532 0130 00", "DE89370400440532013000", false);
		expect("0E89 3704 0044 0532 0130 00", "DE89370400440532013000", false);
		expect("DE89 3704 0044 0532 0130 0", "DE89370400440532013000", true);
		expect("DE89 3704 0044 05x32 0130 00", "DE89370400440532013000", true);

		System.out.println(passed + " passed, " + failed + " failed");
		if (failed > 0) {
			System.exit(1);
		}
	}
}
