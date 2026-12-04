/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.util.Locale;

/** BICs (ISO 9362): bank, country, location, optional branch. */
final class Bic {
	private Bic() {
	}

	static boolean valid(String s) {
		return s.toUpperCase(Locale.ROOT).matches("[A-Z]{4}[A-Z]{2}[A-Z2-9][A-NP-Z0-9]([A-Z0-9]{3})?");
	}

	/** The BIC's country, which must be the IBAN's. */
	static String country(String bic) {
		return bic.substring(4, 6).toUpperCase(Locale.ROOT);
	}
}
