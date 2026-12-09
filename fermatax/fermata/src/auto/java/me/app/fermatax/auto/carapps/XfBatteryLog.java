package me.app.fermatax.auto.carapps;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.Locale;

import me.aap.fermata.projection.CarLinkState;
import me.aap.fermata.xf.XfLog;

/**
 * The battery in the app's log, to tell the projection's drain from what runs after the car: every few minutes in the
 * car, the whole drive's drop when it ends, and on the next drive what went between the two (phone off the car).
 * Numbers only.
 */
public final class XfBatteryLog {

	private static final String TAG = "Battery";
	static final long EVERY_MS = 10 * 60_000L;
	private static final String PREFS = "xf_battery_log";
	private static final String K_GONE_AT = "gone_at"; // System.currentTimeMillis() when the last drive ended
	private static final String K_GONE_LEVEL = "gone_level";
	private static boolean installed;
	private static boolean connected;
	private static long startMs;
	private static int startLevel;
	private static Context app;
	private static Handler main;

	private static final Runnable sample = new Runnable() {
		@Override
		public void run() {
			if (!connected) return;
			XfLog.i(TAG, "in car " + minutes(SystemClock.elapsedRealtime() - startMs) + " min: " + now());
			main.postDelayed(this, EVERY_MS);
		}
	};

	private XfBatteryLog() {
	}

	/** Main thread; once per process. */
	public static void install(Context context) {
		if (installed) return;
		installed = true;
		app = context.getApplicationContext();
		main = new Handler(Looper.getMainLooper());
		CarLinkState.addListener(XfBatteryLog::onLinkChanged);
		onLinkChanged();
	}

	private static void onLinkChanged() {
		boolean on = CarLinkState.transport() != null;
		if (on == connected) return;
		connected = on;
		int level = level();
		SharedPreferences p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
		if (on) {
			startMs = SystemClock.elapsedRealtime();
			startLevel = level;
			long goneAt = p.getLong(K_GONE_AT, 0);
			int goneLevel = p.getInt(K_GONE_LEVEL, -1);
			String between = "";
			if (goneAt > 0 && goneLevel >= 0) {
				long min = minutes(System.currentTimeMillis() - goneAt);
				int drop = goneLevel - level;
				between = (drop < 0) ? ", since the last drive " + min + " min, charged"
						: ", since the last drive " + min + " min: -" + drop + "%" + perHour(drop, min);
			}
			XfLog.i(TAG, "car connected: " + now() + between);
			main.removeCallbacks(sample);
			main.postDelayed(sample, EVERY_MS);
		} else {
			main.removeCallbacks(sample);
			long min = minutes(SystemClock.elapsedRealtime() - startMs);
			int drop = startLevel - level;
			XfLog.i(TAG, "car gone after " + min + " min: " + now() + ", drive -" + drop + "%" + perHour(drop, min));
			p.edit().putLong(K_GONE_AT, System.currentTimeMillis()).putInt(K_GONE_LEVEL, level).apply();
		}
	}

	/** "84%, -850 mA, 33.1 C, on battery" (current as the phone reports it, negative = draining). */
	private static String now() {
		BatteryManager bm = app.getSystemService(BatteryManager.class);
		int level = level();
		long ua = (bm == null) ? Long.MIN_VALUE : bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
		Intent b = app.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
		int temp = (b == null) ? -1 : b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1);
		int plugged = (b == null) ? 0 : b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
		StringBuilder s = new StringBuilder().append(level).append('%');
		if (ua != Long.MIN_VALUE && ua != 0) s.append(", ").append(ua / 1000).append(" mA");
		if (temp > 0) s.append(", ").append(String.format(Locale.ROOT, "%.1f C", temp / 10f));
		s.append((plugged != 0) ? ", charging" : ", on battery");
		return s.toString();
	}

	private static int level() {
		BatteryManager bm = app.getSystemService(BatteryManager.class);
		return (bm == null) ? -1 : bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
	}

	private static long minutes(long ms) {
		return Math.max(0, ms / 60_000L);
	}

	private static String perHour(int drop, long min) {
		return (min < 10 || drop <= 0) ? "" : String.format(Locale.ROOT, " (%.1f%%/h)", drop * 60f / min);
	}
}
