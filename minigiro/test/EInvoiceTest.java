/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.Deflater;

public final class EInvoiceTest {
	private static int passed;
	private static int failed;
	private static final String IBAN = "DE89370400440532013000";

	private static void check(String what, boolean ok) {
		if (ok) {
			passed++;
		} else {
			failed++;
			System.out.println("FAIL: " + what);
		}
	}

	private static byte[] utf8(String s) {
		return s.getBytes(StandardCharsets.UTF_8);
	}

	private static String cii(String type, String cur, String iban, String bic, String ref, String payee) {
		return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
				+ "<rsm:CrossIndustryInvoice xmlns:rsm=\"urn:un:unece:uncefact:data:standard:CrossIndustryInvoice:100\""
				+ " xmlns:ram=\"urn:un:unece:uncefact:data:standard:ReusableAggregateBusinessInformationEntity:100\""
				+ " xmlns:udt=\"urn:un:unece:uncefact:data:standard:UnqualifiedDataType:100\">"
				+ "<rsm:ExchangedDocument><ram:ID>RE-2026-17</ram:ID><ram:TypeCode>" + type + "</ram:TypeCode>"
				+ "</rsm:ExchangedDocument><rsm:SupplyChainTradeTransaction>"
				+ "<ram:ApplicableHeaderTradeAgreement><ram:SellerTradeParty><ram:Name>Müller &amp; Söhne GmbH</ram:Name>"
				+ "</ram:SellerTradeParty></ram:ApplicableHeaderTradeAgreement>"
				+ "<ram:ApplicableHeaderTradeSettlement>" + ref
				+ "<ram:InvoiceCurrencyCode>" + cur + "</ram:InvoiceCurrencyCode>" + payee
				+ "<ram:SpecifiedTradeSettlementPaymentMeans><ram:TypeCode>58</ram:TypeCode>"
				+ "<ram:PayeePartyCreditorFinancialAccount>" + (iban.isEmpty() ? "" : "<ram:IBANID>" + iban + "</ram:IBANID>")
				+ "</ram:PayeePartyCreditorFinancialAccount>"
				+ (bic.isEmpty() ? "" : "<ram:PayeeSpecifiedCreditorFinancialInstitution><ram:BICID>" + bic
						+ "</ram:BICID></ram:PayeeSpecifiedCreditorFinancialInstitution>")
				+ "</ram:SpecifiedTradeSettlementPaymentMeans>"
				+ "<ram:SpecifiedTradePaymentTerms><ram:DueDateDateTime><udt:DateTimeString format=\"102\">20261231"
				+ "</udt:DateTimeString></ram:DueDateDateTime></ram:SpecifiedTradePaymentTerms>"
				+ "<ram:SpecifiedTradeSettlementHeaderMonetarySummation><ram:GrandTotalAmount>1357.90"
				+ "</ram:GrandTotalAmount><ram:DuePayableAmount>1234.56</ram:DuePayableAmount>"
				+ "</ram:SpecifiedTradeSettlementHeaderMonetarySummation></ram:ApplicableHeaderTradeSettlement>"
				+ "</rsm:SupplyChainTradeTransaction></rsm:CrossIndustryInvoice>";
	}

	private static String ubl(String root, String cur, String iban, String paymentId) {
		return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
				+ "<" + root + " xmlns=\"urn:oasis:names:specification:ubl:schema:xsd:" + root + "-2\""
				+ " xmlns:cac=\"urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2\""
				+ " xmlns:cbc=\"urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2\">"
				+ "<cbc:ID>2026-99</cbc:ID><cbc:DueDate>2026-11-30</cbc:DueDate>"
				+ "<cbc:DocumentCurrencyCode>" + cur + "</cbc:DocumentCurrencyCode>"
				+ "<cac:AccountingSupplierParty><cac:Party><cac:PartyLegalEntity><cbc:RegistrationName>Bäckerei Größe KG"
				+ "</cbc:RegistrationName></cac:PartyLegalEntity></cac:Party></cac:AccountingSupplierParty>"
				+ "<cac:PaymentMeans><cbc:PaymentMeansCode>58</cbc:PaymentMeansCode>" + paymentId
				+ "<cac:PayeeFinancialAccount>" + (iban.isEmpty() ? "" : "<cbc:ID>" + iban + "</cbc:ID>")
				+ "<cac:FinancialInstitutionBranch><cbc:ID>COBADEFFXXX</cbc:ID></cac:FinancialInstitutionBranch>"
				+ "</cac:PayeeFinancialAccount></cac:PaymentMeans>"
				+ "<cac:LegalMonetaryTotal><cbc:PayableAmount currencyID=\"" + cur + "\">99.995</cbc:PayableAmount>"
				+ "</cac:LegalMonetaryTotal></" + root + ">";
	}

	private static byte[] deflate(byte[] in) {
		Deflater d = new Deflater();
		d.setInput(in);
		d.finish();
		ByteArrayOutputStream o = new ByteArrayOutputStream();
		byte[] b = new byte[1024];
		while (!d.finished()) {
			o.write(b, 0, d.deflate(b));
		}
		d.end();
		return o.toByteArray();
	}

	private static byte[] pdf(byte[] xml) throws Exception {
		ByteArrayOutputStream o = new ByteArrayOutputStream();
		o.write(utf8("%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\nendobj\n"));
		o.write(utf8("2 0 obj\n<< /Length 5 >>\nstream\nhello\nendstream\nendobj\n"));
		byte[] z = deflate(xml);
		o.write(utf8("3 0 obj\n<< /Type /EmbeddedFile /Subtype /text#2Fxml /Filter /FlateDecode /Length " + z.length
				+ " >>\nstream\r\n"));
		o.write(z);
		o.write(utf8("\nendstream\nendobj\n%%EOF\n"));
		return o.toByteArray();
	}

	public static void main(String[] args) throws Exception {
		EInvoice.Result r = EInvoice.fromXml(utf8(cii("380", "EUR", IBAN, "COBADEFFXXX",
				"<ram:PaymentReference>RF18 5390 0754 7034</ram:PaymentReference>", "")));
		check("cii found", r != null);
		check("cii name", r.payment.name.equals("Müller & Söhne GmbH"));
		check("cii iban", r.payment.iban.equals(IBAN));
		check("cii bic", r.payment.bic.equals("COBADEFFXXX"));
		check("cii cents", r.payment.cents == 123456);
		check("cii ref", r.payment.reference.equals("RF18 5390 0754 7034"));
		check("cii due", r.due.equals("31.12.2026"));

		r = EInvoice.fromXml(utf8(cii("380", "EUR", IBAN, "", "", "")));
		check("cii no ref falls back to id", r != null && r.payment.reference.equals("Rechnung RE-2026-17"));
		check("cii no bic ok", r != null && r.payment.bic.isEmpty());

		r = EInvoice.fromXml(utf8(cii("380", "EUR", IBAN, "", "",
				"<ram:PayeeTradeParty><ram:Name>Zahlstelle Köln</ram:Name></ram:PayeeTradeParty>")));
		check("cii payee preferred", r != null && r.payment.name.equals("Zahlstelle Köln"));

		check("cii credit note", EInvoice.fromXml(utf8(cii("381", "EUR", IBAN, "", "", ""))) == null);
		check("cii non-EUR", EInvoice.fromXml(utf8(cii("380", "USD", IBAN, "", "", ""))) == null);
		check("cii missing iban", EInvoice.fromXml(utf8(cii("380", "EUR", "", "", "", ""))) == null);
		check("cii bad iban", EInvoice.fromXml(utf8(cii("380", "EUR", "DE00123", "", "", ""))) == null);

		r = EInvoice.fromXml(utf8(ubl("Invoice", "EUR", IBAN, "<cbc:PaymentID>KD-4711</cbc:PaymentID>")));
		check("ubl found", r != null);
		check("ubl name", r != null && r.payment.name.equals("Bäckerei Größe KG"));
		check("ubl iban", r != null && r.payment.iban.equals(IBAN));
		check("ubl bic", r != null && r.payment.bic.equals("COBADEFFXXX"));
		check("ubl rounding", r != null && r.payment.cents == 10000);
		check("ubl ref", r != null && r.payment.reference.equals("KD-4711"));
		check("ubl due", r != null && r.due.equals("30.11.2026"));
		r = EInvoice.fromXml(utf8(ubl("Invoice", "EUR", IBAN, "")));
		check("ubl ref fallback", r != null && r.payment.reference.equals("Rechnung 2026-99"));
		check("ubl credit note", EInvoice.fromXml(utf8(ubl("CreditNote", "EUR", IBAN, ""))) == null);
		check("ubl non-EUR", EInvoice.fromXml(utf8(ubl("Invoice", "CHF", IBAN, ""))) == null);
		check("ubl missing iban", EInvoice.fromXml(utf8(ubl("Invoice", "EUR", "", ""))) == null);

		check("garbage", EInvoice.fromXml(utf8("not xml")) == null);
		check("null", EInvoice.fromXml(null) == null && EInvoice.fromPdf(null) == null);

		java.io.File secret = java.io.File.createTempFile("xxe", ".txt");
		secret.deleteOnExit();
		java.nio.file.Files.write(secret.toPath(), utf8("TOPSECRET"));
		String xxe = "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"" + secret.toURI() + "\">]>"
				+ cii("380", "EUR", IBAN, "", "<ram:PaymentReference>&e;</ram:PaymentReference>", "")
						.replaceFirst("<\\?xml[^>]*\\?>", "");
		r = EInvoice.fromXml(utf8(xxe));
		check("xxe no leak", r == null || !r.payment.reference.contains("TOPSECRET"));

		byte[] p = pdf(utf8(cii("380", "EUR", IBAN, "COBADEFFXXX", "", "")));
		r = EInvoice.fromPdf(p);
		check("pdf found", r != null && r.payment.iban.equals(IBAN) && r.payment.cents == 123456);
		check("pdf umlaut", r != null && r.payment.name.equals("Müller & Söhne GmbH"));
		check("pdf without xml", EInvoice.fromPdf(utf8("%PDF-1.4\n1 0 obj\n<< >>\nstream\nabc\nendstream\nendobj\n")) == null);
		byte[] trunc = java.util.Arrays.copyOf(p, p.length - 60);
		EInvoice.fromPdf(trunc);

		System.out.println(passed + " passed, " + failed + " failed");
		System.exit(failed == 0 ? 0 : 1);
	}
}
