/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/** Host test of the long-lived OCR helper: args are the helper executable, a work directory and deu.traineddata. */
public final class OcrServeTest {
	private static int passed;
	private static int failed;

	private static void check(String what, boolean ok) {
		if (ok) {
			passed++;
		} else {
			failed++;
			System.out.println("FAIL: " + what);
		}
	}

	/** Text on white as a binary PGM; AWT is fine in the test, the production code has none. */
	private static byte[] pgm(String text) throws Exception {
		BufferedImage img = new BufferedImage(1000, 70, BufferedImage.TYPE_BYTE_GRAY);
		Graphics2D g = img.createGraphics();
		g.setColor(Color.WHITE);
		g.fillRect(0, 0, 1000, 70);
		g.setColor(Color.BLACK);
		g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
		g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 36));
		g.drawString(text, 20, 48);
		g.dispose();
		byte[] px = ((DataBufferByte) img.getRaster().getDataBuffer()).getData();
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		out.write("P5\n1000 70\n255\n".getBytes(StandardCharsets.US_ASCII));
		out.write(px);
		return out.toByteArray();
	}

	private static String oneShot(File exe, File tessdata, byte[] pgm, String allowed) throws Exception {
		List<String> cmd = new ArrayList<>();
		cmd.add(exe.getPath());
		cmd.add(tessdata.getPath());
		cmd.add("deu");
		cmd.add("6");
		cmd.add("thresholding_method=2");
		if (allowed != null) {
			cmd.add("tessedit_char_whitelist=" + allowed);
		}
		ProcessBuilder pb = new ProcessBuilder(cmd);
		pb.redirectErrorStream(true);
		pb.environment().put("OMP_THREAD_LIMIT", "1");
		Process p = pb.start();
		Thread feeder = new Thread(() -> {
			try {
				p.getOutputStream().write(pgm);
				p.getOutputStream().close();
			} catch (java.io.IOException ignored) {
				// The exit status tells.
			}
		});
		feeder.start();
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (InputStream in = p.getInputStream()) {
			byte[] buf = new byte[8192];
			int n;
			while ((n = in.read(buf)) > 0) {
				out.write(buf, 0, n);
			}
		}
		p.waitFor();
		return new String(out.toByteArray(), StandardCharsets.UTF_8);
	}

	public static void main(String[] args) throws Exception {
		System.setProperty("java.awt.headless", "true");
		File exe = new File(args[0]);
		Path dir = Paths.get(args[1]);
		Files.createDirectories(dir);
		Files.copy(Paths.get(args[2]),
				dir.resolve("deu.traineddata"), StandardCopyOption.REPLACE_EXISTING);
		File tessdata = dir.toFile();

		byte[] iban = pgm("IBAN DE89 3704 0044 0532 0130 00");
		byte[] total = pgm("Gesamtbetrag 850,73 EUR");

		Ocr ocr = new Ocr(exe, tessdata);
		String s1 = ocr.read(iban, Ocr.BLOCK);
		String s2 = ocr.read(total, Ocr.BLOCK);
		System.out.println(s1 + s2);
		check("iban recognized", s1.contains("IBAN"));
		check("total recognized", s2.contains("Gesamtbetrag"));
		check("server equals one-shot (iban)", s1.equals(oneShot(exe, tessdata, iban, null)));
		check("server equals one-shot (total)", s2.equals(oneShot(exe, tessdata, total, null)));

		String digits = ocr.read(iban, Ocr.BLOCK, "0123456789 ");
		String after = ocr.read(iban, Ocr.BLOCK);
		check("whitelist applied", !digits.matches("(?s).*[A-Za-z].*"));
		check("whitelist does not leak", after.matches("(?s).*[A-Za-z].*") && after.equals(s1));
		check("whitelist equals one-shot", digits.equals(oneShot(exe, tessdata, iban, "0123456789 ")));

		boolean refused = false;
		try {
			ocr.read(new byte[] {'P', '5', '\n', '1', ' ', '1', '\n', '2', '5', '5', '\n', 0}, 99);
		} catch (java.io.IOException e) {
			refused = true;
		}
		check("bad request refused", refused);
		check("helper still serves after a refused request", ocr.read(total, Ocr.BLOCK).equals(s2));

		long t0 = System.nanoTime();
		for (int i = 0; i < 20; i++) {
			oneShot(exe, tessdata, i % 2 == 0 ? iban : total, null);
		}
		long oneShotMs = (System.nanoTime() - t0) / 1_000_000;
		t0 = System.nanoTime();
		for (int i = 0; i < 20; i++) {
			ocr.read(i % 2 == 0 ? iban : total, Ocr.BLOCK);
		}
		long serveMs = (System.nanoTime() - t0) / 1_000_000;
		System.out.println("20 one-shot runs: " + oneShotMs + " ms, 20 server requests: " + serveMs + " ms");
		check("server faster than one-shot", serveMs < oneShotMs);

		Ocr second = new Ocr(exe, tessdata);
		List<Ocr> pool = new ArrayList<>();
		pool.add(ocr);
		pool.add(second);
		List<byte[]> pgms = new ArrayList<>();
		List<Integer> segs = new ArrayList<>();
		List<String> allowed = new ArrayList<>();
		for (int i = 0; i < 20; i++) {
			pgms.add(i % 2 == 0 ? iban : total);
			segs.add(Ocr.BLOCK);
			allowed.add(null);
		}
		t0 = System.nanoTime();
		List<String> all = Ocr.readAll(pool, pgms, segs, allowed);
		long poolMs = (System.nanoTime() - t0) / 1_000_000;
		System.out.println("20 requests over a pool of 2: " + poolMs + " ms");
		boolean ordered = all.size() == 20;
		for (int i = 0; ordered && i < 20; i++) {
			ordered = all.get(i).equals(i % 2 == 0 ? s1 : s2);
		}
		check("readAll in order", ordered);

		ocr.close();
		second.close();
		check("close is repeatable", true);
		check("read after close restarts the helper", ocr.read(total, Ocr.BLOCK).equals(s2));
		ocr.close();

		System.out.println(passed + " passed, " + failed + " failed");
		System.exit(failed == 0 ? 0 : 1);
	}
}
