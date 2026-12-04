/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minidial;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.util.List;

/** The saved conferences: one tap shows one for calling, each can be deleted. */
public final class ListActivity extends Activity {
	private LinearLayout rows;
	private Format format;

	@Override
	protected void onCreate(Bundle saved) {
		super.onCreate(saved);
		format = Format.fromAssets(this);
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
		fill();
	}

	private int dp(int v) {
		return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
	}

	private TextView text(String s, int sp) {
		TextView t = new TextView(this);
		t.setText(s);
		t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
		return t;
	}

	private void fill() {
		rows.removeAllViews();
		List<Saved.Entry> list;
		try {
			list = Saved.load(this);
		} catch (IOException e) {
			rows.addView(text("Die gespeicherten Konferenzen konnten nicht gelesen werden: " + e.getMessage(), 18));
			return;
		}
		if (list.isEmpty()) {
			rows.addView(text("Noch keine Konferenz gespeichert. Nach dem Lesen einer Einladung: "
					+ "„Speichern, um später anzurufen“.", 18));
			return;
		}
		for (Saved.Entry e : list) {
			LinearLayout row = new LinearLayout(this);
			row.setOrientation(LinearLayout.HORIZONTAL);
			row.setGravity(Gravity.CENTER_VERTICAL);
			row.setPadding(0, dp(8), 0, dp(8));
			StringBuilder about = new StringBuilder(e.name).append('\n').append(format.number(e.number));
			Invitation.Code meeting = e.invitation.code(Invitation.Kind.MEETING);
			if (meeting != null) {
				about.append("\nKonferenz-ID ").append(Format.code(meeting.digits));
			}
			TextView t = text(about.toString(), 18);
			t.setPadding(0, 0, dp(8), 0);
			t.setOnClickListener(v -> open(e));
			row.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
			Button delete = new Button(this);
			delete.setText("Löschen");
			delete.setAllCaps(false);
			delete.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
			delete.setOnClickListener(v -> confirmDelete(e));
			row.addView(delete);
			rows.addView(row);
		}
	}

	private void open(Saved.Entry e) {
		Intent i = new Intent(this, MainActivity.class);
		i.putExtra(MainActivity.EXTRA_SAVED, e.id);
		startActivity(i);
		finish();
	}

	private void confirmDelete(Saved.Entry e) {
		new AlertDialog.Builder(this)
				.setTitle("„" + e.name + "“ löschen?")
				.setPositiveButton("Löschen", (d, w) -> {
					try {
						Saved.delete(this, e.id);
					} catch (IOException x) {
						new AlertDialog.Builder(this).setMessage("Nicht gelöscht: " + x.getMessage())
								.setPositiveButton("OK", null).show();
					}
					fill();
				})
				.setNegativeButton("Abbrechen", null)
				.show();
	}
}
