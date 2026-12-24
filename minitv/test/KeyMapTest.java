package org.minitv;

import java.io.BufferedReader;
import java.io.StringReader;

import android.view.KeyEvent;

/** Run with test.sh. What the lines of minitv-keys.conf make of a key. */
public class KeyMapTest {
	static int failures;

	/** Android's own lookup is native; the few names used here. */
	static int code(String name) {
		switch (name) {
		case "KEYCODE_MENU": return KeyEvent.KEYCODE_MENU;
		case "KEYCODE_INFO": return KeyEvent.KEYCODE_INFO;
		case "KEYCODE_BACK": return KeyEvent.KEYCODE_BACK;
		case "KEYCODE_PROG_BLUE": return KeyEvent.KEYCODE_PROG_BLUE;
		default: return KeyEvent.KEYCODE_UNKNOWN;
		}
	}

	static void check(String what, int got, int expected) {
		boolean ok = got == expected;
		System.out.println((ok ? "ok   " : "FAIL ") + what + " -> " + got + (ok ? "" : " (expected " + expected + ")"));
		if (!ok) failures++;
	}

	static KeyMap parse(String text) throws Exception {
		return KeyMap.parse(new BufferedReader(new StringReader(text)), KeyMapTest::code);
	}

	public static void main(String[] args) throws Exception {
		KeyMap none = parse("");
		check("without lines Menu stays", none.of(KeyEvent.KEYCODE_MENU, 139), KeyEvent.KEYCODE_MENU);
		check("without lines 1 stays", none.of(KeyEvent.KEYCODE_1, 0), KeyEvent.KEYCODE_1);

		KeyMap m = parse("# a comment\n\nKEYCODE_MENU = channel-list\nprog_blue=Radio # for the kitchen\nscan:240 = channel-up\n"
				+ "scan:131 = 7\nKEYCODE_INFO = none\n");
		check("a name", m.of(KeyEvent.KEYCODE_MENU, 139), KeyMap.CHANNEL_LIST);
		check("without KEYCODE_, any case, a comment behind", m.of(KeyEvent.KEYCODE_PROG_BLUE, 401), KeyMap.RADIO);
		check("a scan code", m.of(KeyEvent.KEYCODE_UNKNOWN, 240), KeyEvent.KEYCODE_CHANNEL_UP);
		check("the scan code before the name", m.of(KeyEvent.KEYCODE_MENU, 240), KeyEvent.KEYCODE_CHANNEL_UP);
		check("a digit", m.of(KeyEvent.KEYCODE_TV_TELETEXT, 131), KeyEvent.KEYCODE_7);
		check("none", m.of(KeyEvent.KEYCODE_INFO, 358), KeyMap.NOTHING);
		check("a key that is not named stays", m.of(KeyEvent.KEYCODE_DPAD_UP, 103), KeyEvent.KEYCODE_DPAD_UP);
		check("no problems", m.problems.size(), 0);

		KeyMap bad = parse("KEYCODE_BACK = radio\nscan:158 = none\nscan:0 = 1\nscan:x = 1\nNO_SUCH_KEY = 1\nKEYCODE_INFO = dance\n"
				+ "nonsense\nKEYCODE_MENU = info\n");
		check("Back cannot be taken away", bad.of(KeyEvent.KEYCODE_BACK, 0), KeyEvent.KEYCODE_BACK);
		check("nor by its scan code", bad.of(KeyEvent.KEYCODE_BACK, 158), KeyEvent.KEYCODE_BACK);
		check("a wrong line leaves its key alone", bad.of(KeyEvent.KEYCODE_INFO, 358), KeyEvent.KEYCODE_INFO);
		check("scan code 0 is no key", bad.of(KeyEvent.KEYCODE_1, 0), KeyEvent.KEYCODE_1);
		check("the line after wrong ones counts", bad.of(KeyEvent.KEYCODE_MENU, 139), KeyMap.INFO);
		check("problems reported", bad.problems.size(), 7);
		System.out.println(failures == 0 ? "all passed" : failures + " failed");
		System.exit(failures == 0 ? 0 : 1);
	}
}
