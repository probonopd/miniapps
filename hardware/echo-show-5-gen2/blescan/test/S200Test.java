/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

import java.util.Arrays;
import java.util.List;

/**
 * Host tests of the S200 session pieces, against vectors made with Python's hmac and cryptography (AESCCM) from the
 * reference project's public test token (no real device's).
 */
public final class S200Test {
	private static int failed;

	private static void check(boolean ok, String what) {
		System.out.println((ok ? "ok   " : "FAIL ") + what);
		if (!ok) {
			failed++;
		}
	}

	private static String hex(byte[] b) {
		return S200.MiBeaconHex.of(b);
	}

	public static void main(String[] args) throws Exception {
		byte[] token = MiBeacon.hex("00112233445566778899aabb");
		byte[] rand = MiBeacon.hex("000102030405060708090a0b0c0d0e0f");
		byte[] remote = MiBeacon.hex("101112131415161718191a1b1c1d1e1f");
		byte[] k = S200.Crypto.hkdf(token, S200.concat(rand, remote), "mible-login-info", 64);
		check(hex(k).equals("e5df0983fe4cba7691fd62dfc987e3c693adbc4327d0f8571456299ee83fe364"
				+ "1771c7b37dd5a347a401ddb4f7173f272ec39ef7cd4e945d5286c670bc2cbb31"), "HKDF mible-login-info");
		byte[] devKey = Arrays.copyOfRange(k, 0, 16);
		byte[] appKey = Arrays.copyOfRange(k, 16, 32);
		byte[] devIv = Arrays.copyOfRange(k, 32, 36);
		byte[] appIv = Arrays.copyOfRange(k, 36, 40);
		check(hex(S200.Crypto.hmac(devKey, S200.concat(remote, rand)))
				.equals("5a3323412e10f41fb05b603c5f74a301a91c1a35d29846f358876d8e28640e0d"), "remote info check");
		check(hex(S200.Crypto.hmac(appKey, S200.concat(rand, remote)))
				.equals("2cf423b81cd882acfc89a26bf3e7016a21fb0a711a1f26491d15f8e17ae08d1e"), "login info");

		byte[] hello = S200.Miot.encode(1, 0xF0, new byte[0]);
		check(hex(hello).equals("052001" + "00f0"), "hello message");
		byte[] nonce0 = S200.concat(appIv, MiBeacon.hex("0000000000000000"));
		check(hex(S200.Crypto.ccmEncrypt(appKey, nonce0, hello)).equals("2768765f0fa6e664b9"), "session encrypt");

		byte[] nonce5 = S200.concat(devIv, MiBeacon.hex("0000000005000000"));
		byte[] plain = S200.Crypto.ccmDecrypt(devKey, nonce5, MiBeacon.hex("edb0ca49a2197f4f3ef117bf0d57e706af"));
		check(plain != null && hex(plain).equals("0d200200060000010300011012"), "session decrypt");
		S200.Miot.Message m = S200.Miot.decode(plain);
		check(m.op == 6 && m.tid == 2 && m.status == 0 && Long.valueOf(18).equals(m.params.get(3)), "result: 18 stored");
		byte[] bad = MiBeacon.hex("edb0ca49a2197f4f3ef117bf0d57e706ae");
		check(S200.Crypto.ccmDecrypt(devKey, nonce5, bad) == null, "a wrong tag is refused");

		// The reference's live weight event: p3 = 7000 (70.00 kg).
		S200.Miot.Message live = S200.Miot.decode(MiBeacon.hex("19200f0007050300030100011000020001100103000230581b"));
		check(live.op == 7 && live.siid == 5 && live.iid == 3 && Long.valueOf(7000).equals(live.params.get(3)),
				"event 5.3: " + live.params);

		// Get result for property 7.6 (battery), built from the Xiaomi app's parser: 1 property, siid 7, piid 6,
		// status 0, uint8 1 (low).
		S200.Miot.Message battery = S200.Miot.decode(MiBeacon.hex("0e2001000301070600000001100" + "1"));
		check(battery.op == 3 && battery.tid == 1 && battery.siid == 7 && Long.valueOf(1).equals(battery.params.get(6)),
				"get 7.6: " + battery.params);
		S200.Miot.Message refused = S200.Miot.decode(MiBeacon.hex("0b200200030107060001fc"));
		check(refused.params.isEmpty() && refused.status == 0xfc01, "failed get: status " + refused.status);

		// Set result for property 2.2 (clock): 1 property, siid 2, piid 2, status 0; and a refusal.
		S200.Miot.Message set = S200.Miot.decode(MiBeacon.hex("0b20030001010202000000"));
		check(set.op == 1 && set.tid == 3 && set.siid == 2 && set.status == 0, "set 2.2: status " + set.status);
		S200.Miot.Message setRefused = S200.Miot.decode(MiBeacon.hex("0b200300010102020001fc"));
		check(setRefused.status == 0xfc01, "set refused: status " + setRefused.status);

		// A made-up weigh-in broadcast in the S200's layout (frame control 0x5940, product 0x4C04, counter 1,
		// object 0x4E16): profile 0, 72.35 kg, scale time 1790000000.
		MiBeacon.Beacon b = MiBeacon.beacon(MiBeacon.hex("1416" + "95fe" + "4059" + "044c" + "01" + "164e09" + "00"
				+ "431c0000" + "803bb16a"));
		check(b != null && b.product == 0x4C04 && b.counter == 1 && b.object(S200.WEIGH_IN) != null,
				"weigh-in broadcast frame");
		S200.WeighIn bw = S200.WeighIn.broadcast(b.object(S200.WEIGH_IN));
		check(bw.weight == 7235 && bw.scaleTime == 1790000000L && bw.time == 1790000000L, "weigh-in broadcast value");
		MiBeacon.Beacon idle = MiBeacon.beacon(MiBeacon.hex("0816" + "95fe" + "1059" + "044c" + "01"));
		check(idle != null && idle.counter == 1 && idle.object(S200.WEIGH_IN) == null, "beacon without objects");

		// Bluetooth restarts: only after two sessions in a row without an answer, never twice within six hours.
		Recovery rec = new Recovery();
		long h = 3600_000L;
		check(!rec.afterSession(true, 100 * h, 0), "one failure: no restart");
		check(rec.afterSession(true, 100 * h, 0), "two failures: restart");
		check(!rec.afterSession(true, 101 * h, 100 * h) && !rec.afterSession(true, 102 * h, 100 * h),
				"not again within six hours");
		check(!rec.afterSession(false, 107 * h, 100 * h) && !rec.afterSession(true, 107 * h, 100 * h),
				"a success resets the count");
		check(rec.afterSession(true, 107 * h, 100 * h), "after six hours, two failures again: restart");

		List<S200.WeighIn> r = S200.Miot.records("41,1,1,8025,0,1790000000_42,0,0,7260,2,1790000060");
		check(r.size() == 2 && r.get(0).weight == 8025 && r.get(1).flag == 2 && r.get(1).time == 1790000060,
				"stored records");

		// A scale whose clock was never set: times are seconds since its batteries went in; the newest is now.
		r = S200.Miot.records("1,0,0,8720,2,4660_2,0,0,8695,2,6078");
		S200.realTimes(r, 1796201900L);
		check(r.get(1).time == 1796201900L && r.get(0).time == 1796201900L - (6078 - 4660) && r.get(0).scaleTime == 4660,
				"unset scale clock: real times from the newest");
		r = S200.Miot.records("1,0,0,8720,2,1790000000");
		S200.realTimes(r, 1796201900L);
		check(r.get(0).time == 1790000000L, "a set scale clock is kept");

				S200.WeighIn f = S200.Miot.finished("0,0,8695,2,6078");
		check(f != null && f.weight == 8695 && f.flag == 2 && f.scaleTime == 6078, "finished weigh-in (event 5.4)");

				System.out.println(failed == 0 ? "all passed" : failed + " failed");
		System.exit(failed == 0 ? 0 : 1);
	}
}
