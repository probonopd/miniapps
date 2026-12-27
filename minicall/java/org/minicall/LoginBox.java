/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicall;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * One key of this app for one new broker login from the owner's PC. The login reaches the app in a command line
 * (a broadcast sent with adb), which other programs may see, so it comes sealed: the PC and the app each make a
 * key pair for this one login, exchange the public halves, and the PC seals the login with what only the two can
 * work out (ECDH on P-256, SHA-256 of the shared secret and LABEL as the AES-256-GCM key; the box is the 12-byte
 * nonce and the sealed bytes). The public keys travel as X.509 SubjectPublicKeyInfo.
 */
final class LoginBox {
	private static final String LABEL = "minicall login 1";
	private static final int NONCE = 12;
	private final KeyPair pair;

	LoginBox() throws GeneralSecurityException {
		KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
		g.initialize(new ECGenParameterSpec("secp256r1"));
		pair = g.generateKeyPair();
	}

	/** This side's public key, for the PC. */
	byte[] publicKey() {
		return pair.getPublic().getEncoded();
	}

	/** What the PC sealed in box with its key pair, whose public half is peer. Refused: anything else. */
	byte[] open(byte[] peer, byte[] box) throws GeneralSecurityException {
		if (box.length <= NONCE) {
			throw new GeneralSecurityException("too short");
		}
		PublicKey theirs = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(peer));
		KeyAgreement a = KeyAgreement.getInstance("ECDH");
		a.init(pair.getPrivate());
		a.doPhase(theirs, true);
		MessageDigest d = MessageDigest.getInstance("SHA-256");
		d.update(a.generateSecret());
		byte[] key = d.digest(LABEL.getBytes(StandardCharsets.UTF_8));
		Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
		c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, Arrays.copyOf(box, NONCE)));
		return c.doFinal(box, NONCE, box.length - NONCE);
	}

	static String hex(byte[] b) {
		StringBuilder s = new StringBuilder();
		for (byte x : b) {
			s.append(String.format("%02x", x));
		}
		return s.toString();
	}

	static byte[] unhex(String s) throws GeneralSecurityException {
		if (s == null || s.length() % 2 != 0 || !s.matches("[0-9a-f]*")) {
			throw new GeneralSecurityException("not hex");
		}
		byte[] b = new byte[s.length() / 2];
		for (int i = 0; i < b.length; i++) {
			b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
		}
		return b;
	}
}
