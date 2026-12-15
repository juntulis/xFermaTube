package me.aap.fermata.xf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

public class XfDayNightTest {
	private static final long MIN = 60_000L, HOUR = 60 * MIN;

	private static int at(int hour, int minute) {
		return hour * 60 + minute;
	}

	@After
	public void tearDown() {
		XfDayNight.setCarNight(null);
	}

	@Test
	public void eveningLimitIsHalfPastEight() {
		// The sun is still up (June): light until 20:29, dark from 20:30
		assertFalse(XfDayNight.night(at(20, 29), true, 5 * MIN));
		assertTrue(XfDayNight.night(at(20, 30), true, 5 * MIN));
		// The same without a forecast
		assertFalse(XfDayNight.night(at(20, 29), null, 0));
		assertTrue(XfDayNight.night(at(20, 30), null, 0));
	}

	@Test
	public void summerEveningIsDarkWithTheSunUp() {
		assertTrue(XfDayNight.night(at(21, 0), true, MIN));
		assertTrue(XfDayNight.night(at(23, 59), true, MIN));
	}

	@Test
	public void withoutAForecastTheMorningStartsAtSeven() {
		assertTrue(XfDayNight.night(at(0, 0), null, 0));
		assertTrue(XfDayNight.night(at(6, 59), null, 0));
		assertFalse(XfDayNight.night(at(7, 0), null, 0));
		assertFalse(XfDayNight.night(at(12, 0), null, 0));
	}

	@Test
	public void winterAfternoonIsDarkOnceTheSunIsDown() {
		assertFalse(XfDayNight.night(at(15, 40), true, 10 * MIN));
		assertTrue(XfDayNight.night(at(16, 10), false, 10 * MIN));
		// And stays dark in a winter morning until the sun is up, also after 07:00
		assertTrue(XfDayNight.night(at(7, 45), false, 10 * MIN));
		assertFalse(XfDayNight.night(at(8, 50), true, 10 * MIN));
	}

	@Test
	public void summerMorningIsLightOnceTheSunIsUp() {
		assertFalse(XfDayNight.night(at(5, 30), true, 10 * MIN));
		assertTrue(XfDayNight.night(at(3, 30), false, 10 * MIN));
	}

	@Test
	public void anOldForecastDoesNotCount() {
		// Three hours is still fresh
		assertTrue(XfDayNight.night(at(16, 10), false, 3 * HOUR));
		// Older: the clock alone decides
		assertFalse(XfDayNight.night(at(16, 10), false, 3 * HOUR + 1));
		assertFalse(XfDayNight.night(at(7, 0), false, 5 * HOUR));
		assertTrue(XfDayNight.night(at(6, 59), true, 5 * HOUR));
		// A clock set back leaves a negative age: not trusted either
		assertFalse(XfDayNight.night(at(16, 10), false, -1));
	}

	@Test
	public void carScreenColoursReachTheListenersOnceAChange() {
		int[] runs = {0};
		Runnable l = () -> runs[0]++;
		XfDayNight.addListener(l);
		XfDayNight.addListener(l);
		assertNull(XfDayNight.carNight());

		XfDayNight.setCarNight(false);
		assertEquals(Boolean.FALSE, XfDayNight.carNight());
		assertEquals(1, runs[0]);
		XfDayNight.setCarNight(false);
		assertEquals(1, runs[0]);
		XfDayNight.setCarNight(true);
		assertEquals(Boolean.TRUE, XfDayNight.carNight());
		assertEquals(2, runs[0]);

		XfDayNight.removeListener(l);
		XfDayNight.setCarNight(null);
		assertNull(XfDayNight.carNight());
		assertEquals(2, runs[0]);
	}
}
