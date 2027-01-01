package me.aap.fermata.xf;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

/**
 * Projection: the picture follows the car's sound reserve at once. How much sound the car holds unplayed is not the same
 * on every stream (a reconnect, cable or Wi-Fi) and moves slowly within a long one, and the sound is later by just that.
 * The microphone finds it out too, but needs up to a minute, or never does while people talk (the drive of 2026-12-21).
 * <p>
 * So the saved delay is kept together with the reserve it was found on (prefs "b_proj@&lt;car&gt;"). Another reserve
 * moves the delay by the difference; the microphone then only refines it. Whoever sets the delay while
 * a stream's reserve is known (microphone, hand, a page) ties it to that reserve; set before it is known, the delay is
 * tied to the next one known.
 */
public final class XfReserveSync {
	/** The reserve is counted in sent blocks of ~43 ms: one block of difference is noise. */
	static final int MIN_SHIFT_MS = 60;
	private static XfReserveSync instance;

	private final Context app;
	private final SharedPreferences prefs;
	private final Handler main = new Handler(Looper.getMainLooper());
	/** (the prefs hold their listeners weakly) */
	private final SharedPreferences.OnSharedPreferenceChangeListener changed = this::onPrefChanged;
	/** The reserve of the stream now, -1 unknown. */
	private int current = -1;

	XfReserveSync(Context ctx) {
		app = ctx.getApplicationContext();
		prefs = XfSyncPrefs.prefs(app);
		prefs.registerOnSharedPreferenceChangeListener(changed);
	}

	/** Main thread; once per process. */
	public static XfReserveSync get(Context ctx) {
		if (instance == null) instance = new XfReserveSync(ctx);
		return instance;
	}

	/** Any thread: the media stream's reserve in ms; below zero: a new stream began, or there is none. */
	public void onReserve(int ms) {
		if (Looper.myLooper() == Looper.getMainLooper()) {
			main.removeCallbacksAndMessages(null); // (one still on its way is older: the last session's)
			take(ms);
		} else {
			main.post(() -> take(ms));
		}
	}

	private void take(int ms) {
		current = Math.max(-1, ms);
		if ((ms < 0) || !XfSyncPrefs.hasProjectionDelay(app)) return;
		String key = XfSyncPrefs.prefName(app, XfSyncPrefs.RESERVE, XfSyncPrefs.PROJ);
		int ref = prefs.getInt(key, -1);
		if (ref < 0) {
			prefs.edit().putInt(key, ms).apply();
			return;
		}
		if (Math.abs(ms - ref) < MIN_SHIFT_MS) return;
		int was = XfSyncPrefs.projectionDelayMs(app);
		int now = XfSyncPrefs.shiftProjectionDelay(app, ms - ref, ms);
		XfLog.i("xfSync", "projection: the car holds " + ms + " ms of sound, " + ref + " when the delay was found: delay " +
				was + " -> " + now + " ms");
	}

	/**
	 * Any thread: the microphone measured the saved delay and found it right as it is. Nothing is saved then, but the
	 * delay belongs to the reserve the car holds now (2026-12-25: found on 853 ms, confirmed on 811, then a stream of
	 * 896 was taken for one block of difference and the sound stayed 85 ms late).
	 */
	public static void confirmed(Context ctx) {
		new Handler(Looper.getMainLooper()).post(() -> get(ctx).onConfirmed());
	}

	void onConfirmed() {
		if ((current >= 0) && XfSyncPrefs.hasProjectionDelay(app)) tie(prefs);
	}

	private void onPrefChanged(SharedPreferences p, String key) {
		if ((key != null) && key.equals(XfSyncPrefs.prefName(app, "d_", XfSyncPrefs.PROJ))) tie(p);
	}

	/** The saved delay belongs to the reserve of the stream now, or to the next one known. */
	private void tie(SharedPreferences p) {
		String r = XfSyncPrefs.prefName(app, XfSyncPrefs.RESERVE, XfSyncPrefs.PROJ);
		if (current < 0) {
			if (p.contains(r)) p.edit().remove(r).apply();
		} else if (p.getInt(r, -1) != current) {
			p.edit().putInt(r, current).apply();
		}
	}
}
