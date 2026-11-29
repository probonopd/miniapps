/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicam;

import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The headers the account endpoints check on every login request (TAPO-API.md, "Account"): the body's MD5, and an
 * HMAC-SHA1 over that MD5, a fixed timestamp, a nonce and the path. The key pair identifies the client application,
 * not a user, and opens nothing beyond what the user's own login allows.
 */
final class LoginSignature {
	static final String CLIENT = "TP-Link_Tapo_Android";
	static final String CLIENT_VERSION = "3.20.512";
	private static final String KEY_ID = "e37525375f8845999bcc56d5e6faa76d";
	private static final String KEY = "314bc6700b3140ca80bc655e527cb062";
	private static final String TIMESTAMP = "9999999999";
	private static final SecureRandom RANDOM = new SecureRandom();

	private LoginSignature() {
	}

	/** 32 random upper case hex digits: a terminal id, or a nonce. */
	static String randomId() {
		byte[] b = new byte[16];
		RANDOM.nextBytes(b);
		return hex(b, true);
	}

	/** Content-MD5 and X-Authorization for a POST of exactly {@code body} to {@code path}. */
	static Map<String, String> headers(String path, byte[] body, String nonce) {
		try {
			String md5 = Base64.encodeToString(MessageDigest.getInstance("MD5").digest(body), Base64.NO_WRAP);
			Mac hmac = Mac.getInstance("HmacSHA1");
			hmac.init(new SecretKeySpec(KEY.getBytes(StandardCharsets.US_ASCII), "HmacSHA1"));
			String signed = String.join("\n", md5, TIMESTAMP, nonce, path);
			String signature = hex(hmac.doFinal(signed.getBytes(StandardCharsets.UTF_8)), false);
			Map<String, String> h = new HashMap<>();
			h.put("Content-MD5", md5);
			h.put("X-Authorization", "Timestamp=" + TIMESTAMP + ", Nonce=" + nonce + ", AccessKey=" + KEY_ID
					+ ", Signature=" + signature);
			return h;
		} catch (GeneralSecurityException e) {
			// MD5 and HmacSHA1 are part of every Java runtime; without them no login can work at all.
			throw new IllegalStateException(e);
		}
	}

	private static String hex(byte[] bytes, boolean upper) {
		char[] out = new char[bytes.length * 2];
		for (int i = 0; i < bytes.length; i++) {
			out[2 * i] = Character.forDigit((bytes[i] >> 4) & 0xf, 16);
			out[2 * i + 1] = Character.forDigit(bytes[i] & 0xf, 16);
		}
		String s = new String(out);
		return upper ? s.toUpperCase(java.util.Locale.ROOT) : s;
	}
}
