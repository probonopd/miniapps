/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import android.content.Context;
import android.content.SharedPreferences;

/** The payer's own name and IBAN, which the paper form asks for under "Kontoinhaber/Zahler". */
final class Settings {
	private Settings() {
	}

	private static SharedPreferences prefs(Context c) {
		return c.getSharedPreferences("payer", Context.MODE_PRIVATE);
	}

	static String payerName(Context c) {
		return prefs(c).getString("name", "");
	}

	static String payerIban(Context c) {
		return prefs(c).getString("iban", "");
	}

	static void setPayer(Context c, String name, String iban) {
		prefs(c).edit().putString("name", name.trim()).putString("iban", Iban.compact(iban)).apply();
	}
}
