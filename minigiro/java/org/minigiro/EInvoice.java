/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.EntityResolver;
import org.xml.sax.InputSource;

/**
 * The exact payment data of a German e-invoice (ZUGFeRD / Factur-X / XRechnung, in CII or UBL syntax), read from the
 * XML itself or from the XML embedded in a PDF/A-3. No OCR guessing needed when this succeeds.
 */
final class EInvoice {
	static final class Result {
		final Payment payment;
		/** "dd.MM.yyyy" or "". */
		final String due;

		Result(Payment payment, String due) {
			this.payment = payment;
			this.due = due;
		}
	}

	private static final int MAX_PDF = 20 * 1024 * 1024;
	private static final int MAX_STREAM_OUT = 5 * 1024 * 1024;
	// Bounds the work on a hostile PDF full of small compressed streams.
	private static final long MAX_TOTAL_OUT = 40L * 1024 * 1024;

	private EInvoice() {
	}

	/** Null when this is no payable e-invoice: unparsable, no valid IBAN, a credit note or not in euros. */
	static Result fromXml(byte[] xml) {
		if (xml == null || xml.length == 0) {
			return null;
		}
		try {
			// A DOCTYPE has no place in an invoice; refusing it outright also covers parsers that ignore the
			// disallow-doctype-decl feature (Android's), so no entity can ever be resolved.
			String head = new String(xml, 0, Math.min(xml.length, 8192), StandardCharsets.ISO_8859_1);
			if (head.indexOf("<!DOCTYPE") >= 0 || head.indexOf("<!ENTITY") >= 0) {
				return null;
			}
			DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
			f.setNamespaceAware(true);
			f.setExpandEntityReferences(false);
			try {
				f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
			} catch (Exception e) {
				// Unsupported by this parser; the textual DOCTYPE check above and the resolver below hold.
			}
			DocumentBuilder b = f.newDocumentBuilder();
			b.setEntityResolver(new EntityResolver() {
				@Override
				public InputSource resolveEntity(String publicId, String systemId) {
					return new InputSource(new java.io.StringReader(""));
				}
			});
			// The default handler prints to stderr; a non-invoice is an expected input here.
			b.setErrorHandler(null);
			Document doc = b.parse(new ByteArrayInputStream(xml));
			Element root = doc.getDocumentElement();
			if (root == null) {
				return null;
			}
			String r = local(root);
			if (r.equals("CrossIndustryInvoice")) {
				return fromCii(root);
			}
			if (r.equals("Invoice")) {
				return fromUbl(root);
			}
			return null;
		} catch (Exception e) {
			return null;
		}
	}

	/** Finds the invoice XML embedded in a PDF/A-3 and reads it; null when there is none. */
	static Result fromPdf(byte[] pdf) {
		if (pdf == null || pdf.length == 0 || pdf.length > MAX_PDF) {
			return null;
		}
		String s = new String(pdf, StandardCharsets.ISO_8859_1);
		// Two passes: declared embedded files first, then any other stream.
		long[] budget = { MAX_TOTAL_OUT };
		for (int pass = 0; pass < 2; pass++) {
			int pos = 0;
			while (true) {
				int kw = s.indexOf("stream", pos);
				if (kw < 0) {
					break;
				}
				int data = kw + 6;
				if (data < s.length() && s.charAt(data) == '\r') {
					data++;
				}
				if (data < s.length() && s.charAt(data) == '\n') {
					data++;
				} else if (data == kw + 6 || s.charAt(data - 1) != '\n') {
					pos = kw + 6;
					continue;
				}
				// "endstream" contains "stream"; a keyword preceded by "end" is not a start.
				if (kw >= 3 && s.startsWith("end", kw - 3)) {
					pos = kw + 6;
					continue;
				}
				int end = s.indexOf("endstream", data);
				if (end < 0) {
					break;
				}
				pos = end + 9;
				int obj = s.lastIndexOf("obj", kw);
				String dict = obj < 0 ? "" : s.substring(Math.max(obj, kw - 4096), kw);
				boolean embedded = dict.contains("/EmbeddedFile");
				if ((pass == 0) != embedded) {
					continue;
				}
				byte[] raw = java.util.Arrays.copyOfRange(pdf, data, end);
				byte[] xml = dict.contains("/FlateDecode") ? inflate(raw, budget) : raw;
				if (xml == null || xml.length == 0) {
					continue;
				}
				String text = new String(xml, 0, Math.min(xml.length, 65536), StandardCharsets.ISO_8859_1);
				if (text.contains("CrossIndustryInvoice") || text.contains("<Invoice")
						|| text.contains("urn:oasis:names:specification:ubl")) {
					Result res = fromXml(xml);
					if (res != null) {
						return res;
					}
				}
			}
		}
		return null;
	}

	private static byte[] inflate(byte[] in, long[] budget) {
		Inflater inf = new Inflater();
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try {
			inf.setInput(in);
			byte[] buf = new byte[8192];
			while (!inf.finished() && out.size() < MAX_STREAM_OUT && budget[0] > 0) {
				int n = inf.inflate(buf);
				if (n == 0 && (inf.needsInput() || inf.needsDictionary())) {
					break;
				}
				out.write(buf, 0, n);
				budget[0] -= n;
			}
		} catch (DataFormatException e) {
			// Keep what was decoded before the damage; the XML may still be complete.
		} finally {
			inf.end();
		}
		return out.toByteArray();
	}

	private static Result fromCii(Element root) {
		Element doc = desc(root, "ExchangedDocument");
		if (doc != null && "381".equals(text(child(doc, "TypeCode")))) {
			return null;
		}
		Element st = desc(root, "ApplicableHeaderTradeSettlement");
		if (st == null) {
			return null;
		}
		String cur = text(child(st, "InvoiceCurrencyCode"));
		if (!cur.equals("EUR")) {
			return null;
		}
		String iban = "";
		String bic = "";
		for (Node n = st.getFirstChild(); n != null; n = n.getNextSibling()) {
			if (!(n instanceof Element) || !local(n).equals("SpecifiedTradeSettlementPaymentMeans")) {
				continue;
			}
			Element acc = child((Element) n, "PayeePartyCreditorFinancialAccount");
			String cand = text(child(acc, "IBANID"));
			if (Iban.valid(cand)) {
				iban = cand;
				bic = text(child(child((Element) n, "PayeeSpecifiedCreditorFinancialInstitution"), "BICID"));
				break;
			}
		}
		if (iban.isEmpty()) {
			return null;
		}
		String name = text(child(child(st, "PayeeTradeParty"), "Name"));
		if (name.isEmpty()) {
			name = text(child(desc(root, "SellerTradeParty"), "Name"));
		}
		Element sum = child(st, "SpecifiedTradeSettlementHeaderMonetarySummation");
		long cents = cents(text(child(sum, "DuePayableAmount")));
		if (cents < 0) {
			return null;
		}
		String ref = text(child(st, "PaymentReference"));
		if (ref.isEmpty()) {
			String id = text(child(doc, "ID"));
			ref = id.isEmpty() ? "" : "Rechnung " + id;
		}
		String due = date(text(child(child(child(st, "SpecifiedTradePaymentTerms"), "DueDateDateTime"),
				"DateTimeString")));
		return new Result(new Payment(name, iban, bic, cents, ref), due);
	}

	private static Result fromUbl(Element root) {
		if ("381".equals(text(child(root, "InvoiceTypeCode")))) {
			return null;
		}
		if (!text(child(root, "DocumentCurrencyCode")).equals("EUR")) {
			return null;
		}
		String iban = "";
		String bic = "";
		String ref = "";
		for (Node n = root.getFirstChild(); n != null; n = n.getNextSibling()) {
			if (!(n instanceof Element) || !local(n).equals("PaymentMeans")) {
				continue;
			}
			Element acc = child((Element) n, "PayeeFinancialAccount");
			String cand = text(child(acc, "ID"));
			if (Iban.valid(cand)) {
				iban = cand;
				bic = text(child(child(acc, "FinancialInstitutionBranch"), "ID"));
				ref = text(child((Element) n, "PaymentID"));
				break;
			}
		}
		if (iban.isEmpty()) {
			return null;
		}
		String name = text(child(child(child(root, "PayeeParty"), "PartyName"), "Name"));
		if (name.isEmpty()) {
			Element party = child(child(root, "AccountingSupplierParty"), "Party");
			name = text(child(child(party, "PartyLegalEntity"), "RegistrationName"));
			if (name.isEmpty()) {
				name = text(child(child(party, "PartyName"), "Name"));
			}
		}
		Element total = child(root, "LegalMonetaryTotal");
		Element payable = child(total, "PayableAmount");
		if (payable != null) {
			String c = payable.getAttribute("currencyID");
			if (!c.isEmpty() && !c.equals("EUR")) {
				return null;
			}
		}
		long cents = cents(text(payable));
		if (cents < 0) {
			return null;
		}
		if (ref.isEmpty()) {
			String id = text(child(root, "ID"));
			ref = id.isEmpty() ? "" : "Rechnung " + id;
		}
		String due = date(text(child(root, "DueDate")));
		return new Result(new Payment(name, iban, bic, cents, ref), due);
	}

	/** "1234.56" to cents, rounded half up; -1 when missing or malformed. */
	private static long cents(String s) {
		if (s.isEmpty()) {
			return -1;
		}
		try {
			BigDecimal v = new BigDecimal(s).setScale(2, RoundingMode.HALF_UP);
			if (v.signum() < 0 || v.compareTo(new BigDecimal("9999999999.99")) > 0) {
				return -1;
			}
			return v.movePointRight(2).longValueExact();
		} catch (ArithmeticException | NumberFormatException e) {
			return -1;
		}
	}

	/** yyyyMMdd (CII format 102) or yyyy-MM-dd (UBL, possibly with a time zone suffix) to dd.MM.yyyy. */
	private static String date(String s) {
		if (s.matches("\\d{8}")) {
			return s.substring(6, 8) + "." + s.substring(4, 6) + "." + s.substring(0, 4);
		}
		if (s.matches("\\d{4}-\\d{2}-\\d{2}.*")) {
			return s.substring(8, 10) + "." + s.substring(5, 7) + "." + s.substring(0, 4);
		}
		return "";
	}

	private static String local(Node n) {
		String l = n.getLocalName();
		return l != null ? l : n.getNodeName();
	}

	/** Prefixes differ between producers, so everything is matched by local name. */
	private static Element child(Element e, String name) {
		if (e == null) {
			return null;
		}
		for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
			if (n instanceof Element && local(n).equals(name)) {
				return (Element) n;
			}
		}
		return null;
	}

	private static Element desc(Element e, String name) {
		if (e == null) {
			return null;
		}
		for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
			if (n instanceof Element) {
				if (local(n).equals(name)) {
					return (Element) n;
				}
				Element d = desc((Element) n, name);
				if (d != null) {
					return d;
				}
			}
		}
		return null;
	}

	private static String text(Element e) {
		return e == null ? "" : e.getTextContent().trim();
	}
}
