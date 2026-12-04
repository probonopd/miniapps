/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.minigiro.InvoiceReader.Candidate;
import org.minigiro.InvoiceReader.Field;
import org.minigiro.InvoiceReader.Flag;

/**
 * What all photos of one invoice say together. A value read in several photos counts more than one read once, so
 * a close-up of the small print settles what the overall photo left open; a printed GiroCode settles everything.
 */
final class Evidence {
	/** One value of a field over all photos. */
	static final class Value {
		final String value;
		double score;
		/** Photos it was read in. */
		int photos;
		/** Readings (photos and second looks at them) that gave it: two readings that agree confirm it. */
		int readings;
		/** IBAN: checksum correct as read; amount: the sum of other amounts on the page. */
		boolean verified;
		/** The highest confidence of its least certain word over the readings; -1 when not known. */
		int conf = -1;
		/** Where it stands on a photo (a page reading, not a crop), and which photo: for showing it to compare. */
		InvoiceReader.Source source;
		String photo;
		/** Other spellings read for it ("Mül1er GmbH" for "Müller GmbH"): it was read differently somewhere. */
		final Set<String> variants = new java.util.LinkedHashSet<>();
		/** Readings that gave one of the other spellings. */
		int variantReadings;
		final Set<Integer> photoNumbers = new java.util.TreeSet<>();

		Value(String value) {
			this.value = value;
		}
	}

	private final Map<Field, Map<String, Value>> fields = new LinkedHashMap<>();
	final Set<Flag> flags = EnumSet.noneOf(Flag.class);
	/** The photos (1, 2, ...) each warning came from: page 2 of the terms may mention a direct debit. */
	final Map<Flag, Set<Integer>> flagPhotos = new java.util.EnumMap<>(Flag.class);
	String due;
	double skontoPercent;
	String skontoUntil;
	/** The transfer of a GiroCode printed on the invoice, which beats everything read. */
	Payment printed;
	/** All GiroCodes found; more than one different one is a conflict. */
	final List<Payment> codes = new ArrayList<>();
	int photos;
	/** The invoice mentions a QR code, or one was read that is no GiroCode: a close-up of it may find the GiroCode. */
	boolean mentionsCode;
	int otherCodes;
	/** Labels seen without a value read in any reading (until a reading gives the value). */
	boolean purposeUnread, holderUnread;
	/** Notes about single photos ("Foto 2: unscharf"). */
	final List<String> notes = new ArrayList<>();

	void addCode(Payment p) {
		codes.add(p);
		if (printed == null) {
			printed = p;
		}
	}

	void add(InvoiceReader.Reading r) {
		add(r, false, null);
	}

	void add(InvoiceReader.Reading r, boolean second) {
		add(r, second, null);
	}

	/**
	 * A reading; second = a second look at part of a photo already added ({@link Zoom}), which settles a value
	 * but is not another photo of the invoice. photo names the photo (for showing where a value stands).
	 */
	void add(InvoiceReader.Reading r, boolean second, String photo) {
		if (!second) {
			photos++;
		}
		int number = Math.max(1, photos);
		flags.addAll(r.flags);
		for (Flag f : r.flags) {
			flagPhotos.computeIfAbsent(f, k -> new java.util.TreeSet<>()).add(number);
		}
		if (due == null) {
			due = r.due;
		}
		purposeUnread |= r.purposeUnread;
		mentionsCode |= r.mentionsCode;
		holderUnread |= r.holderUnread;
		if (skontoPercent == 0 && r.skontoPercent > 0) {
			skontoPercent = r.skontoPercent;
			skontoUntil = r.skontoUntil;
		}
		Map<Field, Double> bestOfField = new java.util.EnumMap<>(Field.class);
		for (Candidate c : r.candidates) {
			bestOfField.merge(c.field, c.score, Math::max);
		}
		for (Candidate c : r.candidates) {
			Map<String, Value> m = fields.computeIfAbsent(c.field, k -> new LinkedHashMap<>());
			String key = InvoiceReader.key(c.value);
			if (!m.containsKey(key) && (c.field == Field.NAME || c.field == Field.INVOICE || c.field == Field.CUSTOMER
					|| c.field == Field.PURPOSE)) {
				// A spelling a letter or two from one read before (in another photo or a second look): the same text
				// read differently, counted as such for the value read before.
				Value near = null;
				for (Value x : m.values()) {
					if (InvoiceReader.similar(InvoiceReader.key(x.value), key)) {
						near = x;
					}
				}
				if (near != null) {
					near.variants.add(c.value);
					near.variantReadings += c.count();
					continue;
				}
			}
			Value v = m.computeIfAbsent(key, k -> new Value(c.value));
			// Agreement counts only for a value that is among the best of its reading: a weak value read in three
			// photos must not outrank a strong one read in one.
			boolean strong = c.score >= 0.5 * bestOfField.get(c.field);
			if (second) {
				v.score = Math.max(v.score, c.score);
			} else {
				v.score = v.photos == 0 ? c.score : Math.max(v.score, c.score) + (strong ? 2 : 0);
				v.photos++;
			}
			// Each separate place on the page that shows it is a reading of its own: a name in the letterhead and
			// again in the footer, read alike, confirm each other.
			v.readings += c.count();
			v.variants.addAll(c.variants);
			v.variantReadings += c.variantCount;
			v.variants.removeIf(x -> InvoiceReader.key(x).equals(InvoiceReader.key(v.value)));
			v.photoNumbers.add(number);
			v.verified |= c.verified;
			if (c.source != null) {
				v.conf = Math.max(v.conf, c.source.conf);
				if (!second && (v.source == null || photo != null)) {
					v.source = c.source;
					v.photo = photo;
				}
			}
		}
	}

	/**
	 * Whether a value needs comparing with the paper: an IBAN not valid as read; an amount neither confirmed by
	 * the sum of others on the page nor read alike twice; any value read with low confidence once only.
	 */
	boolean unsure(Field f, Value v) {
		if (printed != null) {
			return false;
		}
		// Read differently somewhere counts as unsure unless the one spelling clearly outnumbers the others.
		boolean disputed = !v.variants.isEmpty() && v.readings < v.variantReadings + 2;
		boolean shaky = v.conf >= 0 && v.conf < 80 && v.readings < 2 || disputed;
		switch (f) {
		case IBAN:
			return !v.verified;
		case AMOUNT:
			return !v.verified && v.readings < 2 || shaky;
		default:
			return shaky;
		}
	}

	/** Contradictions between photos or places on the invoice, as notes for the user; empty when none. */
	List<String> conflicts() {
		List<String> out = new ArrayList<>();
		for (int i = 1; i < codes.size(); i++) {
			Payment a = codes.get(0), b = codes.get(i);
			if (!a.iban.equals(b.iban) || a.cents != b.cents) {
				out.add("⚠ Mehrere verschiedene GiroCodes: der erste wird genommen.");
				break;
			}
		}
		if (printed != null && printed.cents > 0 && !values(Field.AMOUNT).isEmpty()
				&& find(Field.AMOUNT, Payment.germanAmount(printed.cents)) == null) {
			// A GiroCode may be for a discount, a down payment or an old amount.
			out.add("⚠ Der Betrag im GiroCode (" + Payment.germanAmount(printed.cents) + " €) steht so nicht auf der Rechnung.");
		}
		if (printed != null) {
			return out;
		}
		List<Value> ibans = values(Field.IBAN);
		int valid = 0;
		for (Value v : ibans) {
			valid += v.verified && v.score >= 8 ? 1 : 0;
		}
		if (valid >= 2) {
			out.add("⚠ Mehrere Konten auf der Rechnung: unter „Andere…“ das richtige wählen.");
		}
		for (Field f : new Field[] { Field.NAME, Field.INVOICE, Field.CUSTOMER, Field.PURPOSE }) {
			List<Value> l = values(f);
			if (!l.isEmpty() && !l.get(0).variants.isEmpty() && l.get(0).readings < l.get(0).variantReadings + 2) {
				out.add("⚠ An verschiedenen Stellen verschieden gelesen: " + l.get(0).value + " / "
						+ String.join(" / ", l.get(0).variants));
			}
		}
		// What the invoice asks to be given, unread: the reference built from other numbers may be incomplete.
		if (purposeUnread && values(Field.PURPOSE).isEmpty() && values(Field.RF).isEmpty()) {
			out.add("⚠ Die Rechnung nennt einen Verwendungszweck, der nicht lesbar war: bitte mit der Rechnung vergleichen "
					+ "oder eine Nahaufnahme machen.");
		}
		if (values(Field.PURPOSE).isEmpty() && values(Field.RF).isEmpty() && values(Field.INVOICE).isEmpty()
				&& !values(Field.CUSTOMER).isEmpty()) {
			// Only a customer number: what the invoice wants given (its number) was not read.
			out.add("⚠ Verwendungszweck nur aus der Kundennummer gebildet: bitte mit der Rechnung vergleichen.");
		}
		boolean holder = false;
		for (Value v : values(Field.NAME)) {
			holder |= v.score >= InvoiceReader.HOLDER;
		}
		if (holderUnread && !holder) {
			out.add("⚠ Die Rechnung nennt einen Kontoinhaber, der nicht lesbar war: den Empfänger bitte vergleichen.");
		}
		close(out, Field.AMOUNT, "Betrag");
		close(out, Field.NAME, "Empfänger");
		List<Value> inv = values(Field.INVOICE);
		if (inv.size() >= 2 && inv.get(1).score >= 8 && java.util.Collections.disjoint(inv.get(0).photoNumbers,
				inv.get(1).photoNumbers)) {
			out.add("⚠ Die Fotos zeigen verschiedene Rechnungsnummern (" + inv.get(0).value + ", " + inv.get(1).value
					+ "): gehören sie zu zwei Rechnungen?");
		}
		return out;
	}

	/** Two values of a field almost equally well supported: the photos or places disagree. */
	private void close(List<String> out, Field f, String name) {
		List<Value> l = values(f);
		if (f == Field.NAME && l.size() >= 2 && (InvoiceReader.partOf(l.get(1).value, l.get(0).value)
				|| InvoiceReader.partOf(l.get(0).value, l.get(1).value))) {
			// A name cut off at a line start is part of the whole one, no second name.
			return;
		}
		if (l.size() >= 2 && l.get(1).score >= 10 && l.get(0).score - l.get(1).score < 3.5) {
			out.add("⚠ " + name + " nicht eindeutig: " + l.get(0).value + " oder " + l.get(1).value + "?");
		}
	}

	Value find(Field f, String value) {
		return fields.getOrDefault(f, new LinkedHashMap<>()).get(InvoiceReader.key(value));
	}

	/** The values of a field, best first. */
	List<Value> values(Field f) {
		List<Value> l = new ArrayList<>(fields.getOrDefault(f, new LinkedHashMap<>()).values());
		l.removeIf(v -> v.score <= 0);
		// An IBAN valid as read beats any repaired one whatever the scores; an amount's arithmetic is part of its
		// score already (a net sum is "confirmed" too, and must not beat the labeled gross total).
		l.sort((a, b) -> f == Field.IBAN && a.verified != b.verified ? (a.verified ? -1 : 1)
				: Double.compare(b.score, a.score));
		return l;
	}

	String best(Field f) {
		List<Value> l = values(f);
		if (f == Field.NAME && l.size() >= 2 && InvoiceReader.partOf(l.get(0).value, l.get(1).value)) {
			// The best is a cut-off piece of the second: the whole name.
			return l.get(1).value;
		}
		return l.isEmpty() ? "" : l.get(0).value;
	}

	/**
	 * The reference to give. An RF reference alone (it is structured, nothing may be added). Otherwise what the
	 * invoice asks to be given ("Bitte bei Zahlung angeben: ...", "Verwendungszweck: ..."), and always the invoice
	 * and the customer number besides, when they were read and are not in it already: the payee matches the
	 * payment by them.
	 */
	String reference() {
		if (printed != null) {
			return Labels.strip(printed.reference);
		}
		String rf = best(Field.RF);
		if (!rf.isEmpty()) {
			return rf;
		}
		String purpose = best(Field.PURPOSE), inv = best(Field.INVOICE);
		StringBuilder b = new StringBuilder(purpose);
		String have = InvoiceReader.key(purpose);
		if (!inv.isEmpty() && !have.contains(InvoiceReader.key(inv))) {
			b.append(b.length() > 0 ? ", " : "").append("Rechnung ").append(inv);
		}
		// Customer, contract and member numbers (up to two) that are not in it yet.
		int added = 0;
		for (Value v : values(Field.CUSTOMER)) {
			String k = InvoiceReader.key(v.value);
			if (added < 2 && v.score >= 5 && !InvoiceReader.key(b.toString()).contains(k)
					&& !k.equals(InvoiceReader.key(inv))) {
				b.append(b.length() > 0 ? ", " : "").append("Kd.-Nr. ").append(v.value);
				added++;
			}
		}
		String r = b.toString();
		return r.length() > 140 ? r.substring(0, 140) : r;
	}

	/** The transfer as the photos suggest it; fields not found are empty. */
	Payment suggestion() {
		if (printed != null) {
			// Some invoice software writes labels into the GiroCode as well.
			return new Payment(Labels.strip(printed.name), printed.iban, printed.bic, printed.cents,
					Labels.strip(printed.reference));
		}
		String iban = best(Field.IBAN);
		String bic = best(Field.BIC);
		if (!bic.isEmpty() && !iban.isEmpty() && !Bic.country(bic).equals(iban.substring(0, 2))) {
			bic = "";
		}
		// The register's BIC is only for checking what was read, never a value of its own: a BIC not read stays
		// empty, one of another bank stays as read (and is flagged). Only a misread lookalike ("I" for "1") of the
		// very same BIC gets its right spelling.
		Banks.Bank bank = Banks.of(iban);
		if (bank != null && Banks.lookalike(bic, bank.bic)) {
			bic = bank.bic;
		}
		String amount = best(Field.AMOUNT);
		return new Payment(best(Field.NAME), iban, bic, amount.isEmpty() ? 0 : Payment.parseGerman(amount), reference());
	}
}
