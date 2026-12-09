package me.aap.fermata.xf;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.CopyOnWriteArraySet;
import java.util.function.IntConsumer;

/**
 * xFermaTube: the A/V sync delays kept per connection (prefs "xf_sync": d_&lt;conn&gt; the delay,
 * o_&lt;conn&gt; the microphone correction, k_&lt;conn&gt; the sync signal's constant), as the
 * pages' sync script (assets/xf-video-delay.js, through the web module's XfWebSync) saves them.
 * <p>
 * Projection ("proj"): above zero the picture waits, below zero the sound waits ({@link XfSoundDelay}).
 * A delay set here (the car screen's −/+ chip) reaches the running pages at once through
 * {@link #addProjectionListener(IntConsumer)}; the sound side is applied here directly.
 */
public final class XfSyncPrefs {
	public static final String PREFS = "xf_sync";
	public static final String PROJ = "proj";
	/** The largest picture delay the sync script takes. */
	public static final int MAX_MS = 3000;
	/** Projection only: the sound can wait this long (a negative delay). */
	public static final int PROJ_MIN_MS = -XfSoundDelay.MAX_MS;
	private static final CopyOnWriteArraySet<IntConsumer> listeners = new CopyOnWriteArraySet<>();
	private static Handler main;

	private XfSyncPrefs() {
	}

	public static SharedPreferences prefs(Context c) {
		return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
	}

	/** The projection's delay in ms (PROJ_MIN_MS..MAX_MS; below zero the sound waits), 0 when never set. */
	public static int projectionDelayMs(Context c) {
		return clampProjection(prefs(c).getInt("d_" + PROJ, 0));
	}

	/** True once a projection delay was saved (by a page or by {@link #adjustProjectionDelay}). */
	public static boolean hasProjectionDelay(Context c) {
		return prefs(c).contains("d_" + PROJ);
	}

	/**
	 * Moves the projection's delay by deltaMs, clamped to PROJ_MIN_MS..MAX_MS (0..3000 for the
	 * picture, down to −1000 for the sound), saves it as the pages do (d_proj; o_proj and k_proj stay)
	 * and applies it at once: the sound's wait here, the picture's in the running pages (listeners).
	 * Returns the new delay.
	 */
	public static int adjustProjectionDelay(Context c, int deltaMs) {
		int now = projectionDelayMs(c);
		int next = clampProjection((long) now + deltaMs);
		SharedPreferences p = prefs(c);
		if (next != now || !p.contains("d_" + PROJ)) {
			SharedPreferences.Editor e = p.edit().putInt("d_" + PROJ, next);
			if (!p.contains("o_" + PROJ)) e.putInt("o_" + PROJ, 0);
			e.apply();
		}
		XfSoundDelay.set(c, Math.max(0, -next));
		if (next != now) notifyProjection(next);
		return next;
	}

	static int clampProjection(long ms) {
		return (int) Math.max(PROJ_MIN_MS, Math.min(MAX_MS, ms));
	}

	/** Called on the main thread with the new delay after {@link #adjustProjectionDelay}. */
	public static void addProjectionListener(IntConsumer l) {
		if (l != null) listeners.add(l);
	}

	public static void removeProjectionListener(IntConsumer l) {
		listeners.remove(l);
	}

	private static void notifyProjection(int ms) {
		Runnable r = () -> {
			for (IntConsumer l : listeners) l.accept(ms);
		};
		Looper looper = Looper.getMainLooper();
		if (Looper.myLooper() == looper) {
			r.run();
			return;
		}
		synchronized (XfSyncPrefs.class) {
			if (main == null) main = new Handler(looper);
		}
		main.post(r);
	}
}
