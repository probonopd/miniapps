/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minidial;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** What minidial makes of the helper's answer on stdin: for checking photos of real invitations (test/read.sh). */
public final class Read {
	public static void main(String[] args) throws IOException {
		String text = Words.lines(new String(System.in.readAllBytes(), StandardCharsets.UTF_8));
		System.out.print(text);
		System.out.println("----");
		Invitation inv = Invitation.parse(text);
		System.out.println("vendor " + inv.vendor);
		for (Invitation.Phone p : inv.phones) {
			System.out.println("phone " + p.number + (p.tollFree ? " free" : "") + (p.oneTap != null ? " tap " + p.oneTap : "")
					+ " | " + p.label);
		}
		for (Invitation.Code c : inv.codes) {
			System.out.println("code " + c.kind + " " + c.digits + " rank " + c.rank);
		}
		String home = args.length > 0 ? args[0] : null;
		Invitation.Phone best = inv.best(home);
		if (best != null) {
			System.out.println("dial " + Dial.string(inv, best));
		}
	}
}
