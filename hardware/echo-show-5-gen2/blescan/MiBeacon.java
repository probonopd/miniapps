/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * Decrypts Xiaomi MiBeacon v4/v5 advertisements (service data 0xFE95) with the devices' keys ("bindkeys"), here
 * in the helper because the nonce holds the device's full address, which nothing past the helper ever sees.
 *
 * A frame: frame control (2), product (2), counter (1), address (6, if bit 0x10), capability (1, if 0x20; then 2
 * more if its bit 0x20), then, if encrypted (0x08): the objects encrypted with AES-CCM, 3 bytes of extended
 * counter, a 4-byte tag. Nonce: the address as sent (reversed), product, counter, extended counter (12 bytes);
 * associated data the byte 0x11. Each key is tried on each encrypted frame; the tag tells the right one, so keys
 * need not be assigned to devices. A decrypted frame comes back with the encryption bit cleared, the plain objects
 * in place of the encrypted ones and no counter or tag: everything after it reads it like an unencrypted one.
 *
 * Keys come from minible's settings (never from the source or the repository) and are kept in KEYS, root's alone,
 * so that the log decrypts while the app is closed too.
 */
final class MiBeacon {
	static final File KEYS = new File("/data/minible/keys");
	private static final byte AAD = 0x11;

	private final List<byte[]> keys = new ArrayList<>();

	MiBeacon() {
		load();
	}

	/** With given keys and no file, for the tests. */
	MiBeacon(List<String> hexKeys) {
		for (String h : hexKeys) {
			keys.add(hex(h));
		}
	}

	/** Keys as hex, one per line in KEYS. */
	private void load() {
		keys.clear();
		if (!KEYS.exists()) {
			return;
		}
		try (FileInputStream in = new FileInputStream(KEYS)) {
			byte[] b = new byte[(int) KEYS.length()];
			int n = 0;
			while (n < b.length) {
				int r = in.read(b, n, b.length - n);
				if (r < 0) {
					break;
				}
				n += r;
			}
			for (String line : new String(b, 0, n, StandardCharsets.US_ASCII).split("\n")) {
				byte[] k = hex(line.trim());
				if (k != null && k.length == 16) {
					keys.add(k);
				}
			}
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	/** Replaces the keys (from minible); written to KEYS only when they changed, to spare the flash. */
	void setKeys(List<String> hexKeys) {
		List<byte[]> next = new ArrayList<>();
		StringBuilder file = new StringBuilder();
		for (String h : hexKeys) {
			byte[] k = hex(h.trim().toLowerCase());
			if (k == null || k.length != 16) {
				throw new IllegalArgumentException("a key is 32 hex digits");
			}
			next.add(k);
			file.append(h.trim().toLowerCase()).append('\n');
		}
		if (same(next)) {
			return;
		}
		try (FileOutputStream out = new FileOutputStream(KEYS)) {
			out.write(file.toString().getBytes(StandardCharsets.US_ASCII));
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
		if (!KEYS.setReadable(false, false) || !KEYS.setReadable(true, true) || !KEYS.setWritable(true, true)) {
			throw new IllegalStateException("cannot restrict " + KEYS);
		}
		keys.clear();
		keys.addAll(next);
	}

	private boolean same(List<byte[]> next) {
		if (next.size() != keys.size()) {
			return false;
		}
		for (int i = 0; i < next.size(); i++) {
			if (!Arrays.equals(next.get(i), keys.get(i))) {
				return false;
			}
		}
		return true;
	}

	/**
	 * The advertisement with its MiBeacon frame decrypted, or the advertisement itself if it has none, it is not
	 * encrypted, or no key fits. address: the device's 6 bytes in reading order.
	 */
	byte[] decrypt(byte[] adv, byte[] address) {
		if (keys.isEmpty()) {
			return adv;
		}
		int i = 0;
		while (i + 1 < adv.length) {
			int len = adv[i] & 0xff;
			if (len == 0 || i + 1 + len > adv.length) {
				return adv;
			}
			if ((adv[i + 1] & 0xff) == 0x16 && len >= 3 && (adv[i + 2] & 0xff) == 0x95 && (adv[i + 3] & 0xff) == 0xFE) {
				byte[] frame = Arrays.copyOfRange(adv, i + 4, i + 1 + len);
				byte[] plain = frame(frame, address);
				if (plain == null) {
					return adv;
				}
				byte[] out = new byte[adv.length - frame.length + plain.length];
				System.arraycopy(adv, 0, out, 0, i);
				out[i] = (byte) (len - frame.length + plain.length);
				out[i + 1] = 0x16;
				out[i + 2] = (byte) 0x95;
				out[i + 3] = (byte) 0xFE;
				System.arraycopy(plain, 0, out, i + 4, plain.length);
				System.arraycopy(adv, i + 1 + len, out, i + 4 + plain.length, adv.length - i - 1 - len);
				return out;
			}
			i += 1 + len;
		}
		return adv;
	}

	/** One frame decrypted with the first key whose tag fits, or null. */
	byte[] frame(byte[] f, byte[] address) {
		if (f.length < 5) {
			return null;
		}
		int control = (f[0] & 0xff) | (f[1] & 0xff) << 8;
		int version = control >> 12;
		if ((control & 0x08) == 0 || version < 4) {
			return null;
		}
		int head = 5;
		if ((control & 0x10) != 0) {
			head += 6;
		}
		if ((control & 0x20) != 0 && head < f.length) {
			head += (f[head] & 0x20) != 0 ? 3 : 1;
		}
		int encrypted = f.length - head - 7;
		if (encrypted <= 0) {
			return null;
		}
		byte[] nonce = new byte[12];
		for (int k = 0; k < 6; k++) {
			nonce[k] = address[5 - k];
		}
		nonce[6] = f[2];
		nonce[7] = f[3];
		nonce[8] = f[4];
		System.arraycopy(f, f.length - 7, nonce, 9, 3);
		byte[] cipher = Arrays.copyOfRange(f, head, head + encrypted);
		byte[] tag = Arrays.copyOfRange(f, f.length - 4, f.length);
		for (byte[] key : keys) {
			byte[] plain = Ccm.decrypt(key, nonce, new byte[] {AAD}, cipher, tag);
			if (plain != null) {
				byte[] out = new byte[head + plain.length];
				System.arraycopy(f, 0, out, 0, head);
				out[0] = (byte) (control & ~0x08);
				System.arraycopy(plain, 0, out, head, plain.length);
				return out;
			}
		}
		return null;
	}

	/**
	 * The product ID of the advertisement's MiBeacon frame and whether that frame, in the clear (unencrypted or
	 * decrypted), carries the given object; {-1, 0} without a frame.
	 */
	/** The plaintext MiBeacon frame of an advertisement: product, frame counter, objects. */
	static final class Beacon {
		final int control;
		final int product;
		final int counter;
		private final java.util.Map<Integer, byte[]> objects = new java.util.HashMap<>();

		Beacon(int control, int product, int counter) {
			this.control = control;
			this.product = product;
			this.counter = counter;
		}

		/** The value of an object, or null if the frame does not carry it. */
		byte[] object(int id) {
			return objects.get(id);
		}
	}

	/** The MiBeacon frame in an advertisement (already decrypted), or null; objects only if it is in plaintext. */
	static Beacon beacon(byte[] adv) {
		int i = 0;
		while (i + 1 < adv.length) {
			int len = adv[i] & 0xff;
			if (len == 0 || i + 1 + len > adv.length) {
				break;
			}
			if ((adv[i + 1] & 0xff) == 0x16 && len >= 8 && (adv[i + 2] & 0xff) == 0x95 && (adv[i + 3] & 0xff) == 0xFE) {
				byte[] f = Arrays.copyOfRange(adv, i + 4, i + 1 + len);
				int control = (f[0] & 0xff) | (f[1] & 0xff) << 8;
				Beacon b = new Beacon(control, (f[2] & 0xff) | (f[3] & 0xff) << 8, f[4] & 0xff);
				if ((control & 0x08) != 0 || (control & 0x40) == 0) {
					return b;
				}
				int j = 5;
				if ((control & 0x10) != 0) {
					j += 6;
				}
				if ((control & 0x20) != 0 && j < f.length) {
					j += (f[j] & 0x20) != 0 ? 3 : 1;
				}
				while (j + 3 <= f.length) {
					int id = (f[j] & 0xff) | (f[j + 1] & 0xff) << 8;
					int n = f[j + 2] & 0xff;
					if (j + 3 + n > f.length) {
						break;
					}
					b.objects.put(id, Arrays.copyOfRange(f, j + 3, j + 3 + n));
					j += 3 + n;
				}
				return b;
			}
			i += 1 + len;
		}
		return null;
	}

	static byte[] hex(String s) {
		if (s.length() % 2 != 0) {
			return null;
		}
		byte[] b = new byte[s.length() / 2];
		for (int i = 0; i < b.length; i++) {
			int hi = Character.digit(s.charAt(2 * i), 16);
			int lo = Character.digit(s.charAt(2 * i + 1), 16);
			if (hi < 0 || lo < 0) {
				return null;
			}
			b[i] = (byte) (hi << 4 | lo);
		}
		return b;
	}

	/** AES-CCM (RFC 3610) decryption with its tag check, as Android 7 has no CCM cipher. */
	static final class Ccm {
		private Ccm() {
		}

		/** The plaintext, or null if the tag does not fit (wrong key, or not this device's frame). */
		static byte[] decrypt(byte[] key, byte[] nonce, byte[] aad, byte[] cipher, byte[] tag) {
			try {
				Cipher aes = Cipher.getInstance("AES/ECB/NoPadding");
				aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
				int lsize = 15 - nonce.length;
				// Counter mode: block i is flags(L-1) | nonce | i.
				byte[] plain = new byte[cipher.length];
				byte[] s0 = null;
				for (int block = 0; block <= (cipher.length + 15) / 16; block++) {
					byte[] a = new byte[16];
					a[0] = (byte) (lsize - 1);
					System.arraycopy(nonce, 0, a, 1, nonce.length);
					for (int k = 0; k < lsize; k++) {
						a[15 - k] = (byte) (block >> (8 * k));
					}
					byte[] s = aes.doFinal(a);
					if (block == 0) {
						s0 = s;
						continue;
					}
					for (int k = 0; k < 16 && (block - 1) * 16 + k < cipher.length; k++) {
						plain[(block - 1) * 16 + k] = (byte) (cipher[(block - 1) * 16 + k] ^ s[k]);
					}
				}
				// CBC-MAC over B0 | aad length and aad, padded | plaintext, padded.
				int m = tag.length;
				byte[] b0 = new byte[16];
				b0[0] = (byte) ((aad.length > 0 ? 0x40 : 0) | ((m - 2) / 2) << 3 | (lsize - 1));
				System.arraycopy(nonce, 0, b0, 1, nonce.length);
				for (int k = 0; k < lsize; k++) {
					b0[15 - k] = (byte) (plain.length >> (8 * k));
				}
				byte[] x = aes.doFinal(b0);
				// Without associated data there is no length block (the S200's session layer has none).
				if (aad.length > 0) {
					byte[] head = new byte[2 + aad.length];
					head[0] = (byte) (aad.length >> 8);
					head[1] = (byte) aad.length;
					System.arraycopy(aad, 0, head, 2, aad.length);
					x = mac(aes, x, head);
				}
				x = mac(aes, x, plain);
				for (int k = 0; k < m; k++) {
					if ((byte) (x[k] ^ s0[k]) != tag[k]) {
						return null;
					}
				}
				return plain;
			} catch (GeneralSecurityException e) {
				throw new IllegalStateException(e);
			}
		}

		/** Ciphertext followed by an m-byte tag (the S200's session layer). */
		static byte[] encrypt(byte[] key, byte[] nonce, byte[] aad, byte[] plain, int m) {
			try {
				Cipher aes = Cipher.getInstance("AES/ECB/NoPadding");
				aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
				int lsize = 15 - nonce.length;
				byte[] b0 = new byte[16];
				b0[0] = (byte) ((aad.length > 0 ? 0x40 : 0) | ((m - 2) / 2) << 3 | (lsize - 1));
				System.arraycopy(nonce, 0, b0, 1, nonce.length);
				for (int k = 0; k < lsize; k++) {
					b0[15 - k] = (byte) (plain.length >> (8 * k));
				}
				byte[] x = aes.doFinal(b0);
				if (aad.length > 0) {
					byte[] head = new byte[2 + aad.length];
					head[0] = (byte) (aad.length >> 8);
					head[1] = (byte) aad.length;
					System.arraycopy(aad, 0, head, 2, aad.length);
					x = mac(aes, x, head);
				}
				x = mac(aes, x, plain);
				byte[] out = new byte[plain.length + m];
				for (int block = 0; block <= (plain.length + 15) / 16; block++) {
					byte[] a = new byte[16];
					a[0] = (byte) (lsize - 1);
					System.arraycopy(nonce, 0, a, 1, nonce.length);
					for (int k = 0; k < lsize; k++) {
						a[15 - k] = (byte) (block >> (8 * k));
					}
					byte[] s = aes.doFinal(a);
					if (block == 0) {
						for (int k = 0; k < m; k++) {
							out[plain.length + k] = (byte) (x[k] ^ s[k]);
						}
						continue;
					}
					for (int k = 0; k < 16 && (block - 1) * 16 + k < plain.length; k++) {
						out[(block - 1) * 16 + k] = (byte) (plain[(block - 1) * 16 + k] ^ s[k]);
					}
				}
				return out;
			} catch (GeneralSecurityException e) {
				throw new IllegalStateException(e);
			}
		}

		private static byte[] mac(Cipher aes, byte[] x, byte[] data) throws GeneralSecurityException {
			for (int i = 0; i < data.length; i += 16) {
				byte[] block = x.clone();
				for (int k = 0; k < 16 && i + k < data.length; k++) {
					block[k] ^= data[i + k];
				}
				x = aes.doFinal(block);
			}
			return x;
		}
	}
}
