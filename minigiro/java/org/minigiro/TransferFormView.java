/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.view.View;

/**
 * The SEPA transfer form (Belegschlüssel 16) as laid down in the "Richtlinien für einheitliche
 * Zahlungsverkehrsvordrucke (2016)", Abbildung 2: 149.86 x 105.83 mm, lines of 1/6 inch, 27 writing boxes per line
 * and 34 for the recipient's IBAN, filled in OCR-B. All positions below are millimeters on the paper form,
 * measured from its top left corner; the view scales the whole form to the screen.
 */
final class TransferFormView extends View {
	static final float WIDTH = 149.86f, HEIGHT = 105.83f;
	/** Left edge of the writing area (the white zone before it is 3/10 inch). */
	private static final float LEFT = 7.62f, RIGHT = 142.24f;
	private static final float BOX = (RIGHT - LEFT) / TransferForm.BOXES;
	private static final float IBAN_BOX = (RIGHT - LEFT) / 34;
	/** Machine writing: 10 OCR-B characters per inch. */
	private static final float PITCH = 2.54f;
	/** The middle part (eight fields of two 1/6-inch lines) starts after the head of 4 1/2 lines. */
	private static final float MIDDLE = 19.05f, FIELD = 8.4667f;
	/** The tinted band at the top of each field (with its label), and the frame line width. */
	private static final float BAND = 2.85f, FRAME = 0.95f;

	/** The guideline's blind colors as they appear in its figure: orange tint, orange, and red for texts. */
	private static final int TINT = Color.rgb(255, 220, 153);
	private static final int ORANGE = Color.rgb(253, 184, 19);
	private static final int RED = Color.rgb(243, 111, 50);

	private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint ocr = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Rect bounds = new Rect();
	private TransferForm form;
	/** Pixels per millimeter of the form as drawn. */
	private float k = 1;

	TransferFormView(Context c, Typeface ocrB) {
		super(c);
		ocr.setTypeface(ocrB);
		ocr.setColor(Color.BLACK);
		ocr.setTextAlign(Paint.Align.CENTER);
	}

	void show(TransferForm f) {
		form = f;
		invalidate();
	}

	@Override
	protected void onDraw(Canvas c) {
		c.drawColor(Color.WHITE);
		if (form == null) {
			return;
		}
		k = Math.min(getWidth() / WIDTH, getHeight() / HEIGHT);
		c.save();
		c.translate((getWidth() - WIDTH * k) / 2, (getHeight() - HEIGHT * k) / 2);
		c.scale(k, k);
		drawForm(c);
		drawContent(c);
		c.restore();
	}

	/**
	 * Text at x, y (mm) in a paint whose size is in mm. Drawn at its real pixel size: a font set at a size of one
	 * or two units and then scaled up gets its letter spacing rounded to whole units, and letters run together.
	 */
	private void drawText(Canvas c, String s, float x, float y, Paint p) {
		float size = p.getTextSize();
		c.save();
		c.scale(1 / k, 1 / k);
		p.setTextSize(size * k);
		c.drawText(s, x * k, y * k, p);
		p.setTextSize(size);
		c.restore();
	}

	/** Width in mm of s in a paint whose size is in mm. */
	private float measure(String s, Paint p) {
		float size = p.getTextSize();
		p.setTextSize(size * k);
		float w = p.measureText(s) / k;
		p.setTextSize(size);
		return w;
	}

	private float top(int field) {
		// The bands are measured from the figure: the first field's band is shorter, the head's last half line.
		return field == 0 ? MIDDLE : 26.36f + FIELD * (field - 1);
	}

	private float writeTop(int field) {
		return field == 0 ? 20.66f : top(field) + BAND;
	}

	private float writeBottom(int field) {
		return top(field + 1);
	}

	private void rect(Canvas c, float l, float t, float r, float b, int color) {
		fill.setColor(color);
		c.drawRect(l, t, r, b, fill);
	}

	private void drawForm(Canvas c) {
		// Head.
		text.setColor(Color.BLACK);
		label(c, "SEPA-Überweisung", 3.4f, 5.2f, 3.6f, true, 0);
		text.setColor(RED);
		label(c, "Für Überweisungen in Deutschland,", 83.8f, 4.6f, 2.9f, true, 0);
		label(c, "in andere EU-/EWR-Staaten und in die", 83.8f, 7.85f, 2.9f, true, 0);
		label(c, "Schweiz in Euro.", 83.8f, 11.1f, 2.9f, true, 0);

		// Middle part: tinted from the head's line to the footer, white writing areas in it.
		rect(c, LEFT, MIDDLE, 142.74f, 86.92f, TINT);
		for (int f = 0; f < 8; f++) {
			rect(c, LEFT + FRAME, writeTop(f), 141.79f, writeBottom(f), Color.WHITE);
		}
		// Field 3 right: the hint area stays tinted; field 8 right: the Belegschlüssel area.
		rect(c, 75.76f, writeTop(2), 141.79f, writeBottom(2), TINT);
		rect(c, 62.22f, 38.0f, 75.76f, writeBottom(2), TINT);
		rect(c, 117.56f, 77.66f, 142.74f, 86.92f, TINT);

		// Writing ticks: 27 boxes, the recipient's IBAN 34 boxes with a strong tick every four.
		int[] boxFields = { 0, 3, 4, 5, 6 };
		for (int f : boxFields) {
			ticks(c, f, BOX, TransferForm.BOXES, 0, RIGHT);
		}
		ticks(c, 1, IBAN_BOX, 34, 4, RIGHT);
		ticks(c, 2, BOX, 11, 0, 62.22f);
		ticks(c, 7, BOX, 22, 4, 117.56f);

		// Thin full-width lines: top of the middle part, top of the footer.
		fill.setColor(ORANGE);
		c.drawRect(0, 19.0f, WIDTH, 19.24f, fill);
		c.drawRect(0, 86.69f, WIDTH, 86.92f, fill);

		// Strong frames: fields 1 to 3 (with the step around the BIC hint), the amount, fields 7 and 8.
		frame(c, new float[] { 8.08f, 19.48f, 142.27f, 19.48f, 142.27f, 35.15f, 76.23f, 35.15f, 76.23f, 38.2f,
				62.7f, 38.2f, 62.7f, 43.94f, 8.08f, 43.94f });
		frame(c, new float[] { 82.65f, 44.89f, 142.27f, 44.89f, 142.27f, 52.72f, 82.65f, 52.72f });
		frame(c, new float[] { 8.08f, 70.3f, 142.27f, 70.3f, 142.27f, 78.14f, 118.04f, 78.14f, 118.04f, 86.69f, 8.08f,
				86.69f });

		// The BIC hint: a red box with an arrow pointing at the BIC.
		Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
		stroke.setStyle(Paint.Style.STROKE);
		stroke.setStrokeWidth(0.24f);
		stroke.setColor(RED);
		c.drawRect(82.9f, 37.4f, 137.0f, 43.3f, stroke);
		Path arrow = new Path();
		arrow.moveTo(78.1f, 40.35f);
		arrow.lineTo(82.9f, 37.9f);
		arrow.lineTo(82.9f, 42.8f);
		arrow.close();
		fill.setColor(RED);
		c.drawPath(arrow, fill);
		text.setColor(RED);
		label(c, "Kann bei Zahlungen innerhalb EU/EWR entfallen.", 84.2f, 41.0f, 2.0f, true, 51.5f);

		// Labels, red on white patches at the top of each field.
		fieldLabel(c, 0, 20.55f, "Angaben zum Zahlungsempfänger: ", "Name, Vorname/Firma ",
				"(max. 27 Stellen, bei maschineller Beschriftung max. 35 Stellen)", 130.4f);
		fieldLabel(c, 1, 0, "IBAN", "", "", 14.7f);
		fieldLabel(c, 2, 0, "BIC des Kreditinstituts/Zahlungsdienstleisters ", "", "(8 oder 11 Stellen)", 75.0f);
		fieldLabelAt(c, 83.6f, top(3) + 2.45f, "Betrag: Euro, Cent", "", "", 106.3f);
		fieldLabel(c, 4, 0, "Kunden-Referenznummer ", "",
				"- Verwendungszweck, ggf. Name und Anschrift des Zahlers - (nur für Zahlungsempfänger)", 116.3f);
		fieldLabel(c, 5, 0, "noch Verwendungszweck ", "",
				"(insgesamt max. 2 Zeilen à 27 Stellen, bei maschineller Beschriftung max. 2 Zeilen à 35 Stellen)", 120.4f);
		fieldLabel(c, 6, 0, "Angaben zum Kontoinhaber: ", "Name, Vorname/Firma, Ort ",
				"(max. 27 Stellen, keine Straßen- oder Postfachangaben)", 120.4f);
		fieldLabel(c, 7, 0, "IBAN", "", "", 14.7f);

		// Belegschlüssel 16 in OCR-B on white, at the right of field 8.
		rect(c, 132.9f, 80.27f, 141.79f, 85.97f, Color.WHITE);
		ocrText(c, "16", 137.35f, 84.6f, PITCH, 2.6f);

		// Footer: date and signature boxes on the tint.
		rect(c, 7.8f, 86.92f, 142.74f, 104.74f, TINT);
		rect(c, 8.8f, 88.59f, 42.52f, 103.79f, Color.WHITE);
		rect(c, 47.52f, 88.59f, 132.28f, 103.79f, Color.WHITE);
		text.setColor(RED);
		label(c, "Datum", 9.6f, 90.9f, 2.0f, true, 0);
		label(c, "Unterschrift(en)", 48.3f, 90.9f, 2.0f, true, 0);
	}

	/** Thin ticks between the boxes, a small foot under each; strong ticks every group boxes. */
	private void ticks(Canvas c, int field, float box, int n, int group, float right) {
		float t = writeTop(field), b = writeBottom(field);
		for (int i = 1; i < n; i++) {
			float x = LEFT + i * box;
			if (x > right - 0.5f) {
				break;
			}
			if (group > 0 && i % group == 0) {
				rect(c, x - 0.48f, t, x + 0.48f, b, ORANGE);
			} else {
				rect(c, x - 0.12f, t, x + 0.12f, b - 1.2f, ORANGE);
				rect(c, x - 0.6f, b - 1.4f, x + 0.6f, b, TINT);
			}
		}
	}

	/** A strong frame along the center line of the measured frame edges. */
	private void frame(Canvas c, float[] pts) {
		Path p = new Path();
		p.moveTo(pts[0], pts[1]);
		for (int i = 2; i < pts.length; i += 2) {
			p.lineTo(pts[i], pts[i + 1]);
		}
		p.close();
		Paint s = new Paint(Paint.ANTI_ALIAS_FLAG);
		s.setStyle(Paint.Style.STROKE);
		s.setStrokeWidth(FRAME);
		s.setColor(ORANGE);
		c.drawPath(p, s);
	}

	private void fieldLabel(Canvas c, int field, float baseline, String bold, String regular, String small, float end) {
		if (bold.isEmpty()) {
			return;
		}
		fieldLabelAt(c, 9.3f, baseline > 0 ? baseline : top(field) + 2.45f, bold, regular, small, end);
	}

	/**
	 * A field label: bold, regular and small parts, in the type size at which it ends where the figure's does
	 * (letters keep their proportions), but never larger than the band allows.
	 */
	private void fieldLabelAt(Canvas c, float x, float baseline, String bold, String regular, String small, float end) {
		float size = 1.75f;
		Paint b = label(Typeface.DEFAULT_BOLD, size), r = label(Typeface.DEFAULT, size),
				s = label(Typeface.DEFAULT, size * 0.8f);
		float w = measure(bold, b) + measure(regular, r) + measure(small, s);
		float f = Math.min(1.15f, (end - x) / w);
		for (Paint p : new Paint[] { b, r, s }) {
			p.setTextSize(p.getTextSize() * f);
		}
		w *= f;
		rect(c, x - 0.5f, baseline - 1.55f, x + w + 0.5f, baseline + 0.45f, Color.WHITE);
		drawText(c, bold, x, baseline, b);
		x += measure(bold, b);
		drawText(c, regular, x, baseline, r);
		x += measure(regular, r);
		drawText(c, small, x, baseline, s);
	}

	private Paint label(Typeface t, float size) {
		Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
		p.setTypeface(t);
		p.setTextSize(size);
		p.setColor(RED);
		return p;
	}

	/** Head and footer texts; width > 0 sets the size at which the text is that wide (in its proportions). */
	private void label(Canvas c, String s, float x, float baseline, float size, boolean bold, float width) {
		text.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
		text.setTextSize(size);
		if (width > 0) {
			text.setTextSize(size * width / measure(s, text));
		}
		drawText(c, s, x, baseline, text);
	}

	/** OCR-B characters centered at x, x + pitch, ... with the given cap height, on the baseline. */
	private void ocrText(Canvas c, String s, float x, float baseline, float pitch, float capHeight) {
		ocr.setTextSize(10);
		ocr.getTextBounds("H", 0, 1, bounds);
		ocr.setTextSize(10 * capHeight / bounds.height());
		for (int i = 0; i < s.length(); i++) {
			char ch = s.charAt(i);
			if (ch != ' ') {
				drawText(c, String.valueOf(ch), x + i * pitch, baseline, ocr);
			}
		}
	}

	/**
	 * OCR-B characters, one per box from the box whose center is x, as large as the writing area allows: as high
	 * as the space above the tick feet, as wide as the box between its ticks.
	 */
	private void ocrFit(Canvas c, String s, int field, float x, float pitch) {
		if (s.isEmpty()) {
			return;
		}
		float bottom = writeBottom(field) - 1.6f;
		float room = bottom - writeTop(field) - 0.3f;
		ocr.setTextSize(100);
		ocr.getTextBounds("H", 0, 1, bounds);
		float cap = bounds.height();
		float widest = 0;
		for (char ch : (s + "MW").toCharArray()) {
			ocr.getTextBounds(String.valueOf(ch), 0, 1, bounds);
			widest = Math.max(widest, bounds.width());
		}
		// Clear of the ticks (0.24 mm) with a little air on each side.
		float size = Math.min(100 * room / cap, 100 * (pitch - 0.7f) / widest);
		ocr.setTextSize(size);
		for (int i = 0; i < s.length(); i++) {
			char ch = s.charAt(i);
			if (ch != ' ') {
				drawText(c, String.valueOf(ch), x + i * pitch, bottom, ocr);
			}
		}
	}

	private void drawContent(Canvas c) {
		line(c, 0, form.name);
		// The IBAN in its 34 boxes, the BIC in its 11.
		ocrFit(c, form.iban, 1, LEFT + IBAN_BOX / 2, IBAN_BOX);
		ocrFit(c, form.bic, 2, LEFT + BOX / 2, BOX);
		// The amount right-aligned, its comma in a box of its own, ending in the last box.
		int first = TransferForm.BOXES - form.amount.length();
		ocrFit(c, form.amount, 3, LEFT + (first + 0.5f) * BOX, BOX);
		line(c, 4, form.reference1);
		line(c, 5, form.reference2);
		line(c, 6, form.payerName);
		// The payer's country code "DE" is printed on the form, in OCR-B like the rest.
		String payer = form.payerIban.startsWith("DE") ? form.payerIban : "DE";
		ocrFit(c, payer, 7, LEFT + BOX / 2, BOX);
	}

	private void line(Canvas c, int field, TransferForm.Line l) {
		ocrFit(c, l.text, field, LEFT + (l.machine ? PITCH : BOX) / 2, l.machine ? PITCH : BOX);
	}
}
