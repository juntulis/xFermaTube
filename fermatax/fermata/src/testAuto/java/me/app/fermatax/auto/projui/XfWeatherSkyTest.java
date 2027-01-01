package me.app.fermatax.auto.projui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.time.Instant;
import java.util.TimeZone;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = me.aap.fermata.FermataApplication.class)
public class XfWeatherSkyTest {

	private static JSONArray repeat(Object value, int count) {
		JSONArray out = new JSONArray();
		for (int i = 0; i < count; i++) out.put(value);
		return out;
	}

	/** The usual answer with what the sky needs on top. */
	private static JSONObject full() throws Exception {
		JSONObject json = new JSONObject(XfWeatherTileTest.forecastJson()).put("latitude", 48.86).put("longitude", 2.35)
				.put("utc_offset_seconds", 3600);
		json.getJSONObject("hourly").put("cloud_cover", repeat(40, 24)).put("wind_speed_10m", repeat(9, 24));
		return json;
	}

	/** What the tile shows is the same whatever the extra fields are like. */
	private static XfWeather parse(JSONObject json) throws Exception {
		XfWeather w = XfWeather.parse(json.toString());
		assertEquals(3, w.degrees);
		assertEquals(5, w.hours.size());
		assertEquals("14", w.hours.get(0).hour);
		return w;
	}

	@Test
	public void readsWhatTheSkyNeeds() throws Exception {
		XfWeather w = parse(full());
		assertEquals(24, w.sky.size());
		XfSkyModel.Hour h = w.sky.get(13);
		assertEquals(3, h.code());
		assertEquals(6.5, h.temp(), 0); // not rounded
		assertEquals(.4, h.cloud(), 1e-9);
		assertEquals(.2, h.wind(), 1e-9);
		assertEquals(48.86, w.latitude, 0);
		assertEquals(2.35, w.longitude, 0);
		assertEquals(60, w.utcOffsetMin);
		assertEquals(Instant.parse("2026-12-08T23:00:00Z").toEpochMilli(), w.dayStartMs);
		assertThrows(UnsupportedOperationException.class, () -> w.sky.clear());
	}

	@Test
	public void aForecastSavedByAnOlderVersionStillHasASky() throws Exception {
		TimeZone before = TimeZone.getDefault();
		try {
			TimeZone.setDefault(TimeZone.getTimeZone("GMT+02:00"));
			XfWeather w = parse(new JSONObject(XfWeatherTileTest.forecastJson()));
			assertEquals(24, w.sky.size());
			assertEquals(.88, w.sky.get(5).cloud(), 0); // by the weather code: cloudy
			assertEquals(.25, w.sky.get(5).wind(), 0);
			assertTrue(Double.isNaN(w.latitude) && Double.isNaN(w.longitude));
			assertEquals(120, w.utcOffsetMin); // the phone's clock
			assertEquals(Instant.parse("2026-12-08T22:00:00Z").toEpochMilli(), w.dayStartMs);
		} finally {
			TimeZone.setDefault(before);
		}
	}

	@Test
	public void oddExtraFieldsDoNotSpoilTheForecast() throws Exception {
		JSONObject json = full().put("latitude", JSONObject.NULL).put("longitude", "far");
		json.getJSONObject("hourly").put("cloud_cover", new JSONArray().put(JSONObject.NULL).put(250).put("x").put(-5))
				.put("wind_speed_10m", "none");
		XfWeather w = parse(json);
		assertEquals(24, w.sky.size());
		assertEquals(.88, w.sky.get(0).cloud(), 0);
		assertEquals(1, w.sky.get(1).cloud(), 0);
		assertEquals(.88, w.sky.get(2).cloud(), 0);
		assertEquals(0, w.sky.get(3).cloud(), 0);
		assertEquals(.88, w.sky.get(23).cloud(), 0); // the array is too short
		assertEquals(.25, w.sky.get(1).wind(), 0);
		assertTrue(Double.isNaN(w.latitude) && Double.isNaN(w.longitude));

		json = full();
		json.getJSONObject("hourly").put("wind_speed_10m", repeat(90, 60));
		w = parse(json);
		assertEquals(24, w.sky.size());
		assertEquals(1, w.sky.get(0).wind(), 0);
	}

	@Test
	public void everyHourKeepsItsPlaceAroundGaps() throws Exception {
		JSONObject json = full();
		JSONArray temps = json.getJSONObject("hourly").getJSONArray("temperature_2m");
		temps.put(0, JSONObject.NULL).put(5, JSONObject.NULL).put(6, JSONObject.NULL);
		XfWeather w = parse(json);
		assertEquals(24, w.sky.size());
		assertEquals(.5, w.sky.get(0).temp(), 0);
		assertEquals(2, w.sky.get(5).temp(), 0);
		assertEquals(2, w.sky.get(6).temp(), 0);
		assertEquals(3.5, w.sky.get(7).temp(), 0);

		// An answer that starts later than midnight.
		json = full();
		JSONObject hourly = json.getJSONObject("hourly");
		for (String name : new String[]{"time", "temperature_2m", "weather_code", "is_day", "precipitation_probability"}) {
			for (int i = 0; i < 3; i++) hourly.getJSONArray(name).remove(0);
		}
		w = parse(json);
		assertEquals(24, w.sky.size());
		assertEquals(1.5, w.sky.get(0).temp(), 0);
		assertEquals(6, w.sky.get(12).temp(), 0);
		assertEquals(Instant.parse("2026-12-08T23:00:00Z").toEpochMilli(), w.dayStartMs);

		// A first hour that is no time at all: no sky, the rest as before.
		json = full();
		json.getJSONObject("hourly").getJSONArray("time").put(0, "2026-99-99T00:00");
		w = parse(json);
		assertTrue(w.sky.isEmpty());
		assertTrue(Math.abs(System.currentTimeMillis() - w.dayStartMs) <= 24 * 3600_000L);
	}
}
