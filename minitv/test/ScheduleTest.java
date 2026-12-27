/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
package org.minitv;

import org.json.JSONObject;

/** Run with test.sh (org.json from the Android jar). */
public class ScheduleTest {
	static int failures;

	static void check(String what, boolean ok) {
		System.out.println((ok ? "ok   " : "FAIL ") + what);
		if (!ok) {
			failures++;
		}
	}

	static String problem(String entry) throws Exception {
		return Schedule.checkAction(new JSONObject(entry));
	}

	static final class Memory implements RadioRun.Store {
		String kept;

		public String load() {
			return kept;
		}

		public void save(String run) {
			kept = run;
		}
	}

	static final long MIN = 60000L, T0 = 1800000000000L;

	public static void main(String[] args) throws Exception {
		check("action: none is a message", Schedule.action(new JSONObject("{\"text\":\"a\"}")).equals(Schedule.MESSAGE));
		check("action: a message is not checked here", problem("{\"text\":\"a\"}") == null && problem("{\"action\":\"message\",\"text\":\"a\"}") == null);
		check("action: off", problem("{\"action\":\"off\"}") == null);
		check("action: unknown refused", "action message, radio or off".equals(problem("{\"action\":\"volume\"}")));
		check("action: not a text refused", problem("{\"action\":5}") != null);
		check("action: no text with an action", "text only with a message".equals(problem("{\"action\":\"off\",\"text\":\"x\"}")));
		check("radio: fine", problem("{\"action\":\"radio\",\"station\":\"s1\",\"station_name\":\"One\",\"minutes\":30}") == null);
		check("radio: needs a station", problem("{\"action\":\"radio\",\"minutes\":30}") != null
				&& problem("{\"action\":\"radio\",\"station\":\" \",\"minutes\":30}") != null);
		check("radio: minutes 1 to 1440", problem("{\"action\":\"radio\",\"station\":\"s1\"}") != null
				&& problem("{\"action\":\"radio\",\"station\":\"s1\",\"minutes\":0}") != null
				&& problem("{\"action\":\"radio\",\"station\":\"s1\",\"minutes\":1441}") != null
				&& problem("{\"action\":\"radio\",\"station\":\"s1\",\"minutes\":\"30\"}") != null
				&& problem("{\"action\":\"radio\",\"station\":\"s1\",\"minutes\":1440}") == null);
		check("radio: station_name a text", problem("{\"action\":\"radio\",\"station\":\"s1\",\"minutes\":5,\"station_name\":7}") != null);

		check("due: once a day", Schedule.due(420, 421, 60, 420) && !Schedule.due(420, 421, 60, 421) && !Schedule.due(420, 421, 60, 419));
		check("due: every 30 in a window, end outside", Schedule.due(600, 661, 30, 630) && Schedule.due(600, 661, 30, 660)
				&& !Schedule.due(600, 661, 30, 645) && !Schedule.due(600, 660, 30, 660));
		check("due: across midnight", Schedule.due(1380, 120, 60, 0) && Schedule.due(1380, 120, 60, 60) && !Schedule.due(1380, 120, 60, 120));
		check("due: whole day", Schedule.due(300, 300, 720, 1020) && !Schedule.due(300, 300, 720, 1021));
		check("due: broken times never", !Schedule.due(-1, 10, 1, 5) && !Schedule.due(5, -1, 1, 5));

		Memory m = new Memory();
		RadioRun r = new RadioRun(m);
		check("run: none at first", !r.active() && !r.finish(T0, "s1"));
		check("run: begin starts the station", r.begin("s1", 30, T0, "") && r.active() && m.kept != null && r.until() == T0 + 30 * MIN);
		r.playing("s9");
		check("run: the station the radio had before is passed on the way", r.active());
		r.playing("s1");
		check("run: not over before its end", !r.finish(T0 + 29 * MIN, "s1") && r.active());
		check("run: over at its end, the station is stopped", r.finish(T0 + 30 * MIN, "s1") && !r.active() && m.kept == null);
		check("run: stops once", !r.finish(T0 + 31 * MIN, "s1"));

		r.begin("s1", 30, T0, "");
		r.playing("s1");
		r.playing("s2");
		check("run: someone chose another station - nothing is stopped", !r.active() && m.kept == null && !r.finish(T0 + 30 * MIN, "s2"));
		r.playing("s1");
		check("run: and coming back to the station does not bring the run back", !r.finish(T0 + 30 * MIN, "s1"));

		r.begin("s1", 30, T0, "");
		r.playing("s1");
		r.playing("");
		check("run: a TV channel chosen ends it", !r.active());

		r.begin("s1", 30, T0, "");
		r.playing("s1");
		r.turnedOff();
		check("run: turned off meanwhile - turned on again later, nothing is stopped", !r.active() && !r.finish(T0 + 30 * MIN, "s1"));

		check("run: a station someone listens to is not taken over", !r.begin("s1", 30, T0, "s1") && !r.active());
		check("run: another station than the one playing is started", r.begin("s2", 10, T0, "s1"));
		r.playing("s2");
		check("run: a later entry for another station wins", r.begin("s3", 5, T0 + 2 * MIN, "s2") && r.station().equals("s3"));
		r.playing("s3");
		check("run: and the earlier end is forgotten", !r.finish(T0 + 6 * MIN, "s3") && r.finish(T0 + 7 * MIN, "s3"));

		r.begin("s1", 30, T0, "");
		r.playing("s1");
		check("run: a later entry for the same station moves the end, without starting it again", !r.begin("s1", 5, T0 + 10 * MIN, "s1"));
		r.playing("s2");
		check("run: the moved run still knows its station was heard", !r.active());
		r.begin("s1", 30, T0, "");
		r.playing("s1");
		r.begin("s1", 5, T0 + 10 * MIN, "s1");
		check("run: the moved end counts", r.finish(T0 + 15 * MIN, "s1"));

		r.begin("s1", 30, T0, "");
		RadioRun again = new RadioRun(m);
		check("run: survives a restart", again.active() && again.station().equals("s1") && again.until() == T0 + 30 * MIN);
		check("run: after a restart, still stopped at its end", !again.finish(T0 + 5 * MIN, "s1") && again.finish(T0 + 30 * MIN, "s1"));
		r = new RadioRun(m);
		check("run: and gone for the next start", !r.active());

		r.begin("s1", 30, T0, "");
		again = new RadioRun(m);
		check("run: the end passed while the app was away - stopped at once if the station plays again", again.finish(T0 + 600 * MIN, "s1"));
		r = new RadioRun(m);
		r.begin("s1", 30, T0, "");
		again = new RadioRun(m);
		check("run: ... and forgotten when something else plays", !again.finish(T0 + 600 * MIN, "") && !again.active() && m.kept == null);
		again.begin("s1", 30, T0, "");
		again = new RadioRun(m);
		again.playing("");
		check("run: after a restart on a TV channel the run waits for nothing that was heard", again.active());
		check("run: ... and stops nothing at its end", !again.finish(T0 + 30 * MIN, ""));

		r = new RadioRun(m);
		r.begin("s1", 30, T0, "");
		r.playing("s1");
		check("run: a clock set back before the start ends it", r.finish(T0 - MIN, "s1"));

		m.kept = "not json";
		boolean refused = false;
		try {
			new RadioRun(m);
		} catch (IllegalStateException e) {
			refused = true;
		}
		check("run: an unreadable one is an error", refused);

		if (failures > 0) {
			System.out.println(failures + " FAILED");
			System.exit(1);
		}
	}
}
