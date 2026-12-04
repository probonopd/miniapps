/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.util.ArrayList;
import java.util.List;

/** Host tests of everything that needs no device: IBANs, GiroCodes, reading invoices, merging photos. */
public final class MinigiroTest {
	private static int failed, passed;

	private static void check(String what, boolean ok) {
		if (ok) {
			passed++;
		} else {
			failed++;
			System.out.println("FAIL " + what);
		}
	}

	private static void equal(String what, Object want, Object got) {
		check(what + ": want <" + want + "> got <" + got + ">", want.equals(got));
	}

	/**
	 * A page from text: one row per line, a character 20 px wide, so that runs of spaces become the gaps between
	 * columns. A line starting with "##" is in larger type.
	 */
	static Page page(String text) {
		List<Page.Word> words = new ArrayList<>();
		String[] lines = text.split("\n");
		for (int row = 0; row < lines.length; row++) {
			String l = lines[row];
			int h = 30;
			if (l.startsWith("##")) {
				l = "  " + l.substring(2);
				h = 48;
			}
			int i = 0;
			while (i < l.length()) {
				if (l.charAt(i) == ' ') {
					i++;
					continue;
				}
				int j = i;
				while (j < l.length() && l.charAt(j) != ' ') {
					j++;
				}
				words.add(new Page.Word(row, 95, i * 20, row * 60, (j - i) * 20, h, l.substring(i, j)));
				i = j;
			}
		}
		return new Page(words);
	}

	private static final String INVOICE =
			"##Malerbetrieb Schneider GmbH\n"
			+ "Hauptstraße 12 · 80331 München\n"
			+ "Malerbetrieb Schneider GmbH · Hauptstraße 12 · 80331 München\n"
			+ "Herrn\n"
			+ "Max Mustermann\n"
			+ "Lindenweg 5\n"
			+ "12345 Musterstadt\n"
			+ "##Rechnung\n"
			+ "Rechnungsnummer:      RE-2026-0815          Datum: 28.11.2026\n"
			+ "Kundennummer:         47110\n"
			+ "Pos. Beschreibung     Menge    Einzelpreis      Gesamt\n"
			+ "1    Wand streichen   42 m²    12,50 €          525,00 €\n"
			+ "2    Material         1        189,90 €         189,90 €\n"
			+ "Nettobetrag                                     714,90 €\n"
			+ "zzgl. 19 % MwSt.                                135,83 €\n"
			+ "##Gesamtbetrag                                  850,73 €\n"
			+ "Bitte überweisen Sie den Betrag bis zum 12.12.2026 unter Angabe der Rechnungsnummer.\n"
			+ "Geschäftsführer: P. Schneider · USt-IdNr. DE123456789 · Amtsgericht München HRB 12345\n"
			+ "Stadtsparkasse München · IBAN: DE89 3704 0044 0532 0130 00 · BIC: COBADEFFXXX\n";

	/** A German IBAN with correct check digits for any bank code and account. */
	static String germanIban(String blz, String account) {
		String bban = blz + account;
		int mod = new java.math.BigInteger(bban + "131400").mod(java.math.BigInteger.valueOf(97)).intValue();
		return String.format("DE%02d%s", 98 - mod, bban);
	}

	/** A QR code as a sharp grayscale picture, four pixels per module. */
	static Gray picture(boolean[][] mod) {
		int px = 4, n = mod.length * px;
		byte[] img = new byte[n * n];
		for (int y = 0; y < n; y++) {
			for (int x = 0; x < n; x++) {
				img[y * n + x] = (byte) (mod[y / px][x / px] ? 0 : 255);
			}
		}
		return new Gray(n, n, img);
	}

	public static void main(String[] args) throws Exception {
		Banks.load(new java.io.InputStreamReader(new java.io.FileInputStream(args[0]), "UTF-8"));
		// IBAN
		check("valid", Iban.valid("DE89 3704 0044 0532 0130 00"));
		check("bad check digits", !Iban.valid("DE88 3704 0044 0532 0130 00"));
		check("bad length", !Iban.valid("DE89 3704 0044 0532 0130 0"));
		check("austrian", Iban.valid("AT61 1904 3002 3457 3201"));
		equal("format", "DE89 3704 0044 0532 0130 00", Iban.format("de89370400440532013000"));
		List<Iban.Found> f = Iban.find("IBAN: DE89 37O4 OO44 O532 Ol3O OO  BIC COBADEFFXXX");
		equal("letters read as digits", 1, f.size());
		equal("letters read as digits value", "DE89370400440532013000", f.isEmpty() ? "" : f.get(0).iban);
		check("as read", !f.isEmpty() && !f.get(0).repaired);
		f = Iban.find("IBAN DE89 3704 0044 0532 0136 00");
		check("one wrong digit is repaired or rejected, never accepted as read",
				f.isEmpty() || f.get(0).repaired && f.get(0).iban.equals("DE89370400440532013000"));
		f = Iban.find("UniCredit Bank IBAN: DEO89 3704 0044 0532 0130 00 BIC: HYVEDEMM473");
		check("stray letter in the first group removed",
				f.size() == 1 && f.get(0).repaired && f.get(0).iban.equals("DE89370400440532013000"));
		f = Iban.find("IBAN DE89 3704 044 0532 0130 00");
		check("lost digit restored only when unique",
				f.isEmpty() || f.get(0).repaired && f.get(0).iban.equals("DE89370400440532013000"));
		equal("no IBAN in a VAT id", 0, Iban.find("USt-IdNr. DE123456789").size());
		equal("not inside a word", 0, Iban.find("FREUNDE89370400440532013000").size());

		// Amounts
		equal("german amount", 123456L, Payment.parseGerman("1.234,56"));
		equal("german amount with euro", 85073L, Payment.parseGerman("850,73 €"));
		equal("whole euros", 1700L, Payment.parseGerman("17"));
		equal("one decimal", 1750L, Payment.parseGerman("17,5"));
		equal("not an amount", -1L, Payment.parseGerman("12.34.5"));
		equal("format", "1.234,56", Payment.germanAmount(123456));

		// RF and BIC
		check("rf", Rf.valid("RF18 5390 0754 7034"));
		check("rf bad", !Rf.valid("RF19 5390 0754 7034"));
		check("bic", Bic.valid("COBADEFFXXX") && Bic.valid("MARKDEF1"));
		check("bic bad", !Bic.valid("COBADE"));

		// GiroCode
		Payment p = new Payment("Malerbetrieb Schneider GmbH", "DE89370400440532013000", "", 85073,
				"Rechnung RE-2026-0815");
		String code = GiroCode.build(p);
		equal("girocode", "BCD\n002\n1\nSCT\n\nMalerbetrieb Schneider GmbH\nDE89370400440532013000\nEUR850.73\n\n\n"
				+ "Rechnung RE-2026-0815", code);
		Payment back = GiroCode.parse(code);
		check("roundtrip", back != null && back.cents == 85073 && back.reference.equals("Rechnung RE-2026-0815")
				&& back.iban.equals(p.iban) && back.name.equals(p.name));
		String rf = GiroCode.build(new Payment("X GmbH", "DE89370400440532013000", "", 100, "RF18 5390 0754 7034"));
		check("rf goes into the structured line", rf.endsWith("EUR1.00\n\nRF18539007547034"));
		boolean threw = false;
		try {
			GiroCode.build(new Payment("X", "DE88370400440532013000", "", 1, ""));
		} catch (IllegalArgumentException e) {
			threw = "iban".equals(e.getMessage());
		}
		check("bad iban refused", threw);
		check("version 001 parsed", GiroCode.parse("BCD\n001\n1\nSCT\nCOBADEFFXXX\nA\nDE89370400440532013000\nEUR1") != null);

		// The bank register
		Banks.Bank cb = Banks.of("DE89 3704 0044 0532 0130 00");
		equal("bank by code", "COBADEFFXXX", cb == null ? "" : cb.bic);
		check("bic of the bank", Banks.matches("DE89370400440532013000", "COBADEFF"));
		check("bic of another bank", !Banks.matches("DE89370400440532013000", "HYVEDEMM473"));
		check("a BIC read with I for 1 is the same BIC", Banks.matches("DE89370400440532013000", "C0BADEFFXXX"));
		String nobank = germanIban("99999999", "0532013000");
		check("checksum alone passes", Iban.valid(nobank));
		check("but the bank code does not exist", !Banks.plausible(nobank));
		List<Iban.Found> nb = Iban.find("IBAN " + Iban.format(nobank));
		check("an IBAN without a bank is only unsure", nb.size() == 1 && nb.get(0).repaired);
		Evidence wrongBic = new Evidence();
		wrongBic.add(InvoiceReader.read(page("IBAN: DE89 3704 0044 0532 0130 00  BIC: HYVEDEMM473\n")));
		equal("a BIC of another bank stays as read (it is flagged)", "HYVEDEMM473", wrongBic.suggestion().bic);
		Evidence noBic = new Evidence();
		noBic.add(InvoiceReader.read(page("IBAN: DE02 1203 0000 0000 2020 51\n")));
		equal("a missing BIC is not taken from the register", "", noBic.suggestion().bic);
		Evidence misreadBic = new Evidence();
		misreadBic.add(InvoiceReader.read(page("IBAN: DE02 1203 0000 0000 2020 51  BIC: BYLADEMI00I\n")));
		equal("a lookalike misread of the bank's BIC is spelled right", "BYLADEM1001", misreadBic.suggestion().bic);

		// The bank's own check of the account number (Commerzbank: method 13)
		check("account check passes", Banks.account("DE89370400440532013000") == AccountCheck.Result.VALID);
		String badAccount = null;
		// One digit changed somewhere: the first change that the bank's method rejects.
		for (int pos = 0; pos < 10 && badAccount == null; pos++) {
			for (char d = '0'; d <= '9' && badAccount == null; d++) {
				String acc = "0532013000".substring(0, pos) + d + "0532013000".substring(pos + 1);
				if (AccountCheck.check("13", "37040044", acc) == AccountCheck.Result.INVALID) {
					badAccount = germanIban("37040044", acc);
				}
			}
		}
		check("valid IBAN checksum, but no such account number", Iban.valid(badAccount) && !Banks.plausible(badAccount));

		// Reading a whole invoice
		InvoiceReader.Reading r = InvoiceReader.read(page(INVOICE));
		Evidence e = new Evidence();
		e.add(r);
		Payment s = e.suggestion();
		equal("name", "Malerbetrieb Schneider GmbH", s.name);
		equal("iban", "DE89370400440532013000", s.iban);
		equal("amount", 85073L, s.cents);
		equal("reference", "Rechnung RE-2026-0815, Kd.-Nr. 47110", s.reference);
		equal("bic", "COBADEFFXXX", s.bic);
		equal("due", "12.12.2026", e.due);
		check("no warnings", e.flags.isEmpty());

		// Labels above values, an explicit Verwendungszweck, a payer IBAN to ignore
		String boxes = "Stadtwerke Musterstadt GmbH · Am Markt 1 · 12345 Musterstadt\n"
				+ "Herrn Max Mustermann\n"
				+ "Rechnungsnr.     Kundennr.      Datum\n"
				+ "2026/11-4711     900123         01.12.2026\n"
				+ "Rechnungsbetrag                 1.234,56 EUR\n"
				+ "Verwendungszweck: 900123 2026/11-4711\n"
				+ "Stadtwerke Musterstadt GmbH   IBAN DE02 1203 0000 0000 2020 51\n";
		e = new Evidence();
		e.add(InvoiceReader.read(page(boxes)));
		s = e.suggestion();
		equal("box name", "Stadtwerke Musterstadt GmbH", s.name);
		equal("box iban", "DE02120300000000202051", s.iban);
		equal("box amount", 123456L, s.cents);
		equal("explicit purpose", "900123 2026/11-4711", s.reference);
		equal("invoice below its label", "2026/11-4711", e.best(InvoiceReader.Field.INVOICE));

		String debit = "Der Betrag von 49,99 € wird am 15.12.2026 von Ihrem Konto DE89 3704 0044 0532 0130 00 abgebucht.\n";
		e = new Evidence();
		e.add(InvoiceReader.read(page(debit)));
		check("direct debit flagged", e.flags.contains(InvoiceReader.Flag.DIRECT_DEBIT));
		equal("payer's iban not offered", "", e.suggestion().iban);

		// The account holder in the fine print beats the letterhead; the sender is the fallback
		String holder = "##Stadtwerke Musterstadt GmbH\n"
				+ "Rechnungsbetrag                 99,00 EUR\n"
				+ "Bankverbindung: Sparkasse Musterstadt · Kontoinhaber: Stadtwerke Musterstadt Netz GmbH · IBAN DE02 1203 0000 0000 2020 51\n";
		e = new Evidence();
		e.add(InvoiceReader.read(page(holder)));
		equal("holder by label", "Stadtwerke Musterstadt Netz GmbH", e.suggestion().name);
		String column = "##Muster AG\n"
				+ "Kontoinhaber\n"
				+ "Muster Inkasso GmbH\n"
				+ "IBAN DE02 1203 0000 0000 2020 51\n";
		e = new Evidence();
		e.add(InvoiceReader.read(page(column)));
		equal("holder below its label", "Muster Inkasso GmbH", e.suggestion().name);

		// Several photos: the overview misreads the IBAN, a close-up reads it
		String blurred = INVOICE.replace("DE89 3704 0044 0532 0130 00", "DE89 3704 0O44 O5?2 0130 00");
		e = new Evidence();
		e.add(InvoiceReader.read(page(blurred)));
		equal("blurred iban not found", "", e.suggestion().iban);
		equal("but the amount is", 85073L, e.suggestion().cents);
		e.add(InvoiceReader.read(page("IBAN: DE89 3704 0044 0532 0130 00\n")));
		equal("close-up adds the iban", "DE89370400440532013000", e.suggestion().iban);
		equal("and keeps the rest", "Malerbetrieb Schneider GmbH", e.suggestion().name);
		equal("photos", 2, e.photos);

		// The paper form
		TransferForm t = new TransferForm(new Payment("Malerbetrieb Schneider GmbH", "DE89370400440532013000", "",
				85073, "Rechnung RE-2026-0815, Kd.-Nr. 47110"), "Max Mustermann, Musterstadt", "");
		equal("boxes name", "MALERBETRIEB SCHNEIDER GMBH", t.name.text);
		check("name in the boxes", !t.name.machine);
		equal("boxes line 1", "RECHNUNG RE-2026-0815,", t.reference1.text);
		equal("boxes line 2", "KD.-NR. 47110", t.reference2.text);
		equal("boxes amount", "850,73", t.amount);
		check("fits", t.cut.isEmpty());
		TransferForm m = new TransferForm(new Payment("Malerbetrieb Schneider GmbH & Co KG", "DE89370400440532013000",
				"", 1, "Kd.-Nr. Z7734120, Rech.-Nr. 5512098877, Lieferschein 5512098801"), "", "");
		check("28 to 35 characters at machine spacing", m.name.machine && m.cut.isEmpty() && m.name.text.length() == 35);
		check("long reference at machine spacing", m.reference1.machine && m.reference2.machine);
		check("too long name cut and noted",
				new TransferForm(new Payment("Eine wirklich sehr lange Firmenbezeichnung Gesellschaft mbH", "DE89370400440532013000", "", 1, ""), "", "").cut.contains("Empfänger"));

		// Umlauts and ß everywhere
		String umlauts = "##Bäckerei Müller & Söhne GmbH\n"
				+ "Große Straße 5 · 97070 Würzburg\n"
				+ "Frau Jürgen Öztürk\n"
				+ "Verwendungszweck: Brötchen-Abo Übergröße März\n"
				+ "Zahlbetrag                       12,30 €\n"
				+ "IBAN DE89 3704 0044 0532 0130 00\n";
		e = new Evidence();
		e.add(InvoiceReader.read(page(umlauts)));
		s = e.suggestion();
		equal("umlaut name", "Bäckerei Müller & Söhne GmbH", s.name);
		equal("umlaut purpose without digits", "Brötchen-Abo Übergröße März", s.reference);
		equal("decomposed umlauts are composed", "Müller", new Payment("Mu\u0308ller", "DE89370400440532013000", "", 1, "").name);
		Payment up = new Payment("Bäckerei Müller & Söhne GmbH", "DE89370400440532013000", "", 1230, "Große Übergröße");
		String uc = GiroCode.build(up);
		check("girocode keeps umlauts", uc.contains("Bäckerei Müller & Söhne GmbH") && uc.endsWith("Große Übergröße"));
		Payment qr = QrCodes.find(picture(QrCodes.encode(uc)));
		check("umlauts survive the QR code", qr != null && qr.name.equals(up.name) && qr.reference.equals(up.reference));
		String latinCode = uc.replace("BCD\n002\n1\n", "BCD\n002\n2\n");
		Payment ql = QrCodes.find(picture(QrCodes.encode(latinCode, "ISO-8859-1")));
		check("an ISO-8859-1 GiroCode is read with its umlauts", ql != null && ql.name.equals(up.name));
		Payment qe = QrCodes.find(picture(QrCodes.encode("BCD\n002\n1\nSCT\n\nPflegedienst Südmühle\nDE89370400440532013000\nEUR1.00", "UTF-8")));
		check("a code with a UTF-8 ECI", qe != null && qe.name.equals("Pflegedienst Südmühle"));
		byte[] latin = "BCD\n002\n2\nSCT\n\nPflegedienst Südmühle\nDE89370400440532013000\nEUR1.00".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
		equal("ISO-8859-1 GiroCode", "Pflegedienst Südmühle", GiroCode.parse(GiroCode.decode(latin)).name);
		byte[] mislabeled = "BCD\n002\n1\nSCT\n\nPflegedienst Südmühle\nDE89370400440532013000\nEUR1.00".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
		equal("GiroCode saying UTF-8 but holding ISO-8859-1", "Pflegedienst Südmühle", GiroCode.parse(GiroCode.decode(mislabeled)).name);
		equal("UTF-8 GiroCode", "Pflegedienst Südmühle", GiroCode.parse(GiroCode.decode(
				"BCD\n002\n1\nSCT\n\nPflegedienst Südmühle\nDE89370400440532013000\nEUR1.00".getBytes(java.nio.charset.StandardCharsets.UTF_8))).name);
		TransferForm uf = new TransferForm(up, "Jürgen Öztürk, Würzburg", "");
		equal("form capitals with umlauts", "BÄCKEREI MÜLLER & SÖHNE GMBH", uf.name.text);
		equal("ß becomes SS on the form", "GROSSE ÜBERGRÖSSE", uf.reference1.text);
		equal("payer with umlauts", "JÜRGEN ÖZTÜRK, WÜRZBURG", uf.payerName.text);
		java.io.File uf2 = java.io.File.createTempFile("invoices", ".tsv");
		uf2.delete();
		InvoiceList ul = new InvoiceList(uf2);
		ul.put(up, "1.1.2027", 0, 1);
		ul.save();
		equal("list keeps umlauts", up.name, new InvoiceList(uf2).entries.get(0).payment.name);
		uf2.delete();
		equal("bank names with umlauts", "Commerzbank Köln", Banks.of("DE89370400440532013000").name);

		// Labels never end up in the values
		equal("label stripped", "Stadtwerke Musterstadt GmbH", Labels.strip("Zahlungsempfänger: Stadtwerke Musterstadt GmbH"));
		equal("misread label stripped", "Stadtwerke Musterstadt GmbH", Labels.strip("Zahlungsemplänger Stadtwerke Musterstadt GmbH"));
		equal("two labels", "Muster AG", Labels.strip("Empfänger/Kontoinhaber: Muster AG"));
		equal("form wording", "Muster AG", Labels.strip("Angaben zum Zahlungsempfänger: Muster AG"));
		equal("purpose label", "Kd.-Nr. 4711", Labels.strip("Verwendungszweck: Kd.-Nr. 4711"));
		equal("a name starting with Zum stays", "Zum Goldenen Hirsch GmbH", Labels.strip("Zum Goldenen Hirsch GmbH"));
		equal("a label alone stays (nothing else to keep)", "Empfänger", Labels.strip("Empfänger"));
		e = new Evidence();
		e.add(InvoiceReader.read(page("Zahlungsemplänger Stadtwerke Musterstadt GmbH\nIBAN DE02 1203 0000 0000 2020 51\n")));
		equal("no label in the recipient", "Stadtwerke Musterstadt GmbH", e.suggestion().name);
		e = new Evidence();
		e.printed = GiroCode.parse("BCD\n002\n1\nSCT\n\nEmpfänger: Muster AG\nDE89370400440532013000\nEUR1.00\n\n\nVerwendungszweck: RE 4711");
		check("no labels from a GiroCode", e.suggestion().name.equals("Muster AG") && e.suggestion().reference.equals("RE 4711"));

		// A company beside the IBAN beats the letterhead
		e = new Evidence();
		e.add(InvoiceReader.read(page("##Stadtwerke Musterstadt GmbH\nBetrag 99,00 EUR\n"
				+ "Stadtwerke Musterstadt Vertrieb GmbH · Sparkasse Musterstadt · IBAN DE02 1203 0000 0000 2020 51\n")));
		equal("company in the IBAN line", "Stadtwerke Musterstadt Vertrieb GmbH", e.suggestion().name);
		e = new Evidence();
		e.add(InvoiceReader.read(page("##Muster AG\nBetrag 99,00 EUR\nBankverbindung\nMuster Inkasso GmbH\nCommerzbank AG\n"
				+ "IBAN DE89 3704 0044 0532 0130 00\nBIC COBADEFFXXX\n")));
		equal("company in the bank details block, not the bank", "Muster Inkasso GmbH", e.suggestion().name);
		check("a company by the IBAN ranks highest", InvoiceReader.BANK_NAME > InvoiceReader.HOLDER);

		// No recipient anywhere else: the name by the phone number and e-mail address
		e = new Evidence();
		e.add(InvoiceReader.read(page("Rechnung Nr. 17\nBetrag 50,00 EUR\nIBAN DE02 1203 0000 0000 2020 51\n"
				+ "Hans Meier Fliesenleger\nAm Bach 3\n71034 Böblingen\nTel. 07031 123456\nhans@meier-fliesen.de\n")));
		equal("name above the contact details", "Hans Meier Fliesenleger", e.suggestion().name);
		e = new Evidence();
		e.add(InvoiceReader.read(page("Betrag 50,00 EUR\nKarin Vogt Übersetzungen · Tel. 0711 98765 · kv@vogt.de\n")));
		equal("name in front of the contact details", "Karin Vogt Übersetzungen", e.suggestion().name);
		e = new Evidence();
		e.add(InvoiceReader.read(page("##Muster AG\nBetrag 50,00 EUR\nKarin Vogt · Tel. 0711 98765\n")));
		equal("only a last resort", "Muster AG", e.suggestion().name);

		// Turning photos
		Gray small = new Gray(3, 2, new byte[] { 1, 2, 3, 4, 5, 6 });
		Gray r90 = small.rotate(90);
		check("turned 90 clockwise", r90.width == 2 && r90.height == 3 && r90.pixels[0] == 4 && r90.pixels[1] == 1
				&& r90.pixels[5] == 3);
		check("four turns are none", java.util.Arrays.equals(small.pixels, r90.rotate(90).rotate(90).rotate(90).pixels));
		check("180 is two turns", java.util.Arrays.equals(small.rotate(180).pixels, r90.rotate(90).pixels));
		check("sideways words do not count", Orientation.score("0\t95\t0\t0\t20\t80\tRechnung\n") == 0
				&& Orientation.score("0\t95\t0\t0\t80\t20\tRechnung\n") == 1);

		// Recognition noise with a legal form in it is no name
		e = new Evidence();
		e.add(InvoiceReader.read(page("##Bäckerei Müller & Söhne GmbH\nBäckerei Müller & Söhne Lu 19 11 0 SE CE 2 he\n"
				+ "IBAN DE89 3704 0044 0532 0130 00\n")));
		equal("garbled line not taken", "Bäckerei Müller & Söhne GmbH", e.suggestion().name);
		check("legal form at the end", InvoiceReader.legalForm("Muster SE") && InvoiceReader.legalForm("Muster GmbH & Co. KG")
				&& !InvoiceReader.legalForm("Muster SE Abteilung Nord"));

		// Repetitions on the page as a check of text without a checksum
		e = new Evidence();
		e.add(InvoiceReader.read(page("##Malerbetrieb Schneider GmbH\nGesamtbetrag 99,00 €\n"
				+ "Malerbetrieb Schneider GmbH · Hauptstraße 1 · 80331 München\n")));
		Evidence.Value nv = e.find(InvoiceReader.Field.NAME, "Malerbetrieb Schneider GmbH");
		check("a name read alike at two places counts twice", nv != null && nv.readings >= 2 && nv.variants.isEmpty());
		e = new Evidence();
		e.add(InvoiceReader.read(page("##Malerbetrieb Schneider GmbH\nGesamtbetrag 99,00 €\n"
				+ "Malerbetrieb Schne1der GmbH · Hauptstraße 1 · 80331 München\n"
				+ "Malerbetrieb Schneider GmbH · Geschäftsführer P. Schneider\n")));
		equal("the spelling read more often wins", "Malerbetrieb Schneider GmbH", e.suggestion().name);
		nv = e.find(InvoiceReader.Field.NAME, "Malerbetrieb Schneider GmbH");
		check("a name read differently somewhere is unsure", nv != null && e.unsure(InvoiceReader.Field.NAME, nv)
				&& String.join(" ", e.conflicts()).contains("Schne1der"));
		e = new Evidence();
		e.add(InvoiceReader.read(page("IBAN: DE89 3704 0044 0532 0130 00\n")));
		check("one place found twice (cell and row) is one reading",
				e.find(InvoiceReader.Field.IBAN, "DE89370400440532013000").readings == 1);
		e = new Evidence();
		e.add(InvoiceReader.read(page("Gesamtbetrag 77,00 €\nBitte überweisen Sie 77,00 € bis zum 1.1.2027.\n")));
		check("an amount printed twice is confirmed", !e.unsure(InvoiceReader.Field.AMOUNT, e.find(InvoiceReader.Field.AMOUNT, "77,00")));

		e = new Evidence();
		e.add(InvoiceReader.read(page("##Bei Spiel GmbH\nKundennummer: 4711\nBitte bei Zahlung angeben:\nKontoinhaber:\nGesamtbetrag 10,00 €\n")));
		Evidence onlyCustomer = new Evidence();
		onlyCustomer.add(InvoiceReader.read(page("Kundennummer: 4711\nGesamtbetrag 10,00 €\n")));
		check("a reference from the customer number alone is noted", String.join(" ", onlyCustomer.conflicts()).contains("Kundennummer"));
		check("unread reference and holder are noted", String.join(" ", e.conflicts()).contains("Verwendungszweck")
				&& String.join(" ", e.conflicts()).contains("Kontoinhaber"));

		// Lessons from an insurance invoice (no real data here)
		e = new Evidence();
		e.add(InvoiceReader.read(page("[XY direkt\nWir sind für Sie da\nwww.xy-direkt.de\nXY Direkt Versicherung, 12345 Musterstadt\n"
				+ "Herrn\nMax Muster\nStraße 1\n12345 Ort\n"
				+ "Beitragsrechnung zu Ihrer Kraftfahrtversicherung Nr. 4.512.338 (bitte stets angeben)\n"
				+ "Ihr neuer Beitrag     525,60 EUR\nIBAN     Verwendungszweck     Beitrag\n"
				+ "XY Musterversicherung Aktiengesellschaft\nIBAN: DE89 3704 0044 0532 0130 00\n")));
		check("a slogan is no name, a spelled-out legal form is", !e.suggestion().name.contains("Wir sind")
				&& e.suggestion().name.contains("Aktiengesellschaft"));
		equal("the number before (bitte stets angeben)", "4.512.338", e.suggestion().reference);

		// Invoice and customer number always in the reference, the "angeben" value first
		e = new Evidence();
		e.add(InvoiceReader.read(page("Bitte bei Zahlung angeben:\nVertragsnummer 55-123\nRechnungsnummer: R-7781\nKundennummer: K-4400\n")));
		equal("purpose plus invoice and customer number", "Vertragsnummer 55-123, Rechnung R-7781, Kd.-Nr. K-4400", e.suggestion().reference);
		e = new Evidence();
		e.add(InvoiceReader.read(page("Bitte bei Zahlung angeben:\nRechnungsnummer 2026-700345-1\nBetrag 202,50 €\n")));
		check("an invoice number already in the purpose is not doubled", e.suggestion().reference.equals("Rechnungsnummer 2026-700345-1"));
		e = new Evidence();
		e.add(InvoiceReader.read(page("Rettungsdienst Musterland gGmbH\nLeistungsabrechnung\nE-Mail abrechnung@rd-musterland.de\n"
				+ "IBAN DE89 3704 0044 0532 0130 00\n")));
		equal("gGmbH is a legal form, a department is no name", "Rettungsdienst Musterland gGmbH", e.suggestion().name);

		for (String lf : new String[] { "Muster GmbH", "Muster gGmbH", "Muster UG (haftungsbeschränkt)", "Muster gUG",
				"Muster AG", "Muster SE", "Muster KG", "Muster GmbH & Co. KG", "Muster AG & Co. KGaA", "Muster KGaA",
				"Muster OHG", "Muster GbR", "Muster PartG mbB", "Muster e.K.", "Muster e.Kfm.", "Muster e.V.", "Muster eG",
				"Muster VVaG", "Muster GesmbH", "Muster Ges.m.b.H.", "Muster Sàrl", "Muster SA", "Muster Ltd.",
				"Muster Limited", "Muster Inc.", "Muster LLC", "Muster B.V.", "Muster N.V.", "Stadtwerke Muster AöR",
				"Muster Stiftung", "Muster Unternehmergesellschaft", "Muster eingetragener Verein",
				"Muster Gesellschaft mit beschränkter Haftung", "Muster Kommanditgesellschaft auf Aktien" }) {
			check("legal form: " + lf, InvoiceReader.legalForm(lf));
		}
		check("no legal form", !InvoiceReader.legalForm("Muster Bau") && !InvoiceReader.legalForm("Leistungsabrechnung"));
		e = new Evidence();
		e.add(InvoiceReader.read(page("Rettungsdienst Musterland-Süd gGmbH\nRettungsdienst\n"
				+ "Musterland-Süd gGmbH · Aufsichtsrat\nIBAN DE89 3704 0044 0532 0130 00\n")));
		check("a name cut off at the line start is part of the whole", e.conflicts().isEmpty()
				&& e.suggestion().name.startsWith("Rettungsdienst Musterland"));

		Evidence across = new Evidence();
		across.add(InvoiceReader.read(page("##Musterhilfe Nord gGmbH\nMusterhilfe Nord gGmbH · Straße 1 · 12345 Ort\n"
				+ "Musterhilfe Nord gGmbH · Geschäftsführer\n")), false, "a");
		across.add(InvoiceReader.read(page("Musterhilfe Nord 9gGmbH · Geschäftsführer\n")), true, "a");
		check("a garbled second reading of a name read three times is no contradiction", across.conflicts().isEmpty()
				&& across.suggestion().name.equals("Musterhilfe Nord gGmbH"));
		check("boilerplate about reminders is none", !InvoiceReader.read(page("Rechnung\nSie geraten 30 Tage nach Fälligkeit "
				+ "in Verzug, ohne dass es einer Mahnung bedarf.\nGesamtbetrag 202,50 €\n")).flags.contains(InvoiceReader.Flag.REMINDER));
		// A GiroCode beside another QR code (a portal link)
		{
			boolean[][] link = QrCodes.encode("https://portal.example.de/#/login?id=123456789&invoice=2026-700345-1");
			boolean[][] gc = QrCodes.encode(GiroCode.build(new Payment("Muster gGmbH", "DE89370400440532013000", "", 20250,
					"Rechnungsnummer 2026-700345-1")));
			int px = 3, n = 900;
			byte[] img = new byte[n * n];
			java.util.Arrays.fill(img, (byte) 255);
			for (int pass = 0; pass < 2; pass++) {
				boolean[][] qrm = pass == 0 ? link : gc;
				int ox = pass == 0 ? 60 : 560, oy = pass == 0 ? 600 : 620;
				for (int y = 0; y < qrm.length * px; y++) {
					for (int x = 0; x < qrm.length * px; x++) {
						img[(oy + y) * n + ox + x] = (byte) (qrm[y / px][x / px] ? 0 : 255);
					}
				}
			}
			List<String> codes = QrCodes.texts(new Gray(n, n, img));
			boolean giro = false;
			for (String c : codes) {
				giro |= GiroCode.parse(c) != null;
			}
			check("GiroCode found beside a portal link", giro);
		}

		InvoiceReader.Reading w;
		// Lessons from the web corpus
		e = new Evidence();
		e.add(InvoiceReader.read(page("Rechnungsersteller\nLieferant GmbH\nRechnungsempfänger\nKunden AG Mitte\nHans Muster\n"
				+ "Referenz (bitte bei Zahlung angeben)     2013-471102\nRechnungssumme Netto (excl. USt.)     473,00\n"
				+ "Steuer 7 %     19,25\nSteuer 19 %     37,62\nRechnungssumme Brutto (inkl. USt.)     529,87\n"
				+ "IBAN DE08 7009 0100 1234 5678 90\n")));
		equal("sender by label, not the invoice's addressee", "Lieferant GmbH", e.suggestion().name);
		equal("gross total with inkl. USt.", 52987L, e.suggestion().cents);
		equal("reference after a bracketed label", "2013-471102", e.suggestion().reference);
		e = new Evidence();
		e.add(InvoiceReader.read(page("Kontoname :          Tanja Schneider\nIBAN:                DE75512108001245126199\n")));
		equal("holder in the column beside its label", "Tanja Schneider", e.suggestion().name);
		w = InvoiceReader.read(page("Steuerbefreit nach $4 Nr. 10a UStG\nGesamtbetrag der Abschläge -0,00\nGesamtbetrag 107,72 €\n"));
		check("no false currency or credit", w.flags.isEmpty());

		// Warnings that stop a wrong transfer
		w = InvoiceReader.read(page("##Gutschrift Nr. 4711\nGesamtbetrag 50,00 €\n"));
		check("credit note", w.flags.contains(InvoiceReader.Flag.CREDIT));
		w = InvoiceReader.read(page("Rechnung\nGesamtbetrag 50,00-\n"));
		check("trailing minus total is a credit", w.flags.contains(InvoiceReader.Flag.CREDIT) && w.of(InvoiceReader.Field.AMOUNT).isEmpty());
		w = InvoiceReader.read(page("Rechnung\nGesamtbetrag 120,00 CHF\n"));
		check("foreign currency", w.flags.contains(InvoiceReader.Flag.FOREIGN_CURRENCY));
		w = InvoiceReader.read(page("Zahlung per Lastschrift oder Überweisung möglich.\nGesamtbetrag 50,00 €\n"));
		check("boilerplate Lastschrift is no direct debit", !w.flags.contains(InvoiceReader.Flag.DIRECT_DEBIT));
		w = InvoiceReader.read(page("Der Betrag wird am 01.03.2027 von Ihrem Konto abgebucht.\n"));
		check("announced direct debit", w.flags.contains(InvoiceReader.Flag.DIRECT_DEBIT));
		w = InvoiceReader.read(page("Nachzahlung 131,44 €\nIhr neuer monatlicher Abschlag von 94,00 € wird ab Februar per Lastschrift eingezogen.\n"));
		check("future instalments by debit are no direct debit of this amount", !w.flags.contains(InvoiceReader.Flag.DIRECT_DEBIT));
		w = InvoiceReader.read(page("Mahnung\nRechnungsbetrag          100,00 €\nMahngebühr                5,00 €\n"
				+ "Verzugszinsen             1,20 €\nGesamtforderung         106,20 €\n"));
		check("reminder", w.flags.contains(InvoiceReader.Flag.REMINDER));
		equal("reminder total with fees", "106,20", w.of(InvoiceReader.Field.AMOUNT).get(0).value);
		check("the total is the sum above it", w.of(InvoiceReader.Field.AMOUNT).get(0).verified);
		w = InvoiceReader.read(page("Offene Posten\nRE 1001 vom 01.10.2026     10,00 €\nRE 1002 vom 01.11.2026     12,00 €\n"
				+ "RE 1003 vom 01.12.2026     14,00 €\n"));
		check("several open items", w.flags.contains(InvoiceReader.Flag.MANY_ITEMS));
		w = InvoiceReader.read(page("Rechnungsbetrag      Fällig am\n1.234,56 €           01.03.2027\nPosition 99,00 €\n"));
		equal("amount below its label", "1.234,56", w.of(InvoiceReader.Field.AMOUNT).get(0).value);
		w = InvoiceReader.read(page("Rechnungsdatum: 01.12.2026\nZahlbar innerhalb von 14 Tagen ohne Abzug.\n"));
		equal("due from the payment term", "15.12.2026", w.due);
		w = InvoiceReader.read(page("Bei Zahlung bis 10.12.2026 gewähren wir 2 % Skonto.\n"));
		check("skonto", w.skontoPercent == 2 && "10.12.2026".equals(w.skontoUntil));
		w = InvoiceReader.read(page("Bitte als Referenz angeben: RF18 539O 0754 7034\n"));
		equal("RF repaired by its checksum", "RF18539007547034", w.of(InvoiceReader.Field.RF).isEmpty() ? "" : w.of(InvoiceReader.Field.RF).get(0).value);

		// How sure a value is, and contradictions
		Evidence once = new Evidence();
		once.add(InvoiceReader.read(page("Gesamtbetrag 77,00 €\n")));
		check("an amount read once is unsure", once.unsure(InvoiceReader.Field.AMOUNT, once.find(InvoiceReader.Field.AMOUNT, "77,00")));
		Evidence summed = new Evidence();
		summed.add(InvoiceReader.read(page("Netto 100,00 €\nMwSt 19 % 19,00 €\nGesamtbetrag 119,00 €\n")));
		check("an amount that is the sum is sure", !summed.unsure(InvoiceReader.Field.AMOUNT, summed.find(InvoiceReader.Field.AMOUNT, "119,00")));
		Evidence twice = new Evidence();
		twice.add(InvoiceReader.read(page("Gesamtbetrag 77,00 €\n")), false, "a");
		twice.add(InvoiceReader.read(page("77,00\n")), true, "a");
		check("an amount read alike twice is sure", !twice.unsure(InvoiceReader.Field.AMOUNT, twice.find(InvoiceReader.Field.AMOUNT, "77,00")));
		Evidence two = new Evidence();
		two.add(InvoiceReader.read(page("Rechnungsnummer: A-1001\nGesamtbetrag 10,00 €\n")));
		two.add(InvoiceReader.read(page("Rechnungsnummer: B-2002\nGesamtbetrag 20,00 €\n")));
		check("two invoices noticed", String.join(" ", two.conflicts()).contains("zwei Rechnungen"));
		Evidence withCode = new Evidence();
		withCode.add(InvoiceReader.read(page("Gesamtbetrag 10,00 €\n")));
		withCode.addCode(new Payment("X GmbH", "DE89370400440532013000", "", 900, ""));
		check("a GiroCode amount not on the page is noticed", String.join(" ", withCode.conflicts()).contains("GiroCode"));

		// A place in a turned picture found again in the original
		byte[] px = new byte[7 * 5];
		for (int k = 0; k < px.length; k++) {
			px[k] = (byte) k;
		}
		Gray raw = new Gray(7, 5, px);
		boolean all = true;
		for (int turn : new int[] { 0, 90, 180, 270 }) {
			Gray turned = raw.rotate(turn);
			int[] place = Gray.unturn(1, 2, 3, 2, turn, raw.width, raw.height);
			Gray a = turned.crop(1, 2, 3, 2, 1), b = raw.crop(place[0], place[1], place[2], place[3], 1).rotate(turn);
			all &= java.util.Arrays.equals(a.pixels, b.pixels);
		}
		check("unturn finds the same pixels", all);

		// The list of invoices
		java.io.File lf = java.io.File.createTempFile("invoices", ".tsv");
		lf.delete();
		InvoiceList il = new InvoiceList(lf);
		Payment inv = new Payment("Malerbetrieb\tSchneider GmbH", "DE89370400440532013000", "", 85073, "Rechnung RE-2026-0815\nzwei");
		InvoiceList.Entry first = il.put(inv, "12.12.2026", 0, 1000);
		first.done = true;
		il.save();
		InvoiceList back2 = new InvoiceList(lf);
		check("list survives saving", back2.entries.size() == 1 && back2.entries.get(0).done
				&& back2.entries.get(0).payment.name.equals(inv.name) && back2.entries.get(0).payment.reference.equals(inv.reference));
		Payment again = new Payment("Malerbetrieb Schneider", "DE89370400440532013000", "", 85073, "Rechnung RE-2026-0815\nzwei");
		check("same IBAN and reference is the same invoice", back2.same(again) != null);
		Payment nextMonth = new Payment("Malerbetrieb\tSchneider GmbH", "DE89370400440532013000", "", 85073, "Rechnung RE-2026-0901");
		check("same IBAN and amount but another invoice number is not the same", back2.same(nextMonth) == null
				&& back2.similar(nextMonth) != null);
		check("same name, other account is noticed",
				back2.otherAccount(new Payment("Malerbetrieb Schneider GmbH", "DE02120300000000202051", "", 1, "x")) != null);
		check("another amount and reference is another invoice",
				back2.same(new Payment("X", "DE89370400440532013000", "", 100, "Rechnung RE-2026-0999")) == null);
		back2.put(again, null, 0, 2000);
		check("a second scan updates, keeps done", back2.entries.size() == 1 && back2.entries.get(0).done);
		lf.delete();

		System.out.println(passed + " passed, " + failed + " failed");
		if (failed > 0) {
			System.exit(1);
		}
	}
}
