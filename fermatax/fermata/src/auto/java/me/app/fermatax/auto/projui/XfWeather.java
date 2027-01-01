package me.app.fermatax.auto.projui;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

final class XfWeather {
	private static final Executor WORKER = Executors.newSingleThreadExecutor();
	private static final Handler MAIN = new Handler(Looper.getMainLooper());
	/** A good forecast is refreshed this often; a failed attempt is retried after RETRY_MS. */
	static final long REFRESH_MS = 15 * 60_000L, RETRY_MS = 60_000L;
	/** Older than one refresh (plus a minute of slack): the tile says when it was updated. */
	static final long STALE_AFTER_MS = REFRESH_MS + 60_000L;
	/** A forecast older than this is dropped, even when no new one could be fetched (may be another town). */
	static final long MAX_AGE_MS = 3 * 3600_000L;
	private static final long DAY_MS = 24 * 3600_000L;
	private static final String CACHE_PREFS = "xf_weather_cache";
	// Only the worker writes these; the main thread reads nextFetch to schedule the next refresh.
	// Failed attempts also get a cooldown.
	private static volatile long nextFetch;
	@Nullable private static volatile XfWeather cached;

	/** Milliseconds until a refresh would really fetch again (0 = now). */
	static long untilNextFetch() {
		return Math.max(0, nextFetch - SystemClock.elapsedRealtime());
	}

	/**
	 * The last forecast fetched or restored, however old (see {@link #ageMs}); null before the first one.
	 * For the light / night colours: its {@link #day} says whether the sun is up.
	 */
	@Nullable
	static XfWeather latest() {
		return cached;
	}

	/** Why there is (or isn't) a forecast. */
	enum Status {
		/** A forecast (possibly stale, see {@link #stale()}). */
		READY,
		/** The app has no location permission: no forecast is attempted. */
		NO_PERMISSION,
		/** No forecast yet and none could be fetched (no location fix, no network, a server error). */
		UNAVAILABLE
	}

	interface Callback {
		/** weather is non-null only with {@link Status#READY}. */
		void accept(@Nullable XfWeather weather, @NonNull Status status);
	}

	enum Kind {
		CLEAR("Clear"), PARTLY_CLOUDY("Partly cloudy"), CLOUDY("Cloudy"), FOG("Fog"),
		DRIZZLE("Drizzle"), RAIN("Rain"), SNOW("Snow"), SHOWERS("Showers"), THUNDER("Thunder");

		final String label;

		Kind(String label) { this.label = label; }

		static Kind fromCode(int code) {
			switch (code) {
				case 0: case 1: return CLEAR;
				case 2: return PARTLY_CLOUDY;
				case 3: return CLOUDY;
				case 45: case 48: return FOG;
				case 51: case 53: case 55: case 56: case 57: return DRIZZLE;
				case 61: case 63: case 65: case 66: case 67: return RAIN;
				case 71: case 73: case 75: case 77: case 85: case 86: return SNOW;
				case 80: case 81: case 82: return SHOWERS;
				case 95: case 96: case 99: return THUNDER;
				default: return CLOUDY;
			}
		}
	}

	static final class Hour {
		final String hour;
		final long degrees;
		final Kind kind;
		final boolean day;

		Hour(JSONObject hourly, int index) throws JSONException {
			String time = hourly.getJSONArray("time").getString(index);
			hour = hourOf(time).substring(11);
			degrees = rounded(hourly.getJSONArray("temperature_2m").getDouble(index));
			kind = Kind.fromCode(hourly.getJSONArray("weather_code").getInt(index));
			day = hourly.getJSONArray("is_day").getInt(index) == 1;
		}
	}

	static final class Tomorrow {
		final long max, min;
		final Kind kind;

		Tomorrow(JSONObject daily) throws JSONException {
			max = rounded(daily.getJSONArray("temperature_2m_max").getDouble(1));
			min = rounded(daily.getJSONArray("temperature_2m_min").getDouble(1));
			kind = Kind.fromCode(daily.getJSONArray("weather_code").getInt(1));
		}
	}

	final long degrees, feelsLike, windKmh, todayMax, todayMin;
	final int precipitation;
	final Kind kind;
	final boolean day;
	final List<Hour> hours;
	final Tomorrow tomorrow;
	/** Every hour from the first day's 00:00 on, for the sky ({@link XfSkyModel}); empty when it can't be told. */
	final List<XfSkyModel.Hour> sky;
	/** The forecast's place, NaN when the answer doesn't tell. Never logged. */
	final double latitude, longitude;
	/** The forecast place's clock, and when its first day began (epoch ms). */
	final int utcOffsetMin;
	final long dayStartMs;
	/** The town the forecast is for (from the phone's geocoder), null when unknown. Never logged. */
	@Nullable String place;
	/** When it was fetched: wall clock (for "Updated 14:05") and elapsed realtime (for its age). */
	final long updatedAt, fetchedElapsed;

	/** Parses an Open-Meteo answer (package-private for tests). */
	static XfWeather parse(String json) throws JSONException {
		return new XfWeather(new JSONObject(json), System.currentTimeMillis(), SystemClock.elapsedRealtime());
	}

	/** Milliseconds since the forecast was fetched. */
	long ageMs() {
		return SystemClock.elapsedRealtime() - fetchedElapsed;
	}

	/** Older than one refresh: a refresh failed (or none was due yet while hidden), show when it was updated. */
	boolean stale() {
		return isStale(ageMs());
	}

	static boolean isStale(long ageMs) {
		return ageMs > STALE_AFTER_MS;
	}

	/** Whether a forecast of this age may still be shown after a failed refresh. */
	static boolean keep(long ageMs) {
		return ageMs <= MAX_AGE_MS;
	}

	private XfWeather(JSONObject forecast, long updatedAt, long fetchedElapsed) throws JSONException {
		this.updatedAt = updatedAt;
		this.fetchedElapsed = fetchedElapsed;
		JSONObject current = forecast.getJSONObject("current");
		degrees = rounded(current.getDouble("temperature_2m"));
		feelsLike = rounded(current.getDouble("apparent_temperature"));
		windKmh = rounded(current.getDouble("wind_speed_10m"));
		kind = Kind.fromCode(current.getInt("weather_code"));
		day = current.getInt("is_day") == 1;
		JSONObject daily = forecast.getJSONObject("daily");
		todayMax = rounded(daily.getJSONArray("temperature_2m_max").getDouble(0));
		todayMin = rounded(daily.getJSONArray("temperature_2m_min").getDouble(0));
		tomorrow = new Tomorrow(daily);

		JSONObject hourly = forecast.getJSONObject("hourly");
		JSONArray times = hourly.getJSONArray("time");
		String now = hourOf(current.getString("time"));
		int i = 0;
		while (i < times.length() && !hourOf(times.getString(i)).equals(now)) i++;
		if (i == times.length()) throw new JSONException("Missing current forecast hour");
		precipitation = hourly.getJSONArray("precipitation_probability").getInt(i);
		List<Hour> points = new ArrayList<>(5);
		for (int offset = 2; offset <= 10; offset += 2) points.add(new Hour(hourly, i + offset));
		hours = Collections.unmodifiableList(points);

		// Only the sky needs these: a forecast saved by an older version, or an odd answer, still shows without them.
		latitude = finite(forecast.optDouble("latitude"));
		longitude = finite(forecast.optDouble("longitude"));
		double offset = finite(forecast.optDouble("utc_offset_seconds"));
		utcOffsetMin = (int) Math.round(Double.isNaN(offset)
				? TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000d : offset / 60);
		long offsetMs = utcOffsetMin * 60_000L, day0;
		List<XfSkyModel.Hour> all;
		try {
			LocalDateTime first = LocalDateTime.parse(times.getString(0));
			day0 = first.toLocalDate().toEpochDay();
			all = sky(hourly, times.length(), first.getHour());
		} catch (DateTimeParseException invalid) {
			day0 = Math.floorDiv(updatedAt + offsetMs, DAY_MS);
			all = Collections.emptyList();
		}
		dayStartMs = day0 * DAY_MS - offsetMs;
		sky = Collections.unmodifiableList(all);
	}

	/** missing: hours of the first day before the first one of the answer. */
	private static List<XfSkyModel.Hour> sky(JSONObject hourly, int count, int missing) {
		JSONArray codes = hourly.optJSONArray("weather_code"), temps = hourly.optJSONArray("temperature_2m"),
				clouds = hourly.optJSONArray("cloud_cover"), winds = hourly.optJSONArray("wind_speed_10m");
		List<XfSkyModel.Hour> out = new ArrayList<>(count + missing);
		for (int i = 0; i < count; i++) {
			double code = value(codes, i), temp = value(temps, i), cloud = value(clouds, i), wind = value(winds, i);
			if (Double.isNaN(code) || Double.isNaN(temp)) {
				missing++;
				continue;
			}
			XfSkyModel.Hour hour = new XfSkyModel.Hour((int) code, temp,
					Double.isNaN(cloud) ? XfSkyModel.cover((int) code) : Math.max(0, Math.min(1, cloud / 100)),
					Double.isNaN(wind) ? .25 : Math.max(0, Math.min(1, wind / 45)));
			// A gap repeats the hour before it (at the start: the one after), so each hour keeps its place.
			XfSkyModel.Hour gap = out.isEmpty() ? hour : out.get(out.size() - 1);
			for (; missing > 0; missing--) out.add(gap);
			out.add(hour);
		}
		return out;
	}

	/** NaN when the array or this value is missing. */
	private static double value(@Nullable JSONArray values, int i) {
		return values == null ? Double.NaN : finite(values.optDouble(i));
	}

	private static double finite(double value) {
		return Double.isInfinite(value) ? Double.NaN : value;
	}

	// Both timestamps are local ISO 8601 strings from the same timezone=auto response.
	private static String hourOf(String time) throws JSONException {
		if (time.length() < 13 || time.charAt(10) != 'T') throw new JSONException("Invalid forecast time");
		return time.substring(0, 13);
	}

	private static long rounded(double value) throws JSONException {
		if (Double.isNaN(value) || Double.isInfinite(value)) throw new JSONException("Invalid weather value");
		return Math.round(value);
	}

	static void load(Context context, Callback callback) {
		Context app = context.getApplicationContext();
		// The worker may wait on the network for a while: don't keep the caller's views alive meanwhile.
		WeakReference<Callback> ref = new WeakReference<>(callback);
		WORKER.execute(() -> {
			Status status;
			XfWeather result = null;
			if (app == null) status = Status.UNAVAILABLE;
			else if (!permitted(app)) {
				// Permission taken away: forget where we were, and fetch at once when it comes back.
				cached = null;
				nextFetch = 0;
				app.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE).edit().clear().apply();
				status = Status.NO_PERMISSION;
			} else {
				SharedPreferences prefs = app.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE);
				if (nextFetch == 0) {
					cached = restore(prefs);
					if (cached != null) deliver(ref, cached, Status.READY);
				}
				result = read(app, prefs);
				status = result == null ? Status.UNAVAILABLE : Status.READY;
			}
			deliver(ref, result, status);
		});
	}

	private static void deliver(WeakReference<Callback> ref, @Nullable XfWeather weather, Status status) {
		MAIN.post(() -> {
			Callback c = ref.get();
			if (c != null) c.accept(weather, status);
		});
	}

	@Nullable
	private static XfWeather restore(SharedPreferences prefs) {
		try {
			long updated = prefs.getLong("updated", 0);
			long age = System.currentTimeMillis() - updated;
			if (updated <= 0 || age < 0 || age >= MAX_AGE_MS) return null;
			String json = prefs.getString("forecast", null);
			if (json == null) return null;
			XfWeather weather = new XfWeather(new JSONObject(json), updated, SystemClock.elapsedRealtime() - age);
			weather.place = prefs.getString("place", null);
			return weather;
		} catch (JSONException | ClassCastException invalid) {
			prefs.edit().clear().apply();
			return null;
		}
	}

	private static boolean permitted(Context app) {
		return app.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
				|| app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
	}

	/**
	 * The forecast to show: the cached one while it is fresh, otherwise a new one. When the refresh
	 * fails (tunnel, no fix, server error) the last good forecast stays until it is {@link #MAX_AGE_MS}
	 * old; the caller shows its age.
	 */
	@Nullable
	private static XfWeather read(Context app, SharedPreferences prefs) {
		if (SystemClock.elapsedRealtime() < nextFetch) return usable();
		boolean fetched = false;
		try {
			LocationManager lm = (LocationManager) app.getSystemService(Context.LOCATION_SERVICE);
			if (lm == null) return usable();
			List<String> enabled = lm.getProviders(true);
			Location newest = null;
			for (String provider : new String[]{"network", "fused", "gps", "passive"}) {
				if (!enabled.contains(provider)) continue;
				Location fix;
				try {
					fix = lm.getLastKnownLocation(provider);
				} catch (SecurityException | IllegalArgumentException unavailable) {
					continue; // Other providers may still be accessible with coarse permission.
				}
				if (fix != null && (newest == null || fix.getElapsedRealtimeNanos() > newest.getElapsedRealtimeNanos())) {
					newest = fix;
				}
			}
			// Nothing remembered (or hours old): ask the phone once for a fresh approximate fix (8 s at most).
			if (newest == null || SystemClock.elapsedRealtimeNanos() - newest.getElapsedRealtimeNanos()
					>= TimeUnit.HOURS.toNanos(3)) {
				Location fresh = current(lm, enabled);
				if (fresh != null) newest = fresh;
				// A fix from days ago may be another town: better no weather than the wrong one.
				else if (newest != null && SystemClock.elapsedRealtimeNanos() - newest.getElapsedRealtimeNanos()
						> 24 * 3600_000_000_000L) newest = null;
			}
			if (newest != null) {
				String json = fetch(newest);
				XfWeather fresh = parse(json);
				float lat = (float) newest.getLatitude(), lon = (float) newest.getLongitude();
				SharedPreferences.Editor entry = prefs.edit().putString("forecast", json)
						.putLong("updated", fresh.updatedAt).putFloat("latitude", lat).putFloat("longitude", lon);
				fresh.place = nearbyPlace(prefs, newest);
				if (fresh.place == null) {
					fresh.place = place(app, newest);
					entry.putString("place", fresh.place).putFloat("placeLat", lat).putFloat("placeLon", lon);
				}
				entry.apply();
				cached = fresh;
				fetched = true;
			}
		} catch (IOException | JSONException | RuntimeException unavailable) {
			// Keep the last good forecast (checked for age below); the tile shows when it was updated.
		} finally {
			// After a failure try again soon (location may come on, the tunnel ends), otherwise every 15 minutes.
			nextFetch = SystemClock.elapsedRealtime() + (fetched ? REFRESH_MS : RETRY_MS);
		}
		// Checked again: waiting for a fix or the network can take the old forecast past its limit.
		return usable();
	}

	/** The cached forecast if it is still young enough to show; drops it otherwise. */
	@Nullable
	private static XfWeather usable() {
		XfWeather c = cached;
		if (c != null && !keep(c.ageMs())) cached = c = null;
		return c;
	}

	/** Wait up to eight seconds across all providers. */
	@Nullable
	private static Location current(LocationManager lm, List<String> enabled) {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null;
		long deadline = SystemClock.elapsedRealtime() + 8000;
		for (String provider : new String[]{"network", "fused"}) {
			if (!enabled.contains(provider)) continue;
			if (SystemClock.elapsedRealtime() >= deadline) break;
			CountDownLatch done = new CountDownLatch(1);
			Location[] fix = new Location[1];
			CancellationSignal cancel = new CancellationSignal();
			try {
				lm.getCurrentLocation(provider, cancel, Runnable::run, l -> {
					fix[0] = l;
					done.countDown();
				});
				if (!done.await(deadline - SystemClock.elapsedRealtime(), TimeUnit.MILLISECONDS)) {
					cancel.cancel();
					return null;
				}
			} catch (SecurityException | IllegalArgumentException unavailable) {
				continue;
			} catch (InterruptedException e) {
				cancel.cancel();
				Thread.currentThread().interrupt();
				return null;
			}
			if (fix[0] != null) return fix[0];
		}
		return null;
	}

	@Nullable
	private static String nearbyPlace(SharedPreferences prefs, Location fix) {
		// Compare with the actual lookup, not successive nearby fixes: the name must not drift.
		String name = prefs.getString("place", null);
		if (name == null || !prefs.contains("placeLat") || !prefs.contains("placeLon")) return null;
		float[] distance = new float[1];
		Location.distanceBetween(prefs.getFloat("placeLat", 0), prefs.getFloat("placeLon", 0),
				fix.getLatitude(), fix.getLongitude(), distance);
		return distance[0] <= 2000 ? name : null;
	}

	/** The fix's town by the phone's own geocoder (same 2-decimal rounding as the forecast); null if it can't tell. */
	@Nullable
	@SuppressWarnings("deprecation") // the blocking call is fine here: the worker thread
	private static String place(Context app, Location fix) {
		if (!Geocoder.isPresent()) return null;
		try {
			double lat = Math.round(fix.getLatitude() * 100) / 100d, lon = Math.round(fix.getLongitude() * 100) / 100d;
			List<Address> found = new Geocoder(app, Locale.getDefault()).getFromLocation(lat, lon, 1);
			if (found == null || found.isEmpty()) return null;
			Address a = found.get(0);
			for (String name : new String[]{a.getLocality(), a.getSubAdminArea(), a.getAdminArea()}) {
				if (name != null && !name.trim().isEmpty()) return name.trim();
			}
		} catch (IOException | RuntimeException unavailable) {
			// No network or no geocoder service: the forecast shows without a place.
		}
		return null;
	}

	private static String fetch(Location fix) throws IOException {
		URL url = new URL(String.format(Locale.US, "https://api.open-meteo.com/v1/forecast"
				+ "?latitude=%.2f&longitude=%.2f&current=temperature_2m,apparent_temperature,weather_code,is_day,wind_speed_10m"
				+ "&hourly=temperature_2m,weather_code,is_day,precipitation_probability,cloud_cover,wind_speed_10m"
				+ "&daily=weather_code,temperature_2m_max,temperature_2m_min&forecast_days=2&timezone=auto",
				fix.getLatitude(), fix.getLongitude()));
		HttpURLConnection connection = (HttpURLConnection) url.openConnection();
		try {
			connection.setConnectTimeout(8000);
			connection.setReadTimeout(8000);
			connection.setUseCaches(false);
			connection.setInstanceFollowRedirects(false);
			if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) throw new IOException("Weather unavailable");
			try (BufferedReader in = new BufferedReader(new InputStreamReader(connection.getInputStream(),
					StandardCharsets.UTF_8))) {
				StringBuilder json = new StringBuilder();
				char[] buf = new char[2048];
				for (int n; (n = in.read(buf)) != -1; ) {
					if (json.length() + n > 32 * 1024) throw new IOException("Weather answer too big");
					json.append(buf, 0, n);
				}
				return json.toString();
			}
		} finally {
			connection.disconnect();
		}
	}

	static final class Icon extends Drawable {
		private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final Path path = new Path();

		Icon(Kind kind, boolean day, int color) {
			paint.setColor(color);
			paint.setStyle(Paint.Style.STROKE);
			paint.setStrokeWidth(1.8f);
			paint.setStrokeCap(Paint.Cap.ROUND);
			paint.setStrokeJoin(Paint.Join.ROUND);
			if (kind == Kind.CLEAR) {
				if (day) {
					path.addCircle(12, 12, 4.5f, Path.Direction.CW);
					for (int i = 0; i < 8; i++) {
						float x = (float) Math.cos(i * Math.PI / 4), y = (float) Math.sin(i * Math.PI / 4);
						line(12 + 7 * x, 12 + 7 * y, 12 + 10 * x, 12 + 10 * y);
					}
				} else {
					path.moveTo(14, 3);
					path.cubicTo(2, 1, 0, 20, 13, 21);
					path.quadTo(19, 21, 22, 16);
					path.cubicTo(13, 19, 7, 9, 14, 3);
					path.close();
				}
				return;
			}
			path.moveTo(7, 15);
			path.cubicTo(1, 15, 1, 7, 7, 7);
			path.cubicTo(9, 1, 17, 2, 18, 8);
			path.cubicTo(24, 8, 24, 15, 18, 15);
			path.close();
			switch (kind) {
				case PARTLY_CLOUDY:
					path.moveTo(16, 5);
					path.cubicTo(17, 0, 24, 2, 21, 8);
					break;
				case FOG:
					line(3, 18, 17, 18);
					line(7, 21, 21, 21);
					break;
				case DRIZZLE: case RAIN: case SHOWERS:
					int length = kind == Kind.DRIZZLE ? 1 : 4;
					line(8, 18, 7, 18 + length);
					line(15, 18, 14, 18 + length);
					if (kind == Kind.SHOWERS) line(20, 18, 19, 22);
					break;
				case SNOW:
					for (int x = 6; x <= 18; x += 6) path.addCircle(x, x == 12 ? 21 : 18, .8f, Path.Direction.CW);
					break;
				case THUNDER:
					line(13, 15, 9, 19);
					path.lineTo(14, 19);
					path.lineTo(10, 23);
					break;
			}
		}

		private void line(float x, float y, float endX, float endY) {
			path.moveTo(x, y);
			path.lineTo(endX, endY);
		}

		@Override
		public void draw(Canvas canvas) {
			Rect b = getBounds();
			int save = canvas.save();
			canvas.translate(b.left, b.top);
			canvas.scale(b.width() / 24f, b.height() / 24f);
			canvas.drawPath(path, paint);
			canvas.restoreToCount(save);
		}

		@Override
		public void setAlpha(int alpha) {
			paint.setAlpha(alpha);
			invalidateSelf();
		}

		@Override
		public void setColorFilter(ColorFilter filter) {
			paint.setColorFilter(filter);
			invalidateSelf();
		}

		@Override
		public int getOpacity() { return PixelFormat.TRANSLUCENT; }
	}
}
