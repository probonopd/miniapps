/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicall;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Adding contacts must never lose or change what is there. Usage: SettingsFileTest DIR (for a scratch file). */
final class SettingsFileTest {
	private static final String OLD = "# my notes\r\ndisplay-name=Moto\n\nmqtt-password=a#b=c  # broker\nsip-user=x\n"
			+ "unknown-to-this-version=1\ncontact=Echo=mqtt:tv/a/call\ncontact=Oma=web:Oma\ntv=Bad=tv/b\n";

	private SettingsFileTest() {
	}

	private static byte[] bytes(String s) {
		return s.getBytes(StandardCharsets.UTF_8);
	}

	private static void check(String what, boolean ok) {
		if (!ok) throw new AssertionError(what);
		System.out.println("ok: " + what);
	}

	private static String add(String old, String extra) throws IOException {
		return new String(SettingsFile.add(bytes(old), bytes(extra)), StandardCharsets.UTF_8);
	}

	private static boolean refused(String extra) {
		try {
			add(OLD, extra);
			return false;
		} catch (IOException e) {
			return true;
		}
	}

	public static void main(String[] args) throws IOException {
		String tv = "contact=AI PONT=mqtt:tv/c/call\n";
		check("the old text stays, the contact goes behind it", add(OLD, tv).equals(OLD + tv));
		check("no line break at the end", add(OLD.trim(), tv).equals(OLD.trim() + "\n" + tv));
		check("adding again changes nothing", add(OLD + tv, tv).equals(OLD + tv));
		check("twice in one file is added once", add(OLD, tv + tv).equals(OLD + tv));
		check("comments in the added file are left out", add(OLD, "# x\n\n" + tv).equals(OLD + tv));
		check("a contact and a TV may share a name", add(OLD, "tv=Echo=tv/a\n").equals(OLD + "tv=Echo=tv/a\n"));
		check("another address for a name is refused", refused("contact=echo=mqtt:tv/other/call\n"));
		check("another password is refused", refused(tv + "mqtt-password=z\n"));
		check("a password with # and = is read whole",
				SettingsFile.lines(bytes(OLD)).get(1)[1].equals("a#b=c"));
		File f = new File(args[0], "minicall.conf");
		SettingsFile.write(f, bytes(OLD));
		SettingsFile.write(f, bytes(OLD + tv));
		check("the file is replaced whole", new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)
				.equals(OLD + tv) && !new File(f.getPath() + ".new").exists());
	}
}
