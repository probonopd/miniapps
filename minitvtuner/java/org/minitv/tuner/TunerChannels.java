package org.minitv.tuner;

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
 * The broadcast tuner inputs of the TV input framework and the channels that have been scanned into them.
 *
 * An unprivileged app cannot drive the tuner hardware itself: the raw android.media.tv.tuner.Tuner API needs the
 * signature|privileged permission ACCESS_TV_TUNER, which only the system tuner input service holds. It can, however,
 * read the channels that service has scanned into the standard TvProvider and ask a TvView to tune them; the system
 * then runs the privileged input service on the app's behalf. This class is the read side of that path.
 */
final class TunerChannels {

	/** One broadcast tuner input (a DVB-T, DVB-C or DVB-S front end is a separate input on this device). */
	static final class Input {
		final String id;
		final String name;
		final boolean canSetup;

		Input(String id, String name, boolean canSetup) {
			this.id = id;
			this.name = name;
			this.canSetup = canSetup;
		}
	}

	/** One scanned channel: what to show in the list, and the input and URI a TvView tunes to reach it. */
	static final class Channel {
		final String inputId;
		final Uri uri;
		final String number;
		final String name;

		Channel(String inputId, Uri uri, String number, String name) {
			this.inputId = inputId;
			this.uri = uri;
			this.number = number;
			this.name = name;
		}

		String label() {
			if (number == null || number.isEmpty()) {
				return name;
			}
			return number + "  " + name;
		}
	}

	private TunerChannels() {
	}

	/** The tuner-type inputs registered on this device, in the order the framework lists them. Empty on a device
	 *  without the TV input framework (no manager service). */
	static List<Input> inputs(Context context) {
		List<Input> result = new ArrayList<>();
		TvInputManager manager = (TvInputManager) context.getSystemService(Context.TV_INPUT_SERVICE);
		if (manager == null) {
			return result;
		}
		List<TvInputInfo> infos;
		try {
			infos = manager.getTvInputList();
		} catch (NullPointerException e) {
			// getTvInputList throws this when the system has no TV input manager service (e.g. a smart display).
			return result;
		}
		for (TvInputInfo info : infos) {
			if (info.getType() == TvInputInfo.TYPE_TUNER) {
				CharSequence label = info.loadLabel(context);
				String name = label == null ? info.getId() : label.toString();
				result.add(new Input(info.getId(), name, info.canRecord() || info.createSetupIntent() != null));
			}
		}
		return result;
	}

	/** The setup (channel scan) activity intent of an input, or null when it declares none. Launching it is how an
	 *  unprivileged app starts a scan: the activity belongs to the privileged input service and does the scan. */
	static android.content.Intent setupIntent(Context context, String inputId) {
		TvInputManager manager = (TvInputManager) context.getSystemService(Context.TV_INPUT_SERVICE);
		if (manager == null) {
			return null;
		}
		TvInputInfo info = manager.getTvInputInfo(inputId);
		return info == null ? null : info.createSetupIntent();
	}

	/** Every scanned channel of the given inputs, read from the standard TvProvider. Needs READ_TV_LISTINGS. */
	static List<Channel> channels(Context context, List<Input> inputs) {
		List<Channel> result = new ArrayList<>();
		ContentResolver resolver = context.getContentResolver();
		String[] projection = {
			TvContract.Channels._ID,
			TvContract.Channels.COLUMN_DISPLAY_NUMBER,
			TvContract.Channels.COLUMN_DISPLAY_NAME,
		};
		for (Input input : inputs) {
			Uri forInput = TvContract.buildChannelsUriForInput(input.id);
			try (Cursor cursor = resolver.query(forInput, projection, null, null, null)) {
				if (cursor == null) {
					continue;
				}
				int idCol = cursor.getColumnIndex(TvContract.Channels._ID);
				int numCol = cursor.getColumnIndex(TvContract.Channels.COLUMN_DISPLAY_NUMBER);
				int nameCol = cursor.getColumnIndex(TvContract.Channels.COLUMN_DISPLAY_NAME);
				while (cursor.moveToNext()) {
					long id = cursor.getLong(idCol);
					String number = numCol < 0 ? null : cursor.getString(numCol);
					String name = nameCol < 0 ? null : cursor.getString(nameCol);
					if (name == null || name.isEmpty()) {
						name = number == null ? Long.toString(id) : number;
					}
					result.add(new Channel(input.id, TvContract.buildChannelUri(id), number, name));
				}
			}
		}
		return result;
	}
}
