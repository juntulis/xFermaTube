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
 * Projection ("proj"): kept per car (d_proj@&lt;car&gt;, see {@link #setCar}): cars play the sound with
 * different lateness, so each starts from its own last delay. Above zero the picture waits, below zero the sound waits ({@link XfSoundDelay}).
 * A delay set here (the car screen's −/+ chip) reaches the running pages at once through
 * {@link #addProjectionListener(IntConsumer)}; the sound side is applied here directly.
 */
public final class XfSyncPrefs {
	public static final String PREFS = "xf_sync";
	public static final String PROJ = "proj";
	/** Prefs name: the car the projection last ran on (see {@link #carId}). */
	private static final String CAR = "car";
	/** The largest picture delay the sync script takes. */
	public static final int MAX_MS = 3000;
	/** Projection only: the sound can wait this long (a negative delay). */
	public static final int PROJ_MIN_MS = -XfSoundDelay.MAX_MS;
	/** Prefix, projection only: the car's sound reserve in ms the saved delay belongs to (XfReserveSync). */
	static final String RESERVE = "b_";
	private static final CopyOnWriteArraySet<IntConsumer> listeners = new CopyOnWriteArraySet<>();
	private static final CopyOnWriteArraySet<IntConsumer> shiftListeners = new CopyOnWriteArraySet<>();
	private static Handler main;

	private XfSyncPrefs() {
	}

	public static SharedPreferences prefs(Context c) {
		return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
	}

	/**
	 * The projection started on this car (its head unit's name, "" unknown). From now on the
	 * projection's delay, correction and signal constant are this car's own. A car seen for the first
	 * time starts from the values used last (better than none) and keeps its own from then on. The
	 * sound's wait is applied at once; pages take the delay when they load (XfWebSync's seed).
	 */
	public static void setCar(Context c, String name) {
		SharedPreferences p = prefs(c);
		String id = carId(name);
		// A car without a usable name: the last car's values stay in use.
		if (id.isEmpty()) return;
		boolean known, changed;
		synchronized (XfSyncPrefs.class) {
			String old = p.getString(CAR, "");
			changed = !id.equals(old);
			SharedPreferences.Editor e = p.edit().putString(CAR, id);
			known = p.contains("d_" + PROJ + '@' + id);
			// The values used last: the previous car's, or the ones saved before cars were told apart.
			// (The signal's constant belongs to the phone: taken over also by a car that has a delay.)
			String from = PROJ + (old.isEmpty() ? "" : "@" + old);
			for (String k : new String[]{"d_", "o_", "k_"}) {
				String to = k + PROJ + '@' + id;
				if ((known && !k.equals("k_")) || p.contains(to) || !p.contains(k + from)) continue;
				e.putInt(to, p.getInt(k + from, 0));
			}
			e.commit();
		}
		int d = projectionDelayMs(c);
		XfSoundDelay.set(c, Math.max(0, -d));
		me.aap.utils.log.Log.i("sync: car \"", id, "\", ", hasProjectionDelay(c) ?
				(known ? "its saved delay " : "new, starting from the last delay ") + d + " ms" : "no delay saved yet");
		// A page left from another car must not keep that car's delay (and save it as this one's).
		if (changed && hasProjectionDelay(c)) notifyProjection(d);
	}

	/** The car's name as a key: letters and digits, the rest as "_", at most 48. */
	public static String carId(String name) {
		if (name == null) return "";
		StringBuilder b = new StringBuilder();
		for (int i = 0; (i < name.length()) && (b.length() < 48); i++) {
			char ch = Character.toLowerCase(name.charAt(i));
			if (Character.isLetterOrDigit(ch)) b.append(ch);
			else if ((b.length() > 0) && (b.charAt(b.length() - 1) != '_')) b.append('_');
		}
		while ((b.length() > 0) && (b.charAt(b.length() - 1) == '_')) b.setLength(b.length() - 1);
		return b.toString();
	}

	/**
	 * The prefs name of a connection's value (prefix "d_", "o_" or "k_"): the projection's is the
	 * current car's, the others are as before.
	 */
	public static String prefName(Context c, String prefix, String conn) {
		if (!PROJ.equals(conn)) return prefix + conn;
		String id = prefs(c).getString(CAR, "");
		return id.isEmpty() ? prefix + PROJ : prefix + PROJ + '@' + id;
	}

	/** The projection's delay in ms (PROJ_MIN_MS..MAX_MS; below zero the sound waits), 0 when never set. */
	public static int projectionDelayMs(Context c) {
		return clampProjection(prefs(c).getInt(prefName(c, "d_", PROJ), 0));
	}

	/** True once a projection delay was saved (by a page or by {@link #adjustProjectionDelay}). */
	public static boolean hasProjectionDelay(Context c) {
		return prefs(c).contains(prefName(c, "d_", PROJ));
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
		String dk = prefName(c, "d_", PROJ), ok = prefName(c, "o_", PROJ);
		if (next != now || !p.contains(dk)) {
			SharedPreferences.Editor e = p.edit().putInt(dk, next);
			if (!p.contains(ok)) e.putInt(ok, 0);
			e.apply();
		}
		XfSoundDelay.set(c, Math.max(0, -next));
		if (next != now) notifyProjection(next);
		return next;
	}

	/**
	 * The projection's sound became later (or earlier) by deltaMs, known without measuring (XfReserveSync): the saved
	 * delay moves by it, with reserveMs as the car's reserve it belongs to now. Unlike {@link #adjustProjectionDelay} the
	 * pages take it as a shift: the microphone's auto mode stays on. Main thread. Returns the new delay.
	 */
	static int shiftProjectionDelay(Context c, int deltaMs, int reserveMs) {
		int now = projectionDelayMs(c);
		int next = clampProjection((long) now + deltaMs);
		prefs(c).edit().putInt(prefName(c, "d_", PROJ), next).putInt(prefName(c, RESERVE, PROJ), reserveMs).apply();
		XfSoundDelay.set(c, Math.max(0, -next));
		if (next != now) for (IntConsumer l : shiftListeners) l.accept(next - now);
		return next;
	}

	/** Called on the main thread with the change in ms after {@link #shiftProjectionDelay}. */
	public static void addShiftListener(IntConsumer l) {
		if (l != null) shiftListeners.add(l);
	}

	public static void removeShiftListener(IntConsumer l) {
		shiftListeners.remove(l);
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
