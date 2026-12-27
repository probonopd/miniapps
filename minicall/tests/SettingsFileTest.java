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

	private static String login(String old, String login) throws IOException {
		return new String(SettingsFile.login(bytes(old), bytes(login)), StandardCharsets.UTF_8);
	}

	private static boolean loginRefused(String old, String login) {
		try {
			login(old, login);
			return false;
		} catch (IOException e) {
			return true;
		}
	}

	/** A new broker login replaces the old one and nothing else. */
	private static void loginChange() throws IOException {
		String old = "# notes\r\ndisplay-name=Echo\n# the broker\nmqtt-host=old.example\nmqtt-user=old\n"
				+ "mqtt-password=old#pw  # comment\nmqtt-topic=minicall/echo\n#mqtt-tls=off\ncontact=Oma=web:Oma\n";
		String next = "id=0123456789abcdef0123456789abcdef\nmqtt-host=new.example\nmqtt-port=8883\nmqtt-user=new\n"
				+ "mqtt-password=n=e#w\nmqtt-tls=on\n";
		String block = "mqtt-host=new.example\nmqtt-port=8883\nmqtt-user=new\nmqtt-password=n=e#w\nmqtt-tls=on\n";
		check("the login is replaced where it was, the rest stays byte for byte", login(old, next).equals(
				"# notes\r\ndisplay-name=Echo\n# the broker\n" + block
						+ "mqtt-topic=minicall/echo\n#mqtt-tls=off\ncontact=Oma=web:Oma\n"));
		check("the topic is not touched", SettingsFile.value(bytes(login(old, next)), "mqtt-topic").equals("minicall/echo"));
		check("the new password is read back whole",
				SettingsFile.value(bytes(login(old, next)), "mqtt-password").equals("n=e#w"));
		check("changing twice leaves one login", login(login(old, next), next).equals(login(old, next)));
		check("a login as the last line without a line break",
				login("display-name=x\nmqtt-host=h", next).equals("display-name=x\n" + block));
		check("the id is read", SettingsFile.value(bytes(next), "id").equals("0123456789abcdef0123456789abcdef"));
		check("half a login is refused", loginRefused(old, next.replace("mqtt-port=8883\n", "")));
		check("another setting in the login file is refused", loginRefused(old, next + "mqtt-topic=other\n"));
		check("settings without a broker are refused", loginRefused("display-name=x\n", next));
	}

	public static void main(String[] args) throws IOException {
		loginChange();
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
