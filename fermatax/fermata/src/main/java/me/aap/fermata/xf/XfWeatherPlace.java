package me.aap.fermata.xf;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Weather on the car screen for a typed city instead of the phone's location ("Use a city instead"): no location
 * permission is needed then. The place is looked up once (the phone's geocoder, else Open-Meteo's geocoding, the
 * same service the forecast comes from) and only its name and coordinates rounded to 2 decimals (about 1 km) are
 * kept. Neither the typed text, the name nor the coordinates are ever logged.
 * <p>
 * The car dashboard's weather reads {@link #city(Context)}: a fix to use instead of the phone's location, or null to
 * follow the car.
 */
public final class XfWeatherPlace {
	private static final String PREFS = "xf_weather";
	private static final String NAME = "city_name";
	private static final String LAT = "city_lat";
	private static final String LON = "city_lon";
	/** The provider name of the {@link #city} fix. */
	public static final String PROVIDER = "xf_city";
	private static final int MAX_RESULTS = 5;
	private static final int MAX_ANSWER = 64 * 1024;

	/** A place the lookup found: what the driver picks from, and what is stored. */
	public static final class Found {
		/** Short name shown on the car screen ("Vilnius"). */
		public final String name;
		/** Name with region and country, to tell places of the same name apart in the list. */
		public final String label;
		public final double lat, lon;

		public Found(String name, String label, double lat, double lon) {
			this.name = name;
			this.label = label;
			this.lat = round2(lat);
			this.lon = round2(lon);
		}
	}

	private XfWeatherPlace() {
	}

	/** About 1 km: enough for a forecast, not enough to tell a street. */
	public static double round2(double v) {
		return Math.round(v * 100d) / 100d;
	}

	public static boolean hasCity(Context ctx) {
		return city(ctx) != null;
	}

	/** The chosen city as a fix (coordinates rounded to 2 decimals), null when the weather follows the car. */
	@Nullable
	public static Location city(Context ctx) {
		SharedPreferences p = prefs(ctx);
		String name = p.getString(NAME, null);
		String lat = p.getString(LAT, null), lon = p.getString(LON, null);
		if ((name == null) || (lat == null) || (lon == null)) return null;
		try {
			double la = round2(Double.parseDouble(lat)), lo = round2(Double.parseDouble(lon));
			if (!valid(la, lo)) return null;
			Location l = new Location(PROVIDER);
			l.setLatitude(la);
			l.setLongitude(lo);
			return l;
		} catch (NumberFormatException ex) {
			return null;
		}
	}

	/** The chosen city's short name (for the car screen and Settings only: never log it), null when none. */
	@Nullable
	public static String cityName(Context ctx) {
		return hasCity(ctx) ? prefs(ctx).getString(NAME, null) : null;
	}

	public static void setCity(Context ctx, Found f) {
		prefs(ctx).edit().putString(NAME, f.name).putString(LAT, Double.toString(f.lat))
				.putString(LON, Double.toString(f.lon)).apply();
		XfLog.add("car", "weather: a typed city is used");
	}

	/** Back to following the car (the phone's location). */
	public static void clearCity(Context ctx) {
		if (!prefs(ctx).contains(NAME)) return;
		prefs(ctx).edit().remove(NAME).remove(LAT).remove(LON).apply();
		XfLog.add("car", "weather: follows the car");
	}

	static boolean valid(double lat, double lon) {
		return !Double.isNaN(lat) && !Double.isNaN(lon) && (lat >= -90) && (lat <= 90) && (lon >= -180) && (lon <= 180);
	}

	// ---- Lookup (worker thread) ----

	/**
	 * Places matching the typed text, best first, at most 5, without duplicates. The phone's geocoder first; when it
	 * is missing, fails or finds nothing, Open-Meteo's geocoding. Empty when nothing is found.
	 *
	 * @throws IOException when neither could be asked (no network)
	 */
	@WorkerThread
	public static List<Found> lookup(Context ctx, String typed) throws IOException {
		String q = (typed == null) ? "" : typed.trim();
		if (q.isEmpty()) return new ArrayList<>();
		IOException failure = null;
		if (Geocoder.isPresent()) {
			try {
				List<Found> found = fromAddresses(geocoder(ctx, q));
				if (!found.isEmpty()) return found;
			} catch (IOException ex) {
				failure = ex;
			} catch (RuntimeException ignored) {
				// a broken geocoder service: try Open-Meteo
			}
		}
		try {
			return parseOpenMeteo(openMeteo(q));
		} catch (IOException ex) {
			// A fixed message: the original may quote the query or the URL with it
			throw new IOException(((failure != null) ? "Geocoder: " + failure.getClass().getSimpleName() :
					"Lookup: " + ex.getClass().getSimpleName()));
		} catch (JSONException ex) {
			throw new IOException("Unexpected answer");
		}
	}

	@SuppressWarnings("deprecation") // the blocking call is fine here: the worker thread
	private static List<Address> geocoder(Context ctx, String q) throws IOException {
		List<Address> a = new Geocoder(ctx.getApplicationContext(), Locale.getDefault()).getFromLocationName(q, MAX_RESULTS);
		return (a == null) ? new ArrayList<>() : a;
	}

	static List<Found> fromAddresses(List<Address> addresses) {
		Map<String, Found> out = new LinkedHashMap<>();
		for (Address a : addresses) {
			if ((a == null) || !a.hasLatitude() || !a.hasLongitude()) continue;
			String name = first(a.getLocality(), a.getSubAdminArea(), a.getFeatureName(), a.getAdminArea());
			if (name == null) continue;
			add(out, name, label(name, a.getAdminArea(), a.getCountryName()), a.getLatitude(), a.getLongitude());
		}
		return new ArrayList<>(out.values());
	}

	private static String openMeteo(String q) throws IOException {
		String lang = Locale.getDefault().getLanguage();
		URL url = new URL("https://geocoding-api.open-meteo.com/v1/search?count=" + MAX_RESULTS + "&format=json&language="
				+ (lang.matches("[a-z]{2}") ? lang : "en") + "&name=" + URLEncoder.encode(q, "UTF-8"));
		HttpURLConnection c = (HttpURLConnection) url.openConnection();
		try {
			c.setConnectTimeout(8000);
			c.setReadTimeout(8000);
			c.setUseCaches(false);
			c.setInstanceFollowRedirects(false);
			if (c.getResponseCode() != HttpURLConnection.HTTP_OK) throw new IOException("Lookup unavailable");
			try (BufferedReader in = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
				StringBuilder b = new StringBuilder();
				char[] buf = new char[2048];
				for (int n; (n = in.read(buf)) != -1; ) {
					if (b.length() + n > MAX_ANSWER) throw new IOException("Answer too big");
					b.append(buf, 0, n);
				}
				return b.toString();
			}
		} finally {
			c.disconnect();
		}
	}

	/** Open-Meteo geocoding answer ({"results":[{"name","latitude","longitude","admin1","country"}]}); no results: empty. */
	static List<Found> parseOpenMeteo(String json) throws JSONException {
		Map<String, Found> out = new LinkedHashMap<>();
		JSONArray results = new JSONObject(json).optJSONArray("results");
		if (results == null) return new ArrayList<>();
		for (int i = 0; i < results.length(); i++) {
			JSONObject r = results.optJSONObject(i);
			if ((r == null) || !r.has("latitude") || !r.has("longitude")) continue;
			String name = blankToNull(r.optString("name", null));
			if (name == null) continue;
			add(out, name, label(name, blankToNull(r.optString("admin1", null)),
					blankToNull(r.optString("country", null))), r.getDouble("latitude"), r.getDouble("longitude"));
		}
		return new ArrayList<>(out.values());
	}

	private static void add(Map<String, Found> out, String name, String label, double lat, double lon) {
		if (!valid(lat, lon) || (out.size() >= MAX_RESULTS)) return;
		Found f = new Found(name, label, lat, lon);
		out.putIfAbsent(label.toLowerCase(Locale.ROOT), f);
	}

	static String label(@NonNull String name, @Nullable String region, @Nullable String country) {
		// Whole parts only: "France" is not dropped because of "Île-de-France"
		List<String> parts = new ArrayList<>();
		parts.add(name);
		for (String part : new String[]{region, country}) {
			if (part == null) continue;
			boolean dup = false;
			for (String p : parts) dup |= p.equalsIgnoreCase(part);
			if (!dup) parts.add(part);
		}
		return String.join(", ", parts);
	}

	@Nullable
	private static String first(String... names) {
		for (String n : names) {
			n = blankToNull(n);
			if (n != null) return n;
		}
		return null;
	}

	@Nullable
	private static String blankToNull(@Nullable String s) {
		if (s == null) return null;
		s = s.trim();
		return s.isEmpty() ? null : s;
	}

	private static SharedPreferences prefs(Context ctx) {
		return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
	}
}
