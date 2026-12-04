/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minidial;

import java.util.List;

/** Host tests of everything that needs no device: reading invitations, choosing a number, dial strings. */
public final class MinidialTest {
	private static int failed, passed;

	private static void check(String what, boolean ok) {
		if (ok) {
			passed++;
		} else {
			failed++;
			System.out.println("FAIL " + what);
		}
	}

	private static void equal(String what, Object want, Object got) {
		check(what + ": want <" + want + "> got <" + got + ">", want == null ? got == null : want.equals(got));
	}

	private static String code(Invitation inv, Invitation.Kind kind) {
		Invitation.Code c = inv.code(kind);
		return c == null ? null : c.digits;
	}

	public static void main(String[] args) {
		zoom();
		teams();
		webex();
		meet();
		germanBridge();
		ocrDigits();
		choosing();
		dialStrings();
		tones();
		formatting(args[0]);
		saving();
		System.out.println(passed + " passed, " + failed + " failed");
		if (failed > 0) {
			System.exit(1);
		}
	}

	private static void zoom() {
		Invitation inv = Invitation.parse(String.join("\n",
				"Join Zoom Meeting",
				"https://us02web.zoom.us/j/85123456789?pwd=abcdef",
				"",
				"Meeting ID: 851 2345 6789",
				"Passcode: xY7kq2",
				"",
				"One tap mobile",
				"+496971049922,,85123456789#,,,,*482913# Germany",
				"+493056795800,,85123456789#,,,,*482913# Germany",
				"",
				"Dial by your location",
				"\t+49 69 7104 9922 Germany",
				"\t+49 30 5679 5800 Germany",
				"\t+1 646 558 8656 US (New York)",
				"\t+49 800 724 3138 Germany Toll-free",
				"Meeting ID: 851 2345 6789",
				"Passcode: 482913"));
		equal("zoom vendor", Invitation.Vendor.ZOOM, inv.vendor);
		equal("zoom meeting", "85123456789", code(inv, Invitation.Kind.MEETING));
		// The alphanumeric passcode is for the app; the numeric one for phones.
		equal("zoom passcode", "482913", code(inv, Invitation.Kind.PASSCODE));
		// The one tap lines and the list name the same numbers twice.
		equal("zoom phones", 4, inv.phones.size());
		equal("zoom first number", "+496971049922", inv.phones.get(0).number);
		equal("zoom one tap", ",,85123456789#,,,,*482913#", inv.phones.get(0).oneTap);
		equal("zoom us number", "+16465588656", inv.phones.get(2).number);
		check("zoom toll free", inv.phones.get(3).tollFree);
		check("zoom toll", !inv.phones.get(1).tollFree);
	}

	private static void teams() {
		Invitation inv = Invitation.parse(String.join("\n",
				"Microsoft Teams Hilfe?",
				"Jetzt an der Besprechung teilnehmen",
				"Besprechungs-ID: 312 456 789 012",
				"Kenncode: Ab3dEf",
				"Einwahl per Telefon",
				"+49 69 365052080,,624317958#   Deutschland, Frankfurt",
				"(866) 555-0198,,624317958#   United States (Toll-free)",
				"Telefonkonferenz-ID: 624 317 958#",
				"Lokale Nummer finden | PIN zurücksetzen"));
		equal("teams vendor", Invitation.Vendor.TEAMS, inv.vendor);
		// The meeting ID is for the app; on the phone the conference ID counts.
		equal("teams conference id", "624317958", code(inv, Invitation.Kind.MEETING));
		equal("teams no passcode", null, code(inv, Invitation.Kind.PASSCODE));
		equal("teams phones", 1, inv.phones.size());
		equal("teams number", "+4969365052080", inv.phones.get(0).number);
		equal("teams one tap", ",,624317958#", inv.phones.get(0).oneTap);
		// Without the conference ID line: Teams' meeting ID is for the app only, never dialed.
		Invitation cut = Invitation.parse(String.join("\n", "Microsoft Teams", "Besprechungs-ID: 312 456 789 012",
				"+49 69 365052080,,624317958#   Deutschland, Frankfurt"));
		equal("teams without conference id line", "624317958", code(cut, Invitation.Kind.MEETING));
		equal("teams without conference id line dial", "+4969365052080,,624317958#", Dial.string(cut, cut.phones.get(0)));
	}

	private static void webex() {
		Invitation inv = Invitation.parse(String.join("\n",
				"https://example.webex.com/meet/jdoe",
				"Join by phone",
				"+49-619-6781-9736 Germany Toll",
				"+49-89-95467578 Germany Toll 2",
				"Access code: 2734 561 9908",
				"Attendee ID: 41 52",
				"Meeting password: Qx7Lm (79756 from phones)"));
		equal("webex vendor", Invitation.Vendor.WEBEX, inv.vendor);
		equal("webex access code", "27345619908", code(inv, Invitation.Kind.MEETING));
		equal("webex attendee", "4152", code(inv, Invitation.Kind.PARTICIPANT));
		equal("webex passcode", "79756", code(inv, Invitation.Kind.PASSCODE));
		equal("webex phones", 2, inv.phones.size());
		equal("webex number", "+4961967819736", inv.phones.get(0).number);
		equal("webex no one tap", null, inv.phones.get(0).oneTap);
	}

	private static void meet() {
		Invitation inv = Invitation.parse(String.join("\n",
				"Google Meet joining info",
				"Video call link: https://meet.google.com/abc-defg-hij",
				"Or dial: (DE) +49 30 300195412 PIN: 538 271 694#",
				"More phone numbers: https://tel.meet/abc-defg-hij?pin=538271694"));
		equal("meet vendor", Invitation.Vendor.MEET, inv.vendor);
		equal("meet pin", "538271694", code(inv, Invitation.Kind.MEETING));
		equal("meet phones", 1, inv.phones.size());
		equal("meet number", "+4930300195412", inv.phones.get(0).number);
	}

	private static void germanBridge() {
		Invitation inv = Invitation.parse(String.join("\n",
				"Telefonkonferenz am Montag",
				"Einwahlnummer: 0800 330 1234 (gebührenfrei)",
				"Aus dem Ausland: +49 30 2555 7788",
				"Konferenzraum:",
				"7712 4490",
				"Teilnehmer-PIN: 3318",
				"Moderator-PIN: 9901"));
		equal("bridge vendor", Invitation.Vendor.OTHER, inv.vendor);
		equal("bridge room on next line", "77124490", code(inv, Invitation.Kind.MEETING));
		// Never the moderator PIN.
		equal("bridge participant pin", "3318", code(inv, Invitation.Kind.PASSCODE));
		equal("bridge phones", 2, inv.phones.size());
		equal("bridge local number", "08003301234", inv.phones.get(0).number);
		check("bridge toll free", inv.phones.get(0).tollFree);
	}

	private static void ocrDigits() {
		// Tesseract reads 0 as O and 1 as l now and then; in a field of digits that is never meant.
		Invitation inv = Invitation.parse(String.join("\n",
				"Meeting ID: 851 2O45 67l9",
				"Passcode: 48Z9I3",
				"+49 69 71O4 9922 Germany"));
		equal("ocr meeting", "85120456719", code(inv, Invitation.Kind.MEETING));
		equal("ocr passcode", "482913", code(inv, Invitation.Kind.PASSCODE));
		equal("ocr number", "+496971049922", inv.phones.get(0).number);
		// A word is not a number just because some of its letters look like digits.
		Invitation words = Invitation.parse("Passcode: Ab3dEf");
		equal("letters stay letters", null, code(words, Invitation.Kind.PASSCODE));
	}

	private static void choosing() {
		Invitation inv = Invitation.parse(String.join("\n",
				"+1 646 558 8656 US (New York)",
				"+49 69 7104 9922 Germany",
				"+49 800 724 3138 Germany Toll-free",
				"Meeting ID: 851 2345 6789"));
		// The phone's own country first, a free number before one that costs.
		equal("best in germany", "+498007243138", inv.best("49").number);
		equal("best in the us", "+16465588656", inv.best("1").number);
		// No number of the phone's country: the first one, as the invitation lists it.
		equal("best elsewhere", "+16465588656", inv.best("43").number);
		equal("best without country", "+16465588656", inv.best(null).number);
		// A national number (0...) is one of the phone's own country.
		Invitation local = Invitation.parse(String.join("\n", "+1 646 558 8656 US", "Einwahl: 030 2555 7788"));
		equal("national number", "03025557788", local.best("49").number);
		equal("calling code de", "49", Countries.callingCode("de"));
		equal("calling code us", "1", Countries.callingCode("US"));
		equal("calling code unknown", null, Countries.callingCode("zz"));
		equal("no numbers", null, Invitation.parse("Meeting ID: 123 456 789").best("49"));
	}

	private static void dialStrings() {
		Invitation zoom = Invitation.parse(String.join("\n",
				"zoom.us",
				"+49 69 7104 9922 Germany",
				"Meeting ID: 851 2345 6789",
				"Passcode: 482913"));
		Invitation.Phone p = zoom.phones.get(0);
		// Without a one tap string: wait (;) before every code, so the phone asks before it sends it. Zoom asks for
		// a participant ID after the meeting ID; # skips it.
		equal("zoom built", "+496971049922;85123456789#;#;482913#", Dial.string(zoom, p));
		Invitation tap = Invitation.parse("+496971049922,,85123456789#,,,,*482913# Germany\nzoom.us");
		equal("one tap as given", "+496971049922,,85123456789#,,,,*482913#", Dial.string(tap, tap.phones.get(0)));
		Invitation bridge = Invitation.parse("Einwahl: 0800 330 1234\nKonferenzraum: 7712 4490\nTeilnehmer-PIN: 3318");
		equal("bridge built", "08003301234;77124490#;3318#", Dial.string(bridge, bridge.phones.get(0)));
		Invitation webex = Invitation.parse(String.join("\n", "webex", "+49-619-6781-9736",
				"Access code: 2734 561 9908", "Attendee ID: 4152", "Meeting password: Qx7Lm (79756 from phones)"));
		equal("webex built", "+4961967819736;27345619908#;4152#;79756#", Dial.string(webex, webex.phones.get(0)));
		// Tesseract puts a space before the comma now and then.
		Invitation spaced = Invitation.parse("zoom.us\n+496971049922 , ,85123456789#,,,,*482913# Germany");
		equal("one tap with spaces", ",,85123456789#,,,,*482913#", spaced.phones.get(0).oneTap);
		equal("one tap with spaces label", "Germany", spaced.phones.get(0).label);
		// "#" read as "4": the one tap string would send a wrong code, so it is not one.
		Invitation misread = Invitation.parse(String.join("\n", "zoom.us",
				"+496971049922,,851234567894,,,*482913# Germany", "Meeting ID: 851 2345 6789", "Passcode: 482913"));
		equal("misread one tap", null, misread.phones.get(0).oneTap);
		equal("misread one tap meeting", "85123456789", code(misread, Invitation.Kind.MEETING));
		equal("misread one tap dial", "+496971049922;85123456789#;#;482913#", Dial.string(misread, misread.phones.get(0)));
		// A one tap string that disagrees with the labeled codes: one of them is misread, the labels are larger.
		Invitation disagree = Invitation.parse(String.join("\n", "zoom.us",
				"+496971049922,,85123456789#,,,,*482918# Germany", "Meeting ID: 851 2345 6789", "Passcode: 482913"));
		equal("disagreeing one tap", "+496971049922;85123456789#;#;482913#",
				Dial.string(disagree, disagree.phones.get(0)));
		Invitation none = Invitation.parse("+49 30 2555 7788");
		equal("number only", "+493025557788", Dial.string(none, none.phones.get(0)));
	}

	private static void formatting(String areaCodes) {
		Format f;
		try {
			f = Format.load(new java.io.FileInputStream(areaCodes));
		} catch (java.io.IOException e) {
			throw new RuntimeException(e);
		}
		// The old DIN 5008: country code, area code and subscriber number apart, and the digits of each in pairs
		// from the right, so that no group is longer than two or three digits and a number is easy to dial.
		equal("stuttgart", "07 11 6 11 11", f.number("071161111"));
		equal("stuttgart international", "+49 7 11 6 11 11", f.number("+4971161111"));
		equal("berlin international", "+49 30 25 55 77 88", f.number("+493025557788"));
		equal("berlin national", "0 30 25 55 77 88", f.number("03025557788"));
		equal("frankfurt", "+49 69 71 04 99 22", f.number("+496971049922"));
		// Area codes have 2 to 5 digits; the list of the Bundesnetzagentur tells which.
		equal("five digit area code", "+49 3 32 03 1 23 45", f.number("+493320312345"));
		equal("four digit area code", "0 62 21 12 34 56", f.number("06221123456"));
		equal("mobile", "01 71 1 23 45 67", f.number("01711234567"));
		equal("mobile international", "+49 1 51 12 34 56 78", f.number("+4915112345678"));
		equal("free number", "08 00 7 24 31 38", f.number("08007243138"));
		equal("free number international", "+49 8 00 7 24 31 38", f.number("+498007243138"));
		equal("service number", "0 18 05 12 34 56", f.number("01805123456"));
		// Abroad only the country code is certain; North America's area codes all have three digits.
		equal("us", "+1 6 46 5 58 86 56", f.number("+16465588656"));
		equal("austria", "+43 15 01 23 45", f.number("+4315012345"));
		// Unknown: the digits in pairs, at least.
		equal("unknown country", "+99 91 23 45 67 89", f.number("+999123456789"));
		equal("unknown area", "+49 0 12 34 56", f.number("+490123456"));
		equal("pairs", "1 23 45", Format.pairs("12345"));
		equal("pairs even", "12 34", Format.pairs("1234"));
		// Codes in threes from the left, as Teams writes its conference ID.
		equal("code", "851 234 567 89", Format.code("85123456789"));
		equal("code with hash", "624 317 958#", Format.code("624317958#"));
		equal("code short", "48", Format.code("48"));
		equal("code only hash", "#", Format.code("#"));
	}

	private static void saving() {
		Invitation inv = Invitation.parse(String.join("\n", "zoom.us",
				"+496971049922,,85123456789#,,,,*482913# Germany",
				"+49 800 724 3138 Germany Toll-free",
				"Meeting ID: 851 2345 6789",
				"Passcode: 482913"));
		List<Saved.Entry> list = new java.util.ArrayList<>();
		list.add(new Saved.Entry(1700000000000L, "Team \"Montag\"", "+498007243138", inv));
		list.add(new Saved.Entry(1700000001000L, "Bridge", "08003301234",
				Invitation.parse("Einwahl: 0800 330 1234\nKonferenzraum: 7712 4490")));
		List<Saved.Entry> back;
		try {
			back = Saved.fromJson(Saved.toJson(list));
		} catch (org.json.JSONException e) {
			throw new RuntimeException(e);
		}
		equal("saved count", 2, back.size());
		Saved.Entry e = back.get(0);
		equal("saved id", 1700000000000L, e.id);
		equal("saved name", "Team \"Montag\"", e.name);
		equal("saved number", "+498007243138", e.number);
		equal("saved vendor", Invitation.Vendor.ZOOM, e.invitation.vendor);
		equal("saved phones", 2, e.invitation.phones.size());
		equal("saved one tap", ",,85123456789#,,,,*482913#", e.invitation.phones.get(0).oneTap);
		equal("saved label", "Germany Toll-free", e.invitation.phones.get(1).label);
		check("saved toll free", e.invitation.phones.get(1).tollFree);
		equal("saved meeting", "85123456789", code(e.invitation, Invitation.Kind.MEETING));
		equal("saved passcode", "482913", code(e.invitation, Invitation.Kind.PASSCODE));
		// Dialed as before saving.
		equal("saved dials the same", Dial.string(inv, inv.phones.get(0)), Dial.string(e.invitation, e.invitation.phones.get(0)));
		equal("saved second", "77124490", code(back.get(1).invitation, Invitation.Kind.MEETING));
		equal("saved second no one tap", null, back.get(1).invitation.phones.get(0).oneTap);
		equal("saved phone of entry", "+498007243138", e.phone().number);
		try {
			equal("empty list", 0, Saved.fromJson("").size());
		} catch (org.json.JSONException x) {
			throw new RuntimeException(x);
		}
	}

	private static void tones() {
		Invitation zoom = Invitation.parse("zoom.us\nMeeting ID: 851 2345 6789\nPasscode: 482913");
		List<Dial.Step> steps = Dial.steps(zoom);
		equal("zoom steps", 3, steps.size());
		equal("zoom step 1", "85123456789#", steps.get(0).tones);
		equal("zoom step 1 kind", Invitation.Kind.MEETING, steps.get(0).kind);
		equal("zoom step 2 skips the participant ID", "#", steps.get(1).tones);
		equal("zoom step 3", "482913#", steps.get(2).tones);
		// A landline dials by tones too, but cannot send a "+": the number as dialed from the phone's country.
		equal("landline home", "06971049922", Dial.landline("+496971049922", "49"));
		equal("landline abroad", "00496971049922", Dial.landline("+496971049922", "43"));
		equal("landline from the us", "011496971049922", Dial.landline("+496971049922", "1"));
		equal("landline national", "03025557788", Dial.landline("03025557788", "49"));
		equal("landline unknown country", null, Dial.landline("+496971049922", null));
	}
}
