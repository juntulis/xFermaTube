package me.aap.fermata.xf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.location.Location;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.List;

/** The typed weather city: rounding, the Open-Meteo answer, labels and what is stored. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = XfInstallFixTest.TestApp.class)
public class XfWeatherPlaceTest {
	private Context ctx;

	@Before
	public void setUp() {
		ctx = RuntimeEnvironment.getApplication();
		XfWeatherPlace.clearCity(ctx);
	}

	@Test
	public void coordinatesAreRoundedToTwoDecimals() {
		assertEquals(54.69, XfWeatherPlace.round2(54.68716), 0);
		assertEquals(-25.28, XfWeatherPlace.round2(-25.27981), 0);
		XfWeatherPlace.Found f = new XfWeatherPlace.Found("Vilnius", "Vilnius, Lithuania", 54.68716, 25.27981);
		assertEquals(54.69, f.lat, 0);
		assertEquals(25.28, f.lon, 0);
	}

	@Test
	public void openMeteoAnswerIsParsedDeduplicatedAndCapped() throws Exception {
		String json = "{\"results\":[" +
				"{\"name\":\"Vilnius\",\"latitude\":54.68916,\"longitude\":25.2798,\"admin1\":\"Vilnius\",\"country\":\"Lithuania\"}," +
				"{\"name\":\"Vilnius\",\"latitude\":54.7,\"longitude\":25.3,\"admin1\":\"Vilnius\",\"country\":\"Lithuania\"}," +
				"{\"name\":\"Paris\",\"latitude\":48.85341,\"longitude\":2.3488,\"admin1\":\"Île-de-France\",\"country\":\"France\"}," +
				"{\"name\":\"Paris\",\"latitude\":33.66094,\"longitude\":-95.55551,\"admin1\":\"Texas\",\"country\":\"United States\"}," +
				"{\"name\":\"\",\"latitude\":1,\"longitude\":1}," +
				"{\"name\":\"Nowhere\",\"latitude\":91,\"longitude\":1}," +
				"{\"name\":\"NoCoords\"}," +
				"{\"name\":\"A\",\"latitude\":1,\"longitude\":1}," +
				"{\"name\":\"B\",\"latitude\":2,\"longitude\":2}," +
				"{\"name\":\"C\",\"latitude\":3,\"longitude\":3}]}";
		List<XfWeatherPlace.Found> found = XfWeatherPlace.parseOpenMeteo(json);
		assertEquals(5, found.size());
		assertEquals("Vilnius, Lithuania", found.get(0).label);
		assertEquals(54.69, found.get(0).lat, 0);
		assertEquals("Paris, Île-de-France, France", found.get(1).label);
		assertEquals("Paris, Texas, United States", found.get(2).label);
		assertEquals("A", found.get(3).name);
		assertEquals("B", found.get(4).name);

		assertTrue(XfWeatherPlace.parseOpenMeteo("{}").isEmpty());
		assertTrue(XfWeatherPlace.parseOpenMeteo("{\"generationtime_ms\":0.5}").isEmpty());
	}

	@Test
	public void labelSkipsPartsAlreadyInIt() {
		assertEquals("Kaunas, Lithuania", XfWeatherPlace.label("Kaunas", null, "Lithuania"));
		assertEquals("Kaunas, Kaunas County, Lithuania", XfWeatherPlace.label("Kaunas", "Kaunas County", "Lithuania"));
		assertEquals("Monaco", XfWeatherPlace.label("Monaco", "Monaco", "Monaco"));
		assertEquals("Paris, Île-de-France, France", XfWeatherPlace.label("Paris", "Île-de-France", "France"));
	}

	@Test
	public void storedCityIsRoundedAndCanBeCleared() {
		assertFalse(XfWeatherPlace.hasCity(ctx));
		assertNull(XfWeatherPlace.city(ctx));
		assertNull(XfWeatherPlace.cityName(ctx));

		XfWeatherPlace.setCity(ctx, new XfWeatherPlace.Found("Klaipėda", "Klaipėda, Lithuania", 55.70329, 21.14427));
		assertTrue(XfWeatherPlace.hasCity(ctx));
		assertEquals("Klaipėda", XfWeatherPlace.cityName(ctx));
		Location l = XfWeatherPlace.city(ctx);
		assertEquals(55.7, l.getLatitude(), 0);
		assertEquals(21.14, l.getLongitude(), 0);
		assertEquals(XfWeatherPlace.PROVIDER, l.getProvider());

		XfWeatherPlace.clearCity(ctx);
		assertFalse(XfWeatherPlace.hasCity(ctx));
		assertNull(XfWeatherPlace.cityName(ctx));
	}

	@Test
	public void outOfRangeCoordinatesAreRejected() {
		assertTrue(XfWeatherPlace.valid(0, 0));
		assertFalse(XfWeatherPlace.valid(90.5, 0));
		assertFalse(XfWeatherPlace.valid(0, -181));
		assertFalse(XfWeatherPlace.valid(Double.NaN, 0));
	}
}
