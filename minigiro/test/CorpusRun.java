/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.imageio.ImageIO;

import org.minigiro.InvoiceReader.Field;

/**
 * Runs the app's reading steps on a set of invoice photos on the host and compares with the expected values: how
 * often each field is right, and above all how often a field is wrong without any warning, which must not happen.
 *
 *   CorpusRun OCR_HELPER TESSDATA_DIR BLZ_TXT EXPECTED_TSV PHOTO...
 */
public final class CorpusRun {
	private static final double MAX_SIDE = 3600;

	static Gray load(File f) throws Exception {
		BufferedImage img = ImageIO.read(f);
		if (img == null) {
			throw new IllegalArgumentException("not an image: " + f);
		}
		double s = Math.min(1, MAX_SIDE / Math.max(img.getWidth(), img.getHeight()));
		int w = (int) Math.round(img.getWidth() * s), h = (int) Math.round(img.getHeight() * s);
		BufferedImage g = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
		java.awt.Graphics2D gr = g.createGraphics();
		gr.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		gr.drawImage(img, 0, 0, w, h, null);
		gr.dispose();
		byte[] px = new byte[w * h];
		g.getRaster().getDataElements(0, 0, w, h, px);
		return new Gray(w, h, px);
	}

	/** The app's steps (MainActivity.process and loadSession), without Android. */
	static Evidence read(Gray photo, List<Ocr> pool) throws Exception {
		Evidence e = new Evidence();
		int turn = Orientation.find(photo, x -> pool.get(0).read(x.pgm(), Ocr.PAGE));
		Gray g = photo.rotate(turn);
		for (String t : QrCodes.texts(g)) {
			Payment p = GiroCode.parse(t);
			if (p != null) {
				e.addCode(p);
			}
		}
		String tsv = pool.get(0).read(g.pgm(), Ocr.PAGE);
		Page page = Page.parse(tsv);
		String problem = Quality.problem(photo);
		e.add(InvoiceReader.read(page), false, "p");
		if (problem != null) {
			e.notes.add("Foto 1: " + problem);
		}
		for (Zoom.Crop z : Zoom.finePrint(page, g)) {
			int seg = z.gray.height > 8 * Zoom.TARGET_HEIGHT ? Ocr.PAGE : Ocr.BLOCK;
			byte[] pgm = z.gray.pgm();
			e.add(InvoiceReader.read(Page.parse(pool.get(0).read(pgm, seg))), true, "p");
			String second = z.allowed() != null ? pool.get(1).read(pgm, seg, z.allowed())
					: pool.get(1).read(pgm, seg, null, Ocr.OTSU);
			e.add(InvoiceReader.read(Page.parse(second)), true, "p");
		}
		return e;
	}

	private static int right, wrongWarned, wrongSilent, missing, total;

	private static String verdict(String field, String want, String got, boolean warned) {
		if (want.isEmpty()) {
			return field + " (no expectation): " + got;
		}
		total++;
		// Several right answers are separated by "|" (a doctor's two accounts).
		boolean ok = false;
		for (String alt : want.split("\\|")) {
			ok |= InvoiceReader.key(alt).equals(InvoiceReader.key(got))
					|| field.equals("reference") && InvoiceReader.key(got).contains(InvoiceReader.key(alt));
		}
		if (ok) {
			right++;
			return field + " OK";
		}
		if (got.isEmpty()) {
			missing++;
			return field + " MISSING (want " + want + ")";
		}
		if (warned) {
			wrongWarned++;
			return field + " WRONG, warned: got " + got + " want " + want;
		}
		wrongSilent++;
		return field + " WRONG SILENTLY: got " + got + " want " + want;
	}

	public static void main(String[] args) throws Exception {
		Banks.load(new java.io.InputStreamReader(new java.io.FileInputStream(args[2]), StandardCharsets.UTF_8));
		List<String[]> expected = new ArrayList<>();
		for (String l : Files.readAllLines(new File(args[3]).toPath(), StandardCharsets.UTF_8)) {
			if (!l.startsWith("file\t") && !l.trim().isEmpty()) {
				expected.add(Arrays.copyOf(l.split("\t", -1), 6));
			}
		}
		List<Ocr> pool = Arrays.asList(new Ocr(new File(args[0]), new File(args[1])),
				new Ocr(new File(args[0]), new File(args[1])));
		try {
			for (int i = 4; i < args.length; i++) {
				File f = new File(args[i]);
				String name = f.getName().replaceFirst("-(mild|harsh|rot90|rot180)\\.jpg$", "").replaceFirst("\\.png$", "");
				String[] want = null;
				for (String[] x : expected) {
					if (x[0].replaceFirst("\\.png$", "").equals(name)) {
						want = x;
					}
				}
				if (want == null) {
					System.out.println(f.getName() + ": no expected values");
					continue;
				}
				long t0 = System.currentTimeMillis();
				Evidence e = read(load(f), pool);
				Payment p = e.suggestion();
				if (System.getenv("CORPUS_DEBUG") != null) {
					for (Field fd : Field.values()) {
						for (Evidence.Value v : e.values(fd)) {
							System.out.println("    " + fd + " " + v.value + " score=" + Math.round(v.score * 10) / 10.0
									+ " readings=" + v.readings + " conf=" + v.conf + (v.variants.isEmpty() ? "" : " variants=" + v.variants));
						}
					}
					System.out.println("    conflicts " + e.conflicts());
				}
				boolean any = !e.conflicts().isEmpty() || !e.flags.isEmpty();
				Evidence.Value nv = e.find(Field.NAME, p.name), iv = e.find(Field.IBAN, p.iban),
						av = e.find(Field.AMOUNT, p.cents > 0 ? Payment.germanAmount(p.cents) : "");
				System.out.println(f.getName() + " (" + (System.currentTimeMillis() - t0) + " ms)"
						+ (e.printed != null ? " [GiroCode]" : "") + (e.flags.isEmpty() ? "" : " " + e.flags));
				System.out.println("  " + verdict("name", want[1], p.name, any || nv != null && e.unsure(Field.NAME, nv)));
				System.out.println("  " + verdict("iban", want[2], p.iban, any || iv != null && e.unsure(Field.IBAN, iv)
						|| !Banks.plausible(p.iban)));
				System.out.println("  " + verdict("amount", want[3], p.cents > 0 ? Payment.germanAmount(p.cents) : "",
						any || av != null && e.unsure(Field.AMOUNT, av)));
				System.out.println("  " + verdict("reference", want[4], p.reference, any));
			}
		} finally {
			for (Ocr o : pool) {
				o.close();
			}
		}
		System.out.println();
		System.out.println("fields: " + total + ", right " + right + ", missing " + missing + ", wrong with warning "
				+ wrongWarned + ", WRONG SILENTLY " + wrongSilent);
	}
}
