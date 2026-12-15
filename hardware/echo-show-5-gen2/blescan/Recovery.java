/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

/**
 * When to restart Android's Bluetooth process: its stack once gave no answer at all to connection attempts to the
 * scale for days (2026-12-13 to 12-15), and only a restart of the process ended it. FAILURES sessions in a row with
 * no answer, and not again within MIN_GAP_MS of the last restart (also one from before the helper's own restart,
 * which follows every Bluetooth restart), so that a scale that is really gone cannot keep restarting Bluetooth.
 */
final class Recovery {
	static final int FAILURES = 2;
	static final long MIN_GAP_MS = 6 * 3600_000L;

	private int noAnswer;

	/** After a session: whether Bluetooth is to be restarted now. lastRestart: when it was last (0: never). */
	boolean afterSession(boolean stackGaveNoAnswer, long now, long lastRestart) {
		if (!stackGaveNoAnswer) {
			noAnswer = 0;
			return false;
		}
		noAnswer++;
		if (noAnswer < FAILURES || now - lastRestart < MIN_GAP_MS) {
			return false;
		}
		noAnswer = 0;
		return true;
	}
}
