/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicall;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;

/**
 * The app's side of a sealed login, for minitunnel's test of the PC's side (internal/client): the PC's public key
 * is the argument; it prints its own, and then for every box on stdin what was in it (hex), or "refused".
 */
final class LoginBoxPeer {
	private LoginBoxPeer() {
	}

	public static void main(String[] args) throws Exception {
		byte[] peer = LoginBox.unhex(args[0]);
		LoginBox box = new LoginBox();
		System.out.println(LoginBox.hex(box.publicKey()));
		BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
		for (String line = in.readLine(); line != null; line = in.readLine()) {
			try {
				System.out.println(LoginBox.hex(box.open(peer, LoginBox.unhex(line.trim()))));
			} catch (GeneralSecurityException e) {
				System.out.println("refused");
			}
		}
	}
}
