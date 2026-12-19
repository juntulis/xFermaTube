package me.app.fermatax.auto.projui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = me.aap.fermata.FermataApplication.class)
public class XfWeatherTileTest {

	/** A minimal Open-Meteo answer: current hour 12:00, hourly points to 23:00, two days. */
	static String forecastJson() throws Exception {
		JSONObject current = new JSONObject().put("time", "2026-12-09T12:00").put("temperature_2m", 3.4)
				.put("apparent_temperature", -1.2).put("wind_speed_10m", 14.6).put("weather_code", 61).put("is_day", 1);
		JSONArray times = new JSONArray(), temps = new JSONArray(), codes = new JSONArray(), day = new JSONArray(),
				rain = new JSONArray();
		for (int h = 0; h < 24; h++) {
			times.put(String.format("2026-12-09T%02d:00", h));
			temps.put(h / 2.0);
			codes.put(3);
			day.put(h >= 8 && h < 16 ? 1 : 0);
			rain.put(h * 2);
		}
		JSONObject hourly = new JSONObject().put("time", times).put("temperature_2m", temps).put("weather_code", codes)
				.put("is_day", day).put("precipitation_probability", rain);
		JSONObject daily = new JSONObject().put("temperature_2m_max", new JSONArray().put(5.1).put(6.6))
				.put("temperature_2m_min", new JSONArray().put(-0.4).put(1.0)).put("weather_code", new JSONArray().put(61).put(0));
		return new JSONObject().put("current", current).put("hourly", hourly).put("daily", daily).toString();
	}

	private static List<String> texts(View v) {
		List<String> out = new ArrayList<>();
		if (v instanceof TextView t && v.getVisibility() != View.GONE) out.add(t.getText().toString());
		if (v instanceof ViewGroup g) for (int i = 0; i < g.getChildCount(); i++) out.addAll(texts(g.getChildAt(i)));
		return out;
	}

	private static boolean contains(View v, String part) {
		for (String t : texts(v)) if (t.contains(part)) return true;
		return false;
	}

	@Test
	public void parsesTheForecast() throws Exception {
		XfWeather w = XfWeather.parse(forecastJson());
		assertEquals(3, w.degrees);
		assertEquals(-1, w.feelsLike);
		assertEquals(XfWeather.Kind.RAIN, w.kind);
		assertEquals(24, w.precipitation);
		assertEquals(5, w.hours.size());
		assertEquals("14", w.hours.get(0).hour); // two hours ahead, shown as the hour only
		assertEquals(XfWeather.Kind.CLEAR, w.tomorrow.kind);
	}

	@Test
	public void keepsAForecastAfterAFailedRefreshForTwoHours() {
		assertFalse(XfWeather.isStale(XfWeather.REFRESH_MS));
		assertTrue(XfWeather.isStale(XfWeather.STALE_AFTER_MS + 1));
		assertTrue(XfWeather.keep(XfWeather.REFRESH_MS + 1));
		assertTrue(XfWeather.keep(XfWeather.MAX_AGE_MS));
		assertFalse(XfWeather.keep(XfWeather.MAX_AGE_MS + 1));
	}

	@Test
	public void noPermissionAndNoForecastAreDifferentVisibleStates() {
		Context c = RuntimeEnvironment.getApplication();
		XfProjWeatherTile tile = new XfProjWeatherTile(c);
		assertEquals(View.GONE, tile.getVisibility());

		tile.setForecast(null, XfWeather.Status.NO_PERMISSION);
		assertEquals(View.VISIBLE, tile.getVisibility());
		assertTrue(contains(tile, "needs location access"));

		tile.setForecast(null, XfWeather.Status.UNAVAILABLE);
		assertEquals(View.VISIBLE, tile.getVisibility());
		assertTrue(contains(tile, "couldn't update"));
		assertFalse(contains(tile, "location access"));
		assertTrue(tile.compactWidth() > 0);
	}

	@Test
	public void anOldForecastSaysWhenItWasUpdated() throws Exception {
		Context c = RuntimeEnvironment.getApplication();
		XfProjWeatherTile tile = new XfProjWeatherTile(c);
		XfWeather w = XfWeather.parse(forecastJson());
		tile.setForecast(w, XfWeather.Status.READY);
		assertEquals(View.VISIBLE, tile.getVisibility());
		assertTrue(contains(tile, "3°"));
		assertTrue(contains(tile, "Rain 24%"));
		assertFalse(contains(tile, "Updated"));

		// A refresh failed: the same forecast comes back, now older than one refresh.
		ShadowSystemClock.advanceBy(Duration.ofMillis(XfWeather.STALE_AFTER_MS + 1000));
		assertTrue(w.ageMs() > XfWeather.STALE_AFTER_MS);
		tile.setForecast(w, XfWeather.Status.READY);
		assertTrue(contains(tile, "Updated"));
		assertTrue(contains(tile, "3°"));
		assertTrue(SystemClock.elapsedRealtime() > 0);
	}

	@Test
	public void aReadyStatusWithoutAForecastIsUnavailable() {
		XfProjWeatherTile tile = new XfProjWeatherTile(RuntimeEnvironment.getApplication());
		tile.setForecast(null, XfWeather.Status.READY);
		assertTrue(contains(tile, "couldn't update"));
	}
}
