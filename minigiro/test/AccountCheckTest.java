/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * Runs the account number cases of the file given as args[0]: lines of
 * METHOD;valid|invalid;ACCOUNT[;BANKCODE]. The cases come from the test data of bav
 * (https://github.com/bav-php/bav, WTFPL) and the Bundesbank's method document.
 *
 * Ported from bav (https://github.com/bav-php/bav, WTFPL) by Markus Malkusch, checked against the Bundesbank's method document.
 */
public final class AccountCheckTest {
	private AccountCheckTest() {
	}

	public static void main(String[] args) throws IOException {
		int passed = 0;
		int failed = 0;
		try (BufferedReader in = Files.newBufferedReader(Paths.get(args[0]), StandardCharsets.UTF_8)) {
			String line;
			while ((line = in.readLine()) != null) {
				line = line.trim();
				if (line.isEmpty() || line.startsWith("#")) {
					continue;
				}
				String[] f = line.split(";");
				String expected = f[1];
				String bank = f.length > 3 ? f[3] : "12345678";
				AccountCheck.Result got = AccountCheck.check(f[0], bank, f[2]);
				boolean ok = expected.equals("valid") ? got == AccountCheck.Result.VALID
					: got == AccountCheck.Result.INVALID;
				if (ok) {
					passed++;
				} else {
					failed++;
					System.out.println("FAIL " + f[0] + " " + f[2] + " " + expected + " " + got);
				}
			}
		}
		/* Methods that do not check at all must not claim a verdict. */
		String[][] special = {
			{"09", "1234567890", "UNCHECKED"},
			{"ZZ", "1234567890", "UNCHECKED"},
			{"00", "12a4567890", "INVALID"},
			{"00", "12345678901", "INVALID"},
			{"00", "0000000000", "INVALID"}
		};
		for (String[] c : special) {
			AccountCheck.Result got = AccountCheck.check(c[0], "12345678", c[1]);
			if (got.name().equals(c[2])) {
				passed++;
			} else {
				failed++;
				System.out.println("FAIL " + c[0] + " " + c[1] + " " + c[2] + " " + got);
			}
		}
		System.out.println(passed + " passed, " + failed + " failed");
		System.exit(failed == 0 ? 0 : 1);
	}
}
