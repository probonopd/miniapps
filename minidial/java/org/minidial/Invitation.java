/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minidial;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What an invitation to a phone conference says: the numbers to dial and the codes the conference asks for. */
final class Invitation {
	enum Vendor { ZOOM, TEAMS, WEBEX, MEET, OTHER }

	/** In the order a conference asks for them. */
	enum Kind { MEETING, PARTICIPANT, PASSCODE }

	static final class Phone {
		/** "+" and digits, or a national number ("0...") as the invitation wrote it. */
		final String number;
		/** What the invitation wrote after the number ("Germany Toll-free"). */
		final String label;
		final boolean tollFree;
		/** The pauses and codes of a "one tap" string (",,85123456789#,,,,*482913#"), or null. */
		final String oneTap;

		Phone(String number, String label, boolean tollFree, String oneTap) {
			this.number = number;
			this.label = label;
			this.tollFree = tollFree;
			this.oneTap = oneTap;
		}
	}

	static final class Code {
		final Kind kind;
		final String digits;
		/** How sure the label makes it that this is what a phone is asked for (see {@link #LABELS}). */
		final int rank;

		Code(Kind kind, String digits, int rank) {
			this.kind = kind;
			this.digits = digits;
			this.rank = rank;
		}
	}

	final Vendor vendor;
	final List<Phone> phones;
	final List<Code> codes;

	private Invitation(Vendor vendor, List<Phone> phones, List<Code> codes) {
		this.vendor = vendor;
		this.phones = Collections.unmodifiableList(phones);
		this.codes = Collections.unmodifiableList(codes);
	}

	/** An invitation as corrected by hand. */
	static Invitation of(Vendor vendor, List<Phone> phones, List<Code> codes) {
		return new Invitation(vendor, new ArrayList<>(phones), new ArrayList<>(codes));
	}

	/** The code of that kind, or null. */
	Code code(Kind kind) {
		for (Code c : codes) {
			if (c.kind == kind) {
				return c;
			}
		}
		return null;
	}

	/**
	 * The number to call from a phone in the country with that calling code (null: unknown): one of that country,
	 * a free one before one that costs; otherwise the first, as the invitation lists the most common first. Null
	 * without numbers.
	 */
	Phone best(String callingCode) {
		if (phones.isEmpty()) {
			return null;
		}
		if (callingCode != null) {
			Phone home = null;
			for (Phone p : phones) {
				boolean ours = p.number.startsWith("+" + callingCode) || !p.number.startsWith("+");
				if (ours && (home == null || p.tollFree && !home.tollFree)) {
					home = p;
				}
			}
			if (home != null) {
				return home;
			}
		}
		return phones.get(0);
	}

	private static final class Label {
		final String word;
		/** null: a label of something never to be dialed (the moderator's PIN). */
		final Kind kind;
		final int rank;
		final Pattern pattern;

		Label(String word, Kind kind, int rank) {
			this.word = word;
			this.kind = kind;
			this.rank = rank;
			pattern = Pattern.compile("(?<![\\p{L}\\d])" + Pattern.quote(word) + "(?![\\p{L}])");
		}
	}

	/**
	 * The labels, the first that a line contains counts. Rank 2: what phones are asked for; rank 1: an ID that
	 * may be for the app only (Teams' meeting ID; Zoom's is also the phone one); rank 0 comes from a one tap
	 * string.
	 */
	private static final Label[] LABELS = {
		new Label("moderator", null, 0),
		new Label("host key", null, 0),
		new Label("host pin", null, 0),
		new Label("leader", null, 0),
		new Label("chairperson", null, 0),
		new Label("organizer", null, 0),
		new Label("veranstalter", null, 0),
		new Label("gastgeber", null, 0),
		new Label("pin zurücksetzen", null, 0),
		new Label("reset pin", null, 0),
		new Label("participant id", Kind.PARTICIPANT, 2),
		new Label("attendee id", Kind.PARTICIPANT, 2),
		new Label("teilnehmer-id", Kind.PARTICIPANT, 2),
		new Label("teilnehmer id", Kind.PARTICIPANT, 2),
		new Label("teilnehmerkennung", Kind.PARTICIPANT, 2),
		new Label("teilnehmer-pin", Kind.PASSCODE, 2),
		new Label("teilnehmer pin", Kind.PASSCODE, 2),
		new Label("participant pin", Kind.PASSCODE, 2),
		new Label("guest pin", Kind.PASSCODE, 2),
		new Label("gast-pin", Kind.PASSCODE, 2),
		new Label("passcode", Kind.PASSCODE, 2),
		new Label("password", Kind.PASSCODE, 2),
		new Label("passwort", Kind.PASSCODE, 2),
		new Label("kennwort", Kind.PASSCODE, 2),
		new Label("kenncode", Kind.PASSCODE, 2),
		new Label("conference id", Kind.MEETING, 2),
		new Label("telefonkonferenz-id", Kind.MEETING, 2),
		new Label("konferenz-id", Kind.MEETING, 2),
		new Label("konferenzkennung", Kind.MEETING, 2),
		new Label("access code", Kind.MEETING, 2),
		new Label("zugangscode", Kind.MEETING, 2),
		new Label("zugangsnummer", Kind.MEETING, 2),
		new Label("konferenzraum", Kind.MEETING, 2),
		new Label("raumnummer", Kind.MEETING, 2),
		new Label("room number", Kind.MEETING, 2),
		new Label("pin", Kind.MEETING, 2),
		new Label("meeting id", Kind.MEETING, 1),
		new Label("meeting-id", Kind.MEETING, 1),
		new Label("meeting number", Kind.MEETING, 1),
		new Label("besprechungs-id", Kind.MEETING, 1),
	};

	/** Links: a "?pin=" in one would read as a label. */
	private static final Pattern URL = Pattern.compile("\\S*(://|www\\.)\\S*");

	/**
	 * A number begins with "+" or "0"; Tesseract's misreadings of digits (O, o, l, I) are allowed inside. No "."
	 * and no ":", so that dates and times are not numbers.
	 */
	private static final Pattern NUMBER = Pattern.compile("(?<![\\w#*,;])(\\+\\s?[\\dOo]|0)[\\dOolI \\-/()]*");
	/** The pauses and codes that follow a number in a one tap string; OCR puts spaces in. */
	private static final Pattern ONE_TAP = Pattern.compile("\\s*[,;][\\d#*,; ]*[\\d#]");
	/** One code of a one tap string: pauses, the code, "#" ("*" before Zoom's passcode). */
	private static final Pattern ONE_TAP_CODE = Pattern.compile("[,;]+(\\*?)(\\d+)#");

	private static final String[] FREE_WORDS = { "toll-free", "toll free", "tollfree", "gebührenfrei", "kostenlos",
			"kostenfrei", "freecall" };
	private static final Pattern FREE_NUMBER = Pattern.compile("\\+(49|43|41|44)800\\d*|0800\\d*|\\+18(00|33|44|55|66|77|88)\\d*");

	static Invitation parse(String text) {
		String lower = text.toLowerCase(Locale.ROOT);
		Vendor vendor = lower.contains("zoom") ? Vendor.ZOOM
				: lower.contains("teams") ? Vendor.TEAMS
				: lower.contains("webex") ? Vendor.WEBEX
				: lower.contains("meet.google") || lower.contains("google meet") ? Vendor.MEET
				: Vendor.OTHER;
		List<Phone> phones = new ArrayList<>();
		List<Code> codes = new ArrayList<>();
		String[] lines = text.split("\n");
		for (int i = 0; i < lines.length; i++) {
			String line = URL.matcher(lines[i]).replaceAll(" ");
			String lowerLine = line.toLowerCase(Locale.ROOT);
			Label label = null;
			int at = -1, end = -1;
			for (Label l : LABELS) {
				Matcher m = l.pattern.matcher(lowerLine);
				if (m.find()) {
					label = l;
					at = m.start();
					end = m.end();
					break;
				}
			}
			if (label == null) {
				numbers(line, phones, codes);
				continue;
			}
			numbers(line.substring(0, at), phones, codes);
			// Teams' meeting ID is for the app; phones are asked for the conference ID.
			if (label.kind == null || vendor == Vendor.TEAMS && label.rank == 1) {
				continue;
			}
			String digits = digits(line.substring(end));
			// "Konferenzraum:" with the number on the next line.
			if (digits == null && line.substring(end).replaceAll("[\\s:]", "").isEmpty() && i + 1 < lines.length) {
				digits = digits(lines[i + 1]);
				if (digits != null) {
					i++;
				}
			}
			if (digits != null) {
				add(codes, new Code(label.kind, digits, label.rank));
			}
		}
		return new Invitation(vendor, phones, codes);
	}

	/** Adds the code unless one of its kind is already there with at least its rank. */
	private static void add(List<Code> codes, Code c) {
		for (int i = 0; i < codes.size(); i++) {
			Code old = codes.get(i);
			if (old.kind == c.kind) {
				if (c.rank > old.rank) {
					codes.set(i, c);
				}
				return;
			}
		}
		codes.add(c);
	}

	/** The numbers in a piece of a line, with their one tap strings and what follows them. */
	private static void numbers(String s, List<Phone> phones, List<Code> codes) {
		Matcher m = NUMBER.matcher(s);
		int from = 0;
		while (from < s.length() && m.find(from)) {
			int end = m.end();
			// Up to the last digit: "0800 330 1234 (gebührenfrei)" leaves the parenthesis to the label.
			while (end > m.start() && ocrDigit(s.charAt(end - 1)) == 0) {
				end--;
			}
			String raw = s.substring(m.start(), end);
			String number = (raw.startsWith("+") ? "+" : "") + digitsOf(raw);
			from = end;
			if (number.replace("+", "").length() < 7 || number.replace("+", "").length() > 15) {
				continue;
			}
			if (number.startsWith("00")) {
				number = "+" + number.substring(2);
			}
			String oneTap = null;
			Matcher t = ONE_TAP.matcher(s);
			if (t.find(end) && t.start() == end) {
				from = t.end();
				String tap = t.group().replace(" ", "");
				List<Code> tapCodes = oneTapCodes(tap);
				// Taken only if it reads as codes throughout: a "#" misread as "4" would send a wrong code.
				if (tapCodes != null) {
					oneTap = tap;
					for (Code c : tapCodes) {
						add(codes, c);
					}
				}
			}
			String label = s.substring(from).trim();
			String lowerLabel = label.toLowerCase(Locale.ROOT);
			boolean free = FREE_NUMBER.matcher(number).matches();
			for (String w : FREE_WORDS) {
				free |= lowerLabel.contains(w);
			}
			merge(phones, new Phone(number, label, free, oneTap));
		}
	}

	/**
	 * The codes of a one tap string (",,85123456789#,,,,*482913#"): the meeting ID first, then Zoom's "*" and
	 * the passcode, other codes are participant IDs. Null unless the string is nothing but pauses and codes.
	 */
	static List<Code> oneTapCodes(String tap) {
		List<Code> codes = new ArrayList<>();
		Matcher c = ONE_TAP_CODE.matcher(tap);
		int at = 0;
		while (c.find() && c.start() == at) {
			Kind kind = codes.isEmpty() ? Kind.MEETING : c.group(1).isEmpty() ? Kind.PARTICIPANT : Kind.PASSCODE;
			codes.add(new Code(kind, c.group(2), 0));
			at = c.end();
		}
		return at == tap.length() && !codes.isEmpty() ? codes : null;
	}

	/** One tap lines and the list of numbers name the same number twice: one entry with all that is known. */
	private static void merge(List<Phone> phones, Phone p) {
		for (int i = 0; i < phones.size(); i++) {
			Phone old = phones.get(i);
			if (old.number.equals(p.number)) {
				phones.set(i, new Phone(old.number, old.label.length() >= p.label.length() ? old.label : p.label,
						old.tollFree || p.tollFree, old.oneTap != null ? old.oneTap : p.oneTap));
				return;
			}
		}
		phones.add(p);
	}

	/**
	 * The first run of number words in the text ("851 2345 6789", "538 271 694#"), without spaces; words in
	 * between that are no numbers are skipped ("Qx7Lm (79756 from phones)"). Null if there is none.
	 */
	static String digits(String s) {
		StringBuilder out = new StringBuilder();
		for (String word : s.trim().split("\\s+")) {
			String w = word.replaceAll("^[\\p{Punct}&&[^#]]+|[\\p{Punct}]+$", "");
			String d = w.isEmpty() ? null : digitWord(w);
			if (d != null) {
				out.append(d);
				if (word.endsWith("#")) {
					break;
				}
			} else if (out.length() > 0) {
				break;
			}
		}
		return out.length() >= 3 ? out.toString() : null;
	}

	/**
	 * The word as digits if it is one: digits and the letters Tesseract reads digits as, with more real digits
	 * than such letters ("2O45", "48Z9I3"); null for a word ("Ab3dEf").
	 */
	private static String digitWord(String w) {
		StringBuilder d = new StringBuilder();
		int real = 0, read = 0;
		for (int i = 0; i < w.length(); i++) {
			char c = w.charAt(i);
			char digit = ocrDigit(c);
			if (digit == 0) {
				return null;
			}
			if (c == digit) {
				real++;
			} else {
				read++;
			}
			d.append(digit);
		}
		return real > read ? d.toString() : null;
	}

	/** The digits of a number as written ("+49 69 71O4 9922"), with misread digits mapped. */
	private static String digitsOf(String s) {
		StringBuilder d = new StringBuilder();
		for (int i = 0; i < s.length(); i++) {
			char digit = ocrDigit(s.charAt(i));
			if (digit != 0) {
				d.append(digit);
			}
		}
		return d.toString();
	}

	/** The digit c is or is misread for, or 0. */
	private static char ocrDigit(char c) {
		if (c >= '0' && c <= '9') {
			return c;
		}
		switch (c) {
		case 'O':
		case 'o':
			return '0';
		case 'l':
		case 'I':
		case '|':
			return '1';
		case 'Z':
		case 'z':
			return '2';
		case 'S':
			return '5';
		case 'B':
			return '8';
		default:
			return 0;
		}
	}
}
