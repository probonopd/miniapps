/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The invoices recognized so far: only the transfer data (no photos), and whether the user has made the
 * transfer. One line per invoice, tab-separated, newest first.
 */
final class InvoiceList {
	static final class Entry {
		final long id;
		long saved;
		boolean done;
		Payment payment;
		/** Fälligkeit as printed, or "". */
		String due;

		Entry(long id, long saved, boolean done, Payment payment, String due) {
			this.id = id;
			this.saved = saved;
			this.done = done;
			this.payment = payment;
			this.due = due;
		}
	}

	private final File file;
	final List<Entry> entries = new ArrayList<>();

	InvoiceList(File file) throws IOException {
		this.file = file;
		if (!file.isFile()) {
			return;
		}
		byte[] b = new byte[(int) file.length()];
		try (InputStream in = new FileInputStream(file)) {
			int off = 0;
			while (off < b.length) {
				int n = in.read(b, off, b.length - off);
				if (n < 0) {
					throw new IOException("short read " + file);
				}
				off += n;
			}
		}
		for (String line : new String(b, StandardCharsets.UTF_8).split("\n")) {
			if (line.isEmpty()) {
				continue;
			}
			String[] f = line.split("\t", -1);
			if (f.length != 9) {
				throw new IOException("bad line in " + file);
			}
			entries.add(new Entry(Long.parseLong(f[0]), Long.parseLong(f[1]), f[2].equals("1"),
					new Payment(unescape(f[3]), f[4], f[5], Long.parseLong(f[6]), unescape(f[7])), unescape(f[8])));
		}
	}

	void save() throws IOException {
		StringBuilder b = new StringBuilder();
		for (Entry e : entries) {
			Payment p = e.payment;
			b.append(e.id).append('\t').append(e.saved).append('\t').append(e.done ? "1" : "0").append('\t')
					.append(escape(p.name)).append('\t').append(p.iban).append('\t').append(p.bic).append('\t')
					.append(p.cents).append('\t').append(escape(p.reference)).append('\t').append(escape(e.due))
					.append('\n');
		}
		// Written aside and renamed: a crash while writing must not lose the list.
		File part = new File(file.getPath() + ".part");
		try (OutputStream out = new FileOutputStream(part)) {
			out.write(b.toString().getBytes(StandardCharsets.UTF_8));
		}
		if (!part.renameTo(file)) {
			throw new IOException("cannot write " + file);
		}
	}

	Entry byId(long id) {
		for (Entry e : entries) {
			if (e.id == id) {
				return e;
			}
		}
		return null;
	}

	/**
	 * The entry of the same invoice: the same recipient account and the same reference (invoice number). The same
	 * amount alone is not enough: rent, subscriptions and insurance send a new invoice with the same IBAN and amount
	 * every month, and taking it for the old one would update that entry and make the new invoice look paid.
	 */
	Entry same(Payment p) {
		String ref = InvoiceReader.key(p.reference);
		if (p.iban.isEmpty() || ref.isEmpty()) {
			return null;
		}
		for (Entry e : entries) {
			if (e.payment.iban.equals(p.iban) && ref.equals(InvoiceReader.key(e.payment.reference))) {
				return e;
			}
		}
		return null;
	}

	/**
	 * An entry that may be the same invoice: same account and amount, but the reference differs or is missing.
	 * Only to mention, never to update.
	 */
	Entry similar(Payment p) {
		if (p.iban.isEmpty() || p.cents <= 0) {
			return null;
		}
		for (Entry e : entries) {
			if (e.payment.iban.equals(p.iban) && e.payment.cents == p.cents) {
				return e;
			}
		}
		return null;
	}

	/** The latest entry paying the same recipient (by name) to another account: changed bank details? */
	Entry otherAccount(Payment p) {
		return otherAccount(p, 0);
	}

	/** As {@link #otherAccount(Payment)}, not counting the entry self (the invoice's own). */
	Entry otherAccount(Payment p, long self) {
		String name = InvoiceReader.key(p.name);
		if (name.isEmpty() || p.iban.isEmpty()) {
			return null;
		}
		for (Entry e : entries) {
			if (e.id != self && InvoiceReader.key(e.payment.name).equals(name) && !e.payment.iban.equals(p.iban)) {
				return e;
			}
		}
		return null;
	}

	/** The latest entry paying the same account under another name. */
	Entry otherName(Payment p) {
		return otherName(p, 0);
	}

	/** As {@link #otherName(Payment)}, not counting the entry self (the invoice's own). */
	Entry otherName(Payment p, long self) {
		String name = InvoiceReader.key(p.name);
		if (name.isEmpty() || p.iban.isEmpty()) {
			return null;
		}
		for (Entry e : entries) {
			if (e.id != self && e.payment.iban.equals(p.iban) && !InvoiceReader.key(e.payment.name).equals(name)) {
				return e;
			}
		}
		return null;
	}

	/** Adds the invoice, or updates its entry (linked = the entry the user chose to improve); returns the entry. */
	Entry put(Payment p, String due, long linked, long now) {
		Entry e = linked != 0 ? byId(linked) : null;
		if (e == null) {
			e = same(p);
		}
		if (e == null) {
			e = new Entry(now, now, false, p, due == null ? "" : due);
			entries.add(0, e);
		} else {
			e.payment = p;
			e.saved = now;
			if (due != null) {
				e.due = due;
			}
		}
		return e;
	}

	private static String escape(String s) {
		return s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n");
	}

	private static String unescape(String s) {
		StringBuilder b = new StringBuilder();
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '\\' && i + 1 < s.length()) {
				char n = s.charAt(++i);
				b.append(n == 't' ? '\t' : n == 'n' ? '\n' : n);
			} else {
				b.append(c);
			}
		}
		return b.toString();
	}
}
