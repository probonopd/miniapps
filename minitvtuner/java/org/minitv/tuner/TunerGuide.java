package org.minitv.tuner;

import android.content.Context;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * What is on now, read from the standard TvProvider where the privileged tuner input service writes the EPG. A
 * broadcast stream carries its own schedule, so no network guide is needed, unlike minitv's playlist streams.
 *
 * It queries on one background thread (the provider call is blocking) and delivers the answer on the main thread.
 */
final class TunerGuide {

	/** One programme: when it runs, its title and a one-line subtitle, formatted like minitv's guide. */
	static final class Show {
		final String span;
		final String title;
		final String subtitle;

		Show(String span, String title, String subtitle) {
			this.span = span;
			this.title = title;
			this.subtitle = subtitle;
		}

		/** The list detail and nothing more: "HH:mm-HH:mm  Title". */
		String line() {
			return span + "  " + title;
		}

		/** The programme banner: the line, and the subtitle below it when there is one. */
		String full() {
			return subtitle == null || subtitle.isEmpty() ? line() : line() + "\n" + subtitle;
		}
	}

	interface Callback {
		void onShow(Show show);
	}

	private final Context context;
	private final ExecutorService worker = Executors.newSingleThreadExecutor();
	private final Handler main = new Handler(Looper.getMainLooper());

	TunerGuide(Context context) {
		this.context = context.getApplicationContext();
	}

	/** The programme on air now on the given channel, or nothing (silently) when the guide has none for it. */
	void now(Uri channelUri, Callback callback) {
		worker.execute(() -> {
			Show show = query(channelUri);
			if (show != null) {
				main.post(() -> callback.onShow(show));
			}
		});
	}

	void close() {
		worker.shutdownNow();
	}

	private Show query(Uri channelUri) {
		long now = System.currentTimeMillis();
		Uri uri = TvContract.buildProgramsUriForChannel(channelUri, now, now);
		String[] projection = {
			TvContract.Programs.COLUMN_TITLE,
			TvContract.Programs.COLUMN_SHORT_DESCRIPTION,
			TvContract.Programs.COLUMN_START_TIME_UTC_MILLIS,
			TvContract.Programs.COLUMN_END_TIME_UTC_MILLIS,
		};
		try (Cursor cursor = context.getContentResolver().query(uri, projection, null, null, null)) {
			if (cursor == null || !cursor.moveToFirst()) {
				return null;
			}
			String title = cursor.getString(0);
			if (title == null || title.isEmpty()) {
				return null;
			}
			String subtitle = cursor.getString(1);
			long start = cursor.getLong(2);
			long end = cursor.getLong(3);
			if (end <= now) {
				return null;
			}
			SimpleDateFormat time = new SimpleDateFormat("HH:mm", Locale.GERMANY);
			String span = time.format(new Date(start)) + "-" + time.format(new Date(end));
			return new Show(span, title, subtitle);
		} catch (RuntimeException e) {
			return null;
		}
	}
}
