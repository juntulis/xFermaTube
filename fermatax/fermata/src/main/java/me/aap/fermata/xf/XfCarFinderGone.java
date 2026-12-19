package me.aap.fermata.xf;

import android.app.NotificationManager;
import android.content.Context;

import java.io.File;

/**
 * "Find Car" (FermataX's saved parking place, its notification, photos and map) is removed from the app
 * (owner 2026-12-12). What it left on the phone goes too: the saved parking place and the photos are
 * personal data that nothing in the app can show or delete any more.
 */
public final class XfCarFinderGone {
	static final String PREFS = "fermata_car_finder";
	static final String PHOTOS = "parking_photos";
	static final String MAP_CACHE = "tiles_map_cache";
	static final String CHANNEL = "fermata_car_finder_channel";
	static final int NOTIFICATION = 4040;

	private XfCarFinderGone() {}

	/** At the app's start, off the main thread: a few file checks when nothing is left. */
	public static void clean(Context ctx) {
		Context app = ctx.getApplicationContext() == null ? ctx : ctx.getApplicationContext();
		new Thread(() -> {
			try {
				cleanNow(app);
			} catch (Throwable ignore) {
				// The next start tries again.
			}
		}, "xf-car-finder-gone").start();
	}

	static void cleanNow(Context ctx) {
		File prefs = new File(new File(ctx.getDataDir(), "shared_prefs"), PREFS + ".xml");
		if (prefs.exists()) ctx.deleteSharedPreferences(PREFS);
		delete(new File(ctx.getFilesDir(), PHOTOS));
		// Photos of the earliest versions were in the external app storage.
		File ext = ctx.getExternalFilesDir(null);
		if (ext != null) delete(new File(ext, PHOTOS));
		delete(new File(ctx.getCacheDir(), MAP_CACHE));
		NotificationManager nm = ctx.getSystemService(NotificationManager.class);
		if ((nm != null) && (nm.getNotificationChannel(CHANNEL) != null)) {
			nm.cancel(NOTIFICATION);
			nm.deleteNotificationChannel(CHANNEL);
		}
	}

	private static void delete(File f) {
		if (!f.exists()) return;
		File[] ls = f.listFiles();
		if (ls != null) for (File c : ls) delete(c);
		//noinspection ResultOfMethodCallIgnored
		f.delete();
	}
}
