package me.app.fermatax.auto.carapps;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;
import android.location.LocationManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import me.aap.fermata.projection.ProjectionLocation;
import me.aap.fermata.xf.XfLog;

/**
 * The car's GPS given to the phone as its own, as Android Auto does: while the car sends positions, they
 * replace the phone's GPS for every app (Waze beside our screen, Google Maps), so a phone lying in a pocket
 * or a cup holder navigates by the car's roof antenna and its dead reckoning.
 * <p>
 * Android lets an app do that only as the "mock location app"; the shell server gives us that for the drive
 * and takes it back (see ICarDisplayServer.setMockLocation). Safety: the phone's own GPS is back
 * {@link #STALE_MS} after the car's last position, when the car is gone, when the setting goes off, and -
 * should the app die meanwhile - when the server sees it gone or at the next start and connection
 * (the "owed" mark).
 * <p>
 * Privacy: a position is passed on and forgotten: never stored, never logged.
 */
public final class XfCarGps {
	private static final String TAG = "XfCarGps";
	private static final String GPS = LocationManager.GPS_PROVIDER;
	private static final String PREFS = "xf_car_gps_state";
	/** The right to set a test GPS was asked for and not yet given back for sure. */
	private static final String KEY_OWED = "owed";
	/** No position from the car for this long: the phone's own GPS again. */
	static final long STALE_MS = 5_000;
	/** A position that waited longer than this on its way here is not passed on. */
	static final long MAX_AGE_MS = 2_000;
	/** After a refusal (no server yet, Android said no) the next try. */
	private static final long RETRY_MS = 30_000;
	/** A car that tells no accuracy: a usual one for a car's antenna. */
	private static final float DEFAULT_ACCURACY_M = 5f;

	private static Handler handler;
	private static volatile Context app;
	/** Each car session's positions carry its number: one from the session before is dropped. */
	private static volatile int session;
	// Handler thread only:
	private static boolean allowed, feeding;
	private static long refusedUntil;
	private static int fed;
	private static final Runnable stale = () -> end("no position from the car for " + (STALE_MS / 1000) + " s");

	private XfCarGps() {
	}

	private static synchronized Handler handler() {
		if (handler == null) {
			HandlerThread t = new HandlerThread("xf-car-gps");
			t.start();
			handler = new Handler(t.getLooper());
		}
		return handler;
	}

	/** A car session's UI is up: the car's positions, if it sends any, go to the phone from now on. */
	public static void attach(Context ctx) {
		Context c = app = ctx.getApplicationContext();
		int s = ++session;
		handler().post(() -> {
			refusedUntil = 0;
			fed = 0;
			// Left from a run that died: the right is given back now that the server is here.
			if (!allowed && prefs(c).getBoolean(KEY_OWED, false) && CarDisplayClient.get().setMockLocation(false)) {
				prefs(c).edit().putBoolean(KEY_OWED, false).apply();
				XfLog.i(TAG, "test GPS right left from an earlier run given back");
			}
		});
		ProjectionLocation.sink = (lat, lon, acc, alt, speed, bearing) -> {
			long at = SystemClock.elapsedRealtimeNanos();
			handler().post(() -> feed(s, at, lat, lon, acc, alt, speed, bearing));
		};
	}

	/** The car is gone: the phone's own GPS again. */
	public static void detach() {
		session++;
		ProjectionLocation.sink = null;
		handler().post(() -> end("the car is gone"));
	}

	/** The user turned the setting off: at once. */
	public static void off() {
		handler().post(() -> end("setting off"));
	}

	private static SharedPreferences prefs(Context c) {
		return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
	}

	private static void feed(int s, long atNanos, double lat, double lon, float acc, double alt, float speed, float bearing) {
		Context c = app;
		if (c == null || s != session) return;
		if (!ProjectionLocation.wanted(c)) {
			end("setting off");
			return;
		}
		long now = SystemClock.elapsedRealtime();
		if (now < refusedUntil || !valid(lat, lon)) return;
		if (SystemClock.elapsedRealtimeNanos() - atNanos > MAX_AGE_MS * 1_000_000L) return;
		LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
		if (lm == null) return;
		try {
			if (!feeding) {
				if (!allowed) {
					// Marked before asking: whatever happens next, the right is given back some time.
					prefs(c).edit().putBoolean(KEY_OWED, true).commit();
					if (!CarDisplayClient.get().setMockLocation(true)) {
						refusedUntil = now + RETRY_MS;
						XfLog.i(TAG, "car GPS not given to the phone: the helper server did not allow it");
						// (it may have, and failed to say so)
						if (CarDisplayClient.get().setMockLocation(false)) prefs(c).edit().putBoolean(KEY_OWED, false).apply();
						return;
					}
					allowed = true;
				}
				try {
					lm.removeTestProvider(GPS);
				} catch (RuntimeException ignored) {
				}
				lm.addTestProvider(GPS, false, true, false, false, true, true, true, 1 /* POWER_LOW */, 1 /* ACCURACY_FINE */);
				lm.setTestProviderEnabled(GPS, true);
				feeding = true;
				XfLog.i(TAG, "the phone's GPS is the car's from now on");
			}
			Location l = new Location(GPS);
			l.setLatitude(lat);
			l.setLongitude(lon);
			l.setAccuracy(Float.isNaN(acc) || acc <= 0 ? DEFAULT_ACCURACY_M : acc);
			if (!Double.isNaN(alt)) l.setAltitude(alt);
			if (!Float.isNaN(speed)) l.setSpeed(Math.abs(speed));
			if (!Float.isNaN(bearing)) l.setBearing(bearing);
			l.setTime(System.currentTimeMillis());
			l.setElapsedRealtimeNanos(atNanos);
			lm.setTestProviderLocation(GPS, l);
			fed++;
			handler().removeCallbacks(stale);
			handler().postDelayed(stale, STALE_MS);
		} catch (RuntimeException e) {
			// Android refused (not the mock location app after all, a provider it won't take).
			XfLog.w(TAG, "car GPS not given to the phone: " + e.getClass().getSimpleName());
			end("refused");
			refusedUntil = SystemClock.elapsedRealtime() + RETRY_MS;
		}
	}

	/** A position a car can be at: not the 0,0 some head units send before their first fix. */
	static boolean valid(double lat, double lon) {
		if (Double.isNaN(lat) || Double.isNaN(lon)) return false;
		if (Math.abs(lat) > 90 || Math.abs(lon) > 180) return false;
		return Math.abs(lat) > 1e-4 || Math.abs(lon) > 1e-4;
	}

	/** Handler thread. Whatever was set up, even half of it, is taken down. */
	private static void end(String why) {
		handler().removeCallbacks(stale);
		if (!feeding && !allowed) return;
		Context c = app;
		try {
			LocationManager lm = (c == null) ? null : (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
			if (lm != null) lm.removeTestProvider(GPS);
		} catch (RuntimeException e) {
			if (feeding) XfLog.w(TAG, "test GPS not taken off by the app: " + e.getClass().getSimpleName());
		}
		// The server takes the test GPS off too, and the right to set one.
		boolean back = CarDisplayClient.get().setMockLocation(false);
		if (back && c != null) prefs(c).edit().putBoolean(KEY_OWED, false).apply();
		XfLog.i(TAG, "the phone's own GPS again (" + why + "): " + fed + " positions passed on, right given back " + back);
		feeding = false;
		allowed = false;
	}
}
