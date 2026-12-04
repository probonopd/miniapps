/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads what a German invoice asks to be paid from one recognized photo: candidates for each field, each with a
 * score from what surrounds it (labels, position, type size, arithmetic), so that several photos of the same
 * invoice can be added up in {@link Evidence}.
 */
final class InvoiceReader {
	private InvoiceReader() {
	}

	enum Field {
		NAME, IBAN, BIC, AMOUNT, INVOICE, CUSTOMER, PURPOSE, RF
	}

	/** What the invoice says besides the transfer data, shown as a warning. */
	enum Flag {
		/** It is collected by direct debit: nothing to transfer. */
		DIRECT_DEBIT,
		/** It is paid already. */
		PAID,
		/** A credit note: the money goes to the user, nothing to transfer. */
		CREDIT,
		/** Amounts in another currency than euro: a SEPA transfer in euro would be wrong. */
		FOREIGN_CURRENCY,
		/** A reminder: the amount to pay may include fees and interest besides the old invoice amount. */
		REMINDER,
		/** Several open items or invoices: which amount is meant is a choice for the user. */
		MANY_ITEMS
	}

	/** Where a value stands on the photo, and how sure Tesseract was of its least certain word. */
	static final class Source {
		final int x, y, w, h;
		/** Lowest word confidence (0 to 100). */
		final int conf;
		/** Height of its text (median word height): to show it at a readable size, one line or two. */
		final int lineHeight;

		Source(int x, int y, int w, int h, int conf) {
			this(x, y, w, h, conf, h);
		}

		Source(int x, int y, int w, int h, int conf, int lineHeight) {
			this.x = x;
			this.y = y;
			this.w = w;
			this.h = h;
			this.conf = conf;
			this.lineHeight = Math.max(1, lineHeight);
		}

		static Source of(List<Page.Word> words) {
			if (words.isEmpty()) {
				return null;
			}
			int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, x1 = 0, y1 = 0, conf = 100;
			List<Integer> hs = new ArrayList<>();
			for (Page.Word w : words) {
				x0 = Math.min(x0, w.x);
				y0 = Math.min(y0, w.y);
				x1 = Math.max(x1, w.x + w.w);
				y1 = Math.max(y1, w.y + w.h);
				conf = Math.min(conf, w.conf);
				hs.add(w.h);
			}
			hs.sort(null);
			return new Source(x0, y0, x1 - x0, y1 - y0, conf, hs.get(hs.size() / 2));
		}
	}

	static final class Candidate {
		final Field field;
		final String value;
		final double score;
		/** IBAN: checksum correct as read; amount: confirmed by the sum of other amounts on the page. */
		final boolean verified;
		/** Where it was read (the best place); null when not known. */
		Source source;
		/** All places on the page it was read at: each separate place is a reading of its own. */
		final List<Source> places = new ArrayList<>();
		/** Spellings read at other places that differ by a letter or two ("Mül1er GmbH"): read differently. */
		final java.util.Set<String> variants = new java.util.LinkedHashSet<>();
		/** Places that showed one of the other spellings. */
		int variantCount;

		Candidate(Field field, String value, double score, boolean verified) {
			this.field = field;
			this.value = value;
			this.score = score;
			this.verified = verified;
		}

		Candidate at(Source s) {
			source = s;
			if (s != null) {
				places.add(s);
			}
			return this;
		}

		/**
		 * Separate places it was read at (at least 1): the same place found twice (in its cell and in its row)
		 * counts once.
		 */
		int count() {
			List<Source> distinct = new ArrayList<>();
			for (Source p : places) {
				boolean same = false;
				for (Source d : distinct) {
					same |= Math.abs((p.y + p.h / 2) - (d.y + d.h / 2)) < Math.max(p.h, d.h)
							&& p.x < d.x + d.w && d.x < p.x + p.w;
				}
				if (!same) {
					distinct.add(p);
				}
			}
			return Math.max(1, distinct.size());
		}

		@Override
		public String toString() {
			return field + "=" + value + " (" + Math.round(score * 10) / 10.0 + (verified ? ", verified" : "") + ")";
		}
	}

	static final class Reading {
		final List<Candidate> candidates = new ArrayList<>();
		final Set<Flag> flags = EnumSet.noneOf(Flag.class);
		/** Fälligkeit as printed ("12.12.2026"), or computed from the invoice date and a payment term, or null. */
		String due;
		/** The invoice mentions a QR code or GiroCode to pay with. */
		boolean mentionsCode;
		/** A label of the reference to give / of the account holder was found, but no value for it. */
		boolean purposeUnread, holderUnread;
		/** Skonto offered: percent and until when ("12.12.2026", or null). */
		double skontoPercent;
		String skontoUntil;

		List<Candidate> of(Field f) {
			List<Candidate> l = new ArrayList<>();
			for (Candidate c : candidates) {
				if (c.field == f) {
					l.add(c);
				}
			}
			l.sort((a, b) -> Double.compare(b.score, a.score));
			return l;
		}
	}

	private static Pattern p(String re) {
		return Pattern.compile(re, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	}

	// German amounts: 1.234,56 or 1234,56, optionally with € or EUR; not part of a longer number or a date.
	private static final Pattern MONEY = p("(?<![\\d.,])(-?\\d{1,3}(?:[.\\s]\\d{3})+|-?\\d{1,7}),(\\d{2})(?![\\d,]|\\.\\d)");
	private static final Pattern UNIT_AFTER = p("^\\s*(%|m²|m2|m³|qm|std|h\\b|kg|stk|stück|km|kwh|l\\b|min)");

	private static final Object[][] AMOUNT_LABELS = {
			{ p("gesamtbetrag|rechnungsbetrag|zahlbetrag|zahlungsbetrag|endbetrag|zu\\s*zahlen|zahlbar(?:er)?\\s*betrag|"
					+ "f[äa]lliger\\s*betrag|offener\\s*betrag|zu\\s*[üu]berweisen|rechnungssumme|gesamtsumme|bruttobetrag|"
					+ "gesamt\\s*brutto|summe\\s*brutto|brutto\\s*summe|endsumme|forderungsbetrag|nachzahlung|gesamtforderung|"
					+ "zu\\s*zahlender\\s*betrag|offene[rn]?\\s*(?:gesamt)?betrag|forderung\\s*gesamt|ausstehender\\s*betrag"), 10.0 },
			{ p("[üu]berweisen\\s+sie|betrag\\s+von|in\\s+h[öo]he\\s+von"), 8.0 },
			{ p("\\bbrutto|\\bgesamt\\b|\\bsumme\\b|\\btotal\\b"), 5.0 },
			{ p("\\bbetrag\\b|\\beur\\b|€"), 1.5 },
			{ p("netto|zwischensumme|\\bsumme\\s*netto|warenwert"), -6.0 },
			{ p("mwst|ust\\b|umsatzsteuer|mehrwertsteuer|zzgl|zuz[üu]glich|steuer\\b"), -8.0 },
			{ p("einzelpreis|e-preis|ep\\b|st[üu]ckpreis|preis\\s*/|je\\s+st"), -4.0 },
			{ p("skonto|rabatt|nachlass|abz[üu]glich|gutschrift|erstattung|guthaben"), -5.0 },
			{ p("bereits\\s*(?:bezahlt|gezahlt|geleistet)|anzahlung|abschlag|vorauszahlung|erhalten"), -5.0 },
			{ p("menge|anzahl|stunden"), -3.0 },
			// Parts of a reminder's total, not the total.
			{ p("mahngeb[üu]hr|verzugszinsen|\\bzinsen\\b|geb[üu]hr|auslagen|inkassokosten"), -3.0 } };

	/** Labels whose value is the invoice number, customer number or the reference to give, with their field. */
	private static final Object[][] REF_LABELS = {
			{ p("verwendungszweck|zahlungsreferenz|bitte\\b[^.]{0,50}?\\bangeben|bitte\\b[^.]{0,30}?\\bangabe\\s+(?:von|der|des)?\\s*$"),
					Field.PURPOSE, 12.0 },
			{ p("kassenzeichen|buchungszeichen|zahlungskennzeichen"), Field.PURPOSE, 12.0 },
			{ p("^\\W*referenz(?:nummer)?\\b|zahlungsreferenz"), Field.PURPOSE, 11.0 },
			{ p("rechnungs\\s*-?\\s*(?:nummer|nr\\.?)|rechnung\\s*(?:nr\\.?|nummer|#)|\\bre\\.?\\s*-?\\s*nr\\.?|"
					+ "\\brg\\.?\\s*-?\\s*nr\\.?|\\brech\\.?\\s*-?\\s*nr\\.?|belegnummer|beleg\\s*-?\\s*nr\\.?|rechnungsnr|invoice\\s*(?:no|number)"),
					Field.INVOICE, 10.0 },
			{ p("kunden\\s*-?\\s*(?:nummer|nr\\.?)|\\bkd\\.?\\s*-?\\s*nr\\.?|kundennr|kunden-?id|"
					+ "vertrags\\s*-?\\s*(?:nummer|nr\\.?)|vertragskonto|mitglieds\\s*-?\\s*(?:nummer|nr\\.?)|aktenzeichen"),
					Field.CUSTOMER, 7.0 } };

	/** A neighboring column's header ("IBAN | Verwendungszweck | Beitrag"): no value of the label beside it. */
	private static final Pattern HEADER = p("\\W*(?:beitrag|betrag|iban|bic|empf[äa]nger|f[äa]llig(?:keit)?|datum|summe|"
			+ "gesamt|menge|preis|zeitraum|konto|bank)\\W*");

	/** Whether the text has a German amount ("1.234,56"). */
	static boolean hasAmount(String t) {
		return MONEY.matcher(t).find();
	}

	/** Whether the text has a label of the reference to give (Verwendungszweck, invoice or customer number). */
	static boolean hasReferenceLabel(String t) {
		for (Object[] l : REF_LABELS) {
			if (((Pattern) l[0]).matcher(t).find()) {
				return true;
			}
		}
		return false;
	}

	/** Labels of the account holder, who is to receive the money; usually in the fine print by the IBAN. */
	static final Pattern NAME_LABEL = p("kontoinhaber(?:in)?|kontoname|kontobezeichnung|name\\s+des\\s+kontoinhabers|"
			+ "empf[äa]ngername|zahlungsempf[äa]nger|(?<![\\p{L}-])empf[äa]nger|beg[üu]nstigter|"
			+ "(?<![\\p{L}-])inhaber(?:in)?");
	/** Score of a name given as account holder: above any sender (letterhead, return address, footer); only a
	 * company right by the IBAN ({@link #BANK_NAME}) ranks higher. */
	/** Bonus of a name with a legal form (GmbH, AG, e.K., ...) over one without. */
	static final double LEGAL_FORM_BONUS = 3;
	static final double HOLDER = 20;
	/** Where the holder's name ends in a line of bank details: "Kontoinhaber: X GmbH · IBAN ...". */
	private static final Pattern HOLDER_END = p("\\s*[·•|]\\s*|\\s{3,}|\\s+-\\s+|,?\\s+(?:iban|bic|swift|bank|konto)\\b");
	/**
	 * Legal forms (Rechtsformen): German, Austrian, Swiss and the common foreign ones, abbreviated and spelled out.
	 * A name ending in one is a company's.
	 */
	private static final Pattern LEGAL_FORM = p("(?<![\\p{L}])("
			// GmbH and UG with their non-profit and co. variants
			+ "g?gmbh(?:\\s*&\\s*co\\.?\\s*(?:kg|ohg))?|mbh|ges\\.?\\s?m\\.?\\s?b\\.?\\s?h\\.?|gesmbh|"
			+ "g?ug(?:\\s*\\(haftungsbeschr[äa]nkt\\))?(?:\\s*&\\s*co\\.?\\s*kg)?|"
			// stock companies, partnerships, sole traders, associations, cooperatives
			+ "g?ag(?:\\s*&\\s*co\\.?\\s*(?:kg|kgaa|ohg))?|se(?:\\s*&\\s*co\\.?\\s*kg)?|kgaa|kg|ohg|gbr|"
			+ "partg(?:\\s*mbb)?|partgmbb|e\\.\\s?k\\.|e\\.\\s?kfm\\.|e\\.\\s?kfr\\.|e\\.\\s?v\\.|e\\.\\s?g\\.|eg|vvag|ewiv|sce|"
			+ "invag|reit-ag|k[öo]r|a[öo]r|& co\\.?(?:\\s*kg)?|"
			// spelled out
			+ "aktiengesellschaft|kommanditgesellschaft(?:\\s+auf\\s+aktien)?|genossenschaft|eingetragene\\s+genossenschaft|"
			+ "gesellschaft\\s+mit\\s+beschr[äa]nkter\\s+haftung|gemeinn[üu]tzige\\s+gmbh|unternehmergesellschaft|"
			+ "gesellschaft\\s+b[üu]rgerlichen\\s+rechts|offene\\s+handelsgesellschaft|partnerschaftsgesellschaft|"
			+ "eingetragener\\s+verein|eingetragene[rn]?\\s+kauf(?:mann|frau)|versicherungsverein\\s+auf\\s+gegenseitigkeit|"
			+ "europ[äa]ische\\s+gesellschaft|stiftung(?:\\s+(?:b[üu]rgerlichen|[öo]ffentlichen)\\s+rechts)?|zweckverband|"
			+ "eigenbetrieb|k[öo]rperschaft\\s+des\\s+[öo]ffentlichen\\s+rechts|anstalt\\s+des\\s+[öo]ffentlichen\\s+rechts|"
			// Swiss and foreign
			+ "s[àa]rl|s\\.\\s?[àa]\\s?r\\.\\s?l\\.|s\\.\\s?a\\.|sa|ltd\\.?|limited|plc|inc\\.?|llc|b\\.\\s?v\\.|n\\.\\s?v\\."
			+ ")(?=[\\s.,)]|$)");
	private static final Pattern NOT_A_NAME = p("stra(ß|ss)e|str\\.|\\bweg\\b|platz|allee|ring\\b|gasse|postfach|"
			+ "\\b\\d{5}\\b|telefon|tel\\.|fax|e-?mail|www\\.|@|http|gesch[äa]ftsf[üu]hr|vorstand|sitz\\b|"
			+ "amtsgericht|hrb|hra|registergericht|ust-?id|steuer|iban|bic|bankverbindung|seite\\s*\\d|datum|"
			// A street without a street word: words, then a house number ("Am Bach 3", "Lindenhof 12a").
			+ "^\\D+\\s\\d{1,4}\\s?[a-z]?(?:\\s*[-/]\\s*\\d{1,4}[a-z]?)?$");
	private static final Pattern BANK = p("bank|sparkasse|kasse\\b|volksbank|raiffeisen|giro|comdirect|\\bdkb\\b|\\bing\\b");
	private static final Pattern ADDRESSEE = p("^(herrn?|frau|familie|firma|an\\b)|rechnungsempf[äa]nger|"
			+ "leistungsempf[äa]nger|warenempf[äa]nger|lieferanschrift|rechnungsanschrift|kunde\\b|auftraggeber");
	/** Labels of the sender's block ("Rechnungsersteller"): its first line is the company that bills. */
	private static final Pattern SENDER = p("rechnungs-?\\s*(?:er)?steller|^lieferant(?:\\s*:|$)|verk[äa]ufer|auftragnehmer|absender|leistungserbringer");
	/** Score of the company in the sender's block, named so by a label. */
	static final double SENDER_NAME = 13;

	private static final Pattern IBAN_GOOD = p("iban|bankverbindung|konto|zahlbar|[üu]berweis|bank|sparkasse");
	private static final Pattern IBAN_PAYER = p("ihr(?:e|em|er)?\\s+(?:iban|konto|bankverbindung)|von\\s+ihrem|"
			+ "abgebucht|eingezogen|lastschrift|mandat|zahler");
	/**
	 * Direct debit announced for this invoice ("wird ... abgebucht", "Mandatsreferenz"); the mere word
	 * "Lastschrift" in boilerplate ("Zahlung per Lastschrift oder Überweisung") is no such announcement, and
	 * warnings that cry wolf get ignored.
	 */
	private static final Pattern DIRECT_DEBIT = p("\\b(?:wird|werden)\\b.{0,70}?\\b(?:abgebucht|eingezogen|abgebucht)\\b|"
			+ "\\bbuchen\\s+wir\\b.{0,60}?\\bab\\b|\\bziehen\\s+wir\\b.{0,60}?\\bein\\b|mandatsreferenz|"
			+ "per\\s+(?:sepa-?)?lastschrift\\s+(?:von|ab|ein)|lastschrifteinzug|bankeinzug\\s+(?:vom|von|am)");
	private static final Pattern FUTURE_DEBIT = p("abschl[äa]g|k[üu]nftig|monatlich|\\bab\\s+(?:januar|februar|m[äa]rz|april|mai|juni|"
			+ "juli|august|september|oktober|november|dezember|dem\\s+\\d|\\d{1,2}\\.\\d{1,2}\\.)");
	private static final Pattern PAID = p("bereits\\s+(?:bezahlt|beglichen)|dankend\\s+erhalten|betrag\\s+erhalten|"
			+ "bezahlt\\s+am|keine\\s+zahlung\\s+erforderlich");
	/** A credit note or refund: money that comes to the user. */
	private static final Pattern CREDIT = p("^\\W*(?:gutschrift|stornorechnung|storno)\\b|gutschrift\\s*(?:nr|nummer)|"
			+ "zu\\s+ihren\\s+gunsten|ihr\\s+guthaben|erstattungsbetrag|wird\\s+ihnen\\b.{0,40}?\\b(?:überwiesen|erstattet|"
			+ "gutgeschrieben)|(?:wir\\s+)?erstatten\\s+ihnen");
	/** Amounts in another currency than euro. */
	/** Only next to an amount with cents: "§ 4" read as "$4" is no currency. */
	private static final Pattern FOREIGN = p("(?:\\bCHF|\\bUSD|\\bGBP|\\bSFr\\.?|£|\\$)\\s*\\d[\\d.',]*[.,]\\d{2}\\b|"
			+ "\\d[.,]\\d{2}\\s*(?:CHF|USD|GBP|SFr|£|\\$)");
	private static final Pattern REMINDER_TITLE = p("^\\W*(?:\\d\\.\\s*|letzte\\s+|erste\\s+|zweite\\s+|dritte\\s+)?"
			+ "(?:mahnung|zahlungserinnerung|zahlungsaufforderung)\\b");
	private static final Pattern REMINDER = p("\\bmahnung\\b|zahlungserinnerung|\\binkasso|zahlungsaufforderung|"
			+ "mahngeb[üu]hr|verzugszinsen");
	private static final Pattern MANY_ITEMS = p("offene\\s+posten|kontoauszug|sammelrechnung|folgende\\s+rechnungen|"
			+ "offene\\s+rechnungen|offene\\s+forderungen");
	private static final Pattern SKONTO = p("(\\d{1,2}(?:,\\d{1,2})?)\\s*%\\s*skonto|skonto\\D{0,20}?(\\d{1,2}(?:,\\d{1,2})?)\\s*%");
	private static final Pattern DATE = p("(\\d{1,2})\\.\\s?(\\d{1,2})\\.\\s?(\\d{4}|\\d{2})(?!\\d)");
	private static final Pattern INVOICE_DATE = p("rechnungsdatum|datum\\s+der\\s+rechnung|belegdatum|\\bdatum\\b");
	private static final Pattern TERM_DAYS = p("(?:innerhalb\\s+(?:von\\s+)?|binnen\\s+)(\\d{1,3})\\s+tag|(\\d{1,3})\\s+tage\\s+"
			+ "(?:netto|nach\\s+(?:rechnungs|erhalt))|zahlungsziel\\D{0,10}?(\\d{1,3})\\s+tag");
	private static final Pattern DUE = p("(?:zahlbar|f[äa]llig|zahlungsziel|bis\\s+(?:zum|sp[äa]testens)|sp[äa]testens\\s+(?:bis|am))"
			+ "\\D{0,30}?(\\d{1,2}\\.\\s?\\d{1,2}\\.\\s?\\d{2,4})");
	private static final Pattern BIC_LABEL = p("\\b(?:bic|swift)\\b\\s*[:.]?\\s*([A-Z0-9 ]{8,14})");
	private static final Pattern GIVE_BEFORE = p("([A-Z0-9][\\w./-]*\\d[\\w./-]*)\\s*\\(\\s*bitte\\b[^)]{0,40}?\\bangeben\\s*\\)");
	private static final Pattern RF_REF = p("\\bRF\\s?[0-9OISBZG]{2}(?:\\s?[A-Z0-9]){1,21}");

	static Reading read(Page page) {
		Reading r = new Reading();
		readFlags(page, r);
		readIbans(page, r);
		readBic(page, r);
		readAmounts(page, r);
		readReferences(page, r);
		readNames(page, r);
		return r;
	}

	private static void readFlags(Page page, Reading r) {
		String invoiceDate = null;
		int termDays = -1;
		int itemRows = 0;
		for (int i = 0; i < page.rows.size(); i++) {
			String t = page.rows.get(i).text();
			// Future instalments by debit ("Ihr neuer Abschlag wird ab Februar eingezogen") say nothing about the
			// amount of this invoice.
			if (DIRECT_DEBIT.matcher(t).find() && !FUTURE_DEBIT.matcher(t).find()) {
				r.flags.add(Flag.DIRECT_DEBIT);
			}
			if (PAID.matcher(t).find()) {
				r.flags.add(Flag.PAID);
			}
			if (CREDIT.matcher(t).find()) {
				r.flags.add(Flag.CREDIT);
			}
			if (FOREIGN.matcher(t).find()) {
				r.flags.add(Flag.FOREIGN_CURRENCY);
			}
			// A reminder by its heading, a fee or interest line with an amount, or a debt collector at the top; not
			// the boilerplate "ohne dass es einer Mahnung bedarf".
			if (REMINDER_TITLE.matcher(t).find() || REMINDER.matcher(t).find() && MONEY.matcher(t).find()
					|| t.matches("(?is).*\\binkasso.*") && page.rows.get(i).pos < 0.3) {
				r.flags.add(Flag.REMINDER);
			}
			if (t.matches("(?is).*\\b(?:qr-?code|girocode|scan2pay|zahlen\\s+mit\\s+code)\\b.*")) {
				r.mentionsCode = true;
			}
			if (MANY_ITEMS.matcher(t).find()) {
				r.flags.add(Flag.MANY_ITEMS);
			}
			// Rows naming an invoice with a date and an amount: three or more are a list of open items.
			if (t.matches("(?is).*\\b(?:re|rg|rechnung|beleg)\\b.*") && DATE.matcher(t).find() && MONEY.matcher(t).find()) {
				itemRows++;
			}
			Matcher m = DUE.matcher(t);
			if (r.due == null && m.find()) {
				r.due = normalDate(m.group(1));
			}
			Matcher d = INVOICE_DATE.matcher(t);
			if (invoiceDate == null && d.find()) {
				String rest = t.substring(d.end());
				Matcher dm = DATE.matcher(rest);
				if (!dm.find() && i + 1 < page.rows.size()) {
					dm = DATE.matcher(page.rows.get(i + 1).text());
					if (!dm.find()) {
						dm = null;
					}
				}
				if (dm != null) {
					invoiceDate = normalDate(dm.group());
				}
			}
			Matcher td = TERM_DAYS.matcher(t);
			if (termDays < 0 && td.find()) {
				String n = td.group(1) != null ? td.group(1) : td.group(2) != null ? td.group(2) : td.group(3);
				termDays = Integer.parseInt(n);
			}
			Matcher sk = SKONTO.matcher(t);
			if (r.skontoPercent == 0 && sk.find()) {
				r.skontoPercent = Double.parseDouble((sk.group(1) != null ? sk.group(1) : sk.group(2)).replace(',', '.'));
				Matcher sd = DATE.matcher(t);
				r.skontoUntil = sd.find() ? normalDate(sd.group()) : null;
			}
		}
		if (itemRows >= 3) {
			r.flags.add(Flag.MANY_ITEMS);
		}
		// "Zahlbar innerhalb von 14 Tagen": the due date from the invoice date.
		if (r.due == null && invoiceDate != null && termDays >= 0) {
			r.due = Dates.plusDays(invoiceDate, termDays);
		}
	}

	/** "1.2.26" as "01.02.2026". */
	static String normalDate(String s) {
		Matcher m = DATE.matcher(s);
		if (!m.find()) {
			return s.replace(" ", "");
		}
		String y = m.group(3).length() == 2 ? "20" + m.group(3) : m.group(3);
		return String.format(Locale.ROOT, "%02d.%02d.%s", Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), y);
	}

	private static void readIbans(Page page, Reading r) {
		for (int i = 0; i < page.rows.size(); i++) {
			Page.Row row = page.rows.get(i);
			List<String> texts = new ArrayList<>();
			for (Page.Cell c : row.cells) {
				texts.add(c.text());
			}
			texts.add(row.text());
			String context = (i > 0 ? page.rows.get(i - 1).text() + " " : "") + row.text();
			for (String t : texts) {
				for (Iban.Found f : Iban.find(t)) {
					double s = f.repaired ? 4 : 10;
					if (IBAN_GOOD.matcher(context).find()) {
						s += 3;
					}
					if (IBAN_PAYER.matcher(context).find()) {
						s -= 12;
					}
					// Invoices give the account to pay to in the footer or right after the request to pay.
					if (row.pos > 0.75) {
						s += 1;
					}
					// The bank code must exist; a BIC beside it that belongs to that bank confirms both.
					if (!Banks.plausible(f.iban)) {
						s -= 8;
					} else if (bicNear(page, i, f.iban)) {
						s += 4;
					}
					r.candidates.add(new Candidate(Field.IBAN, f.iban, s, !f.repaired).at(ibanSource(row)));
				}
			}
		}
		dedupe(r, Field.IBAN);
	}

	/** The words of a row that make up an IBAN: the country code and the groups of digits. */
	private static Source ibanSource(Page.Row row) {
		List<Page.Word> ws = new ArrayList<>();
		for (Page.Cell c : row.cells) {
			for (Page.Word w : c.words) {
				if (w.text.matches("(?i)[D0O][EF][0-9OIl]{0,4}|.*\\d.*\\d.*")) {
					ws.add(w);
				}
			}
		}
		return Source.of(ws);
	}

	/** Whether a BIC of the IBAN's bank stands in the IBAN's row or the next. */
	private static boolean bicNear(Page page, int i, String iban) {
		for (int k = i; k < Math.min(page.rows.size(), i + 2); k++) {
			Matcher m = BIC_LABEL.matcher(page.rows.get(k).text());
			while (m.find()) {
				String raw = m.group(1).replace(" ", "");
				if (raw.length() >= 8 && Banks.matches(iban, raw.substring(0, Math.min(11, raw.length())))) {
					return true;
				}
			}
		}
		return false;
	}

	private static void readBic(Page page, Reading r) {
		for (Page.Row row : page.rows) {
			Matcher m = BIC_LABEL.matcher(row.text());
			while (m.find()) {
				String raw = m.group(1).replace(" ", "").toUpperCase(Locale.ROOT);
				for (int len : new int[] { 11, 8 }) {
					if (raw.length() >= len) {
						String b = raw.substring(0, len).replace('0', 'O');
						// Bank and country codes are letters; "0" for "O" is the usual misread there.
						b = b.substring(0, 6) + raw.substring(6, len);
						if (Bic.valid(b)) {
							r.candidates.add(new Candidate(Field.BIC, b, 8, false));
							break;
						}
					}
				}
			}
		}
		dedupe(r, Field.BIC);
	}

	private static void readAmounts(Page page, Reading r) {
		// Everything that looks like an amount, with its row and type size, then scored.
		final class A {
			long cents;
			double score;
			int row;
			boolean labeled, sum;
			Source source;
		}
		List<A> as = new ArrayList<>();
		for (int i = 0; i < page.rows.size(); i++) {
			Page.Row row = page.rows.get(i);
			String t = row.text();
			Matcher m = MONEY.matcher(t);
			while (m.find()) {
				if (UNIT_AFTER.matcher(t.substring(m.end())).find()) {
					continue;
				}
				String before = t.substring(0, m.start());
				String label = before.length() > 60 ? before.substring(before.length() - 60) : before;
				// "inkl. USt." names the gross total, not the tax; "exkl./zzgl." stays a net hint.
				label = label.replaceAll("(?iu)\\b(?:inkl|incl|einschl)\\.?\\s*(?:\\d+\\s*%\\s*)?(?:ust|mwst|umsatzsteuer|mehrwertsteuer)\\.?",
						" brutto ");
				double best = 0, worst = 0;
				for (Object[] l : AMOUNT_LABELS) {
					if (((Pattern) l[0]).matcher(label).find()) {
						double w = (Double) l[1];
						best = Math.max(best, w);
						worst = Math.min(worst, w);
					}
				}
				Page.Word word = wordAt(row, m.start());
				if (best == 0 && worst == 0 && i > 0 && word != null) {
					// The label above its value, as in the header cell of a table ("Rechnungsbetrag" over the number).
					for (Page.Cell c : page.rows.get(i - 1).cells) {
						if (c.right() >= word.cx && c.left() <= word.cx + word.w) {
							for (Object[] l : AMOUNT_LABELS) {
								if (((Pattern) l[0]).matcher(c.text()).find()) {
									double w = (Double) l[1] - 1;
									best = Math.max(best, w);
									worst = Math.min(worst, w);
								}
							}
						}
					}
				}
				// A minus in front, or behind as accounting software writes it ("123,45-", "123,45 H"): a credit,
				// never an amount to transfer; as a labeled total it makes the document a credit note.
				String after = t.substring(m.end());
				boolean negative = m.group(1).startsWith("-") || after.matches("(?s)^\\s?(?:-(?!\\s?\\d)|H\\b|CR\\b).*");
				if (negative) {
					// A non-zero negative total, not a discount line ("Gesamtbetrag der Abschläge -0,00").
					boolean nonzero = !(m.group(1).replaceAll("[-.\\s0]", "").isEmpty() && m.group(2).equals("00"));
					if (best >= 8 && nonzero && !label.matches("(?isu).*(abschl[äa]g|rabatt|nachlass|skonto|abzug|anzahlung).*")) {
						r.flags.add(Flag.CREDIT);
					}
					continue;
				}
				long cents = Long.parseLong(m.group(1).replaceAll("[.\\s]", "")) * 100 + Integer.parseInt(m.group(2));
				if (cents == 0) {
					continue;
				}
				A a = new A();
				a.cents = cents;
				a.row = i;
				a.labeled = best > 0;
				a.score = best + worst;
				if (r.flags.contains(Flag.REMINDER) && label.matches("(?is).*rechnungsbetrag.*")) {
					// On a reminder the invoice amount is the old principal; fees and interest come on top.
					a.score -= 6;
				}
				// The total is often in bold or larger type.
				double h = heightAt(row, m.start(), t);
				a.score += Math.max(-1, Math.min(3, 4 * (h / page.bodyHeight - 1)));
				a.source = word == null ? null : Source.of(java.util.Collections.singletonList(word));
				as.add(a);
			}
		}
		// Arithmetic: a total is net plus 19 % or 7 % tax, or the sum of amounts above it (several tax rates,
		// principal plus fees and interest, positions). Such a total is confirmed by the page itself.
		for (A a : as) {
			for (A n : as) {
				for (A v : as) {
					if (n != v && n.cents + v.cents == a.cents && a.cents > n.cents && v.cents < n.cents
							&& (approx(v.cents, n.cents * 0.19) || approx(v.cents, n.cents * 0.07))) {
						a.sum = true;
					}
				}
			}
			if (!a.sum) {
				List<Long> above = new ArrayList<>();
				for (A b : as) {
					if (b.row < a.row && b.cents < a.cents && !above.contains(b.cents)) {
						above.add(b.cents);
					}
				}
				a.sum = sumOf(above, a.cents);
			}
			if (a.sum) {
				a.score += 8;
			}
		}
		long max = 0;
		for (A a : as) {
			max = Math.max(max, a.cents);
		}
		for (A a : as) {
			int same = 0;
			for (A b : as) {
				if (b != a && b.cents == a.cents) {
					same++;
				}
			}
			a.score += Math.min(2, same) * 1.5;
			// The largest only with a label: a yearly consumption or an account balance is no amount to pay.
			if (a.cents == max && a.labeled) {
				a.score += 2;
			}
			r.candidates.add(new Candidate(Field.AMOUNT, Payment.germanAmount(a.cents), a.score, a.sum).at(a.source));
		}
		dedupe(r, Field.AMOUNT);
	}

	/** Whether two to four of the (latest twelve) amounts add up to total exactly. */
	private static boolean sumOf(List<Long> amounts, long total) {
		List<Long> l = amounts.size() > 12 ? amounts.subList(amounts.size() - 12, amounts.size()) : amounts;
		int n = l.size();
		for (int mask = 1; mask < 1 << n; mask++) {
			int bits = Integer.bitCount(mask);
			if (bits < 2 || bits > 4) {
				continue;
			}
			long sum = 0;
			for (int i = 0; i < n; i++) {
				if ((mask & 1 << i) != 0) {
					sum += l.get(i);
				}
			}
			if (sum == total) {
				return true;
			}
		}
		return false;
	}

	/** The word at character offset off of the row's text. */
	private static Page.Word wordAt(Page.Row row, int off) {
		int pos = 0;
		for (Page.Cell c : row.cells) {
			for (Page.Word w : c.words) {
				int end = pos + w.text.length();
				if (off < end) {
					return w;
				}
				pos = end + 1;
			}
			pos += 2;
		}
		return null;
	}

	private static boolean approx(long tax, double expected) {
		return Math.abs(tax - expected) <= 1.01;
	}

	/** The type height of the word at character offset off of the row's text. */
	private static double heightAt(Page.Row row, int off, String text) {
		int pos = 0;
		for (Page.Cell c : row.cells) {
			for (Page.Word w : c.words) {
				int end = pos + w.text.length();
				if (off < end) {
					return w.h;
				}
				pos = end + 1;
			}
			pos += 2;
		}
		return row.cells.get(row.cells.size() - 1).height();
	}

	private static void readReferences(Page page, Reading r) {
		for (int i = 0; i < page.rows.size(); i++) {
			Page.Row row = page.rows.get(i);
			String t = row.text();
			// The number in front of the request: "Versicherung Nr. 4.512.338 (bitte stets angeben)".
			Matcher before = GIVE_BEFORE.matcher(t);
			if (before.find()) {
				r.candidates.add(new Candidate(Field.PURPOSE, before.group(1), 13, false)
						.at(Source.of(row.cells.get(0).words)));
			}
			Matcher rf = RF_REF.matcher(t);
			while (rf.find()) {
				if (Rf.valid(rf.group())) {
					r.candidates.add(new Candidate(Field.RF, Rf.compact(rf.group()), 14, true));
				} else if (Rf.repair(rf.group()) != null) {
					// Repaired by its checksum: likely right, but to be compared.
					r.candidates.add(new Candidate(Field.RF, Rf.repair(rf.group()), 9, false));
				}
			}
			for (int ci = 0; ci < row.cells.size(); ci++) {
				String ct = row.cells.get(ci).text();
				for (Object[] l : REF_LABELS) {
					Matcher m = ((Pattern) l[0]).matcher(ct);
					if (!m.find()) {
						continue;
					}
					Field f = (Field) l[1];
					double s = (Double) l[2];
					String rest = ct.substring(m.end()).replaceFirst("^[\\s:.#/)\\]]+", "");
					String v = null;
					// Where the value stands, with its label: what the app shows to compare.
					List<Page.Word> place = new ArrayList<>(row.cells.get(ci).words);
					if (!rest.isEmpty()) {
						// In running text ("unter Angabe der Rechnungsnummer auf unser Konto") no value follows.
						v = f == Field.PURPOSE ? purposeValue(m.group(), rest) : numberValue(rest);
					}
					// Nothing after the label in its cell, or only more of the label in brackets ("Referenz (bitte
					// bei Zahlung angeben)"): the value is in the next cell or below.
					if (v == null && (rest.isEmpty() || rest.matches("(?s)\\(.*\\)\\W*"))) {
						// A table: label in one column, value in the next; or a header box: value below.
						if (ci + 1 < row.cells.size() && !HEADER.matcher(row.cells.get(ci + 1).text()).matches()) {
							String next = row.cells.get(ci + 1).text();
							v = f == Field.PURPOSE ? purposeValue(m.group(), next) : numberValue(next);
							if (v != null) {
								place.addAll(row.cells.get(ci + 1).words);
							}
						}
						if (v == null && i + 1 < page.rows.size()) {
							// "Bitte bei Zahlung angeben:" introduces the whole next line, not one column of it.
							Page.Row next = page.rows.get(i + 1);
							Page.Cell under = cellUnder(page, i, row.cells.get(ci));
							String below = f == Field.PURPOSE ? next.text().replaceAll(" {3}", " ")
									: under == null ? null : under.text();
							v = f == Field.PURPOSE ? purposeValue(m.group(), below) : numberValue(below);
							if (v != null) {
								if (f == Field.PURPOSE) {
									for (Page.Cell c : next.cells) {
										place.addAll(c.words);
									}
								} else {
									place.addAll(under.words);
								}
							}
							s -= 2;
						}
					}
					if (v == null && f == Field.PURPOSE) {
						r.purposeUnread = true;
					}
					if (v != null) {
						r.candidates.add(new Candidate(f, v, s, false).at(Source.of(place)));
					}
				}
			}
		}
		for (Field f : new Field[] { Field.PURPOSE, Field.INVOICE, Field.CUSTOMER, Field.RF }) {
			dedupe(r, f);
		}
	}

	/** The first word with a digit: invoice and customer numbers ("RE-2026-0815", "47110", "2026/123"). */
	private static String numberValue(String rest) {
		if (rest == null) {
			return null;
		}
		String[] words = rest.trim().split("\\s+");
		for (int k = 0; k < Math.min(3, words.length); k++) {
			String v = words[k].replaceAll("^[\\s:.#(]+|[\\s,;:.)]+$", "");
			if (v.matches("[A-Za-z0-9][A-Za-z0-9./_-]{1,34}") && v.matches(".*\\d.*") && !v.matches("\\d{1,2}\\.\\d{1,2}\\.\\d{2,4}")) {
				return v;
			}
			if (v.matches("(?i)vom|datum|von")) {
				return null;
			}
		}
		return null;
	}

	/** An explicit reference to give: the rest of the row, or for a Kassenzeichen the number. */
	private static String purposeValue(String label, String rest) {
		if (rest == null) {
			return null;
		}
		String v = Labels.strip(rest.split(" {3}")[0].trim());
		String l = label.toLowerCase(Locale.GERMANY);
		// After "Verwendungszweck:" any text is what to give ("Brötchen-Abo März"); after "bitte angeben" only
		// numbers, as running text may follow there.
		boolean explicit = l.startsWith("verwendungszweck") || l.startsWith("zahlungsreferenz");
		// After "bitte angeben" a code: at least two digits ("B 3" is a scrap of recognition, not a number to give).
		if (v.length() < 3 || !(explicit ? v.matches("(?s).*[\\p{L}\\p{N}].*") : v.matches("(?s).*\\d.*\\d.*"))) {
			return null;
		}
		if (!explicit) {
			// A code to give ("2013-471102"): spaces read into it between digits are not part of it.
			v = v.replaceAll("(?<=[\\d-])\\s+(?=[\\d-])", "");
		}
		if (l.matches("kassenzeichen|buchungszeichen|zahlungskennzeichen")) {
			return numberValue(v.replaceAll("(\\d)\\s(?=\\d)", "$1"));
		}
		return v.length() > 140 ? v.substring(0, 140) : v;
	}

	/** The value of a label that ends its cell: the next cell of the row, else the cell below; null when none. */
	private static String valueBeside(Page page, int i, Page.Row row, Page.Cell label) {
		int k = row.cells.indexOf(label);
		if (k >= 0 && k + 1 < row.cells.size()) {
			return row.cells.get(k + 1).text();
		}
		return i + 1 < page.rows.size() ? cellBelow(page, i, label) : null;
	}

	/** The cell of the row below row i that stands under the given label cell, or null. */
	private static Page.Cell cellUnder(Page page, int i, Page.Cell label) {
		for (Page.Cell c : page.rows.get(i + 1).cells) {
			if (c.right() >= label.left() && c.left() <= label.right()) {
				return c;
			}
		}
		return null;
	}

	/** The text of the cell of the row below row i that stands under the given label cell. */
	private static String cellBelow(Page page, int i, Page.Cell label) {
		Page.Row next = page.rows.get(i + 1);
		for (Page.Cell c : next.cells) {
			if (c.right() >= label.left() && c.left() <= label.right()) {
				return c.text();
			}
		}
		return null;
	}

	private static void readNames(Page page, Reading r) {
		java.util.Set<Integer> addresseeRows = new java.util.HashSet<>();
		boolean addressee = false;
		int addresseeLines = 0;
		for (int i = 0; i < page.rows.size(); i++) {
			Page.Row row = page.rows.get(i);
			for (Page.Cell cell : row.cells) {
				String t = cell.text().trim();
				Matcher label = NAME_LABEL.matcher(t);
				if (label.find()) {
					String rest = t.substring(label.end()).replaceFirst("^[\\s:.]+", "");
					if (rest.isEmpty()) {
						// A column of labels with the values beside them, or the label above its value.
						rest = valueBeside(page, i, row, cell);
					}
					String v = rest == null ? null : cleanName(HOLDER_END.split(rest, 2)[0]);
					if (v != null) {
						r.candidates.add(new Candidate(Field.NAME, v, HOLDER, false).at(Source.of(cell.words)));
					} else {
						r.holderUnread = true;
					}
					continue;
				}
				Matcher sender = SENDER.matcher(t);
				if (sender.find()) {
					String rest = t.substring(sender.end()).replaceFirst("^[\\s:.]+", "");
					if (rest.isEmpty()) {
						rest = valueBeside(page, i, row, cell);
					}
					String v = rest == null ? null : cleanName(rest);
					if (v != null) {
						r.candidates.add(new Candidate(Field.NAME, v, SENDER_NAME, false).at(Source.of(cell.words)));
					}
					continue;
				}
				if (ADDRESSEE.matcher(t).find()) {
					addressee = true;
					addresseeLines = 0;
					continue;
				}
				// The return address above the window: "Firma GmbH · Straße 1 · 12345 Ort".
				String[] parts = t.split("\\s*[·•|]\\s*|\\s+-\\s+|,\\s+");
				// Also with only two parts: "Firma, 60252 Frankfurt am Main".
				if (parts.length >= 2 && parts[parts.length - 1].matches(".*\\b\\d{5}\\b.*")
						&& t.matches(".*\\b\\d{5}\\b.*") && row.pos < 0.4) {
					String v = cleanName(parts[0]);
					if (v != null) {
						r.candidates.add(new Candidate(Field.NAME, v, legalForm(v) ? 10 : 6, false)
								.at(Source.of(cell.words)));
					}
					continue;
				}
				if (addressee && addresseeLines < 3) {
					addresseeLines++;
					addresseeRows.add(i);
					continue;
				}
				for (String part : parts) {
					if (!legalForm(part)) {
						continue;
					}
					String v = cleanName(part);
					if (v == null) {
						continue;
					}
					double s = 6;
					if (row.pos < 0.2) {
						s += 3;
					} else if (row.pos > 0.8) {
						s += 1;
					}
					s += Math.max(0, Math.min(3, 3 * (cell.height() / page.bodyHeight - 1)));
					r.candidates.add(new Candidate(Field.NAME, v, s, false).at(Source.of(cell.words)));
				}
			}
		}
		readBankNames(page, r);
		readContactNames(page, r, addresseeRows);
		// A company named the same several times (letterhead, return address, footer) is the sender.
		dedupe(r, Field.NAME);
		// A name with a legal form (GmbH, AG, e.K., ...) is more likely the company that bills than one without,
		// wherever it was found.
		for (int k = 0; k < r.candidates.size(); k++) {
			Candidate c = r.candidates.get(k);
			if (c.field == Field.NAME && legalForm(c.value)) {
				Candidate b = new Candidate(c.field, c.value, c.score + LEGAL_FORM_BONUS, c.verified);
				b.source = c.source;
				b.places.addAll(c.places);
				b.variants.addAll(c.variants);
				b.variantCount = c.variantCount;
				r.candidates.set(k, b);
			}
		}
	}

	/**
	 * Score of a company named by the bank details: the account is surely its, so above everything else, also above
	 * a name after a holder label.
	 */
	static final double BANK_NAME = 25;
	private static final Pattern BANK_DETAILS = p("\\biban\\b|\\bbic\\b|\\bswift\\b|bankverbindung");

	/**
	 * A company named next to the IBAN or BIC, without a label: in the same line ("Muster GmbH · Sparkasse X · IBAN
	 * ...") or up to three lines above or below in the same column and type size (a block of bank details). Only
	 * names with a legal form, and never the bank itself.
	 */
	private static void readBankNames(Page page, Reading r) {
		for (int i = 0; i < page.rows.size(); i++) {
			for (Page.Cell cell : page.rows.get(i).cells) {
				String t = cell.text();
				if (!BANK_DETAILS.matcher(t).find() && Iban.find(t).isEmpty()) {
					continue;
				}
				for (String part : t.split("\\s*[·•|]\\s*|\\s+-\\s+|,\\s+")) {
					bankName(r, part, cell.words);
				}
				// The block of bank details: up and down in the same column while the type stays the same size;
				// a letterhead or the body text above is not part of it.
				for (int dir = -1; dir <= 1; dir += 2) {
					for (int k = i + dir, n = 0; k >= 0 && k < page.rows.size() && n < 3; k += dir, n++) {
						Page.Cell same = null;
						for (Page.Cell c : page.rows.get(k).cells) {
							if (c.right() >= cell.left() && c.left() <= cell.right()
									&& Math.abs(c.height() - cell.height()) <= 0.25 * cell.height()) {
								same = c;
							}
						}
						if (same == null) {
							break;
						}
						bankName(r, same.text(), same.words);
					}
				}
			}
		}
	}

	private static void bankName(Reading r, String text, List<Page.Word> words) {
		if (!legalForm(text)) {
			return;
		}
		String v = cleanName(text);
		if (v != null) {
			r.candidates.add(new Candidate(Field.NAME, v, BANK_NAME, false).at(Source.of(words)));
		}
	}

	private static final Pattern CONTACT = p("\\b(?:tel|telefon|fon|fax|telefax|mobil|handy)\\b\\.?|e-?mail|@|\\bwww\\.");
	/** Score of a name found by the contact details: the last resort, below every other way. */
	static final double CONTACT_NAME = 4;

	/**
	 * The name next to the phone number and e-mail address: in front of them in the same line ("Muster GmbH · Tel.
	 * 0711 1234"), or the nearest name line above them in the same column, past street and town.
	 */
	private static void readContactNames(Page page, Reading r, java.util.Set<Integer> addresseeRows) {
		for (int i = 0; i < page.rows.size(); i++) {
			if (addresseeRows.contains(i)) {
				continue;
			}
			for (Page.Cell cell : page.rows.get(i).cells) {
				String t = cell.text();
				Matcher m = CONTACT.matcher(t);
				if (!m.find()) {
					continue;
				}
				String before = t.substring(0, m.start()).split("\\s*[·•|,]\\s*|\\s+-\\s+")[0];
				String v = cleanName(before);
				for (int k = i - 1; v == null && k >= Math.max(0, i - 5) && !addresseeRows.contains(k); k--) {
					Page.Cell above = null;
					for (Page.Cell c : page.rows.get(k).cells) {
						if (c.right() >= cell.left() && c.left() <= cell.right()) {
							above = c;
						}
					}
					if (above == null) {
						break;
					}
					String a = above.text();
					// Further contact details, street and town lie between name and phone number: go past them.
					if (CONTACT.matcher(a).find() || NOT_A_NAME.matcher(a).find()) {
						continue;
					}
					v = cleanName(a);
					if (v == null) {
						break;
					}
				}
				if (v != null) {
					r.candidates.add(new Candidate(Field.NAME, v, CONTACT_NAME + (legalForm(v) ? 1 : 0), false)
							.at(Source.of(cell.words)));
				}
			}
		}
	}

	private static String cleanName(String s) {
		// Box borders and bullets come out as "|", "[", "*" in front.
		String v = Labels.strip(s.replaceFirst("^[^\\p{L}\\p{N}&]+", "")).replaceAll("[\\s,;:|]+$", "").trim();
		if (v.length() < 3 || v.length() > 70 || NOT_A_NAME.matcher(v).find() || BANK.matcher(v).find()
				|| !v.matches(".*\\p{L}{2,}.*") || garbled(v) || slogan(v) || DEPARTMENT.matcher(v).matches()) {
			return null;
		}
		return v;
	}

	/** A department of the company, not the company: never a recipient on its own. */
	private static final Pattern DEPARTMENT = p("(?:leistungs|rechnungs)?abrechnung|buchhaltung|debitorenbuchhaltung|rechnungswesen|"
			+ "forderungsmanagement|kundenservice|kundencenter|kundenbetreuung|service-?team|abteilung\\b.*|vertrieb|zentrale|"
			+ "rechnungsstelle|finanzbuchhaltung|inkassoabteilung");

	/** Common words of slogans and sentences ("Wir sind für Sie da", "Immer für Sie erreichbar"). */
	private static final Pattern COMMON = p("immer|f[üu]r|sie|ihr|ihre|ihren|wir|uns|unser|unsere|da|und|mit|der|die|das|den|dem|"
			+ "ist|sind|zu|von|bei|auf|im|in|an|am|es|ein|eine|gern|gerne|jederzeit|hier|alles|was|wie|so|nur|mehr|einfach|"
			+ "besser|sicher|gut|team|service|ihnen|zukunft|leben|ganz|nah|vor|ort");

	/** A slogan or sentence rather than a name: most of its words are common words. */
	private static boolean slogan(String v) {
		String[] t = v.split("\\s+");
		int common = 0;
		for (String w : t) {
			common += COMMON.matcher(w.replaceAll("[^\\p{L}]", "")).matches() ? 1 : 0;
		}
		return t.length >= 2 && common * 2 >= t.length;
	}

	/** Short pieces that do belong in names: legal forms, "&", small words. */
	private static final Pattern SHORT_OK = p("&|\\+|g?ag|kg|g?ug|se|eg|ohg|e\\.\\s?k\\.|e\\.\\s?v\\.|e\\.\\s?g\\.|co\\.?|sa|b\\.\\s?v\\.|n\\.\\s?v\\.|"
			+ "k[öo]r|a[öo]r|sce|ltd\\.?|inc\\.?|llc|plc|und|zu|am|im|an|de|of|la|le|dr\\.?");

	/**
	 * Recognized noise rather than a name: more than one fragment of one or two characters or with digits
	 * ("Lu 19 11 0 SE CE 2 he"); names rarely have even one.
	 */
	private static boolean garbled(String v) {
		int bad = 0;
		for (String t : v.split("\\s+")) {
			if (t.matches(".*\\d.*") || t.length() <= 2 && !SHORT_OK.matcher(t).matches()) {
				bad++;
			}
		}
		return bad > 1;
	}

	/** A legal form at the end of a name ("Muster GmbH", "Muster SE", "Muster GmbH & Co. KG"), not anywhere in it. */
	static boolean legalForm(String name) {
		String[] t = name.trim().split("\\s+");
		// The last words: long enough for "Gesellschaft mit beschränkter Haftung".
		StringBuilder b = new StringBuilder();
		for (int k = Math.max(0, t.length - 5); k < t.length; k++) {
			b.append(k > Math.max(0, t.length - 5) ? " " : "").append(t[k]);
		}
		String tail = b.toString();
		Matcher m = LEGAL_FORM.matcher(tail);
		while (m.find()) {
			if (tail.substring(m.end()).replaceAll("[\\s.,)]", "").isEmpty() || m.group(1).startsWith("&")) {
				return true;
			}
		}
		return false;
	}

	/** Merges equal values of a field: best score, plus a little for each repetition on the page. */
	private static void dedupe(Reading r, Field f) {
		List<Candidate> keep = new ArrayList<>();
		List<Candidate> of = new ArrayList<>();
		for (Candidate c : r.candidates) {
			(c.field == f ? of : keep).add(c);
		}
		// Exactly equal values first, then (for text without a checksum) spellings a letter or two apart: the same
		// name or number read differently at another place on the page.
		List<Candidate> merged = mergeEqual(f, of);
		if (f == Field.NAME || f == Field.INVOICE || f == Field.CUSTOMER || f == Field.PURPOSE) {
			merged = mergeSimilar(f, merged);
		}
		r.candidates.clear();
		r.candidates.addAll(keep);
		r.candidates.addAll(merged);
	}

	private static List<Candidate> mergeEqual(Field f, List<Candidate> of) {
		List<Candidate> merged = new ArrayList<>();
		for (Candidate c : of) {
			int found = -1;
			for (int k = 0; k < merged.size(); k++) {
				if (key(merged.get(k).value).equals(key(c.value))) {
					found = k;
				}
			}
			if (found < 0) {
				merged.add(c);
			} else {
				merged.set(found, combine(f, merged.get(found), c, false));
			}
		}
		return merged;
	}

	private static List<Candidate> mergeSimilar(Field f, List<Candidate> of) {
		List<Candidate> merged = new ArrayList<>();
		// Names cut off first: their places count for the whole name, without counting as a different reading.
		if (f == Field.NAME) {
			List<Candidate> whole = new ArrayList<>(of);
			for (Candidate c : of) {
				for (int k = 0; k < whole.size(); k++) {
					Candidate w = whole.get(k);
					if (w != c && partOf(c.value, w.value)) {
						Candidate m = new Candidate(f, w.value, Math.max(w.score, c.score), w.verified);
						m.source = w.source;
						m.places.addAll(w.places);
						m.places.addAll(c.places);
						m.variants.addAll(w.variants);
						whole.set(k, m);
						whole.remove(c);
						break;
					}
				}
			}
			of = whole;
		}
		for (Candidate c : of) {
			int found = -1;
			for (int k = 0; k < merged.size() && found < 0; k++) {
				if (similar(key(merged.get(k).value), key(c.value))) {
					found = k;
				}
			}
			if (found < 0) {
				merged.add(c);
			} else {
				merged.set(found, combine(f, merged.get(found), c, true));
			}
		}
		return merged;
	}

	/**
	 * A company name cut off at the start or end of a line ("Musterland-Süd gGmbH" of "Rettungsdienst
	 * Musterland-Süd gGmbH"): the same company, the longer name is the whole one.
	 */
	static boolean partOf(String shorter, String longer) {
		String a = key(shorter), b = key(longer);
		return a.length() >= 10 && a.length() < b.length() && (b.endsWith(a) || b.startsWith(a)) && legalForm(longer);
	}

	/** A letter or two apart (one in short values): the same text, read differently. */
	static boolean similar(String a, String b) {
		int len = Math.min(a.length(), b.length());
		int allowed = len >= 10 ? 2 : len >= 5 ? 1 : 0;
		return allowed > 0 && !a.equals(b) && Math.abs(a.length() - b.length()) <= allowed
				&& Labels.distance(a, b) <= allowed;
	}

	/**
	 * Two readings of one value: places and spellings joined; the spelling read at more places wins, else the
	 * one read more confidently.
	 */
	private static Candidate combine(Field f, Candidate o, Candidate c, boolean spellings) {
		Candidate best = o;
		if (spellings) {
			int co = o.count(), cc = c.count();
			int fo = o.source == null ? 0 : o.source.conf, fc = c.source == null ? 0 : c.source.conf;
			best = cc > co || cc == co && (fc > fo || fc == fo && c.score > o.score) ? c : o;
		} else if (c.score > o.score) {
			best = c;
		}
		Candidate m = new Candidate(f, best.value, Math.max(o.score, c.score) + 1, o.verified || c.verified);
		m.source = best.source != null ? best.source : o.source != null ? o.source : c.source;
		m.variants.addAll(o.variants);
		m.variants.addAll(c.variants);
		m.variantCount = o.variantCount + c.variantCount;
		if (spellings) {
			// Only the places of the spelling taken count for it; the others count for the other spelling.
			Candidate other = best == o ? c : o;
			m.places.addAll(best.places);
			m.variants.add(other.value);
			m.variantCount += other.count();
		} else {
			m.places.addAll(o.places);
			m.places.addAll(c.places);
		}
		return m;
	}

	/** Values compared without case, spaces and punctuation: "Muster GmbH" and "MUSTER GMBH." are one. */
	static String key(String v) {
		return v.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
	}
}
