/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minidial;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.telephony.TelephonyManager;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Photos of an invitation in, the conference dialed out: by this phone, or by tones another phone (a landline,
 * or one already in the call) picks up through its microphone.
 */
public final class MainActivity extends Activity {
	private static final int TAKE_PHOTO = 1, PICK_IMAGE = 2, CALL_PERMISSION = 3;
	/** The id of a saved conference to show (long, see {@link Saved.Entry#id}). */
	static final String EXTRA_SAVED = "org.minidial.saved";

	private final ExecutorService worker = Executors.newSingleThreadExecutor();
	private Ocr ocr;
	/** The recognized text of all photos of this invitation: a second photo can bring what the first missed. */
	private final StringBuilder text = new StringBuilder();
	private Invitation parsed;
	private String callingCode;
	private Format format;
	/** True while the fields are filled from a recognition, so that this does not count as a correction. */
	private boolean filling;
	private boolean corrected;
	private boolean playing;

	private TextView status;
	private RadioGroup numbers;
	private final List<Invitation.Phone> shownPhones = new ArrayList<>();
	private EditText meeting, participant, passcode;
	private TextView preview;
	private Button call;
	private LinearLayout toneButtons;
	private View result;

	@Override
	protected void onCreate(Bundle saved) {
		super.onCreate(saved);
		TelephonyManager tm = (TelephonyManager) getSystemService(Context.TELEPHONY_SERVICE);
		String iso = tm.getSimCountryIso();
		if (iso == null || iso.isEmpty()) {
			iso = tm.getNetworkCountryIso();
		}
		// No SIM and no network (airplane mode, a phone without SIM): the region the user set for the phone.
		if (iso == null || iso.isEmpty()) {
			iso = getResources().getConfiguration().getLocales().get(0).getCountry();
		}
		callingCode = Countries.callingCode(iso);
		format = Format.fromAssets(this);
		setContentView(build());
		handle(getIntent());
	}

	@Override
	protected void onNewIntent(Intent intent) {
		super.onNewIntent(intent);
		handle(intent);
	}

	@Override
	protected void onDestroy() {
		// The helper belongs to the worker thread: ended there, after a recognition still running.
		worker.execute(() -> {
			if (ocr != null) {
				ocr.close();
			}
		});
		worker.shutdown();
		super.onDestroy();
	}

	private int dp(int v) {
		return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
	}

	private TextView heading(String s) {
		TextView t = new TextView(this);
		t.setText(s);
		t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
		t.setTypeface(Typeface.DEFAULT_BOLD);
		t.setPadding(0, dp(16), 0, dp(4));
		return t;
	}

	private EditText codeField(LinearLayout parent, String label) {
		TextView l = new TextView(this);
		l.setText(label);
		parent.addView(l);
		EditText e = new EditText(this);
		// Digits and spaces: the code is shown in groups of three.
		e.setKeyListener(android.text.method.DigitsKeyListener.getInstance("0123456789 "));
		e.setInputType(InputType.TYPE_CLASS_PHONE);
		e.setOnFocusChangeListener((v, focused) -> {
			if (!focused) {
				// Regrouped when done, not while typing: the cursor would jump.
				filling = true;
				e.setText(Format.code(e.getText().toString().replaceAll("\\D", "")));
				filling = false;
			}
		});
		e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
		e.addTextChangedListener(new TextWatcher() {
			@Override
			public void beforeTextChanged(CharSequence s, int start, int count, int after) {
			}

			@Override
			public void onTextChanged(CharSequence s, int start, int before, int count) {
			}

			@Override
			public void afterTextChanged(Editable s) {
				if (!filling) {
					corrected = true;
					update();
				}
			}
		});
		parent.addView(e);
		return e;
	}

	private Button button(LinearLayout parent, String label, View.OnClickListener l) {
		Button b = new Button(this);
		b.setText(label);
		b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
		b.setAllCaps(false);
		b.setOnClickListener(l);
		parent.addView(b, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
				LinearLayout.LayoutParams.WRAP_CONTENT));
		return b;
	}

	private View build() {
		LinearLayout root = new LinearLayout(this);
		root.setOrientation(LinearLayout.VERTICAL);
		root.setPadding(dp(16), dp(8), dp(16), dp(16));

		button(root, "Einladung fotografieren", v -> takePhoto());
		button(root, "Bild auswählen", v -> pickImage());
		button(root, "Neue Einladung", v -> clear());
		button(root, "Gespeicherte Konferenzen", v -> startActivity(new Intent(this, ListActivity.class)));
		status = new TextView(this);
		status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
		status.setPadding(0, dp(8), 0, 0);
		status.setText("Fotografieren Sie die Einladung zur Telefonkonferenz auf dem Bildschirm.");
		root.addView(status);

		LinearLayout r = new LinearLayout(this);
		r.setOrientation(LinearLayout.VERTICAL);
		result = r;
		r.addView(heading("Einwahlnummer"));
		numbers = new RadioGroup(this);
		numbers.setOnCheckedChangeListener((g, id) -> update());
		r.addView(numbers);
		r.addView(heading("Codes"));
		meeting = codeField(r, "Konferenz-ID / Zugangscode / Raum");
		participant = codeField(r, "Teilnehmer-ID");
		passcode = codeField(r, "Kenncode / PIN");

		button(r, "Speichern, um später anzurufen", v -> askName());

		r.addView(heading("Mit diesem Telefon"));
		preview = new TextView(this);
		preview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
		r.addView(preview);
		call = button(r, "Anrufen", v -> placeCall());

		r.addView(heading("Mit einem anderen Telefon"));
		TextView hint = new TextView(this);
		hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
		hint.setText("Lautsprecher dieses Telefons an das Mikrofon des anderen halten. Festnetz: nach dem Freizeichen "
				+ "die Nummer abspielen. Die Codes erst abspielen, wenn die Ansage danach fragt.");
		r.addView(hint);
		toneButtons = new LinearLayout(this);
		toneButtons.setOrientation(LinearLayout.VERTICAL);
		r.addView(toneButtons);
		r.setVisibility(View.GONE);
		root.addView(r);

		ScrollView scroll = new ScrollView(this);
		scroll.addView(root);
		return scroll;
	}

	private void handle(Intent i) {
		if (i == null) {
			return;
		}
		if (i.hasExtra(EXTRA_SAVED)) {
			showSaved(i.getLongExtra(EXTRA_SAVED, 0));
			return;
		}
		List<Uri> uris = new ArrayList<>();
		if (Intent.ACTION_SEND.equals(i.getAction())) {
			Uri u = i.getParcelableExtra(Intent.EXTRA_STREAM);
			if (u != null) {
				uris.add(u);
			}
		} else if (Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())) {
			List<Uri> l = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
			if (l != null) {
				uris.addAll(l);
			}
		}
		if (!uris.isEmpty()) {
			// A shared screenshot is a new invitation.
			clear();
			recognize(uris);
		}
	}

	private void takePhoto() {
		Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
		i.putExtra(MediaStore.EXTRA_OUTPUT, PhotoProvider.URI);
		i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
		// Before API 21 the grant flags only reach the camera app through ClipData.
		i.setClipData(ClipData.newRawUri("photo", PhotoProvider.URI));
		try {
			startActivityForResult(i, TAKE_PHOTO);
		} catch (ActivityNotFoundException e) {
			Toast.makeText(this, "Keine Kamera-App gefunden", Toast.LENGTH_LONG).show();
		}
	}

	private void pickImage() {
		Intent i = new Intent(Intent.ACTION_GET_CONTENT);
		i.setType("image/*");
		i.addCategory(Intent.CATEGORY_OPENABLE);
		i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
		startActivityForResult(i, PICK_IMAGE);
	}

	@Override
	protected void onActivityResult(int request, int resultCode, Intent data) {
		super.onActivityResult(request, resultCode, data);
		if (resultCode != RESULT_OK) {
			return;
		}
		List<Uri> uris = new ArrayList<>();
		if (request == TAKE_PHOTO) {
			uris.add(PhotoProvider.URI);
		} else if (request == PICK_IMAGE && data != null) {
			ClipData clip = data.getClipData();
			if (clip != null) {
				for (int k = 0; k < clip.getItemCount(); k++) {
					uris.add(clip.getItemAt(k).getUri());
				}
			} else if (data.getData() != null) {
				uris.add(data.getData());
			}
		}
		if (!uris.isEmpty()) {
			recognize(uris);
		}
	}

	private void clear() {
		text.setLength(0);
		parsed = null;
		corrected = false;
		result.setVisibility(View.GONE);
		status.setText("Fotografieren Sie die Einladung zur Telefonkonferenz auf dem Bildschirm.");
	}

	private void recognize(List<Uri> uris) {
		status.setText("Text wird gelesen ...");
		worker.execute(() -> {
			StringBuilder read = new StringBuilder();
			String error = null;
			try {
				if (ocr == null) {
					ocr = new Ocr(this);
				}
				for (Uri u : uris) {
					read.append(ocr.read(Photo.pgm(getContentResolver(), u)));
				}
			} catch (IOException | SecurityException e) {
				// SecurityException: an app shared an image without granting access to it.
				error = e.getMessage();
			}
			String failure = error;
			runOnUiThread(() -> {
				if (failure != null) {
					status.setText("Das Bild konnte nicht gelesen werden: " + failure);
					return;
				}
				text.append(read);
				show(Invitation.parse(text.toString()));
			});
		});
	}

	private void showSaved(long id) {
		List<Saved.Entry> list;
		try {
			list = Saved.load(this);
		} catch (IOException e) {
			status.setText("Die gespeicherten Konferenzen konnten nicht gelesen werden: " + e.getMessage());
			return;
		}
		for (Saved.Entry e : list) {
			if (e.id == id) {
				// A photo taken now starts a new invitation, not one mixed with an earlier text.
				text.setLength(0);
				show(e.invitation);
				status.setText(e.name);
				Invitation.Phone p = e.phone();
				for (int k = 0; k < shownPhones.size(); k++) {
					if (shownPhones.get(k) == p) {
						numbers.check(numbers.getChildAt(k).getId());
					}
				}
				return;
			}
		}
		status.setText("Diese Konferenz ist nicht mehr gespeichert.");
	}

	private void askName() {
		EditText name = new EditText(this);
		name.setSingleLine(true);
		name.setText(vendorName(parsed.vendor) + " " + new SimpleDateFormat("d.M.yyyy", Locale.GERMANY)
				.format(new Date()));
		name.selectAll();
		new AlertDialog.Builder(this)
				.setTitle("Name der Konferenz")
				.setView(name)
				.setPositiveButton("Speichern", (d, w) -> save(name.getText().toString().trim()))
				.setNegativeButton("Abbrechen", null)
				.show();
	}

	private static String vendorName(Invitation.Vendor v) {
		switch (v) {
		case ZOOM:
			return "Zoom";
		case TEAMS:
			return "Teams";
		case WEBEX:
			return "Webex";
		case MEET:
			return "Google Meet";
		default:
			return "Telefonkonferenz";
		}
	}

	private void save(String name) {
		Invitation.Phone phone = selectedPhone();
		if (name.isEmpty() || phone == null) {
			Toast.makeText(this, name.isEmpty() ? "Bitte einen Namen eingeben." : "Keine Nummer ausgewählt.",
					Toast.LENGTH_LONG).show();
			return;
		}
		// As it stands on the screen: corrected codes, and no one tap string that carries the old ones.
		List<Invitation.Phone> phones = new ArrayList<>();
		for (Invitation.Phone p : parsed.phones) {
			phones.add(corrected && p.oneTap != null ? new Invitation.Phone(p.number, p.label, p.tollFree, null) : p);
		}
		Invitation inv = current();
		try {
			Saved.add(this, new Saved.Entry(System.currentTimeMillis(), name, phone.number,
					Invitation.of(inv.vendor, phones, inv.codes)));
		} catch (IOException e) {
			Toast.makeText(this, "Nicht gespeichert: " + e.getMessage(), Toast.LENGTH_LONG).show();
			return;
		}
		Toast.makeText(this, "Gespeichert: " + name, Toast.LENGTH_SHORT).show();
	}

	private void show(Invitation inv) {
		parsed = inv;
		corrected = false;
		if (inv.phones.isEmpty() && inv.codes.isEmpty()) {
			status.setText("Keine Einwahlnummer und kein Code gefunden. Bitte näher heran oder schärfer fotografieren.");
			result.setVisibility(View.GONE);
			return;
		}
		status.setText(inv.phones.isEmpty()
				? "Keine Einwahlnummer gefunden: weiteres Foto aufnehmen."
				: "Bitte prüfen. Ein weiteres Foto ergänzt, was fehlt.");
		filling = true;
		numbers.removeAllViews();
		shownPhones.clear();
		Invitation.Phone best = inv.best(callingCode);
		for (Invitation.Phone p : inv.phones) {
			RadioButton b = new RadioButton(this);
			b.setId(View.generateViewId());
			b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
			b.setText(format.number(p.number) + (p.label.isEmpty() ? "" : "\n" + p.label) + (p.tollFree ? "\nkostenlos" : ""));
			numbers.addView(b);
			shownPhones.add(p);
			if (p == best) {
				numbers.check(b.getId());
			}
		}
		meeting.setText(Format.code(digits(inv, Invitation.Kind.MEETING)));
		participant.setText(Format.code(digits(inv, Invitation.Kind.PARTICIPANT)));
		passcode.setText(Format.code(digits(inv, Invitation.Kind.PASSCODE)));
		filling = false;
		result.setVisibility(View.VISIBLE);
		update();
	}

	private static String digits(Invitation inv, Invitation.Kind kind) {
		Invitation.Code c = inv.code(kind);
		return c == null ? "" : c.digits;
	}

	private Invitation.Phone selectedPhone() {
		int id = numbers.getCheckedRadioButtonId();
		for (int k = 0; k < numbers.getChildCount(); k++) {
			if (numbers.getChildAt(k).getId() == id) {
				Invitation.Phone p = shownPhones.get(k);
				// A one tap string carries the codes as recognized, not as corrected.
				return corrected && p.oneTap != null ? new Invitation.Phone(p.number, p.label, p.tollFree, null) : p;
			}
		}
		return null;
	}

	/** The invitation with the codes as they stand in the fields. */
	private Invitation current() {
		List<Invitation.Code> codes = new ArrayList<>();
		addCode(codes, Invitation.Kind.MEETING, meeting);
		addCode(codes, Invitation.Kind.PARTICIPANT, participant);
		addCode(codes, Invitation.Kind.PASSCODE, passcode);
		return Invitation.of(parsed.vendor, parsed.phones, codes);
	}

	private static void addCode(List<Invitation.Code> codes, Invitation.Kind kind, EditText field) {
		String d = field.getText().toString().replaceAll("\\D", "");
		if (!d.isEmpty()) {
			codes.add(new Invitation.Code(kind, d, 2));
		}
	}

	private void update() {
		if (parsed == null || filling) {
			return;
		}
		Invitation inv = current();
		Invitation.Phone phone = selectedPhone();
		call.setEnabled(phone != null && !playing);
		if (phone == null) {
			preview.setText("Keine Nummer ausgewählt.");
		} else {
			// Exactly what goes to the dialer, ungrouped.
			preview.setText("Wählt: " + Dial.string(inv, phone));
		}
		toneButtons.removeAllViews();
		if (phone != null) {
			String landline = Dial.landline(phone.number, callingCode);
			if (landline != null) {
				toneButtons.addView(toneButton("Nummer " + format.number(landline), landline));
			} else {
				Button b = toneButton("Nummer: Land dieses Telefons unbekannt", "");
				b.setEnabled(false);
				toneButtons.addView(b);
			}
		}
		for (Dial.Step s : Dial.steps(inv)) {
			String what = s.kind == Invitation.Kind.MEETING ? "Konferenz-ID"
					: s.kind == Invitation.Kind.PARTICIPANT ? "Teilnehmer-ID" : "Kenncode";
			toneButtons.addView(toneButton(what + " " + Format.code(s.tones), s.tones));
		}
	}

	private Button toneButton(String label, String keys) {
		Button b = new Button(this);
		b.setText(label);
		b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
		b.setAllCaps(false);
		b.setEnabled(!playing);
		b.setOnClickListener(v -> playTones(keys));
		return b;
	}

	private void playTones(String keys) {
		playing = true;
		update();
		new Thread(() -> {
			try {
				Tones.play(keys);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			runOnUiThread(() -> {
				playing = false;
				update();
			});
		}, "tones").start();
	}

	private void placeCall() {
		if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
			requestPermissions(new String[] { Manifest.permission.CALL_PHONE }, CALL_PERMISSION);
			return;
		}
		Invitation.Phone phone = selectedPhone();
		if (phone == null) {
			return;
		}
		// fromParts encodes "#" and ";", which in a tel: URI would end the number.
		startActivity(new Intent(Intent.ACTION_CALL, Uri.fromParts("tel", Dial.string(current(), phone), null)));
	}

	@Override
	public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
		if (request != CALL_PERMISSION) {
			return;
		}
		if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
			placeCall();
		} else {
			Toast.makeText(this, "Ohne die Erlaubnis für Anrufe kann minidial nicht wählen.", Toast.LENGTH_LONG).show();
		}
	}
}
