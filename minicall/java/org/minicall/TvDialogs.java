/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicall;

import android.app.Activity;
import android.app.Dialog;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The dialogs for a TV: how it is and what became of the last message (live), and writing a message to it. For the
 * family, not for setting the TV up (that is minitv-config.html): big buttons, plain words, few choices.
 */
final class TvDialogs {
	private static final int RECENT_MAX = 30;
	private final Activity activity;
	private final SharedPreferences prefs;
	// The TV dialog that is open, to follow what the TV reports.
	private Dialog open;
	private Tv openTv;
	private TextView details, progress;
	private Button end;

	TvDialogs(Activity activity) {
		this.activity = activity;
		prefs = activity.getSharedPreferences("tv_messages", Activity.MODE_PRIVATE);
	}

	/** The TV's dialog: its state in words, the last message, and the buttons to send one or end it. */
	void show(Tv tv) {
		LinearLayout col = column();
		col.addView(title(tv.name));
		details = Ui.text(activity, "", 18, Ui.TEXT);
		details.setLineSpacing(0, 1.2f);
		col.addView(details, margins(0, 12));
		progress = Ui.text(activity, "", 20, 0xff81c784);
		progress.setTypeface(Typeface.DEFAULT_BOLD);
		col.addView(progress, margins(0, 12));
		Button send = Ui.button(activity, Tv.w("Nachricht senden", "Send a message"), Ui.GREEN, 24);
		send.setOnClickListener(v -> compose(tv));
		col.addView(send, bigButton());
		Button play = Ui.button(activity, Tv.w("Video abspielen", "Play a video"), Ui.GREEN, 24);
		play.setOnClickListener(v -> play(tv));
		col.addView(play, bigButton());
		Button back = Ui.button(activity, Tv.w("Zurück zum Fernsehen", "Back to TV"), Ui.BLUE, 22);
		back.setOnClickListener(v -> {
			if (sendCmd(tv, "cmd/home", "")) {
				Toast.makeText(activity, Tv.w("Zurück zum Fernsehen", "Back to TV"), Toast.LENGTH_SHORT).show();
			}
		});
		col.addView(back, bigButton());
		col.addView(label(Tv.w("Fernbedienung", "Remote control")));
		col.addView(remote(tv, "Radio", "cmd/radio", Ui.BLUE), bigButton());
		col.addView(pair(remote(tv, Tv.w("\u25C0 Sender", "\u25C0 Station"), "cmd/radio-prev", Ui.GRAY),
				remote(tv, Tv.w("Sender \u25B6", "Station \u25B6"), "cmd/radio-next", Ui.GRAY)));
		col.addView(pair(remote(tv, Tv.w("Leiser -", "Quieter -"), "cmd/volume-down", Ui.GRAY),
				remote(tv, Tv.w("Lauter +", "Louder +"), "cmd/volume-up", Ui.GRAY)));
		col.addView(pair(remote(tv, "Standby", "cmd/standby", Ui.GRAY),
				remote(tv, Tv.w("Aufwecken", "Wake"), "cmd/wake", Ui.GRAY)));
		Button powerMore = Ui.button(activity, Tv.w("Ausschalten ...", "Power ..."), Ui.RED, 22);
		powerMore.setOnClickListener(v -> powerMenu(tv));
		col.addView(powerMore, bigButton());
		end = Ui.button(activity, Tv.w("Nachricht löschen", "Clear message"), Ui.BLUE, 22);
		end.setOnClickListener(v -> {
			// An empty message clears the one on the TV: its text and its voice. Harmless when there is none.
			if (send(tv, "")) Toast.makeText(activity, Tv.w("Gelöscht", "Cleared"), Toast.LENGTH_SHORT).show();
		});
		col.addView(end, bigButton());
		Button close = Ui.button(activity, Tv.w("Schließen", "Close"), Ui.GRAY, 22);
		col.addView(close, bigButton());
		Dialog d = dialog(col);
		close.setOnClickListener(v -> d.dismiss());
		d.setOnDismissListener(x -> {
			if (open == d) open = null;
		});
		open = d;
		openTv = tv;
		refresh();
		d.show();
	}

	/** Something new from a TV: the open dialog follows it. */
	void refresh() {
		if (open == null) return;
		details.setText(android.text.TextUtils.join("\n", openTv.details()));
		String p = openTv.messageProgress();
		progress.setText(p == null ? "" : p);
		progress.setVisibility(p == null ? View.GONE : View.VISIBLE);
	}

	/** Writing a message: the text, how (shown, read out or both), how long it stays, how often it is read out. */
	private void compose(Tv tv) {
		LinearLayout col = column();
		col.addView(title(Tv.w("Nachricht an ", "Message to ") + tv.name));
		EditText text = new EditText(activity);
		text.setTextSize(22);
		text.setTextColor(Ui.TEXT);
		text.setHintTextColor(0xff78909c);
		text.setHint(Tv.w("Zum Schreiben hier tippen", "Tap here to type a message"));
		text.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
				| InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
		text.setMinLines(2);
		text.setBackground(Ui.rounded(activity, 0xff263238));
		int pad = Ui.dp(activity, 12);
		text.setPadding(pad, pad, pad, pad);
		col.addView(text, margins(0, 12));
		// The last texts, to send again without typing: a button opens the list to pick from, so the keyboard
		// stays closed unless the family taps the field above to write something new.
		List<String> recent = recent();
		if (!recent.isEmpty()) {
			Button pick = Ui.button(activity, Tv.w("Letzte Nachrichten \u25BE", "Recent messages \u25BE"), Ui.GRAY, 20);
			pick.setOnClickListener(v -> pickRecent(text, recent));
			col.addView(pick, bigButton());
		}
		col.addView(label(Tv.w("Wie?", "How?")));
		Choice mode = new Choice(new String[] { Tv.w("Zeigen", "Show"), Tv.w("Vorlesen", "Read out"), Tv.w("Beides", "Both") },
				new Object[] { "text", "speech", "both" }, prefs.getInt("mode", 2));
		col.addView(mode.row);
		TextView howLong = label(Tv.w("Wie lange zeigen?", "Shown for how long?"));
		col.addView(howLong);
		// 0: until someone at the TV presses a key or touches the screen.
		Choice seconds = new Choice(new String[] { "1 Min", "5 Min", "30 Min", Tv.w("Bis jemand drückt", "Until pressed") },
				new Object[] { 60, 300, 1800, 0 }, prefs.getInt("seconds", 3));
		col.addView(seconds.row);
		TextView howOften = label(Tv.w("Wie oft vorlesen?", "Read out how often?"));
		col.addView(howOften);
		Choice repeat = new Choice(new String[] { "1 ×", "2 ×", "3 ×" }, new Object[] { 1, 2, 3 }, prefs.getInt("repeat", 0));
		col.addView(repeat.row);
		// Only the questions that matter for the chosen way.
		mode.changed = () -> {
			boolean shown = !"speech".equals(mode.value()), spoken = !"text".equals(mode.value());
			howLong.setVisibility(shown ? View.VISIBLE : View.GONE);
			seconds.row.setVisibility(shown ? View.VISIBLE : View.GONE);
			howOften.setVisibility(spoken ? View.VISIBLE : View.GONE);
			repeat.row.setVisibility(spoken ? View.VISIBLE : View.GONE);
		};
		mode.changed.run();
		Button send = Ui.button(activity, Tv.w("Senden", "Send"), Ui.GREEN, 24);
		col.addView(send, bigButton());
		Button cancel = Ui.button(activity, Tv.w("Abbrechen", "Cancel"), Ui.GRAY, 22);
		col.addView(cancel, bigButton());
		Dialog d = dialog(col);
		cancel.setOnClickListener(v -> d.dismiss());
		send.setOnClickListener(v -> {
			String t = text.getText().toString().trim();
			if (t.isEmpty()) {
				text.setError(Tv.w("Bitte einen Text eingeben", "Please write a text"));
				return;
			}
			JSONObject m = new JSONObject();
			try {
				m.put("text", t).put("mode", mode.value()).put("show_seconds", seconds.value()).put("repeat", repeat.value());
			} catch (JSONException e) {
				// put only throws for numbers that are not finite.
				throw new IllegalStateException(e);
			}
			if (!send(tv, m.toString())) return;
			tv.sent();
			prefs.edit().putInt("mode", mode.selected).putInt("seconds", seconds.selected).putInt("repeat", repeat.selected)
					.apply();
			remember(t);
			d.dismiss();
			refresh();
		});
		// No keyboard on open: the family picks a recent message instead, and taps the field only to write a new one.
		d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
		d.show();
	}

	/** Something that cannot be done now, and why, in words a caller understands; one button to close it. */
	void notice(String title, String why) {
		LinearLayout col = column();
		col.addView(title(title));
		TextView text = Ui.text(activity, why, 20, Ui.TEXT);
		text.setLineSpacing(0, 1.2f);
		col.addView(text, margins(0, 12));
		Button ok = Ui.button(activity, "OK", Ui.GRAY, 22);
		col.addView(ok, bigButton());
		Dialog d = dialog(col);
		ok.setOnClickListener(v -> d.dismiss());
		d.show();
	}

	/**
	 * How to let this phone watch a device as a babyphone: the line for the watched device's minicall.conf, to copy.
	 * The name in it must be the watched device's contact name for this phone.
	 */
	void babyphoneKey(String name, String key) {
		String line = "babyphone-key=" + name + " " + key;
		LinearLayout col = column();
		col.addView(title(Tv.w("Babyphone einrichten", "Set up babyphone")));
		TextView how = Ui.text(activity, Tv.w(
				"Damit dieses Telefon ein Gerät als Babyphone sehen darf, gehört diese Zeile in die minicall.conf "
						+ "des beobachteten Geräts. Der Name muss so heißen wie dieses Telefon dort in seiner "
						+ "contact=-Zeile. Der Schlüssel ist nicht geheim; den passenden geheimen Teil hat nur dieses Telefon.",
				"So that this phone may watch a device as a babyphone, this line goes into the watched device's "
						+ "minicall.conf. The name must be this phone's name in that device's contact= line. The key is "
						+ "no secret; only this phone has its secret part."), 17, Ui.TEXT);
		how.setLineSpacing(0, 1.2f);
		col.addView(how, margins(0, 12));
		TextView code = Ui.text(activity, line, 15, Ui.TEXT);
		code.setTypeface(android.graphics.Typeface.MONOSPACE);
		code.setTextIsSelectable(true);
		code.setBackground(Ui.rounded(activity, 0xff263238));
		int pad = Ui.dp(activity, 12);
		code.setPadding(pad, pad, pad, pad);
		col.addView(code, margins(0, 16));
		Button copy = Ui.button(activity, Tv.w("Kopieren", "Copy"), Ui.BLUE, 22);
		copy.setOnClickListener(v -> {
			android.content.ClipboardManager cb = (android.content.ClipboardManager) activity.getSystemService(
					android.content.Context.CLIPBOARD_SERVICE);
			cb.setPrimaryClip(android.content.ClipData.newPlainText("babyphone-key", line));
			Toast.makeText(activity, Tv.w("Kopiert", "Copied"), Toast.LENGTH_SHORT).show();
		});
		col.addView(copy, bigButton());
		Button close = Ui.button(activity, Tv.w("Schließen", "Close"), Ui.GRAY, 22);
		col.addView(close, bigButton());
		Dialog d = dialog(col);
		close.setOnClickListener(v -> d.dismiss());
		d.show();
	}

	private boolean send(Tv tv, String payload) {
		CallService s = CallService.get();
		if (s == null || !s.sendToTv(tv, "cmd/message", payload)) {
			String why = s == null ? null : s.offline();
			notice(Tv.w("Nachricht nicht gesendet", "Message not sent"),
					why != null ? why : Tv.w("Keine Verbindung zum Server", "No connection to the server"));
			return false;
		}
		return true;
	}

	/** Any command to the TV (a video link, back to the TV); tells the family when the server is not reachable. */
	private boolean sendCmd(Tv tv, String command, String payload) {
		CallService s = CallService.get();
		if (s == null || !s.sendToTv(tv, command, payload)) {
			String why = s == null ? null : s.offline();
			notice(Tv.w("Nicht gesendet", "Not sent"),
					why != null ? why : Tv.w("Keine Verbindung zum Server", "No connection to the server"));
			return false;
		}
		return true;
	}

	/** Pasting a video link (a YouTube address) for the TV to play. */
	private void play(Tv tv) {
		LinearLayout col = column();
		col.addView(title(Tv.w("Video an ", "Video to ") + tv.name));
		EditText url = new EditText(activity);
		url.setTextSize(20);
		url.setTextColor(Ui.TEXT);
		url.setHintTextColor(0xff78909c);
		url.setHint(Tv.w("YouTube-Link einfügen", "Paste a YouTube link"));
		url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
		url.setBackground(Ui.rounded(activity, 0xff263238));
		int pad = Ui.dp(activity, 12);
		url.setPadding(pad, pad, pad, pad);
		col.addView(url, margins(0, 12));
		Button send = Ui.button(activity, Tv.w("Abspielen", "Play"), Ui.GREEN, 24);
		col.addView(send, bigButton());
		Button cancel = Ui.button(activity, Tv.w("Abbrechen", "Cancel"), Ui.GRAY, 22);
		col.addView(cancel, bigButton());
		Dialog d = dialog(col);
		cancel.setOnClickListener(v -> d.dismiss());
		send.setOnClickListener(v -> {
			String u = url.getText().toString().trim();
			if (u.isEmpty()) {
				url.setError(Tv.w("Bitte einen Link einfügen", "Please paste a link"));
				return;
			}
			if (sendCmd(tv, "cmd/play", u)) {
				Toast.makeText(activity, Tv.w("Wird abgespielt", "Playing"), Toast.LENGTH_SHORT).show();
				d.dismiss();
			}
		});
		d.show();
	}

	/** A link shared from another app (the YouTube app's "Share"): play it on the one TV, or ask which of several. */
	void playOn(List<Tv> tvs, String url) {
		if (tvs.isEmpty()) {
			notice(Tv.w("Kein Fernseher", "No TV"), Tv.w("Es ist kein Fernseher da.", "There is no TV to play on."));
			return;
		}
		if (tvs.size() == 1) {
			if (sendCmd(tvs.get(0), "cmd/play", url)) {
				Toast.makeText(activity, Tv.w("Wird abgespielt", "Playing"), Toast.LENGTH_SHORT).show();
			}
			return;
		}
		LinearLayout col = column();
		col.addView(title(Tv.w("Auf welchem Fernseher?", "On which TV?")));
		Dialog d = dialog(col);
		for (Tv tv : tvs) {
			Button b = Ui.button(activity, tv.name, Ui.GREEN, 22);
			b.setOnClickListener(v -> {
				if (sendCmd(tv, "cmd/play", url)) {
					Toast.makeText(activity, Tv.w("Wird abgespielt", "Playing"), Toast.LENGTH_SHORT).show();
					d.dismiss();
				}
			});
			col.addView(b, bigButton());
		}
		Button cancel = Ui.button(activity, Tv.w("Abbrechen", "Cancel"), Ui.GRAY, 22);
		cancel.setOnClickListener(v -> d.dismiss());
		col.addView(cancel, bigButton());
		d.show();
	}

	/** The last messages to pick from without the keyboard; picking one fills the field, ready to send. */
	private void pickRecent(EditText text, List<String> recent) {
		LinearLayout col = column();
		col.addView(title(Tv.w("Letzte Nachrichten", "Recent messages")));
		Dialog d = dialog(col);
		for (String r : recent) {
			Button b = Ui.button(activity, r, Ui.GRAY, 18);
			b.setOnClickListener(v -> {
				text.setText(r);
				text.setSelection(r.length());
				d.dismiss();
			});
			col.addView(b, margins(0, 6));
		}
		Button cancel = Ui.button(activity, Tv.w("Abbrechen", "Cancel"), Ui.GRAY, 20);
		cancel.setOnClickListener(v -> d.dismiss());
		col.addView(cancel, bigButton());
		d.show();
	}

	private List<String> recent() {
		List<String> list = new ArrayList<>();
		try {
			JSONArray a = new JSONArray(prefs.getString("recent", "[]"));
			for (int i = 0; i < a.length(); i++) list.add(a.getString(i));
		} catch (JSONException e) {
			// Written only here; unreadable means start over.
			prefs.edit().remove("recent").apply();
		}
		return list;
	}

	private void remember(String text) {
		List<String> list = recent();
		list.remove(text);
		list.add(0, text);
		JSONArray a = new JSONArray();
		for (int i = 0; i < Math.min(RECENT_MAX, list.size()); i++) a.put(list.get(i));
		prefs.edit().putString("recent", a.toString()).apply();
	}

	/** A row of buttons of which one is chosen (blue). */
	private final class Choice {
		final LinearLayout row = new LinearLayout(activity);
		final List<Button> buttons = new ArrayList<>();
		final Object[] values;
		int selected;
		Runnable changed;

		Choice(String[] labels, Object[] values, int selected) {
			this.values = values;
			this.selected = selected >= 0 && selected < values.length ? selected : 0;
			for (int i = 0; i < labels.length; i++) {
				Button b = Ui.button(activity, labels[i], Ui.GRAY, 17);
				int index = i;
				b.setOnClickListener(v -> {
					this.selected = index;
					paint();
					if (changed != null) changed.run();
				});
				// As high as the label needs ("Bis jemand drückt" takes two lines on a phone), at least a finger's width.
				b.setMinHeight(Ui.dp(activity, 60));
				LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
				lp.setMargins(Ui.dp(activity, 3), 0, Ui.dp(activity, 3), 0);
				row.addView(b, lp);
				buttons.add(b);
			}
			paint();
		}

		Object value() {
			return values[selected];
		}

		private void paint() {
			for (int i = 0; i < buttons.size(); i++) buttons.get(i).setBackground(Ui.rounded(activity, i == selected ? Ui.BLUE : Ui.GRAY));
		}
	}

	/** A remote-control button that sends one command to the TV and says so briefly. */
	private Button remote(Tv tv, String text, String command, int color) {
		Button b = Ui.button(activity, text, color, 20);
		b.setOnClickListener(v -> {
			if (sendCmd(tv, command, "")) {
				Toast.makeText(activity, text, Toast.LENGTH_SHORT).show();
			}
		});
		return b;
	}

	/** Two buttons side by side, each half the width, at the big-button height. */
	private LinearLayout pair(View left, View right) {
		LinearLayout row = new LinearLayout(activity);
		row.setOrientation(LinearLayout.HORIZONTAL);
		LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(activity, 72));
		rowParams.setMargins(0, Ui.dp(activity, 12), 0, 0);
		row.setLayoutParams(rowParams);
		LinearLayout.LayoutParams leftHalf = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
		left.setLayoutParams(leftHalf);
		LinearLayout.LayoutParams rightHalf = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
		rightHalf.setMargins(Ui.dp(activity, 12), 0, 0, 0);
		right.setLayoutParams(rightHalf);
		row.addView(left);
		row.addView(right);
		return row;
	}

	/** The drastic power actions, kept off the main screen so they are not hit by accident; each asks first. */
	private void powerMenu(Tv tv) {
		LinearLayout col = column();
		col.addView(title(Tv.w("Ausschalten", "Power")));
		Dialog d = dialog(col);
		col.addView(powerItem(tv, d, Tv.w("Tiefschlaf (Netz aus)", "Deep standby (no network)"),
				Tv.w("In den Tiefschlaf? Das Ger\u00e4t ist dann nicht mehr \u00fcber das Netz erreichbar.",
						"Deep standby? The TV can no longer be reached over the network."), "cmd/deep-standby"));
		col.addView(powerItem(tv, d, Tv.w("Ausschalten", "Power off"),
				Tv.w("Das Ger\u00e4t ausschalten?", "Switch the TV off?"), "cmd/power-off"));
		col.addView(powerItem(tv, d, Tv.w("Neu starten", "Restart"),
				Tv.w("Das Ger\u00e4t neu starten?", "Restart the TV?"), "cmd/reboot"));
		Button cancel = Ui.button(activity, Tv.w("Abbrechen", "Cancel"), Ui.GRAY, 22);
		cancel.setOnClickListener(v -> d.dismiss());
		col.addView(cancel, bigButton());
		d.show();
	}

	private Button powerItem(Tv tv, Dialog parent, String text, String question, String command) {
		Button b = Ui.button(activity, text, Ui.RED, 22);
		b.setOnClickListener(v -> confirm(question, () -> {
			if (sendCmd(tv, command, "")) {
				Toast.makeText(activity, text, Toast.LENGTH_SHORT).show();
				parent.dismiss();
			}
		}));
		return b;
	}

	/** A yes/no the family must answer before a drastic action. */
	private void confirm(String question, Runnable yes) {
		LinearLayout col = column();
		col.addView(title(question));
		Dialog d = dialog(col);
		Button ok = Ui.button(activity, Tv.w("Ja", "Yes"), Ui.RED, 22);
		ok.setOnClickListener(v -> {
			d.dismiss();
			yes.run();
		});
		col.addView(ok, bigButton());
		Button no = Ui.button(activity, Tv.w("Nein", "No"), Ui.GRAY, 22);
		no.setOnClickListener(v -> d.dismiss());
		col.addView(no, bigButton());
		d.show();
	}

	private LinearLayout column() {
		LinearLayout col = new LinearLayout(activity);
		col.setOrientation(LinearLayout.VERTICAL);
		int pad = Ui.dp(activity, 20);
		col.setPadding(pad, pad, pad, pad);
		return col;
	}

	private TextView title(String text) {
		TextView t = Ui.text(activity, text, 28, Ui.TEXT);
		t.setTypeface(Typeface.DEFAULT_BOLD);
		return t;
	}

	private TextView label(String text) {
		TextView t = Ui.text(activity, text, 18, Ui.DIM);
		t.setPadding(0, Ui.dp(activity, 16), 0, Ui.dp(activity, 6));
		return t;
	}

	private LinearLayout.LayoutParams margins(int left, int top) {
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.WRAP_CONTENT);
		lp.setMargins(Ui.dp(activity, left), Ui.dp(activity, top), 0, 0);
		return lp;
	}

	private LinearLayout.LayoutParams bigButton() {
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(activity, 72));
		lp.setMargins(0, Ui.dp(activity, 12), 0, 0);
		return lp;
	}

	/** A dialog nearly as wide as the screen, dark like the app, scrolling when the keyboard is up. */
	private Dialog dialog(View content) {
		ScrollView scroll = new ScrollView(activity);
		scroll.setBackground(Ui.rounded(activity, Ui.BACKGROUND));
		scroll.addView(content);
		Dialog d = new Dialog(activity, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
		d.setContentView(scroll);
		d.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
		d.getWindow().setLayout((int) (activity.getResources().getDisplayMetrics().widthPixels * 0.94),
				ViewGroup.LayoutParams.WRAP_CONTENT);
		return d;
	}
}
