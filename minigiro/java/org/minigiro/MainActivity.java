/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minigiro;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.minigiro.InvoiceReader.Field;

/**
 * Photos of one invoice in, a transfer out. Every photo adds to what is known (a close-up of the small print
 * settles an IBAN the overall photo could not read); every field stays editable, and what the user typed is never
 * overwritten by a later photo.
 */
public final class MainActivity extends Activity {
	private static final int TAKE_PHOTO = 1;
	/** Fixed view ids, so that Android keeps typed text when the camera app pushed minigiro out of memory. */
	private static final int ID_NAME = 101, ID_IBAN = 102, ID_BIC = 103, ID_AMOUNT = 104, ID_REFERENCE = 105;

	private final ExecutorService worker = Executors.newSingleThreadExecutor();
	private final Handler ui = new Handler(Looper.getMainLooper());
	private Evidence evidence = new Evidence();
	/** Fields the user typed into: later photos leave them alone. */
	private final boolean[] edited = new boolean[5];
	private boolean filling;

	private TextView status, warnings;
	/** Buttons for the close-up that would help next. */
	private LinearLayout tips;
	/** Where each value stands on the photo, to compare at a glance. */
	private android.widget.ImageView nameSource, ibanSource, amountSource, referenceSource;
	private ProgressBar busy;
	private EditText name, iban, bic, amount, reference;
	private TextView nameInfo, ibanInfo, bicInfo, amountInfo, referenceInfo;
	private Button photo;

	@Override
	protected void onCreate(Bundle saved) {
		super.onCreate(saved);
		setTitle("minigiro");
		Secure.apply(this);
		if (!Banks.loaded()) {
			try (java.io.Reader r = new java.io.InputStreamReader(getAssets().open("blz.txt"), StandardCharsets.UTF_8)) {
				Banks.load(r);
			} catch (IOException e) {
				throw new IllegalStateException("bank register missing from the APK", e);
			}
		}
		buildUi();
		if (saved != null) {
			boolean[] e = saved.getBooleanArray("edited");
			if (e != null) {
				System.arraycopy(e, 0, edited, 0, edited.length);
			}
		}
		// What earlier photos showed survives the app being closed or pushed out of memory by the camera app.
		filling = saved != null;
		evidence = loadSession();
		refresh();
		filling = false;
		if (saved == null) {
			handleShare(getIntent());
		}
	}

	@Override
	protected void onNewIntent(Intent i) {
		super.onNewIntent(i);
		handleShare(i);
	}

	@Override
	protected void onSaveInstanceState(Bundle out) {
		super.onSaveInstanceState(out);
		out.putBooleanArray("edited", edited);
	}

	@Override
	protected void onRestoreInstanceState(Bundle saved) {
		// Restoring the fields' text is not the user typing.
		filling = true;
		super.onRestoreInstanceState(saved);
		filling = false;
		check();
	}

	@Override
	protected void onDestroy() {
		worker.execute(() -> {
			if (ocr1 != null) {
				ocr1.close();
				ocr2.close();
			}
		});
		worker.shutdown();
		super.onDestroy();
	}

	// --- Layout -------------------------------------------------------------------------------------------------

	private int dp(float v) {
		return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
	}

	private void buildUi() {
		LinearLayout col = new LinearLayout(this);
		col.setOrientation(LinearLayout.VERTICAL);
		col.setPadding(dp(16), dp(12), dp(16), dp(16));

		LinearLayout top = new LinearLayout(this);
		top.setGravity(android.view.Gravity.CENTER_VERTICAL);
		photo = new Button(this);
		photo.setText("Foto aufnehmen");
		photo.setOnClickListener(v -> takePhoto());
		top.addView(photo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
		Button clear = new Button(this);
		clear.setText("Neue Rechnung");
		clear.setOnClickListener(v -> startOver());
		top.addView(clear, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
		col.addView(top);

		LinearLayout line = new LinearLayout(this);
		line.setGravity(android.view.Gravity.CENTER_VERTICAL);
		busy = new ProgressBar(this);
		busy.setIndeterminate(true);
		busy.setVisibility(View.GONE);
		line.addView(busy, new LinearLayout.LayoutParams(dp(28), dp(28)));
		status = new TextView(this);
		status.setPadding(dp(8), 0, 0, 0);
		line.addView(status);
		col.addView(line);
		warnings = new TextView(this);
		warnings.setTextColor(Color.rgb(0xc6, 0x28, 0x28));
		warnings.setTextSize(16);
		col.addView(warnings);
		tips = new LinearLayout(this);
		tips.setOrientation(LinearLayout.VERTICAL);
		col.addView(tips);

		name = field(col, ID_NAME, 0, "Empfänger", Field.NAME, InputType.TYPE_TEXT_FLAG_CAP_WORDS, 70);
		nameInfo = info(col);
		nameSource = sourceView(col);
		iban = field(col, ID_IBAN, 1, "IBAN", Field.IBAN, InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS, 42);
		ibanInfo = info(col);
		ibanSource = sourceView(col);
		bic = field(col, ID_BIC, 2, "BIC (freiwillig)", Field.BIC, InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS, 11);
		bicInfo = info(col);
		amount = field(col, ID_AMOUNT, 3, "Betrag in Euro", Field.AMOUNT, 0, 16);
		amount.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
		amount.setKeyListener(android.text.method.DigitsKeyListener.getInstance("0123456789,."));
		amountInfo = info(col);
		amountSource = sourceView(col);
		reference = field(col, ID_REFERENCE, 4, "Verwendungszweck", Field.PURPOSE, InputType.TYPE_TEXT_FLAG_MULTI_LINE, 140);
		referenceInfo = info(col);
		referenceSource = sourceView(col);

		Button show = new Button(this);
		show.setText("GiroCode und Überweisungsträger");
		show.setOnClickListener(v -> showTransfer());
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.WRAP_CONTENT);
		lp.topMargin = dp(16);
		col.addView(show, lp);
		Button invoices = new Button(this);
		invoices.setText("Gespeicherte Rechnungen");
		invoices.setOnClickListener(v -> startActivity(new Intent(this, ListActivity.class)));
		col.addView(invoices, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.WRAP_CONTENT));

		ScrollView scroll = new ScrollView(this);
		scroll.addView(col);
		setContentView(scroll);
	}

	/** A labeled text field; the label offers the other values the photos showed. */
	private EditText field(LinearLayout col, int id, int index, String label, Field f, int inputFlags, int max) {
		LinearLayout head = new LinearLayout(this);
		head.setGravity(android.view.Gravity.CENTER_VERTICAL);
		head.setPadding(0, dp(10), 0, 0);
		TextView t = new TextView(this);
		t.setText(label);
		t.setTextSize(14);
		head.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
		Button others = new Button(this, null, android.R.attr.borderlessButtonStyle);
		others.setText("Andere…");
		others.setAllCaps(false);
		others.setOnClickListener(v -> chooseOther(f, index));
		head.addView(others);
		col.addView(head);
		EditText e = new EditText(this);
		e.setId(id);
		e.setInputType(InputType.TYPE_CLASS_TEXT | inputFlags);
		e.setFilters(new InputFilter[] { new InputFilter.LengthFilter(max) });
		e.addTextChangedListener(new TextWatcher() {
			@Override
			public void beforeTextChanged(CharSequence s, int a, int b, int c) {
			}

			@Override
			public void onTextChanged(CharSequence s, int a, int b, int c) {
			}

			@Override
			public void afterTextChanged(Editable s) {
				if (!filling) {
					edited[index] = true;
				}
				check();
			}
		});
		col.addView(e);
		return e;
	}

	private android.widget.ImageView sourceView(LinearLayout col) {
		android.widget.ImageView v = new android.widget.ImageView(this);
		v.setAdjustViewBounds(true);
		v.setScaleType(android.widget.ImageView.ScaleType.FIT_XY);
		v.setVisibility(View.GONE);
		col.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
		return v;
	}

	/**
	 * The line a value was read from, cut out of the censored photo of the session: "so steht es auf Ihrem Foto",
	 * to compare with what the field says.
	 */
	private void showSource(android.widget.ImageView view, Field f, String value) {
		Evidence.Value v = value.isEmpty() || evidence.printed != null ? null : evidence.find(f, value);
		if (v == null || v.source == null || v.photo == null) {
			view.setVisibility(View.GONE);
			return;
		}
		File jpg = new File(sessionDir(), v.photo + ".jpg");
		InvoiceReader.Source src = v.source;
		// The surroundings too, to see where on the invoice it stands: a line and a half above and below, the
		// label to the left ("Gesamtbetrag 850,73") and some room to the right, but not a whole page width.
		int m = src.lineHeight * 3 / 2;
		src = new InvoiceReader.Source(Math.max(0, src.x - 12 * src.lineHeight), src.y, src.w + 18 * src.lineHeight, src.h,
				src.conf, src.lineHeight);
		android.graphics.Bitmap bm = null;
		try {
			@SuppressWarnings("deprecation")
			android.graphics.BitmapRegionDecoder d = android.graphics.BitmapRegionDecoder.newInstance(jpg.getPath(), false);
			android.graphics.Rect r = new android.graphics.Rect(Math.max(0, src.x), Math.max(0, src.y - m),
					Math.min(d.getWidth(), src.x + src.w), Math.min(d.getHeight(), src.y + src.h + m));
			if (!r.isEmpty()) {
				bm = d.decodeRegion(r, null);
			}
			d.recycle();
		} catch (IOException e) {
			bm = null;
		}
		view.setImageBitmap(bm);
		view.setVisibility(bm == null ? View.GONE : View.VISIBLE);
		if (bm != null) {
			// The photo's text about as large as the field's own, whether one line or two; never wider than the screen.
			float scale = Math.min(dp(20) / (float) src.lineHeight, view.getResources().getDisplayMetrics().widthPixels
					/ (float) bm.getWidth());
			view.setLayoutParams(new LinearLayout.LayoutParams(Math.round(bm.getWidth() * scale),
					Math.round(bm.getHeight() * scale)));
		}
	}

	private TextView info(LinearLayout col) {
		TextView t = new TextView(this);
		t.setTextSize(13);
		col.addView(t);
		return t;
	}

	// --- Photos -------------------------------------------------------------------------------------------------

	private void takePhoto() {
		File f = PhotoProvider.file(this);
		if (f.exists() && !f.delete()) {
			toast("Altes Foto lässt sich nicht löschen");
			return;
		}
		Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
		i.putExtra(MediaStore.EXTRA_OUTPUT, PhotoProvider.URI);
		i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
		// Older camera apps take the grant from the clip data only.
		i.setClipData(ClipData.newRawUri("photo", PhotoProvider.URI));
		try {
			startActivityForResult(i, TAKE_PHOTO);
		} catch (ActivityNotFoundException e) {
			toast("Keine Kamera-App gefunden");
		}
	}

	@Override
	protected void onActivityResult(int request, int result, Intent data) {
		super.onActivityResult(request, result, data);
		if (request == TAKE_PHOTO && result == RESULT_OK && PhotoProvider.file(this).length() > 0) {
			process(java.util.Collections.singletonList(Uri.fromFile(PhotoProvider.file(this))));
		}
	}

	/**
	 * Photos or a PDF shared from another app (a mail app, the gallery): always a new invoice, never added to the
	 * one on the screen. Several photos shared at once are taken as photos of that one new invoice.
	 */
	private void handleShare(Intent i) {
		if (i == null) {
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
				// A few photos of one invoice; a whole album shared by mistake would take minutes.
				uris.addAll(l.subList(0, Math.min(8, l.size())));
			}
		} else if (Intent.ACTION_VIEW.equals(i.getAction()) && i.getData() != null) {
			uris.add(i.getData());
		}
		if (uris.isEmpty()) {
			return;
		}
		// Handled once: a later recreation of the activity must not take the same share again.
		setIntent(new Intent(this, MainActivity.class));
		startOver();
		process(uris);
	}

	/** Two recognition programs kept running: crops are read in parallel, and the model is loaded once. */
	private Ocr ocr1, ocr2;

	private List<Ocr> pool() throws IOException {
		if (ocr1 == null) {
			ocr1 = new Ocr(this);
			ocr2 = new Ocr(this);
		}
		return Arrays.asList(ocr1, ocr2);
	}

	/** A shared file whole; e-invoices are XML, alone or inside a PDF. */
	private byte[] bytes(Uri uri) throws IOException {
		try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
			if (in == null) {
				throw new IOException("cannot open " + uri);
			}
			java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
			byte[] buf = new byte[65536];
			int n;
			while ((n = in.read(buf)) > 0) {
				b.write(buf, 0, n);
				if (b.size() > 25 << 20) {
					throw new IOException("Datei zu groß");
				}
			}
			return b.toByteArray();
		}
	}

	/** An e-invoice's data, kept like a GiroCode: exact, it beats everything read. */
	private void saveEInvoice(EInvoice.Result r) throws IOException {
		saveSession("girocode-einvoice.txt", GiroCode.text(r.payment));
		if (!r.due.isEmpty()) {
			saveSession("due.txt", r.due);
		}
	}

	private void process(List<Uri> uris) {
		busy(true, "Wird gelesen…");
		worker.execute(() -> {
			try {
				List<Gray> pages = new ArrayList<>();
				// Photos (not PDF pages) keep where they came from, to cut small print from the full original.
				List<Images.Photo> originals = new ArrayList<>();
				for (Uri uri : uris) {
					String type = getContentResolver().getType(uri);
					String path = uri.getPath() == null ? "" : uri.getPath().toLowerCase(java.util.Locale.ROOT);
					if ("application/pdf".equals(type) || path.endsWith(".pdf")) {
						// An e-invoice (ZUGFeRD, Factur-X, XRechnung) inside the PDF has the exact data: no
						// recognition needed.
						EInvoice.Result ei = EInvoice.fromPdf(bytes(uri));
						if (ei != null) {
							saveEInvoice(ei);
						} else {
							pages.addAll(Images.pdf(getContentResolver(), uri));
						}
					} else if (type != null && type.endsWith("xml") || path.endsWith(".xml")) {
						EInvoice.Result ei = EInvoice.fromXml(bytes(uri));
						if (ei == null) {
							throw new IOException("keine E-Rechnung mit IBAN in Euro");
						}
						saveEInvoice(ei);
					} else {
						Images.Photo ph = Images.load(getContentResolver(), uri);
						pages.add(ph.gray);
						while (originals.size() < pages.size() - 1) {
							originals.add(null);
						}
						originals.add(ph);
					}
				}
				List<Ocr> pool = pages.isEmpty() ? null : pool();
				for (int n = 0; n < pages.size(); n++) {
					String step = pages.size() > 1 ? " (Seite " + (n + 1) + " von " + pages.size() + ")" : "";
					String base = System.currentTimeMillis() + "-" + n;
					String problem = Quality.problem(pages.get(n));
					if (problem != null) {
						saveSession(base + "-quality.txt", problem);
					}
					ui.post(() -> busy(true, "Prüfe die Lage…" + step));
					// Paper photographed sideways or upside down is turned upright first.
					int turn = Orientation.find(pages.get(n), x -> pool.get(0).read(x.pgm(), Ocr.PAGE));
					Gray g = pages.get(n).rotate(turn);
					pages.set(n, null);
					ui.post(() -> busy(true, "Suche GiroCode…" + step));
					// Every QR code as read (also those that are no GiroCode, to find out why one was not taken);
					// a GiroCode as printed, not rebuilt: our own stricter limits must not lose it.
					List<String> codes = QrCodes.texts(g);
					for (int q = 0; q < codes.size(); q++) {
						String name = (GiroCode.parse(codes.get(q)) != null ? "girocode-" : "qr-") + base + "-" + q + ".txt";
						saveSession(name, codes.get(q));
					}
					ui.post(() -> busy(true, "Erkenne Text…" + step));
					String tsv = pool.get(0).read(g.pgm(), Ocr.PAGE);
					saveSession(base + ".tsv", tsv);
					// For finding out why something was misread; only the relevant lines, until "Neue Rechnung".
					Images.saveJpeg(Redact.keepRelevant(Page.parse(tsv), g), new File(sessionDir(), base + ".jpg"));
					ui.post(() -> busy(true, "Lese wichtige Stellen vergrößert…" + step));
					Images.Photo original = n < originals.size() ? originals.get(n) : null;
					// PDF pages are rendered sharp already; photos are cut from their full original.
					Zoom.Cutter cutter = original == null ? g::crop
							: (x, y, w, h, sc) -> Images.original(getContentResolver(), original, turn, x, y, w, h, sc);
					readCrops(pool, base, Zoom.finePrint(Page.parse(tsv), g, cutter));
				}
				// The camera's photo has served; only the censored copy stays.
				File photo = PhotoProvider.file(this);
				if (photo.exists() && !photo.delete()) {
					throw new IOException("cannot delete " + photo);
				}
				Evidence e = loadSession();
				ui.post(() -> {
					evidence = e;
					busy(false, null);
					refresh();
					checkKnown();
				});
			} catch (IOException | RuntimeException ex) {
				ui.post(() -> {
					busy(false, null);
					refresh();
					toast("Fehler: " + ex.getMessage());
				});
			}
		});
	}

	/**
	 * Each crop read normally, and a second time differently: with only the field's characters allowed (IBAN,
	 * amount), or with the other binarization. Two different readings that agree confirm a value; a misread that
	 * one binarization makes is rarely made by the other. Two programs read in parallel.
	 */
	private void readCrops(List<Ocr> pool, String base, List<Zoom.Crop> crops) throws IOException {
		List<java.util.concurrent.Callable<Void>> jobs = new ArrayList<>();
		for (int k = 0; k < crops.size(); k++) {
			Zoom.Crop z = crops.get(k);
			int seg = z.gray.height > 8 * Zoom.TARGET_HEIGHT ? Ocr.PAGE : Ocr.BLOCK;
			byte[] pgm = z.gray.pgm();
			String name = base + "-zoom" + k;
			Ocr o = pool.get(k % pool.size()), other = pool.get((k + 1) % pool.size());
			jobs.add(() -> {
				saveSession(name + ".tsv", o.read(pgm, seg));
				return null;
			});
			jobs.add(() -> {
				saveSession(name + "b.tsv", z.allowed() != null ? other.read(pgm, seg, z.allowed())
						: other.read(pgm, seg, null, Ocr.OTSU));
				return null;
			});
		}
		java.util.concurrent.ExecutorService ex = Executors.newFixedThreadPool(pool.size());
		try {
			for (java.util.concurrent.Future<Void> f : ex.invokeAll(jobs)) {
				f.get();
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException("interrupted");
		} catch (java.util.concurrent.ExecutionException e) {
			throw e.getCause() instanceof IOException ? (IOException) e.getCause() : new IOException(e.getCause());
		} finally {
			ex.shutdown();
		}
	}

	private void busy(boolean on, String text) {
		busy.setVisibility(on ? View.VISIBLE : View.GONE);
		photo.setEnabled(!on);
		if (text != null) {
			status.setText(text);
		}
	}

	// --- Session: the recognized text of each photo, as files ----------------------------------------------------

	private File sessionDir() {
		return new File(getFilesDir(), "session");
	}

	private void saveSession(String file, String content) throws IOException {
		File d = sessionDir();
		if (!d.isDirectory() && !d.mkdirs()) {
			throw new IOException("cannot create " + d);
		}
		try (FileOutputStream o = new FileOutputStream(new File(d, file))) {
			o.write(content.getBytes(StandardCharsets.UTF_8));
		}
	}

	/**
	 * The invoice so far from the session files: GiroCodes and e-invoices first, then each photo with the second
	 * looks at it, in the order taken.
	 */
	private Evidence loadSession() {
		Evidence e = new Evidence();
		File[] files = sessionDir().listFiles();
		if (files == null) {
			return e;
		}
		Arrays.sort(files);
		List<String> bases = new ArrayList<>();
		for (File f : files) {
			String n = f.getName();
			try {
				if (n.startsWith("girocode")) {
					Payment p = GiroCode.parse(read(f));
					if (p != null) {
						e.addCode(p);
					}
				} else if (n.startsWith("qr-")) {
					e.otherCodes++;
				} else if (n.equals("due.txt")) {
					e.due = read(f).trim();
				} else if (n.endsWith(".tsv") && !n.contains("-zoom")) {
					bases.add(n.substring(0, n.length() - 4));
				}
			} catch (IOException ex) {
				toast("Fehler: " + n);
			}
		}
		for (String base : bases) {
			for (File f : files) {
				String n = f.getName();
				if (!n.startsWith(base)) {
					continue;
				}
				try {
					if (n.equals(base + ".tsv")) {
						e.add(InvoiceReader.read(Page.parse(read(f))), false, base);
					}
				} catch (IOException | RuntimeException ex) {
					toast("Fehler: " + n);
				}
			}
			for (File f : files) {
				String n = f.getName();
				try {
					if (n.startsWith(base + "-zoom") && n.endsWith(".tsv")) {
						e.add(InvoiceReader.read(Page.parse(read(f))), true, base);
					} else if (n.equals(base + "-quality.txt")) {
						e.notes.add("Foto " + e.photos + ": " + read(f).trim());
					}
				} catch (IOException | RuntimeException ex) {
					toast("Fehler: " + n);
				}
			}
		}
		return e;
	}

	/** Files.readAllBytes needs API 26. */
	private static String read(File f) throws IOException {
		byte[] b = new byte[(int) f.length()];
		try (FileInputStream in = new FileInputStream(f)) {
			int off = 0;
			while (off < b.length) {
				int n = in.read(b, off, b.length - off);
				if (n < 0) {
					throw new IOException("short read " + f);
				}
				off += n;
			}
		}
		return new String(b, StandardCharsets.UTF_8);
	}

	private void startOver() {
		File[] files = sessionDir().listFiles();
		if (files != null) {
			for (File f : files) {
				if (!f.delete()) {
					toast("Fehler: " + f.getName());
				}
			}
		}
		evidence = new Evidence();
		Arrays.fill(edited, false);
		filling = true;
		for (EditText e : new EditText[] { name, iban, bic, amount, reference }) {
			e.setText("");
		}
		filling = false;
		refresh();
	}

	// --- Showing what is known ----------------------------------------------------------------------------------

	/** Fills the fields the user has not typed into with the best values so far. */
	private void refresh() {
		Payment p = evidence.suggestion();
		filling = true;
		set(name, 0, p.name);
		set(iban, 1, p.iban.isEmpty() ? "" : Iban.format(p.iban));
		set(bic, 2, p.bic);
		set(amount, 3, p.cents > 0 ? Payment.germanAmount(p.cents) : "");
		set(reference, 4, p.reference);
		filling = false;

		if (evidence.photos == 0 && evidence.printed == null) {
			status.setText("Rechnung fotografieren: ganz, gerade und gut beleuchtet.");
		} else {
			status.setText(evidence.photos + (evidence.photos == 1 ? " Foto" : " Fotos") + " ausgewertet"
					+ (evidence.printed != null ? ", GiroCode auf der Rechnung gefunden" : "")
					+ (evidence.due != null ? "\nFällig: " + evidence.due : ""));
		}
		warnings.setText(android.text.TextUtils.join("\n", warnings()));
		check();
	}

	/** What the user must know before transferring: the invoice's own warnings, contradictions, the list. */
	private List<String> warnings() {
		List<String> w = new ArrayList<>();
		flag(w, InvoiceReader.Flag.CREDIT, "Gutschrift oder Erstattung: das Geld kommt zu Ihnen, nichts überweisen.");
		flag(w, InvoiceReader.Flag.DIRECT_DEBIT, "Der Betrag wird abgebucht (Lastschrift): dann nicht überweisen.");
		flag(w, InvoiceReader.Flag.PAID, "Die Rechnung klingt nach bereits bezahlt.");
		flag(w, InvoiceReader.Flag.FOREIGN_CURRENCY, "Beträge in fremder Währung: eine Überweisung in Euro wäre falsch.");
		flag(w, InvoiceReader.Flag.REMINDER, "Mahnung: der zu zahlende Betrag enthält oft Gebühren und Zinsen. Bitte prüfen.");
		flag(w, InvoiceReader.Flag.MANY_ITEMS, "Mehrere offene Posten: welcher Betrag gemeint ist, bitte selbst wählen.");
		w.addAll(evidence.conflicts());
		w.addAll(evidence.notes);
		// Changed bank details are how fake invoices and fake reminders take money.
		Payment p = current();
		try {
			InvoiceList list = new InvoiceList(ListActivity.file(this));
			// The invoice's own entry (saved when it was first read) is no earlier invoice.
			InvoiceList.Entry other = list.otherAccount(p, linked());
			if (other != null) {
				w.add("⚠ Andere IBAN als bei der letzten Rechnung von " + other.payment.name + " ("
						+ Iban.format(other.payment.iban) + "): bei der Firma nachfragen, bevor Sie zahlen.");
			}
			InvoiceList.Entry name = list.otherName(p, linked());
			if (name != null) {
				w.add("⚠ Diese IBAN gehörte bisher zu „" + name.payment.name + "“.");
			}
		} catch (IOException e) {
			w.add("Liste nicht lesbar: " + e.getMessage());
		}
		return w;
	}

	private void flag(List<String> w, InvoiceReader.Flag f, String text) {
		java.util.Set<Integer> on = evidence.flagPhotos.get(f);
		if (on != null) {
			w.add("⚠ " + (evidence.photos > 1 ? "Foto " + android.text.TextUtils.join(", ", on) + ": " : "") + text);
		}
	}

	/** The transfer as the fields say now. */
	private Payment current() {
		long cents = Payment.parseGerman(amount.getText().toString());
		return new Payment(name.getText().toString(), iban.getText().toString(), bic.getText().toString(),
				Math.max(0, cents), reference.getText().toString().replace('\n', ' '));
	}

	private void set(EditText e, int index, String value) {
		if (!edited[index] && !value.equals(e.getText().toString())) {
			e.setText(value);
		}
	}

	/** Field notes: whether the IBAN is right, how sure a value is, and what photo would help next. */
	private void check() {
		if (ibanInfo == null) {
			return;
		}
		String ib = Iban.compact(iban.getText().toString());
		List<Evidence.Value> ibans = evidence.values(Field.IBAN);
		Evidence.Value read = find(ibans, ib);
		if (ib.isEmpty()) {
			note(ibanInfo, evidence.photos > 0 ? "Nicht gefunden" : "");
		} else if (!Iban.valid(ib)) {
			note(ibanInfo, "✗ Ungültige IBAN (Prüfziffer oder Länge falsch)");
		} else if (ib.startsWith("DE") && Banks.of(ib) == null) {
			note(ibanInfo, "✗ Die Bankleitzahl " + ib.substring(4, 12) + " gibt es nicht: IBAN mit der Rechnung vergleichen");
		} else if (!Banks.plausible(ib)) {
			note(ibanInfo, "✗ Die Kontonummer " + ib.substring(12).replaceFirst("^0+", "")
					+ " passt nicht zur Prüfziffer-Regel der Bank: IBAN mit der Rechnung vergleichen");
		} else if (evidence.printed != null || read == null || read.verified) {
			Banks.Bank bank = Banks.of(ib);
			boolean checked = Banks.account(ib) == AccountCheck.Result.VALID;
			note(ibanInfo, "✓ Prüfziffer" + (checked ? "n von IBAN und Kontonummer stimmen" : " stimmt")
					+ (bank != null ? ", " + bank.name : "")
					+ (read != null && read.photos > 1 ? ", in " + read.photos + " Fotos gelesen" : ""));
		} else {
			note(ibanInfo, "⚠ Eine Ziffer war unleserlich und wurde ergänzt: bitte mit der Rechnung vergleichen");
		}

		String b = bic.getText().toString().trim();
		Banks.Bank bank = Iban.valid(ib) ? Banks.of(ib) : null;
		List<Evidence.Value> readBics = evidence.values(Field.BIC);
		String printedBic = readBics.isEmpty() ? "" : readBics.get(0).value;
		if (b.isEmpty()) {
			note(bicInfo, "Innerhalb des SEPA-Raums nicht nötig");
		} else if (!Bic.valid(b)) {
			note(bicInfo, "✗ Ungültige BIC");
		} else if (bank != null && !bank.bic.isEmpty() && !Banks.matches(ib, b)) {
			note(bicInfo, "✗ Passt nicht zur IBAN: deren Bank hat " + bank.bic);
		} else if (evidence.printed != null) {
			// The GiroCode's BIC settles it; the BIC that text recognition read beside it does not matter.
			note(bicInfo, bank != null ? "✓ Aus dem GiroCode, passt zur Bankleitzahl der IBAN" : "Aus dem GiroCode");
		} else if (bank != null && !printedBic.isEmpty() && Banks.matches(ib, printedBic)) {
			note(bicInfo, "✓ Gedruckte BIC passt zur Bankleitzahl der IBAN");
		} else if (bank != null && !printedBic.isEmpty()) {
			note(bicInfo, "⚠ Gedruckte BIC " + printedBic + " passt nicht zur IBAN: IBAN und BIC mit der Rechnung vergleichen");
		} else {
			note(bicInfo, "");
		}
		long cents = Payment.parseGerman(amount.getText().toString());
		note(amountInfo, amount.getText().length() == 0 ? (evidence.photos > 0 ? "Nicht gefunden" : "")
				: cents < 0 ? "✗ Kein Betrag (Beispiel: 1.234,56)" : confidence(Field.AMOUNT, amount.getText().toString()));
		note(nameInfo, name.getText().length() == 0 ? (evidence.photos > 0 ? "Nicht gefunden" : "")
				: confidence(Field.NAME, name.getText().toString())
						+ " Banken vergleichen den Namen mit dem Konto: genau wie auf der Rechnung schreiben.");
		referenceInfo.setText(reference.getText().length() + " von 140 Zeichen");

		tips.removeAllViews();
		if (evidence.photos > 0 && evidence.printed == null) {
			Evidence.Value av = evidence.find(Field.AMOUNT, amount.getText().toString());
			if (ib.isEmpty() || read != null && !read.verified) {
				tip("Nahaufnahme der IBAN aufnehmen (meist in der Fußzeile)");
			}
			if (amount.getText().length() == 0 || av != null && evidence.unsure(Field.AMOUNT, av)) {
				tip("Nahaufnahme des Gesamtbetrags aufnehmen");
			}
			if (name.getText().length() == 0) {
				tip("Nahaufnahme des Briefkopfs (Absender) aufnehmen");
			}
			if (evidence.mentionsCode || evidence.otherCodes > 0) {
				// A GiroCode settles everything; one too small or beside another code needs a photo of its own.
				tip("Nahaufnahme des QR-Codes (GiroCode) aufnehmen");
			}
		}
		showSource(nameSource, Field.NAME, name.getText().toString());
		showSource(ibanSource, Field.IBAN, ib);
		showSource(amountSource, Field.AMOUNT, amount.getText().toString());
		String inv = evidence.best(Field.PURPOSE).isEmpty() ? evidence.best(Field.INVOICE) : evidence.best(Field.PURPOSE);
		showSource(referenceSource, evidence.best(Field.PURPOSE).isEmpty() ? Field.INVOICE : Field.PURPOSE, inv);
	}

	/** A close-up that would help: one tap opens the camera. */
	private void tip(String text) {
		Button b = new Button(this, null, android.R.attr.borderlessButtonStyle);
		b.setText("📷 " + text);
		b.setAllCaps(false);
		b.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
		b.setTextColor(Color.rgb(0x1e, 0x5a, 0xa8));
		b.setOnClickListener(v -> takePhoto());
		tips.addView(b);
	}

	/**
	 * A field note, colored by its sign: ✓ green, ✗ and ⚠ red, anything else gray. A sign, not "!" or "?": in German
	 * these end a sentence and never start one.
	 */
	private static void note(TextView t, String s) {
		t.setText(s);
		t.setTextColor(s.startsWith("✓") ? Color.rgb(0x2e, 0x7d, 0x32)
				: s.startsWith("✗") || s.startsWith("⚠") ? Color.rgb(0xc6, 0x28, 0x28)
						: Color.GRAY);
	}

	private String confidence(Field f, String value) {
		if (evidence.printed != null) {
			return "Aus dem GiroCode.";
		}
		Evidence.Value v = evidence.find(f, value);
		if (v == null) {
			return "";
		}
		int others = evidence.values(f).size() - 1;
		String more = others > 0 ? " " + others + (others == 1 ? " anderer Wert" : " andere Werte") + " unter „Andere…“." : "";
		if (evidence.unsure(f, v)) {
			return "⚠ Unsicher gelesen: bitte mit der Rechnung vergleichen." + more;
		}
		if (f == Field.AMOUNT && v.verified) {
			return "✓ Ergibt sich aus den anderen Beträgen auf der Rechnung." + more;
		}
		return (v.readings > 1 ? "✓ " + v.readings + "-mal gleich gelesen." : "Einmal gelesen.") + more;
	}

	private static Evidence.Value find(List<Evidence.Value> values, String v) {
		String k = InvoiceReader.key(v);
		for (Evidence.Value x : values) {
			if (InvoiceReader.key(x.value).equals(k)) {
				return x;
			}
		}
		return null;
	}

	/** The other values the photos showed for a field, best first. */
	private void chooseOther(Field f, int index) {
		List<String> options = new ArrayList<>();
		if (f == Field.AMOUNT && evidence.skontoPercent > 0) {
			long full = Payment.parseGerman(amount.getText().toString());
			if (full > 0) {
				long less = Math.round(full * (100 - evidence.skontoPercent) / 100);
				options.add(Payment.germanAmount(less));
				toast("Mit " + Payment.germanAmount(Math.round(evidence.skontoPercent * 100)).replace(",00", "")
						+ " % Skonto: " + Payment.germanAmount(less) + " €"
						+ (evidence.skontoUntil != null ? ", bei Zahlung bis " + evidence.skontoUntil : ""));
			}
		}
		if (f == Field.PURPOSE) {
			String composed = evidence.reference();
			if (!composed.isEmpty()) {
				options.add(composed);
			}
			for (Field r : new Field[] { Field.RF, Field.PURPOSE, Field.INVOICE, Field.CUSTOMER }) {
				for (Evidence.Value v : evidence.values(r)) {
					String o = r == Field.INVOICE ? "Rechnung " + v.value : r == Field.CUSTOMER ? "Kd.-Nr. " + v.value : v.value;
					if (!options.contains(o)) {
						options.add(o);
					}
				}
			}
		} else {
			for (Evidence.Value v : evidence.values(f)) {
				options.add(f == Field.IBAN ? Iban.format(v.value) : v.value);
			}
		}
		if (options.isEmpty()) {
			toast("Die Fotos zeigen keine anderen Werte");
			return;
		}
		EditText target = new EditText[] { name, iban, bic, amount, reference }[index];
		new AlertDialog.Builder(this).setTitle("Gelesene Werte")
				.setItems(options.toArray(new String[0]), (d, which) -> target.setText(options.get(which)))
				.setNegativeButton("Abbrechen", null).show();
	}

	private void showTransfer() {
		long cents = amount.getText().length() == 0 ? 0 : Payment.parseGerman(amount.getText().toString());
		if (cents < 0) {
			toast("Betrag prüfen");
			return;
		}
		Payment p = new Payment(name.getText().toString(), iban.getText().toString(), bic.getText().toString(), cents,
				reference.getText().toString().replace('\n', ' '));
		try {
			GiroCode.build(p);
		} catch (IllegalArgumentException e) {
			switch (e.getMessage()) {
			case "name":
				toast("Empfänger fehlt");
				break;
			case "iban":
				toast("IBAN prüfen");
				break;
			case "bic":
				toast("BIC prüfen oder leer lassen");
				break;
			default:
				toast("Verwendungszweck zu lang");
				break;
			}
			return;
		}
		// Nothing doubtful goes into a transfer unnoticed: every open warning and unsure value must be confirmed.
		List<String> doubts = doubts(p);
		if (!doubts.isEmpty()) {
			TextView t = new TextView(this);
			t.setPadding(dp(20), dp(8), dp(20), 0);
			t.setTextSize(16);
			t.setText(android.text.TextUtils.join("\n\n", doubts) + "\n\n" + p.name + "\n" + Iban.format(p.iban)
					+ (p.cents > 0 ? "\n" + Payment.germanAmount(p.cents) + " €" : "\nohne Betrag") + "\n" + p.reference);
			ScrollView sv = new ScrollView(this);
			sv.addView(t);
			new AlertDialog.Builder(this).setTitle("Bitte prüfen").setView(sv)
					.setPositiveButton("Ich habe mit der Rechnung verglichen", (d, w) -> show(p))
					.setNegativeButton("Zurück", null).show();
			return;
		}
		show(p);
	}

	/** Everything that speaks against transferring this as it is. */
	private List<String> doubts(Payment p) {
		List<String> out = new ArrayList<>();
		for (String w : warnings()) {
			if (w.startsWith("⚠") || w.startsWith("✗")) {
				out.add(w);
			}
		}
		if (!evidence.conflicts().isEmpty()) {
			for (String c : evidence.conflicts()) {
				if (!out.contains(c)) {
					out.add(c);
				}
			}
		}
		for (TextView info : new TextView[] { nameInfo, ibanInfo, bicInfo, amountInfo }) {
			String t = info.getText().toString();
			if (t.startsWith("⚠") || t.startsWith("✗")) {
				out.add(t);
			}
		}
		if (p.cents == 0) {
			out.add("⚠ Ohne Betrag: den Betrag tippen Sie dann in der Banking-App selbst ein.");
		}
		return out;
	}

	private void show(Payment p) {
		store(p);
		startActivity(ShowActivity.intent(this, p));
	}

	/**
	 * The invoice into the list as soon as it is a usable transfer (valid IBAN, a recipient), or its entry
	 * updated: the list holds every invoice recognized, not only those whose GiroCode was shown.
	 */
	private void store() {
		store(current());
	}

	private void store(Payment p) {
		if (p.name.isEmpty() || !Iban.valid(p.iban)) {
			return;
		}
		try {
			InvoiceList list = new InvoiceList(ListActivity.file(this));
			InvoiceList.Entry entry = list.put(p, evidence.due, linked(), System.currentTimeMillis());
			list.save();
			saveSession(LINK, String.valueOf(entry.id));
		} catch (IOException e) {
			toast("Liste nicht gespeichert: " + e.getMessage());
		}
	}

	@Override
	protected void onPause() {
		super.onPause();
		// What the user typed reaches the list entry of these photos (also for an invoice read before the list
		// was kept this way); a matching entry is updated, not doubled.
		if (evidence.photos > 0 || evidence.printed != null) {
			store();
		}
	}

	// --- The list of invoices: a second scan of a listed invoice -----------------------------------------------

	/** Session file: the id of the list entry these photos belong to ("0": the user chose a new invoice). */
	private static final String LINK = "entry.txt";

	private long linked() {
		File f = new File(sessionDir(), LINK);
		try {
			return f.isFile() ? Long.parseLong(read(f).trim()) : 0;
		} catch (IOException | NumberFormatException e) {
			return 0;
		}
	}

	/**
	 * After the photos of a new session: when they show an invoice already in the list, say so, and offer to
	 * improve its recognition with these and further photos (the entry is then updated, not duplicated).
	 */
	private void checkKnown() {
		if (new File(sessionDir(), LINK).isFile()) {
			// These photos belong to a listed invoice already: its entry gets what they added.
			store();
			return;
		}
		InvoiceList.Entry known;
		try {
			known = new InvoiceList(ListActivity.file(this)).same(evidence.suggestion());
		} catch (IOException e) {
			return;
		}
		if (known == null) {
			store();
			return;
		}
		Payment k = known.payment;
		String when = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, java.util.Locale.GERMANY)
				.format(new java.util.Date(known.saved));
		new AlertDialog.Builder(this).setTitle("Schon in der Liste")
				.setMessage("Diese Rechnung ist schon gespeichert (" + when + ", " + (known.done ? "erledigt" : "noch offen")
						+ "):\n\n" + k.name + "\n" + (k.cents > 0 ? Payment.germanAmount(k.cents) + " €\n" : "") + k.reference
						+ "\n\nMit diesen und weiteren Fotos die Erkennung verbessern? Der Eintrag in der Liste wird dann "
						+ "aktualisiert.")
				.setPositiveButton("Verbessern", (d, w) -> {
					link(known.id);
					store();
				})
				.setNeutralButton("Liste zeigen", (d, w) -> startActivity(new Intent(this, ListActivity.class)))
				.setNegativeButton("Verwerfen", (d, w) -> startOver())
				.setCancelable(false).show();
	}

	private void link(long id) {
		try {
			saveSession(LINK, String.valueOf(id));
		} catch (IOException e) {
			toast("Fehler: " + e.getMessage());
		}
	}

	// --- Menu: the payer's own account for the paper form --------------------------------------------------------

	@Override
	public boolean onCreateOptionsMenu(Menu m) {
		m.add(0, 1, 0, "Eigene Kontodaten");
		m.add(0, 2, 0, "Gespeicherte Rechnungen");
		return true;
	}

	@Override
	public boolean onOptionsItemSelected(MenuItem item) {
		if (item.getItemId() == 2) {
			startActivity(new Intent(this, ListActivity.class));
			return true;
		}
		if (item.getItemId() != 1) {
			return super.onOptionsItemSelected(item);
		}
		LinearLayout l = new LinearLayout(this);
		l.setOrientation(LinearLayout.VERTICAL);
		l.setPadding(dp(20), dp(8), dp(20), 0);
		EditText n = new EditText(this);
		n.setHint("Name, Vorname, Ort");
		n.setText(Settings.payerName(this));
		EditText i = new EditText(this);
		i.setHint("Eigene IBAN");
		i.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
		i.setText(Iban.format(Settings.payerIban(this)));
		l.addView(n);
		l.addView(i);
		new AlertDialog.Builder(this).setTitle("Für den Überweisungsträger").setView(l)
				.setPositiveButton("Speichern", (d, w) -> {
					String ib = i.getText().toString();
					if (!ib.trim().isEmpty() && !Iban.valid(ib)) {
						toast("IBAN ungültig, nicht gespeichert");
						return;
					}
					Settings.setPayer(this, n.getText().toString(), ib);
				}).setNegativeButton("Abbrechen", null).show();
		return true;
	}

	private void toast(String s) {
		Toast.makeText(this, s, Toast.LENGTH_LONG).show();
	}
}
