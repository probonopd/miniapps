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

/**
 * Resolves a playlist {@code tuner:} channel to the input and channel URI that a TvView tunes.
 *
 * An unprivileged app cannot drive the tuner hardware itself: the raw android.media.tv.tuner.Tuner API needs the
 * signature|privileged permission ACCESS_TV_TUNER, which only the system tuner input service holds. It can, however,
 * read the channels that service has scanned into the standard TvProvider (with READ_TV_LISTINGS) and ask a TvView to
 * tune one, so the system then runs the privileged input service on the app's behalf. This is the read side of that
 * path, the same delegated route minitv already uses for the HDMI input.
 */
final class Tuner {

	/** One scanned channel: the input it lives on and the URI a TvView tunes to reach it. */
	static final class Channel {
		final String inputId;
		final Uri uri;

		Channel(String inputId, Uri uri) {
			this.inputId = inputId;
			this.uri = uri;
		}
	}

	private Tuner() {
	}

	/**
	 * The scanned channel whose display name equals {@code name} (case does not matter), searched across every
	 * broadcast tuner input, or null when no such channel exists. The caller fails hard on null: there is no guessing
	 * and no fallback, so a misspelt or unscanned name is a visible error rather than a wrong channel.
	 */
	static Channel resolve(Context context, String name) {
		if (name == null || name.isEmpty()) {
			return null;
		}
		TvInputManager manager = (TvInputManager) context.getSystemService(Context.TV_INPUT_SERVICE);
		if (manager == null) {
			return null;
		}
		java.util.List<TvInputInfo> inputs;
		try {
			inputs = manager.getTvInputList();
		} catch (NullPointerException e) {
			// getTvInputList throws this when the system has no TV input manager service (e.g. a smart display).
			return null;
		}
		ContentResolver resolver = context.getContentResolver();
		String[] projection = { TvContract.Channels._ID, TvContract.Channels.COLUMN_DISPLAY_NAME };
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
				int nameCol = cursor.getColumnIndex(TvContract.Channels.COLUMN_DISPLAY_NAME);
				while (cursor.moveToNext()) {
					String channelName = nameCol < 0 ? null : cursor.getString(nameCol);
					if (channelName != null && channelName.trim().equalsIgnoreCase(name)) {
						long id = cursor.getLong(idCol);
						return new Channel(info.getId(), TvContract.buildChannelUri(id));
					}
				}
			}
		}
		return null;
	}
}
