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
import java.io.File;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import javax.imageio.ImageIO;

/**
 * Synthetic German invoices for the test set, the kinds no licensed sample was found for: GiroCodes (UTF-8 and
 * ISO-8859-1), reminders with fees and interest, debt collection, a doctor's bill with two accounts, a utility bill.
 * Drawn at 300 dpi on A4; the IBANs are built from real bank codes of the register with account numbers that pass
 * the bank's own check, so that all checks of the app apply. Writes clean/synth-*.png and expected-synth.tsv.
 *
 *   SynthInvoices BLZ_TXT OUT_DIR
 */
public final class SynthInvoices {
	private static final int W = 2480, H = 3508;
	/** One millimeter at 300 dpi. */
	private static final double MM = 300 / 25.4;

	/** Loaded from the file: a family name the system does not know falls back to whatever it has (Fraktur, here). */
	private static final Font SANS = font("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf");
	private static final Font SANS_BOLD = font("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf");

	private static Font font(String path) {
		try {
			return Font.createFont(Font.TRUETYPE_FONT, new File(path));
		} catch (Exception e) {
			throw new IllegalStateException("font " + path, e);
		}
	}

	private final BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
	private final Graphics2D g = img.createGraphics();

	private SynthInvoices() {
		g.setColor(Color.WHITE);
		g.fillRect(0, 0, W, H);
		g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
		g.setColor(Color.BLACK);
	}

	private static int mm(double v) {
		return (int) Math.round(v * MM);
	}

	/** Text at x, y (mm, baseline) in points. */
	private void text(double x, double y, String s, double pt, boolean bold) {
		g.setFont((bold ? SANS_BOLD : SANS).deriveFont((float) (pt * 300 / 72)));
		g.drawString(s, mm(x), mm(y));
	}

	/** Right-aligned text ending at x (mm). */
	private void right(double x, double y, String s, double pt, boolean bold) {
		g.setFont((bold ? SANS_BOLD : SANS).deriveFont((float) (pt * 300 / 72)));
		g.drawString(s, mm(x) - g.getFontMetrics().stringWidth(s), mm(y));
	}

	private void line(double x0, double y0, double x1, double y1) {
		g.drawLine(mm(x0), mm(y0), mm(x1), mm(y1));
	}

	/** A GiroCode of side mm at x, y (top left), in the given character set as invoice software writes it. */
	private void qr(double x, double y, double side, String payload, String charset) {
		boolean[][] m = QrCodes.encode(payload, charset);
		int px = Math.max(1, mm(side) / m.length);
		for (int r = 0; r < m.length; r++) {
			for (int c = 0; c < m.length; c++) {
				if (m[r][c]) {
					g.fillRect(mm(x) + c * px, mm(y) + r * px, px, px);
				}
			}
		}
	}

	private void save(File f) throws Exception {
		g.dispose();
		ImageIO.write(img, "png", f);
	}

	/** A German IBAN at a real bank: the first account number from start on that passes the bank's check. */
	static String iban(String blz, long start) {
		Banks.Bank b = Banks.of(String.format("DE00%s0000000000", blz));
		if (b == null) {
			throw new IllegalArgumentException("no bank " + blz);
		}
		for (long acc = start; ; acc++) {
			String a = String.format("%010d", acc);
			if (AccountCheck.check(b.method, blz, a) == AccountCheck.Result.VALID) {
				String bban = blz + a;
				int mod = new java.math.BigInteger(bban + "131400").mod(java.math.BigInteger.valueOf(97)).intValue();
				return String.format("DE%02d%s", 98 - mod, bban);
			}
		}
	}

	static String bic(String iban) {
		return Banks.of(iban).bic;
	}

	/** Letterhead, return address, addressee window, date block: what every letter has. */
	private void letter(String company, String street, String town, String phone, String mail, String to1, String to2,
			String to3) {
		text(20, 25, company, 18, true);
		text(20, 33, street + " · " + town, 9, false);
		text(20, 48, company + " · " + street + " · " + town, 6.5, false);
		line(20, 49.5, 105, 49.5);
		text(20, 57, to1, 11, false);
		text(20, 63, to2, 11, false);
		text(20, 69, to3, 11, false);
		text(140, 57, "Telefon " + phone, 8, false);
		text(140, 61.5, mail, 8, false);
	}

	/** The footer with company and bank details in small type, in three columns. */
	private void footer(String company, String bank, String iban, String bic, String extra) {
		line(20, 270, 190, 270);
		text(20, 275, company, 7, false);
		text(20, 279, "Geschäftsführer: Petra Lange", 7, false);
		text(20, 283, "Amtsgericht München HRB 98765", 7, false);
		text(80, 275, bank, 7, false);
		text(80, 279, "IBAN: " + Iban.format(iban), 7, false);
		text(80, 283, "BIC: " + bic, 7, false);
		text(150, 275, "USt-IdNr. DE298765432", 7, false);
		if (extra != null) {
			text(150, 279, extra, 7, false);
		}
	}

	public static void main(String[] args) throws Exception {
		Banks.load(new java.io.InputStreamReader(new java.io.FileInputStream(args[0]), StandardCharsets.UTF_8));
		File out = new File(args[1]);
		new File(out, "clean").mkdirs();
		List<String> expected = new ArrayList<>();

		// 1. A tradesman's invoice with a GiroCode (UTF-8) beside the total, the IBAN again in the footer.
		{
			String iban = iban("70150000", 1000123), bic = bic(iban);
			String name = "Malermeister Jörg Großmann e.K.";
			SynthInvoices s = new SynthInvoices();
			s.letter(name, "Färberstraße 7", "81379 München", "089 7654321", "info@grossmann-maler.de",
					"Herrn", "Dieter Weiß", "Lindenweg 5, 85521 Ottobrunn");
			s.text(20, 90, "Rechnung", 16, true);
			s.text(20, 100, "Rechnungsnummer: 2026-1147", 10, false);
			s.text(20, 105, "Rechnungsdatum: 18.11.2026", 10, false);
			s.text(20, 120, "Pos.  Leistung", 10, true);
			s.right(190, 120, "Betrag", 10, true);
			s.text(20, 128, "1     Wohnzimmer streichen, 38 m², Wandfarbe weiß", 10, false);
			s.right(190, 128, "612,00 €", 10, false);
			s.text(20, 135, "2     Abdeckmaterial und Spachtel", 10, false);
			s.right(190, 135, "47,50 €", 10, false);
			s.line(120, 140, 190, 140);
			s.text(120, 147, "Nettobetrag", 10, false);
			s.right(190, 147, "659,50 €", 10, false);
			s.text(120, 154, "zzgl. 19 % USt.", 10, false);
			s.right(190, 154, "125,31 €", 10, false);
			s.text(120, 163, "Gesamtbetrag", 12, true);
			s.right(190, 163, "784,81 €", 12, true);
			String ref = "Rechnung 2026-1147";
			Payment p = new Payment(name, iban, bic, 78481, ref);
			s.qr(20, 175, 32, GiroCode.build(p), "UTF-8");
			s.text(56, 182, "Bequem bezahlen: GiroCode mit der", 9, false);
			s.text(56, 187, "Banking-App scannen.", 9, false);
			s.text(20, 220, "Bitte überweisen Sie den Gesamtbetrag bis zum 02.12.2026 unter Angabe der Rechnungsnummer.", 9, false);
			s.footer(name, "Sparkasse München", iban, bic, null);
			s.save(new File(out, "clean/synth-maler-girocode.png"));
			expected.add("synth-maler-girocode.png\t" + name + "\t" + iban + "\t784,81\t" + ref + "\tgirocode utf-8, umlauts");
		}

		// 2. A utility's invoice with a GiroCode in ISO-8859-1 (character set 2), as older software writes it.
		{
			String iban = iban("60050101", 2000456), bic = bic(iban);
			String name = "Stadtwerke Südstadt GmbH";
			SynthInvoices s = new SynthInvoices();
			s.letter(name, "Am Wasserturm 1", "70173 Stuttgart", "0711 123450", "kundenservice@sw-suedstadt.de",
					"Frau", "Käthe Müßig", "Brückenstraße 12, 70190 Stuttgart");
			s.text(20, 90, "Rechnung Fernwärme", 16, true);
			s.text(20, 100, "Rechnungsnummer: FW-26-004711", 10, false);
			s.text(20, 105, "Vertragskonto: 300 812 447", 10, false);
			s.text(20, 120, "Grundpreis 01.10.2026 - 31.10.2026", 10, false);
			s.right(190, 120, "21,40 €", 10, false);
			s.text(20, 127, "Arbeitspreis 812 kWh × 0,1190 €", 10, false);
			s.right(190, 127, "96,63 €", 10, false);
			s.text(120, 137, "Summe netto", 10, false);
			s.right(190, 137, "118,03 €", 10, false);
			s.text(120, 144, "Umsatzsteuer 7 %", 10, false);
			s.right(190, 144, "8,26 €", 10, false);
			s.text(120, 152, "Rechnungsbetrag", 12, true);
			s.right(190, 152, "126,29 €", 12, true);
			String ref = "FW-26-004711";
			String payload = "BCD\n002\n2\nSCT\n" + bic + "\n" + name + "\n" + iban + "\nEUR126.29\n\n\n" + ref;
			s.qr(150, 170, 34, payload, "ISO-8859-1");
			s.text(20, 175, "Zahlbar innerhalb von 14 Tagen ohne Abzug.", 10, false);
			s.text(20, 182, "Verwendungszweck: FW-26-004711", 10, false);
			s.footer(name, "BW-Bank Stuttgart", iban, bic, "Sitz: Stuttgart");
			s.save(new File(out, "clean/synth-stadtwerke-latin1.png"));
			expected.add("synth-stadtwerke-latin1.png\t" + name + "\t" + iban + "\t126,29\t" + ref
					+ "\tgirocode iso-8859-1, umlauts");
		}

		// 3. A payment reminder without fees: the amount is the invoice amount.
		{
			String iban = iban("37040044", 532013100L), bic = bic(iban);
			String name = "Buchhandlung Seitenwind GmbH";
			SynthInvoices s = new SynthInvoices();
			s.letter(name, "Domplatz 3", "50667 Köln", "0221 556677", "post@seitenwind-buch.de",
					"Herrn", "Ömer Yıldız", "Rheinufer 8, 50668 Köln");
			s.text(20, 90, "Zahlungserinnerung", 16, true);
			s.text(20, 102, "sicher haben Sie unsere Rechnung Nr. B-88213 vom 02.10.2026 übersehen.", 10, false);
			s.text(20, 108, "Bitte überweisen Sie den offenen Betrag bis zum 10.12.2026.", 10, false);
			s.text(20, 122, "Rechnung B-88213 vom 02.10.2026", 10, false);
			s.right(190, 122, "64,90 €", 10, false);
			s.text(20, 131, "Offener Betrag", 12, true);
			s.right(190, 131, "64,90 €", 12, true);
			s.text(20, 145, "Verwendungszweck: B-88213", 10, false);
			s.footer(name, "Commerzbank Köln", iban, bic, null);
			s.save(new File(out, "clean/synth-zahlungserinnerung.png"));
			expected.add("synth-zahlungserinnerung.png\t" + name + "\t" + iban + "\t64,90\tB-88213\tmahnung, no fees");
		}

		// 4. A second reminder with fee and interest: the amount to pay is the total claim, not the invoice amount.
		{
			String iban = iban("10050000", 190000001L), bic = bic(iban);
			String name = "Elektro Brandt & Söhne OHG";
			SynthInvoices s = new SynthInvoices();
			s.letter(name, "Kantstraße 77", "10627 Berlin", "030 3123456", "buero@elektro-brandt.de",
					"Firma", "Café Mühlenrad UG", "Spreeweg 2, 10557 Berlin");
			s.text(20, 90, "2. Mahnung", 16, true);
			s.text(20, 102, "trotz unserer Zahlungserinnerung ist der folgende Betrag noch offen:", 10, false);
			s.text(20, 116, "Rechnungsbetrag (Rechnung 7731 vom 14.09.2026)", 10, false);
			s.right(190, 116, "1.250,00 €", 10, false);
			s.text(20, 123, "Mahngebühr", 10, false);
			s.right(190, 123, "5,00 €", 10, false);
			s.text(20, 130, "Verzugszinsen 9,0 % p.a. für 61 Tage", 10, false);
			s.right(190, 130, "18,80 €", 10, false);
			s.line(120, 134, 190, 134);
			s.text(20, 141, "Gesamtforderung", 12, true);
			s.right(190, 141, "1.273,80 €", 12, true);
			s.text(20, 155, "Bitte überweisen Sie die Gesamtforderung bis zum 08.12.2026.", 10, false);
			s.text(20, 161, "Bitte bei Zahlung angeben: Rechnung 7731", 10, false);
			s.footer(name, "Berliner Sparkasse", iban, bic, null);
			s.save(new File(out, "clean/synth-mahnung-gebuehren.png"));
			expected.add("synth-mahnung-gebuehren.png\t" + name + "\t" + iban + "\t1.273,80\tRechnung 7731\tmahnung with fees");
		}

		// 5. Debt collection on behalf of a creditor: the collector's trust account and its holder, an RF reference.
		{
			String iban = iban("20050550", 1234500L), bic = bic(iban);
			String holder = "Hanse Inkasso GmbH Treuhandkonto";
			String rf = "RF18539007547034";
			SynthInvoices s = new SynthInvoices();
			s.letter("Hanse Inkasso GmbH", "Speicherstadt 9", "20457 Hamburg", "040 9988770", "service@hanse-inkasso.de",
					"Herrn", "Björn Østergaard", "Mühlenkamp 31, 22303 Hamburg");
			s.text(20, 90, "Zahlungsaufforderung", 16, true);
			s.text(20, 100, "im Auftrag unserer Mandantin, der Versandhaus Nordlicht AG,", 10, false);
			s.text(20, 106, "fordern wir Sie auf, den folgenden Betrag zu zahlen:", 10, false);
			s.text(20, 120, "Hauptforderung", 10, false);
			s.right(190, 120, "389,00 €", 10, false);
			s.text(20, 127, "Zinsen", 10, false);
			s.right(190, 127, "7,15 €", 10, false);
			s.text(20, 134, "Inkassokosten", 10, false);
			s.right(190, 134, "70,20 €", 10, false);
			s.text(20, 143, "Zu zahlender Betrag", 12, true);
			s.right(190, 143, "466,35 €", 12, true);
			s.text(20, 160, "Zahlung bitte ausschließlich auf unser Treuhandkonto:", 10, false);
			s.text(20, 167, "Kontoinhaber: " + holder, 10, false);
			s.text(20, 173, "IBAN: " + Iban.format(iban) + "   BIC: " + bic, 10, false);
			s.text(20, 179, "Referenz: " + Rf.compact(rf).replaceAll("(.{4})", "$1 ").trim(), 10, false);
			s.footer("Hanse Inkasso GmbH", "Hamburger Sparkasse", iban, bic, null);
			s.save(new File(out, "clean/synth-inkasso.png"));
			expected.add("synth-inkasso.png\t" + holder + "\t" + iban + "\t466,35\t" + rf + "\tinkasso, holder label, rf");
		}

		// 6. A doctor's bill with two accounts in the footer and the invoice number to give.
		{
			String iban1 = iban("66050101", 108000L), bic1 = bic(iban1);
			String iban2 = iban("66190000", 2004000L), bic2 = bic(iban2);
			String name = "Dr. med. Sabine Völker";
			SynthInvoices s = new SynthInvoices();
			s.letter("Praxis Dr. med. Sabine Völker", "Kaiserallee 40", "76133 Karlsruhe", "0721 445566",
					"praxis@dr-voelker.de", "Herrn", "Jürgen Haß", "Ostring 3, 76131 Karlsruhe");
			s.text(20, 90, "Privatliquidation nach GOÄ", 16, true);
			s.text(20, 100, "Rechnungs-Nr.: PL-2026-03318", 10, false);
			s.text(20, 106, "Behandlungszeitraum: 03.11.2026", 10, false);
			s.text(20, 120, "GOÄ 1   Beratung", 10, false);
			s.right(190, 120, "10,72 €", 10, false);
			s.text(20, 127, "GOÄ 5   Symptombezogene Untersuchung", 10, false);
			s.right(190, 127, "10,72 €", 10, false);
			s.text(20, 134, "GOÄ 250 Blutentnahme", 10, false);
			s.right(190, 134, "4,20 €", 10, false);
			s.text(120, 145, "Rechnungsbetrag", 12, true);
			s.right(190, 145, "25,64 €", 12, true);
			s.text(20, 160, "Bitte bei Zahlung angeben: PL-2026-03318", 10, false);
			s.text(20, 166, "Zahlbar innerhalb von 30 Tagen.", 10, false);
			s.line(20, 270, 190, 270);
			s.text(20, 275, "Kontoinhaberin: " + name, 7, false);
			s.text(80, 275, "Sparkasse Karlsruhe", 7, false);
			s.text(80, 279, "IBAN: " + Iban.format(iban1), 7, false);
			s.text(80, 283, "BIC: " + bic1, 7, false);
			s.text(140, 275, "Volksbank pur", 7, false);
			s.text(140, 279, "IBAN: " + Iban.format(iban2), 7, false);
			s.text(140, 283, "BIC: " + bic2, 7, false);
			s.save(new File(out, "clean/synth-arzt-zwei-konten.png"));
			expected.add("synth-arzt-zwei-konten.png\t" + name + "\t" + iban1 + "|" + iban2 + "\t25,64\tPL-2026-03318\ttwo accounts (either is right), holder label");
		}

		// 7. A yearly utility bill: an additional payment to transfer, big consumption numbers, instalments by debit.
		{
			String iban = iban("50050201", 200001L), bic = bic(iban);
			String name = "Energieversorgung Mainland GmbH";
			SynthInvoices s = new SynthInvoices();
			s.letter(name, "Hafenstraße 100", "60327 Frankfurt am Main", "069 4004000", "service@ev-mainland.de",
					"Familie", "Schäfer", "Goethering 21, 60433 Frankfurt am Main");
			s.text(20, 90, "Jahresabrechnung Strom 2026", 16, true);
			s.text(20, 100, "Kundennummer: 4400 1188 22   Rechnungsnummer: JA-2026-551203", 10, false);
			s.text(20, 115, "Verbrauch 01.01.2026 - 31.12.2026: 3.412 kWh", 10, false);
			s.text(20, 122, "Gesamtkosten brutto", 10, false);
			s.right(190, 122, "1.187,44 €", 10, false);
			s.text(20, 129, "abzüglich geleisteter Abschläge", 10, false);
			s.right(190, 129, "1.056,00 €", 10, false);
			s.text(20, 138, "Nachzahlung", 12, true);
			s.right(190, 138, "131,44 €", 12, true);
			s.text(20, 152, "Bitte überweisen Sie die Nachzahlung bis zum 15.01.2027.", 10, false);
			s.text(20, 158, "Verwendungszweck: JA-2026-551203", 10, false);
			s.text(20, 168, "Ihr neuer monatlicher Abschlag von 94,00 € wird ab Februar per Lastschrift eingezogen.", 9, false);
			s.footer(name, "Frankfurter Sparkasse", iban, bic, null);
			s.save(new File(out, "clean/synth-strom-nachzahlung.png"));
			expected.add("synth-strom-nachzahlung.png\t" + name + "\t" + iban + "\t131,44\tJA-2026-551203\tnachzahlung; instalments by debit mentioned");
		}

		try (PrintWriter w = new PrintWriter(new File(out, "expected-synth.tsv"), "UTF-8")) {
			w.println("file\tname\tiban\tamount\treference\tnotes");
			for (String l : expected) {
				w.println(l);
			}
		}
	}
}
