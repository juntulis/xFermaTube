package me.aap.fermata.xf;

import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;

/**
 * Light or night colours on the car screen.
 * <p>
 * The Auto rule ({@link #night}): light by day, dark once the sun is down, and from 20:30 whatever the sun
 * does (a bright screen late in the evening tires the eyes also in June). The sun comes from the dashboard's
 * forecast; without a fresh one the clock alone decides: dark from 20:30 to 07:00.
 * <p>
 * And what the car screen shows now ({@link #carNight}), set by the dashboard, so that the pages beside it
 * (YouTube, Web) take the same colours also after the moon / sun button or the Auto rule changed them.
 * Kept in memory only: the phone app's own look and the old Android Auto mode are not touched.
 */
public final class XfDayNight {
	/** Minute of the day from which the screen is dark whatever the sun does. */
	public static final int EVENING_MIN = 20 * 60 + 30;
	/** Minute of the day until which the screen is dark when nothing fresh is known about the sun. */
	public static final int MORNING_MIN = 7 * 60;
	/** How old the forecast may be for its "the sun is up" to count. */
	public static final long FRESH_MS = 3 * 3600_000L;

	private static final List<WeakReference<Runnable>> listeners = new ArrayList<>();
	@Nullable
	private static volatile Boolean carNight;

	private XfDayNight() {
	}

	/**
	 * The Auto rule: whether the car screen is dark now.
	 *
	 * @param minuteOfDay local time, minutes after midnight (0–1439)
	 * @param sunUp       the forecast's "the sun is up", or null without a forecast
	 * @param sunAgeMs    how old that forecast is
	 */
	public static boolean night(int minuteOfDay, @Nullable Boolean sunUp, long sunAgeMs) {
		if (minuteOfDay >= EVENING_MIN) return true;
		if (sunUp != null && sunAgeMs >= 0 && sunAgeMs <= FRESH_MS) return !sunUp;
		return minuteOfDay < MORNING_MIN;
	}

	/** Whether the car screen is in its night colours now; null when no car screen of ours is shown. */
	@Nullable
	public static Boolean carNight() {
		return carNight;
	}

	/** The car screen's colours changed (null: the screen is gone); listeners run in place when it differs. */
	public static void setCarNight(@Nullable Boolean night) {
		List<Runnable> run;
		synchronized (listeners) {
			if (Objects.equals(carNight, night)) return;
			carNight = night;
			run = new ArrayList<>(listeners.size());
			for (Iterator<WeakReference<Runnable>> it = listeners.iterator(); it.hasNext(); ) {
				Runnable l = it.next().get();
				if (l == null) it.remove();
				else run.add(l);
			}
		}
		for (Runnable l : run) l.run();
	}

	/** Runs after {@link #carNight} changed. Held weakly: the owner keeps the listener in a field. */
	public static void addListener(Runnable l) {
		synchronized (listeners) {
			for (Iterator<WeakReference<Runnable>> it = listeners.iterator(); it.hasNext(); ) {
				Runnable have = it.next().get();
				if (have == null) it.remove();
				else if (have == l) return;
			}
			listeners.add(new WeakReference<>(l));
		}
	}

	public static void removeListener(Runnable l) {
		synchronized (listeners) {
			for (Iterator<WeakReference<Runnable>> it = listeners.iterator(); it.hasNext(); ) {
				Runnable have = it.next().get();
				if (have == null || have == l) it.remove();
			}
		}
	}
}
