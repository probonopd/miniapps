/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

/** Host tests of the advertisement decoder, with advertisements built after the published formats. */
public final class MinibleTest {
	private static int failed;

	private static void check(boolean ok, String what) {
		System.out.println((ok ? "ok   " : "FAIL ") + what);
		if (!ok) {
			failed++;
		}
	}

	private static boolean has(Decoder.Result r, String line) {
		if (r.lines.contains(line)) {
			return true;
		}
		System.out.println("     got " + r.lines);
		return false;
	}

	/** Every minute from first to last listened in. */
	static Coverage full(long first, long last) {
		return coverage(first, last, -1, -1);
	}

	/** Minutes from first to last listened in, except an outage from gapFrom to gapTo. */
	static Coverage coverage(long first, long last, long gapFrom, long gapTo) {
		int n = (int) (last - first + 1);
		long[] m = new long[n];
		int[] c = new int[n];
		for (int i = 0; i < n; i++) {
			m[i] = first + i;
			c[i] = m[i] >= gapFrom && m[i] <= gapTo ? 0 : 50;
		}
		return new Coverage(m, c);
	}

	public static void main(String[] args) {
		Decoder.Result r = Decoder.decode("0201061aff4c000215e2c56db5dffb48d2b060d0f5a71096e000010002c5");
		check("iBeacon".equals(r.kind) && has(r, "iBeacon: e2c56db5-dffb-48d2-b060-d0f5a71096e0, major 1, minor 2,"
				+ " tx -59 dBm at 1 m"), "iBeacon");
		check(has(r, "flags: general discoverable, LE only"), "flags");

		r = Decoder.decode("0201060303aafe1116aafe20000bb818800000006400000e10");
		check(has(r, "Eddystone TLM: battery 3000 mV, 24.5 °C, 100 frames, up 0.1 h"), "Eddystone TLM");
		check(has(r, "services: 0xFEAA Eddystone"), "16-bit service list");

		r = Decoder.decode("0201060d16aafe10eb0367697468756200");
		check(has(r, "Eddystone URL: https://github.com/, tx -21 dBm at 0 m"), "Eddystone URL");

		r = Decoder.decode("0201060a16d2fc4002c40903bf13");
		check("BTHome".equals(r.kind) && has(r, "BTHome: temperature 25.00 °C, humidity 50.55 %"), "BTHome v2");

		r = Decoder.decode("0201060816d2fc4021010164");
		check(has(r, "BTHome: motion on, battery 100 %"), "BTHome binary sensor");

		r = Decoder.decode("0201061216" + "1a18" + "xxxxxxxxxxxx" + "2a097c11b80b550704");
		check(has(r, "pvvx: 23.46 °C, 44.76 %, battery 85 % (3000 mV), count 7"), "pvvx thermometer, masked address");

		r = Decoder.decode("0d09475648353037355f31323334" + "09ff88ec00039b426400");
		check("GVH5075_1234".equals(r.name), "name: " + r.name);
		check(has(r, "Govee: 23.6 °C, 35.4 %, battery 100 %"), "Govee H5075 by name");

		r = Decoder.decode("09ff88ec00039b426400");
		check(has(r, "manufacturer 0xEC88 Govee: 00039b426400"), "Govee without a known name stays raw");

		r = Decoder.decode("1bff9904" + "05" + "xxxx" + "53941ce9" + "000400080400" + "acb6" + "0a" + "03e8"
				+ "xxxxxxxxxxxx");
		check(has(r, "Ruuvi: ? °C, 53.49 %, 574.01 hPa"), "masked bytes read as unknown");

		r = Decoder.decode("04ff060001");
		check(has(r, "manufacturer 0x0006 Microsoft: 01"), "short Microsoft data");

		r = Decoder.decode("02010606ff0600010920");
		check(has(r, "Microsoft Connected Devices: Windows desktop (type 9), 20"), "Microsoft CDP");

		r = Decoder.decode("020106ff");
		check(r.lines.get(0).startsWith("malformed rest"), "malformed structure");

		r = Decoder.decode("0201061aff4c000215e2c56db5dffb48d2b060d0f5a71096e000010002c5");
		check(r.category == Category.BEACON && "iBeacon e2c56db5-dffb-48d2-b060-d0f5a71096e0, major 1, minor 2"
				.equals(r.identity), "beacon identity and category");
		r = Decoder.decode("0201060a16d2fc4002c40903bf13");
		check(r.category == Category.SENSOR && r.values.equals(java.util.Arrays.asList(
				"temperature 25.00 °C, humidity 50.55 %")), "sensor values");
		r = Decoder.decode("0d09475648353037355f31323334");
		check("name GVH5075_1234".equals(r.identity), "name as identity");

		// A phone rotating its address: the new one starts 2 s after the old one went quiet.
		java.util.List<Linker.Sighting> s = new java.util.ArrayList<>();
		s.add(new Linker.Sighting("aaaaa", Linker.RESOLVABLE, 1000, 1900, -70, "Apple nearby info", null, null));
		s.add(new Linker.Sighting("bbbbb", Linker.RESOLVABLE, 1902, 2800, -72, "Apple nearby info", null, null));
		// Another phone at the same time, far away: not joined although it rotates too.
		s.add(new Linker.Sighting("ccccc", Linker.RESOLVABLE, 1903, 2000, -95, "Apple nearby info", null, null));
		// A static device ending at the same moment: different kind, never joined.
		s.add(new Linker.Sighting("ddddd", Linker.STATIC, 1000, 1900, -70, "Govee", "name Govee_H6022_3169", null));
		// Too long a gap.
		s.add(new Linker.Sighting("eeeee", Linker.RESOLVABLE, 2900, 3000, -72, "Apple nearby info", null, null));
		java.util.List<Linker.Track> tracks = Linker.link(s);
		check(tracks.size() == 4, "tracks: " + tracks.size());
		check(s.get(0).track == s.get(1).track, "rotation joined");
		check(s.get(2).track != s.get(1).track, "far device kept apart");
		check(s.get(4).track != s.get(1).track, "long gap kept apart");
		check(s.get(0).track.id().equals("aaaaa") && s.get(0).track.first() == 1000 && s.get(0).track.last() == 2800,
				"track spans both");

		// Two headphones of one model, overlapping: the same name does not join them.
		s.clear();
		s.add(new Linker.Sighting("fffff", Linker.RESOLVABLE, 1000, 2000, -80, "Google Fast Pair", "name JBL", null));
		s.add(new Linker.Sighting("ggggg", Linker.RESOLVABLE, 1500, 2500, -80, "Google Fast Pair", "name JBL", null));
		check(Linker.link(s).size() == 2, "overlapping same name kept apart");

		// A Windows PC: same beacon token across the change, 5 minutes apart and weaker; joined by the token.
		s.clear();
		s.add(new Linker.Sighting("hhhhh", Linker.RESOLVABLE, 1000, 2000, -70, "Microsoft CDP", null, "cdp 01"));
		s.add(new Linker.Sighting("iiiii", Linker.RESOLVABLE, 2300, 3000, -85, "Microsoft CDP", null, "cdp 01"));
		s.add(new Linker.Sighting("jjjjj", Linker.RESOLVABLE, 2001, 3000, -70, "Microsoft CDP", null, "cdp 02"));
		tracks = Linker.link(s);
		check(s.get(0).track == s.get(1).track && s.get(2).track != s.get(0).track, "token joins, timing does not");

		r = Decoder.decode("22ff0600010920" + "0000000000" + "1111111111111111111111111111111111111111111111");
		check(r.token != null && r.token.startsWith("cdp 11"), "Windows token: " + r.token);
		r = Decoder.decode("0aff4c001005131c2b6688");
		check(has(r, "Apple nearby info: idle, locked, primary device, WLAN on (131c2b6688)"), "Apple nearby info");

		// A static device that left for an hour and came back: one track with a gap, not two.
		s.clear();
		s.add(new Linker.Sighting("kkkkk", Linker.STATIC, 1000, 2000, -80, "Govee", "name Govee_X", null));
		s.add(new Linker.Sighting("kkkkk", Linker.STATIC, 5600, 7000, -79, "Govee", "name Govee_X", null));
		tracks = Linker.link(s);
		check(tracks.size() == 1 && tracks.get(0).sightings.size() == 2, "same address after a long gap joins");

				// Roles: what a device says about people being here.
		r = Decoder.decode("0aff4c001005131c2b6688");
		check(Role.of(r) == Role.PERSON && "idle, locked".equals(r.status), "Nearby Info: person, status");
		r = Decoder.decode("02010606ff0600010920");
		check(Role.of(r) == Role.FIXED && "Windows desktop".equals(r.model), "Windows desktop: fixed");
		r = Decoder.decode("02010606ff060001 0f20".replace(" ", ""));
		check(Role.of(r) == Role.PERSON, "Windows laptop: person");
		r = Decoder.decode("0201061aff4c000215e2c56db5dffb48d2b060d0f5a71096e000010002c5");
		check(Role.of(r) == Role.FIXED, "iBeacon: fixed");

		// Presence: a device heard 7 of 7.5 hours is fixed; a phone heard for 20 minutes until now is a person.
		long now = 100000;
		long start = now - 27000;
		s.clear();
		s.add(new Linker.Sighting("fixed", Linker.STATIC, start, now - 1800, -70, "Govee", "name G", null));
		s.add(new Linker.Sighting("phone", Linker.RESOLVABLE, now - 1200, now - 30, -65, "Apple nearby info", null,
				null));
		s.add(new Linker.Sighting("neigh", Linker.RESOLVABLE, now - 3000, now - 10, -92, "Apple nearby info", null,
				null));
		s.add(new Linker.Sighting("brief", Linker.RESOLVABLE, now - 300, now - 10, -60, "Apple Handoff", null,
				"handoff 1"));
		tracks = Linker.link(s);
		java.util.List<Role> roles = new java.util.ArrayList<>();
		for (Linker.Track t : tracks) {
			String kind = t.latest().kind;
			roles.add("Govee".equals(kind) ? Role.FIXED : Role.PERSON);
		}
		check(Presence.fixed(s.get(0).track, full(start / 60, now / 60)), "heard 93 % of the covered time: fixed");
		Coverage holey = coverage(start / 60, now / 60, (now - 1800) / 60, now / 60);
		check(Presence.fixed(s.get(0).track, holey), "time not listened in counts neither way");
		check(!Presence.fixed(s.get(1).track, full(start / 60, now / 60)), "a phone for 20 minutes: not fixed");
		check(!Presence.fixed(s.get(0).track, full((now - 3600) / 60, now / 60)), "too short a log: nothing fixed");
		check(Presence.people(tracks, roles, full(start / 60, now / 60), now) == 1,
				"people: only the strong, long enough, current one");

				// Together: a phone and a watch that come and go together twice, a third device that does not, and one
		// moment when everything restarts (a Bluetooth restart), which must not count.
		java.util.List<Linker.Track> ts = new java.util.ArrayList<>();
		long[][][] stays = {
			{{1000, 5000}, {9000, 12000}, {14000, 20000}},   // phone
			{{1060, 4900}, {9100, 12050}, {14000, 20000}},   // watch, within 3 minutes of the phone
			{{3000, 8000}, {14000, 20000}},                  // another device: its own times
			{{2000, 14000}, {14000, 20000}},                 // and two more around the restart at 14000
			{{6000, 14000}, {14000, 20000}},
		};
		String[] keys = {"phone", "watch", "other", "x4", "x5"};
		for (int i = 0; i < stays.length; i++) {
			java.util.List<Linker.Sighting> one = new java.util.ArrayList<>();
			for (long[] st : stays[i]) {
				// A restart breaks every stay at 14000: modelled as a 400 s gap.
				long first = st[0] == 14000 ? 14400 : st[0];
				one.add(new Linker.Sighting(keys[i], Linker.STATIC, first, st[1], -60, "k" + i, null, null));
			}
			ts.add(Linker.link(one).get(0));
		}
		Together.Result tr = Together.analyze(ts, full(0, 21000));
		check(tr.group[0] >= 0 && tr.group[0] == tr.group[1], "phone and watch come and go together");
		boolean byEvents = false;
		for (Together.Pair p : tr.pairs) {
			if (p.a == 0 && p.b == 1 && p.shared >= 4) {
				byEvents = true;
			}
		}
		check(byEvents, "by their shared arrivals and departures, not only by overlap");
		check(tr.group[2] != tr.group[0] || tr.group[2] < 0, "the other device is not with them");
		boolean restartAlone = true;
		for (Together.Pair p : tr.pairs) {
			if ((p.a == 3 && p.b == 4) || (p.a == 2 && p.b == 3)) {
				restartAlone = false;
			}
		}
		check(restartAlone, "a restart that touches everything is no evidence");

				// Coverage: a minute with too few devices is an outage; it and its neighbors count for nothing.
		Coverage cov = coverage(0, 600, 300, 304);
		check(!cov.covered(301) && !cov.covered(299) && !cov.covered(305) && cov.covered(298) && cov.covered(306),
				"outage minutes and their neighbors are not listened");
		check(!cov.coveredAround(302 * 60, 180) && cov.coveredAround(200 * 60, 180), "events near an outage do not count");

		// Two devices that both vanish in an outage did not leave together.
		ts.clear();
		for (String k : new String[] {"o1", "o2"}) {
			java.util.List<Linker.Sighting> one = new java.util.ArrayList<>();
			// From the log's start to its end: the only events are the ones at the outage.
			one.add(new Linker.Sighting(k, Linker.STATIC, 0, 60 * 300, -60, "Apple nearby info", null, null));
			one.add(new Linker.Sighting(k, Linker.STATIC, 60 * 305, 60 * 600, -60, "Apple nearby info", null, null));
			ts.add(Linker.link(one).get(0));
		}
		tr = Together.analyze(ts, coverage(0, 600, 300, 304));
		boolean outagePair = false;
		for (Together.Pair p : tr.pairs) {
			outagePair |= p.shared > 0;
		}
		check(!outagePair, "an outage is no shared departure or arrival");

		// The day-shift check: two devices that are both here every evening, each on its own (different evenings
		// starts), correlate by the rhythm, not by belonging together; a phone and watch that follow each other do.
		java.util.TimeZone utc = java.util.TimeZone.getTimeZone("UTC");
		ts.clear();
		long day = 86400;
		java.util.List<Linker.Sighting> pa = new java.util.ArrayList<>();
		java.util.List<Linker.Sighting> pb = new java.util.ArrayList<>();
		java.util.List<Linker.Sighting> pc = new java.util.ArrayList<>();
		for (int d = 0; d < 5; d++) {
			long base = d * day;
			// a and b: together, at a time that changes from day to day.
			long t0 = base + (17 + d) * 3600;
			pa.add(new Linker.Sighting("pa", Linker.STATIC, t0, t0 + 3 * 3600, -60, "k", null, null));
			pb.add(new Linker.Sighting("pb", Linker.STATIC, t0 + 60, t0 + 3 * 3600 - 60, -60, "k", null, null));
			// c: every evening 18-23, on its own schedule.
			pc.add(new Linker.Sighting("pc", Linker.STATIC, base + 18 * 3600, base + 23 * 3600, -60, "k", null, null));
		}
		ts.add(Linker.link(pa).get(0));
		ts.add(Linker.link(pb).get(0));
		ts.add(Linker.link(pc).get(0));
		tr = Together.analyze(ts, full(0, 5 * 1440));
		check(tr.group[0] >= 0 && tr.group[0] == tr.group[1], "together beyond the daily rhythm");
		check(tr.group[2] < 0 || tr.group[2] != tr.group[0], "the daily rhythm alone does not join");

		// Households: two groups here on the same 4 nights; a TV on whenever group 0 is here, 5 min after arrival.
		java.util.List<java.util.Set<Long>> gm = new java.util.ArrayList<>();
		java.util.List<java.util.List<Long>> ga = new java.util.ArrayList<>();
		java.util.Set<Long> tv = new java.util.HashSet<>();
		java.util.List<Long> tvStarts = new java.util.ArrayList<>();
		for (int g = 0; g < 3; g++) {
			gm.add(new java.util.HashSet<Long>());
			ga.add(new java.util.ArrayList<Long>());
		}
		for (int d = 0; d < 4; d++) {
			long eve = d * 1440 + 19 * 60;
			for (long m = eve; m < eve + 12 * 60; m++) {
				gm.get(0).add(m);
				gm.get(1).add(m);
			}
			// group 2: daytime only.
			for (long m = d * 1440 + 9 * 60; m < d * 1440 + 15 * 60; m++) {
				gm.get(2).add(m);
			}
			ga.get(0).add(eve * 60);
			for (long m = eve + 5; m < eve + 7 * 60; m++) {
				tv.add(m);
			}
			tvStarts.add((eve + 5) * 60);
		}
		Household.Result hr = Household.analyze(gm, ga, java.util.Collections.singletonList(tv),
				java.util.Collections.singletonList(tvStarts), full(0, 4 * 1440), utc);
		check(hr.household[0] >= 0 && hr.household[0] == hr.household[1], "same nights: one household");
		check(hr.household[2] != hr.household[0], "a daytime group is not that household");
		boolean tvWithGroup0 = false;
		for (Household.Appliance ap : hr.appliances) {
			tvWithGroup0 |= ap.group == 0 && ap.lag == 300 && ap.follows == 4 && ap.starts == 4;
		}
		check(tvWithGroup0, "the TV switches with group 0, 5 minutes after it arrives");

		// Anomalies: a device here 19-07 every day is unusual at 12:00 and missing at 21:00.
		double[] prof = Anomaly.profile(gm.get(0), full(0, 4 * 1440), utc);
		check(Anomaly.check(prof, true, 0, -60, 4 * day + 12 * 3600, 0, true, utc) == Anomaly.Kind.UNUSUAL_HOUR,
				"here at an unusual hour");
		check(Anomaly.check(prof, false, 0, -60, 4 * day + 21 * 3600, 0, true, utc) == Anomaly.Kind.MISSING,
				"missing at a usual hour");
		check(Anomaly.check(prof, false, 0, -60, 4 * day + 21 * 3600, 0, false, utc) == null,
				"not listening: nobody is missing");

		// Routine: leaves 08:20-08:40 on four weekdays (2026-11-30 is a Monday).
		long monday = 1795996800L;
		java.util.List<Long> ev = new java.util.ArrayList<>();
		java.util.List<Long> listened = new java.util.ArrayList<>();
		int[] leave = {8 * 60 + 25, 8 * 60 + 30, 8 * 60 + 20, 8 * 60 + 40};
		for (int d = 0; d < 4; d++) {
			ev.add(-(monday + d * day + leave[d] * 60L));
			listened.add(monday + d * day + 43200);
		}
		java.util.List<Routine.Habit> habits = Routine.habits(ev, listened, utc);
		check(habits.size() == 1 && !habits.get(0).arrives && !habits.get(0).weekend
				&& habits.get(0).minute == 8 * 60 + 30 && habits.get(0).days == 4, "leaves around 08:30 on weekdays");
		Routine.Habit nx = Routine.next(habits, monday + 4 * day + 7 * 3600, utc);
		check(nx != null && nx.minute == 8 * 60 + 30, "predicts the next departure");

				// Motion: a phone carried in and out fades at its edges; a lamp switches at full strength; an outage edge
		// does not count.
		Coverage mc = full(0, 2000);
		java.util.List<Motion.Stay> carried = java.util.Arrays.asList(new Motion.Stay(6000, 12000, -88, -86, -70),
				new Motion.Stay(30000, 40000, -85, -90, -72));
		java.util.List<Motion.Stay> lamp = java.util.Arrays.asList(new Motion.Stay(6000, 12000, -75, -74, -74),
				new Motion.Stay(30000, 40000, -76, -75, -75));
		check(Motion.verdict(carried, mc) == Motion.Verdict.MOVES, "fading edges: moves");
		check(Motion.verdict(lamp, mc) == Motion.Verdict.SWITCHES, "full-strength edges: switches");
		check(Motion.verdict(lamp, coverage(0, 2000, 95, 680)) == Motion.Verdict.UNKNOWN,
				"edges in an outage do not count");

				// Chance: 2 coincidences among few events over a long time are noteworthy, among many events they are not.
		check(Together.poissonTail(0.01, 2) < 0.001 && Together.poissonTail(2.0, 2) > 0.5, "Poisson tail");

				// A phone rotating its address every 15 minutes at full strength, carried in and out at the ends: its
		// address changes are no edges, the stay's ends fade.
		java.util.List<Motion.Stay> rotating = new java.util.ArrayList<>();
		for (int i = 0; i < 8; i++) {
			long f = 6000 + i * 900;
			rotating.add(new Motion.Stay(f, f + 890, i == 0 ? -88 : -70, i == 7 ? -89 : -70, -70));
		}
		rotating.add(new Motion.Stay(30000, 36000, -87, -90, -71));
		check(Motion.verdict(rotating, mc) == Motion.Verdict.MOVES, "address changes inside a stay are no edges");
		java.util.List<Motion.Stay> faint = java.util.Arrays.asList(new Motion.Stay(6000, 12000, -93, -94, -92),
				new Motion.Stay(30000, 40000, -93, -92, -93));
		check(Motion.verdict(faint, mc) == Motion.Verdict.UNKNOWN, "too faint to fade: no verdict");

		// Habits count only days the log listened in: events on a day it did not are not "of" anything.
		java.util.List<Long> ev2 = new java.util.ArrayList<>(ev);
		ev2.add(-(monday + 7 * day + 8 * 3600 + 30 * 60));
		java.util.List<Routine.Habit> h2 = Routine.habits(ev2, listened, utc);
		check(h2.size() == 1 && h2.get(0).days <= h2.get(0).ofDays, "days never more than the listened days");

				// A MiBeacon frame as the helper hands it on once decrypted: encryption bit cleared, objects in the clear.
		r = Decoder.decode("0201060e1695fe40584c0407064c02123400");
		check(has(r, "MiBeacon object 0x4C06: 1234"), "decrypted MiBeacon objects listed");
		r = Decoder.decode("0f1695fe3058044c00xxxxxxxxxxxx08");
		check(has(r, "MiBeacon: no data (unpaired or announcing itself)"), "unpaired MiBeacon");
		r = Decoder.decode("0f1695fe40505b0101" + "0d1004" + "e600" + "f401");
		check(has(r, "MiBeacon: 23.0 °C, 50.0 %"), "MiBeacon temperature and humidity");

				// A decrypted S200 reading: profile 1, 72.35 kg (7235 = 0x1C43, little-endian).
		r = Decoder.decode("101695fe4059044c05" + "164e05" + "01431c0000");
		check(r.category == Category.SENSOR && has(r, "Scale: 72.35 kg, profile 1"), "S200 weight");

				// Visits, in UTC: day 20000 is a Friday. A regular visitor: 45 min at 17:30 on 3 of 4 visitDays days.
				java.util.Set<Long> visitDays = new java.util.HashSet<>(java.util.Arrays.asList(20000L, 20001L, 20002L, 20003L));
		java.util.Set<Long> here = new java.util.HashSet<>();
		for (long d : new long[] {20000, 20001, 20003}) {
			for (int i = 0; i < 45; i++) {
				here.add(d * 1440 + 17 * 60 + 30 + i);
			}
		}
		Visits.Profile v = Visits.of(here, visitDays, 0, 4, 20003 * 1440 + 20 * 60, java.util.TimeZone.getTimeZone("UTC"));
		check(v.kind == Visits.Kind.REGULAR && v.days == 3 && v.typical == 45 && v.arrives == 17 * 60 + 30
				&& v.weekdays[4] == 1 && v.confidence == Visits.Confidence.MEDIUM, "regular visitor: " + v.kind + " "
						+ v.days + " " + v.typical + " " + v.arrives);
		// Passing by: three minutes twice. A long day: 9 hours on 3 days. Away long: every day, now 4 days not.
		here.clear();
		for (int i = 0; i < 3; i++) {
			here.add(20000L * 1440 + 8 * 60 + i);
			here.add(20001L * 1440 + 8 * 60 + i);
		}
		check(Visits.of(here, visitDays, 0, 4, 20003L * 1440, java.util.TimeZone.getTimeZone("UTC")).kind == Visits.Kind.PASSER, "passer-by");
		here.clear();
		for (long d : new long[] {20000, 20001, 20002}) {
			for (int i = 0; i < 540; i++) {
				here.add(d * 1440 + 8 * 60 + i);
			}
		}
		Visits.Profile longDay = Visits.of(here, visitDays, 0, 4, 20006L * 1440, java.util.TimeZone.getTimeZone("UTC"));
		check(longDay.kind == Visits.Kind.DAYTIME && longDay.everyDays == 1 && longDay.awayLong, "daytime, away long: "
				+ longDay.kind + " " + longDay.everyDays + " " + longDay.awayLong);

		// Two people 20 kg apart, one drifting by 3 kg, an empty weigh-in.
		int[] who = Weighers.assign(new int[] {8700, 8650, 6700, 0, 8900, 6600, 9000});
		check(java.util.Arrays.equals(who, new int[] {0, 0, 1, -1, 0, 1, 0}), "weighers: "
				+ java.util.Arrays.toString(who));
		who = Weighers.assign(new int[] {8000, 9100});
		check(who[1] == 1, "11 kg apart: another person");

		System.out.println(failed == 0 ? "all passed" : failed + " failed");
		System.exit(failed == 0 ? 0 : 1);
	}
}
