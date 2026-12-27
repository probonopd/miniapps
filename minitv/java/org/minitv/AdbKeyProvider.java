/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minitv;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.File;
import java.io.FileNotFoundException;

/**
 * Takes the adb key that {@link Atv} uses. It cannot travel in the app, because anyone can download a released one,
 * and adb cannot write an app's private files without root. So it is written once from a computer:
 * {@code adb shell content write --uri content://org.minitv.adbkey/adb-key < KEYFILE}. The manifest lets only holders
 * of WRITE_SECURE_SETTINGS in, which adb's shell is and no ordinary app. The key is never given out again.
 */
public final class AdbKeyProvider extends ContentProvider {
	static final String NAME = "adb-key";

	@Override
	public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
		if (!mode.startsWith("w") || !NAME.equals(uri.getLastPathSegment())) {
			throw new FileNotFoundException(uri + " (" + mode + ")");
		}
		return ParcelFileDescriptor.open(new File(getContext().getFilesDir(), NAME), ParcelFileDescriptor.MODE_WRITE_ONLY
				| ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE);
	}

	@Override
	public boolean onCreate() {
		return true;
	}

	@Override
	public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
		return null;
	}

	@Override
	public String getType(Uri uri) {
		return null;
	}

	@Override
	public Uri insert(Uri uri, ContentValues values) {
		throw new UnsupportedOperationException();
	}

	@Override
	public int delete(Uri uri, String selection, String[] args) {
		throw new UnsupportedOperationException();
	}

	@Override
	public int update(Uri uri, ContentValues values, String selection, String[] args) {
		throw new UnsupportedOperationException();
	}
}
