/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

import java.util.Arrays;

/** Host tests of the MiBeacon decryption, with a published AES-CCM vector and a made-up key (no real device's). */
public final class MiBeaconTest {
	private static int failed;

	private static void check(boolean ok, String what) {
		System.out.println((ok ? "ok   " : "FAIL ") + what);
		if (!ok) {
			failed++;
		}
	}

	private static String hex(byte[] b) {
		StringBuilder sb = new StringBuilder();
		for (byte x : b) {
			sb.append(String.format("%02x", x));
		}
		return sb.toString();
	}

	public static void main(String[] args) {
		// RFC 3610, packet vector #1: 13-byte nonce, 8-byte tag, 8 bytes of associated data.
		byte[] key = MiBeacon.hex("c0c1c2c3c4c5c6c7c8c9cacbcccdcecf");
		byte[] nonce = MiBeacon.hex("00000003020100a0a1a2a3a4a5");
		byte[] aad = MiBeacon.hex("0001020304050607");
		byte[] cipher = MiBeacon.hex("588c979a61c663d2f066d0c2c0f989806d5f6b61dac384");
		byte[] tag = MiBeacon.hex("17e8d12cfdf926e0");
		byte[] plain = MiBeacon.Ccm.decrypt(key, nonce, aad, cipher, tag);
		check(plain != null && hex(plain).equals("08090a0b0c0d0e0f101112131415161718191a1b1c1d1e"), "RFC 3610 vector 1");
		tag[0] ^= 1;
		check(MiBeacon.Ccm.decrypt(key, nonce, aad, cipher, tag) == null, "a wrong tag is refused");

		// A MiBeacon v5 frame, encrypted with Python's cryptography (AESCCM, 4-byte tag, associated data 0x11).
		MiBeacon mi = new MiBeacon(java.util.Collections.singletonList("101112131415161718191a1b1c1d1e1f"));
		byte[] address = MiBeacon.hex("a4c138112233");
		byte[] adv = MiBeacon.hex("02010615" + "1695fe" + "48584c0407" + "59dfaada36ff" + "010203" + "abd911c0");
		byte[] out = mi.decrypt(adv, address);
		check(hex(out).equals("0201060e" + "1695fe" + "40584c0407" + "064c02123400"), "frame decrypted: " + hex(out));
		MiBeacon other = new MiBeacon(java.util.Collections.singletonList("00112233445566778899aabbccddeeff"));
		check(Arrays.equals(other.decrypt(adv, address), adv), "a wrong key leaves it as it is");
		check(Arrays.equals(mi.decrypt(adv, MiBeacon.hex("a4c138112234")), adv), "another device's address: no fit");

		System.out.println(failed == 0 ? "all passed" : failed + " failed");
		System.exit(failed == 0 ? 0 : 1);
	}
}
