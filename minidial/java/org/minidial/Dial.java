/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minidial;

import java.util.ArrayList;
import java.util.List;

/** What to dial for an invitation: one string for this phone's dialer, or tone steps for another phone. */
final class Dial {
	/** One answer to the conference's voice: the tones to send when it asks for that kind of code. */
	static final class Step {
		final Invitation.Kind kind;
		final String tones;

		Step(Invitation.Kind kind, String tones) {
			this.kind = kind;
			this.tones = tones;
		}
	}

	private Dial() {
	}

	/** The codes in the order the conference asks for them, each ended with "#". None without a meeting code. */
	static List<Step> steps(Invitation inv) {
		List<Step> steps = new ArrayList<>();
		Invitation.Code meeting = inv.code(Invitation.Kind.MEETING);
		if (meeting == null) {
			return steps;
		}
		steps.add(new Step(Invitation.Kind.MEETING, meeting.digits + "#"));
		Invitation.Code participant = inv.code(Invitation.Kind.PARTICIPANT);
		if (participant != null) {
			steps.add(new Step(Invitation.Kind.PARTICIPANT, participant.digits + "#"));
		} else if (inv.vendor == Invitation.Vendor.ZOOM) {
			// Zoom always asks for a participant ID after the meeting ID; "#" alone skips it.
			steps.add(new Step(Invitation.Kind.PARTICIPANT, "#"));
		}
		Invitation.Code passcode = inv.code(Invitation.Kind.PASSCODE);
		if (passcode != null) {
			steps.add(new Step(Invitation.Kind.PASSCODE, passcode.digits + "#"));
		}
		return steps;
	}

	/**
	 * The number with its codes for the phone's own dialer. A one tap string is taken as the invitation gives it,
	 * its pauses are the vendor's own, if its codes are those of the invitation. Otherwise a wait (";") before
	 * every code: the dialer asks before it sends it, as the length of the voice's announcements is not known.
	 */
	static String string(Invitation inv, Invitation.Phone phone) {
		if (phone.oneTap != null && agrees(inv, Invitation.oneTapCodes(phone.oneTap))) {
			return phone.number + phone.oneTap;
		}
		StringBuilder s = new StringBuilder(phone.number);
		for (Step step : steps(inv)) {
			s.append(';').append(step.tones);
		}
		return s.toString();
	}

	/** Whether the codes are those of the invitation, kind for kind: a difference means one of them is misread. */
	private static boolean agrees(Invitation inv, List<Invitation.Code> tapCodes) {
		for (Invitation.Kind kind : Invitation.Kind.values()) {
			Invitation.Code c = inv.code(kind);
			String tap = null;
			for (Invitation.Code t : tapCodes) {
				if (t.kind == kind) {
					tap = t.digits;
				}
			}
			if (c == null ? tap != null : !c.digits.equals(tap)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * The number as a landline in the country of that calling code dials it by tones, which cannot send "+".
	 * Null if the country is not known: the prefix would be a guess.
	 */
	static String landline(String number, String callingCode) {
		if (!number.startsWith("+")) {
			return number;
		}
		if (callingCode == null) {
			return null;
		}
		String digits = number.substring(1);
		if (digits.startsWith(callingCode)) {
			return Countries.trunkPrefix(callingCode) + digits.substring(callingCode.length());
		}
		return Countries.internationalPrefix(callingCode) + digits;
	}
}
