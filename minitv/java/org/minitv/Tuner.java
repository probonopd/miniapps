/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minitv;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.Uri;
import java.util.ArrayList;
import java.util.List;

/**
 * Resolves a playlist {@code tuner:} channel to the input and channel URI that a TvView tunes.
 *
 * An unprivileged app cannot drive the tuner hardware itself: the raw android.media.tv.tuner.Tuner API needs the
 * signature|privileged permission ACCESS_TV_TUNER, which only the system tuner input service holds. It can, however,
 * read the channels that service has scanned into the standard TvProvider (with READ_TV_LISTINGS) and ask a TvView to
 * tune one, so the system then runs the privileged input service on the app's behalf. This is the read side of that
 * path, the same delegated route minitv already uses for the HDMI input.
 *
 * A tuner channel is named either by its display name (tuner:Das Erste HD) or, more stably, by its DVB service triplet
 * (tuner:#onid.tsid.sid): the triplet is assigned by the broadcaster and survives rescans, whereas a display name can
 * drift and the row id is reassigned on every rescan.
 */
final class Tuner {

	// The TvProvider column names for the DVB service triplet. Written out rather than using the TvContract constants,
	// because the stub android.jar this app compiles against does not expose all of them.
	private static final String COL_ONID = "original_network_id";
	private static final String COL_TSID = "transport_stream_id";
	private static final String COL_SID = "service_id";
	private static final String COL_NUMBER = "display_number";
	private static final String COL_NAME = "display_name";

	/** One scanned channel: the input it lives on and the URI a TvView tunes to reach it. */
	static final class Channel {
		final String inputId;
		final Uri uri;

		Channel(String inputId, Uri uri) {
			this.inputId = inputId;
			this.uri = uri;
		}
	}

	/** One scanned channel with the fields needed to list it and to pin it in a playlist. */
	static final class Listing {
		final String inputId;
		final String name;
		final String number;
		final int onid;
		final int tsid;
		final int sid;

		Listing(String inputId, String name, String number, int onid, int tsid, int sid) {
			this.inputId = inputId;
			this.name = name;
			this.number = number;
			this.onid = onid;
			this.tsid = tsid;
			this.sid = sid;
		}

		/** The stable playlist address of this channel: tuner:#onid.tsid.sid. */
		String tunerAddress() {
			return Playlist.TUNER + "#" + onid + "." + tsid + "." + sid;
		}
	}

	private Tuner() {
	}

	/** The DVB triplet a {@code #onid.tsid.sid} name carries, as {onid, tsid, sid}, or null when name is a plain name. */
	private static int[] triplet(String name) {
		if (name == null || name.isEmpty() || name.charAt(0) != '#') {
			return null;
		}
		String[] parts = name.substring(1).split("\\.");
		if (parts.length != 3) {
			return null;
		}
		try {
			return new int[] { Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim()),
					Integer.parseInt(parts[2].trim()) };
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/**
	 * The scanned channel named by {@code name}: a DVB triplet (#onid.tsid.sid) if it is one, else a display name
	 * matched case insensitively, searched across every broadcast tuner input, or null when no such channel exists. The
	 * caller fails hard (or falls back) on null: there is no guessing, so a wrong name is a visible error, not a wrong
	 * channel.
	 */
	static Channel resolve(Context context, String name) {
		if (name == null || name.isEmpty()) {
			return null;
		}
		int[] want = triplet(name);
		TvInputManager manager = (TvInputManager) context.getSystemService(Context.TV_INPUT_SERVICE);
		if (manager == null) {
			return null;
		}
		List<TvInputInfo> inputs;
		try {
			inputs = manager.getTvInputList();
		} catch (NullPointerException e) {
			// getTvInputList throws this when the system has no TV input manager service (e.g. a smart display).
			return null;
		}
		ContentResolver resolver = context.getContentResolver();
		String[] projection = { TvContract.Channels._ID, COL_NAME, COL_ONID, COL_TSID, COL_SID };
		for (TvInputInfo info : inputs) {
			if (info.getType() != TvInputInfo.TYPE_TUNER) {
				continue;
			}
			Uri forInput = TvContract.buildChannelsUriForInput(info.getId());
			try (Cursor cursor = resolver.query(forInput, projection, null, null, null)) {
				if (cursor == null) {
					continue;
				}
				int idCol = cursor.getColumnIndex(TvContract.Channels._ID);
				int nameCol = cursor.getColumnIndex(COL_NAME);
				int onidCol = cursor.getColumnIndex(COL_ONID);
				int tsidCol = cursor.getColumnIndex(COL_TSID);
				int sidCol = cursor.getColumnIndex(COL_SID);
				while (cursor.moveToNext()) {
					boolean hit;
					if (want != null) {
						hit = onidCol >= 0 && tsidCol >= 0 && sidCol >= 0 && cursor.getInt(onidCol) == want[0]
								&& cursor.getInt(tsidCol) == want[1] && cursor.getInt(sidCol) == want[2];
					} else {
						String channelName = nameCol < 0 ? null : cursor.getString(nameCol);
						hit = channelName != null && channelName.trim().equalsIgnoreCase(name);
					}
					if (hit) {
						return new Channel(info.getId(), TvContract.buildChannelUri(cursor.getLong(idCol)));
					}
				}
			}
		}
		return null;
	}

	/** Every scanned channel across all tuner inputs, in the order the provider returns them. Needs READ_TV_LISTINGS. */
	static List<Listing> all(Context context) {
		List<Listing> result = new ArrayList<>();
		TvInputManager manager = (TvInputManager) context.getSystemService(Context.TV_INPUT_SERVICE);
		if (manager == null) {
			return result;
		}
		List<TvInputInfo> inputs;
		try {
			inputs = manager.getTvInputList();
		} catch (NullPointerException e) {
			return result;
		}
		ContentResolver resolver = context.getContentResolver();
		String[] projection = { COL_NUMBER, COL_NAME, COL_ONID, COL_TSID, COL_SID };
		for (TvInputInfo info : inputs) {
			if (info.getType() != TvInputInfo.TYPE_TUNER) {
				continue;
			}
			Uri forInput = TvContract.buildChannelsUriForInput(info.getId());
			try (Cursor cursor = resolver.query(forInput, projection, null, null, null)) {
				if (cursor == null) {
					continue;
				}
				int numCol = cursor.getColumnIndex(COL_NUMBER);
				int nameCol = cursor.getColumnIndex(COL_NAME);
				int onidCol = cursor.getColumnIndex(COL_ONID);
				int tsidCol = cursor.getColumnIndex(COL_TSID);
				int sidCol = cursor.getColumnIndex(COL_SID);
				while (cursor.moveToNext()) {
					result.add(new Listing(info.getId(),
							nameCol < 0 ? "" : cursor.getString(nameCol),
							numCol < 0 ? "" : cursor.getString(numCol),
							onidCol < 0 ? 0 : cursor.getInt(onidCol),
							tsidCol < 0 ? 0 : cursor.getInt(tsidCol),
							sidCol < 0 ? 0 : cursor.getInt(sidCol)));
				}
			}
		}
		return result;
	}
}
