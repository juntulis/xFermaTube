package me.aap.fermata.xf;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * xFermaTube Projection: how much later the car gets the phone's sound, so it meets the picture.
 * <p>
 * In that mode the app sends both itself, and the picture (encoder, the car's decoder) takes longer
 * than the sound: the sound is early. A picture can only be delayed, never hurried, so here the
 * sound waits instead. Set with the ⏱ badge on the video: a value below zero is this delay.
 */
public final class XfSoundDelay {
	public static final int MAX_MS = 1000;
	private static final String PREFS = "xf_projection";
	private static final String KEY = "sound_delay_ms";
	private static volatile int ms = -1;

	private XfSoundDelay() {
	}

	/** The delay in ms, 0..{@link #MAX_MS}. Cheap: read on the audio thread for every block. */
	public static int get(Context ctx) {
		int v = ms;
		if (v >= 0) return v;
		synchronized (XfSoundDelay.class) {
			if (ms < 0) ms = clamp(prefs(ctx).getInt(KEY, 0));
			return ms;
		}
	}

	public static void set(Context ctx, int value) {
		int v = clamp(value);
		synchronized (XfSoundDelay.class) {
			if (get(ctx) == v) return;
			ms = v;
			prefs(ctx).edit().putInt(KEY, v).apply();
		}
		XfLog.i("xfSync", "projection: the sound waits " + v + " ms");
	}

	private static int clamp(int v) {
		return Math.max(0, Math.min(MAX_MS, v));
	}

	private static SharedPreferences prefs(Context ctx) {
		return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
	}
}
