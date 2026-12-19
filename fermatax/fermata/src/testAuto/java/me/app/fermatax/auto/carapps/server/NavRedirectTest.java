package me.app.fermatax.auto.carapps.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class NavRedirectTest {

	private static final String SUFFIX = "?entry=gemini&utm_source=gemini&utm_campaign=gem-default";
	/** As Gemini sends it: a stop, then the destination; each waypoint !1d<lon>!2d<lat>. */
	private static final String WITH_STOP = "https://www.google.com/maps/dir//Lidl/Vilniaus+oro+uostas/"
			+ "data=!4m15!4m14!1m0!1m5!1m1!19sChIJstop!2m2!1d25.2700!2d54.6800"
			+ "!1m5!1m1!19sChIJdest!2m2!1d25.2858!2d54.6346!3e0!11m1!6b1" + SUFFIX;
	private static final String NO_STOP = "https://www.google.com/maps/dir//Vilniaus+oro+uostas/"
			+ "data=!4m9!4m8!1m0!1m5!1m1!19sChIJdest!2m2!1d25.2858!2d54.6346!3e0" + SUFFIX;

	private static void assertAt(NavRedirect.Target t, double lat, double lon) {
		assertNotNull(t);
		assertTrue(t.hasCoordinates());
		assertEquals(lat, t.lat, 1e-9);
		assertEquals(lon, t.lon, 1e-9);
	}

	private static void assertQuery(NavRedirect.Target t, String q) {
		assertNotNull(t);
		assertFalse(t.hasCoordinates());
		assertEquals(q, t.query);
	}

	@Test
	public void theDestinationIsTheLastWaypointNotAStop() {
		assertAt(NavRedirect.parse(WITH_STOP), 54.6346, 25.2858);
	}

	@Test
	public void aRouteWithoutStops() {
		assertAt(NavRedirect.parse(NO_STOP), 54.6346, 25.2858);
	}

	@Test
	public void theBlobGivesLongitudeFirst() {
		// !1d is the longitude: 25 E, 54 N is Vilnius, not a point in the Indian Ocean.
		NavRedirect.Target t = NavRedirect.parse(NO_STOP);
		assertEquals(54.6346, t.lat, 1e-9);
		assertEquals(25.2858, t.lon, 1e-9);
		assertNull("a latitude beyond 90 is not a waypoint",
				NavRedirect.parse("https://www.google.com/maps/dir///data=!4m2!2m1!1d25.0!2d95.0"));
	}

	@Test
	public void withoutCoordinatesTheLastPlaceIsSearched() {
		assertQuery(NavRedirect.parse("https://www.google.com/maps/dir//Lidl/Vilniaus+oro+uostas/" + SUFFIX),
				"Vilniaus oro uostas");
		assertQuery(NavRedirect.parse("https://www.google.com/maps/dir//Gedimino%20pr.%209%2C%20Vilnius/@54.68,25.27,15z"),
				"Gedimino pr. 9, Vilnius");
		assertQuery(NavRedirect.parse("https://www.google.com/maps/dir//%C5%A0iauli%C5%B3+g.+1"), "Šiaulių g. 1");
	}

	@Test
	public void otherGoogleHostsAndTheUrlsApi() {
		assertAt(NavRedirect.parse(NO_STOP.replace("www.google.com", "maps.google.com")), 54.6346, 25.2858);
		assertAt(NavRedirect.parse(NO_STOP.replace("www.google.com", "www.google.lt")), 54.6346, 25.2858);
		assertAt(NavRedirect.parse(NO_STOP.replace("www.google.com", "google.co.uk")), 54.6346, 25.2858);
		assertQuery(NavRedirect.parse("https://www.google.com/maps/dir/?api=1&destination=Kaunas%20pilis"), "Kaunas pilis");
		assertAt(NavRedirect.parse("https://www.google.com/maps/dir/?api=1&destination=54.9,23.9"), 54.9, 23.9);
	}

	@Test
	public void googleNavigation() {
		assertAt(NavRedirect.parse("google.navigation:q=54.6346,25.2858"), 54.6346, 25.2858);
		assertAt(NavRedirect.parse("google.navigation:q=54.6346,25.2858&mode=d"), 54.6346, 25.2858);
		assertQuery(NavRedirect.parse("google.navigation:q=Vilniaus+oro+uostas&mode=d"), "Vilniaus oro uostas");
		assertQuery(NavRedirect.parse("google.navigation:q=%C5%BDalgirio%20arena"), "Žalgirio arena");
		assertNull(NavRedirect.parse("google.navigation:"));
		assertNull(NavRedirect.parse("google.navigation:mode=d"));
	}

	@Test
	public void geo() {
		assertAt(NavRedirect.parse("geo:54.6346,25.2858"), 54.6346, 25.2858);
		assertAt(NavRedirect.parse("geo:0,0?q=54.6346,25.2858(Airport)"), 54.6346, 25.2858);
		assertQuery(NavRedirect.parse("geo:0,0?q=Vilniaus+oro+uostas"), "Vilniaus oro uostas");
		assertQuery(NavRedirect.parse("geo:54.6,25.2?q=Lidl"), "Lidl");
		assertAt(NavRedirect.parse("geo:54.6346,25.2858;u=35"), 54.6346, 25.2858);
		assertNull("only the map, nowhere to go", NavRedirect.parse("geo:0,0"));
		assertNull(NavRedirect.parse("geo:0,0?z=10"));
		assertNull(NavRedirect.parse("geo:91,25"));
	}

	@Test
	public void garbageIsNotNavigation() {
		for (String s : new String[]{null, "", "hello", "https://www.google.com/search?q=maps",
				"https://www.google.com/maps/place/Vilnius/@54.68,25.27,12z", "https://www.google.com/maps/search/lidl",
				"https://evil.example/maps/dir//Vilnius/", "https://google.evil.com/maps/dir//Vilnius/",
				"https://user@evil.example/maps/dir//Vilnius/", "https://www.google.com/maps/dir//",
				"https://www.google.com/maps/dir///data=!4m2!3e0", "waze://?q=x", "tel:112", "geo:", "geo:abc,def",
				"google.navigation:q=" + "x".repeat(NavRedirect.MAX_QUERY_LENGTH + 1),
				"https://www.google.com/maps/dir//" + "a".repeat(NavRedirect.MAX_DATA_LENGTH)}) {
			assertNull(s, NavRedirect.parse(s));
		}
	}

	@Test
	public void wazeUrlsComeOnlyFromNumbersOrAnEncodedQuery() {
		assertEquals("https://waze.com/ul?ll=54.634600,25.285800&navigate=yes",
				NavRedirect.wazeUrl(NavRedirect.parse(NO_STOP)));
		assertEquals("https://waze.com/ul?ll=-33.856800,151.215300&navigate=yes",
				NavRedirect.wazeUrl(NavRedirect.parse("geo:-33.8568,151.2153")));
		assertEquals("https://waze.com/ul?q=Vilniaus%20oro%20uostas&navigate=yes",
				NavRedirect.wazeUrl(NavRedirect.parse("google.navigation:q=Vilniaus+oro+uostas")));
		String injected = NavRedirect.wazeUrl(NavRedirect.parse("google.navigation:q=a%26navigate%3Dno%20%22%24(x)%22"));
		assertEquals("https://waze.com/ul?q=a%26navigate%3Dno%20%22%24%28x%29%22&navigate=yes", injected);
		assertNull(NavRedirect.wazeUrl(null));
	}

	@Test
	public void geminiLinksAreKnownByTheirMarkers() {
		assertTrue(NavRedirect.fromGemini(WITH_STOP));
		assertTrue(NavRedirect.fromGemini("https://www.google.com/maps/dir//X/?utm_source=gemini"));
		assertTrue(NavRedirect.fromGemini("https://www.google.com/maps/dir//X/?a=1&entry=gemini"));
		assertFalse(NavRedirect.fromGemini("https://www.google.com/maps/dir//X/?entry=ttu"));
		assertFalse(NavRedirect.fromGemini("https://www.google.com/maps/dir//entry=gemini/"));
		assertFalse(NavRedirect.fromGemini("https://www.google.com/maps/dir//X/?entry=geminix"));
		assertFalse(NavRedirect.fromGemini("google.navigation:q=X"));
		assertFalse(NavRedirect.fromGemini(null));
	}

	@Test
	public void onlyTheAssistantsNavigationIsRedirected() {
		assertTrue(NavRedirect.shouldRedirect(WITH_STOP, false));
		assertFalse("the user's own route", NavRedirect.shouldRedirect(WITH_STOP.replace(SUFFIX, "?entry=ttu"), true));
		assertFalse(NavRedirect.shouldRedirect("google.navigation:q=54.6,25.2", false));
		assertTrue(NavRedirect.shouldRedirect("google.navigation:q=54.6,25.2", true));
		assertTrue(NavRedirect.shouldRedirect("geo:0,0?q=Lidl", true));
		assertFalse(NavRedirect.shouldRedirect("geo:0,0", true));
		assertFalse("marked but not navigation", NavRedirect.shouldRedirect(
				"https://www.google.com/maps/place/X/?entry=gemini", true));
	}

	@Test
	public void theAssistantCountsForThreeMinutes() {
		assertFalse("never ran", CarDisplayServerImpl.assistantRanRecently(-1, 1_000_000));
		assertTrue(CarDisplayServerImpl.assistantRanRecently(1_000_000, 1_000_000 + 179_999));
		assertFalse(CarDisplayServerImpl.assistantRanRecently(1_000_000, 1_000_000 + 180_000));
	}

	/** The car's Gemini is the overlay (2026-12-10): its unmarked navigation links count as the assistant's too. */
	@Test
	public void theOverlayCountsWhileItRunsAndAMinuteAfter() {
		long t = 1_000_000;
		assertFalse("never started", CarDisplayServerImpl.overlayRecent(false, -1, t));
		assertFalse("never started", CarDisplayServerImpl.overlayRecent(true, -1, t));
		assertTrue("just started", CarDisplayServerImpl.overlayRecent(true, t, t));
		assertTrue("still running", CarDisplayServerImpl.overlayRecent(true, t, t + 179_999));
		assertFalse("an end that never came does not keep it open", CarDisplayServerImpl.overlayRecent(true, t, t + 180_000));
		assertTrue("just ended", CarDisplayServerImpl.overlayRecent(false, t, t + 59_999));
		assertFalse("the user's own Maps a minute later", CarDisplayServerImpl.overlayRecent(false, t, t + 60_000));
		assertFalse("a clock that went back", CarDisplayServerImpl.overlayRecent(true, t, t - 1));
	}

	/** Maps open in the background takes the assistant's navigation in its old task: seen again by its new link. */
	@Test
	public void aMapsTaskIsLookedAtAgainOnlyWithAnotherLink() {
		String nav = "google.navigation:q=54.6,25.2";
		assertTrue("a new task", NavRedirectPoller.isNewLink(null, nav));
		assertTrue("a new task without a link", NavRedirectPoller.isNewLink(null, null));
		assertFalse("the same link", NavRedirectPoller.isNewLink(NavRedirectPoller.linkHash(nav), nav));
		assertFalse("still no link", NavRedirectPoller.isNewLink(NavRedirectPoller.linkHash(null), null));
		assertTrue("opened from the launcher, then a route", NavRedirectPoller.isNewLink(NavRedirectPoller.linkHash(null), nav));
		assertTrue("another route", NavRedirectPoller.isNewLink(NavRedirectPoller.linkHash(nav), "geo:0,0?q=Lidl"));
	}
}
