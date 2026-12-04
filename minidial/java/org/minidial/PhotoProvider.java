/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minidial;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * The one file the camera app writes its photo into. The phone's own camera app takes the pictures (its focus,
 * exposure and zoom are better than anything an app can do itself, and minidial needs no camera permission); it
 * gets write access to this file only, for this one request.
 */
public final class PhotoProvider extends ContentProvider {
	static final Uri URI = Uri.parse("content://org.minidial.photos/photo.jpg");

	static File file(Context c) {
		return new File(c.getCacheDir(), "photo.jpg");
	}

	@Override
	public boolean onCreate() {
		return true;
	}

	@Override
	public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
		if (!URI.equals(uri)) {
			throw new FileNotFoundException(uri.toString());
		}
		return ParcelFileDescriptor.open(file(getContext()), ParcelFileDescriptor.parseMode(mode));
	}

	@Override
	public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
		// Some camera apps ask for name and size before writing.
		MatrixCursor c = new MatrixCursor(new String[] { OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE });
		c.addRow(new Object[] { "photo.jpg", file(getContext()).length() });
		return c;
	}

	@Override
	public String getType(Uri uri) {
		return "image/jpeg";
	}

	@Override
	public Uri insert(Uri uri, ContentValues values) {
		return null;
	}

	@Override
	public int delete(Uri uri, String selection, String[] args) {
		return 0;
	}

	@Override
	public int update(Uri uri, ContentValues values, String selection, String[] args) {
		return 0;
	}
}
