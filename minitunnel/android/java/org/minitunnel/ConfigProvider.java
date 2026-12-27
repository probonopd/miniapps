/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minitunnel;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/** The way in for "minitunnel provision --app": without root, adb cannot reach this app's files. */
public final class ConfigProvider extends ContentProvider {
	private static final String AUTHORIZED = "authorized_keys";
	private static final String PUBLIC = "device.pub";
	// "provision --app" proposes a configuration and reads what the service made of it (device.TakeProvisioned):
	// the service keeps a broker login that set-login gave the device, which no PC can know for sure.
	private static final String PROPOSAL = "provision.json";
	private static final String TAKEN = "provision.done";

	/** The binary's directory. It refuses one that others may enter, as those of Context.getDir() are (0771). */
	static File dir(Context ctx) {
		File dir = new File(ctx.getFilesDir(), "tunnel");
		dir.mkdirs();
		try {
			Os.chmod(dir.getPath(), 0700);
		} catch (ErrnoException e) {
			throw new IllegalStateException(e);
		}
		return dir;
	}

	@Override
	public boolean onCreate() {
		return true;
	}

	// The device key and the broker password are never given out, not even to adb.
	@Override
	public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
		String name = uri.getLastPathSegment();
		File file = new File(dir(getContext()), String.valueOf(name));
		if (mode.equals("r") && (AUTHORIZED.equals(name) || PUBLIC.equals(name) || TAKEN.equals(name))) {
			try {
				if (AUTHORIZED.equals(name)) {
					file.createNewFile();
				}
			} catch (IOException e) {
				throw new FileNotFoundException(e.toString());
			}
			return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
		}
		if (mode.startsWith("w") && (AUTHORIZED.equals(name) || PROPOSAL.equals(name))) {
			return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_WRITE_ONLY
					| ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE);
		}
		throw new FileNotFoundException(uri + " (" + mode + ")");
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
