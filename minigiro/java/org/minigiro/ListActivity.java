/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.text.DateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * The invoices recognized so far. The check box marks one as done once the transfer is made; a tap shows its
 * GiroCode and form again, a long press deletes it.
 */
public final class ListActivity extends Activity {
	private InvoiceList list;
	private LinearLayout rows;

	static File file(android.content.Context c) {
		return new File(c.getFilesDir(), "invoices.tsv");
	}

	@Override
	protected void onCreate(Bundle saved) {
		super.onCreate(saved);
		Secure.apply(this);
		setTitle("Rechnungen");
		rows = new LinearLayout(this);
		rows.setOrientation(LinearLayout.VERTICAL);
		rows.setPadding(dp(16), dp(8), dp(16), dp(16));
		ScrollView scroll = new ScrollView(this);
		scroll.addView(rows);
		setContentView(scroll);
	}

	@Override
	protected void onResume() {
		super.onResume();
		try {
			list = new InvoiceList(file(this));
		} catch (IOException e) {
			toast("Liste nicht lesbar: " + e.getMessage());
			finish();
			return;
		}
		fill();
	}

	private int dp(float v) {
		return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
	}

	private void fill() {
		rows.removeAllViews();
		if (list.entries.isEmpty()) {
			TextView t = new TextView(this);
			t.setText("Noch keine Rechnungen. Eine Rechnung kommt in die Liste, sobald ihr GiroCode oder "
					+ "Überweisungsträger angezeigt wurde.");
			rows.addView(t);
			return;
		}
		DateFormat date = DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.GERMANY);
		// Open invoices first, the most urgent on top; done ones after them, newest first.
		java.util.List<InvoiceList.Entry> sorted = new java.util.ArrayList<>(list.entries);
		long now = System.currentTimeMillis();
		sorted.sort((a, b) -> {
			if (a.done != b.done) {
				return a.done ? 1 : -1;
			}
			if (a.done) {
				return Long.compare(b.saved, a.saved);
			}
			java.util.Date da = Dates.parse(a.due), db = Dates.parse(b.due);
			if (da == null || db == null) {
				return da == null && db == null ? Long.compare(b.saved, a.saved) : da == null ? 1 : -1;
			}
			return da.compareTo(db);
		});
		for (InvoiceList.Entry e : sorted) {
			LinearLayout row = new LinearLayout(this);
			row.setGravity(Gravity.CENTER_VERTICAL);
			row.setPadding(0, dp(8), 0, dp(8));
			CheckBox done = new CheckBox(this);
			done.setChecked(e.done);
			done.setContentDescription("Erledigt");
			TextView text = new TextView(this);
			text.setTextSize(16);
			Payment p = e.payment;
			text.setText(p.name + "\n" + (p.cents > 0 ? Payment.germanAmount(p.cents) + " €" : "ohne Betrag")
					+ (e.due.isEmpty() ? "" : " · fällig " + e.due + (!e.done && Dates.past(e.due, now) ? " · ÜBERFÄLLIG" : ""))
					+ "\n" + p.reference + "\n"
					+ "gespeichert " + date.format(new Date(e.saved)));
			strike(text, e.done);
			if (!e.done && Dates.past(e.due, now)) {
				text.setTextColor(Color.rgb(0xc6, 0x28, 0x28));
			}
			done.setOnCheckedChangeListener((b, checked) -> {
				e.done = checked;
				strike(text, checked);
				store();
			});
			text.setOnClickListener(v -> startActivity(ShowActivity.intent(this, p)));
			text.setOnLongClickListener(v -> {
				new AlertDialog.Builder(this).setMessage("Diese Rechnung aus der Liste löschen?\n\n" + p.name)
						.setPositiveButton("Löschen", (d, w) -> {
							list.entries.remove(e);
							store();
							fill();
						}).setNegativeButton("Abbrechen", null).show();
				return true;
			});
			row.addView(done);
			row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
			rows.addView(row);
			View line = new View(this);
			line.setBackgroundColor(Color.LTGRAY);
			rows.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
		}
	}

	private static void strike(TextView t, boolean done) {
		t.setPaintFlags(done ? t.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG
				: t.getPaintFlags() & ~Paint.STRIKE_THRU_TEXT_FLAG);
		t.setAlpha(done ? 0.5f : 1f);
	}

	private void store() {
		try {
			list.save();
		} catch (IOException e) {
			toast("Liste nicht gespeichert: " + e.getMessage());
		}
	}

	private void toast(String s) {
		Toast.makeText(this, s, Toast.LENGTH_LONG).show();
	}
}
