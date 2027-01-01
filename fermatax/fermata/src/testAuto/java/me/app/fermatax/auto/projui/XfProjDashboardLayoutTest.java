package me.app.fermatax.auto.projui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Rect;
import android.view.View;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import me.aap.fermata.ui.carapps.PhoneAppsStatus;
import me.app.fermatax.auto.carapps.CarDisplayClient;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = me.aap.fermata.FermataApplication.class, qualifiers = "mdpi")
public class XfProjDashboardLayoutTest {

	private static XfProjHost host(Context c) {
		return (XfProjHost) Proxy.newProxyInstance(XfProjHost.class.getClassLoader(), new Class<?>[]{XfProjHost.class},
				(proxy, method, args) -> {
					switch (method.getName()) {
						case "prefs": return c.getSharedPreferences("xf_projection_test", Context.MODE_PRIVATE);
						case "syncLabel": return "+466 ms";
						case "syncProfile": return "USB";
					}
					Class<?> r = method.getReturnType();
					if (r == boolean.class) return false;
					if (r == int.class) return 0;
					if (r == long.class) return 0L;
					if (r == float.class) return 0f;
					return null;
				});
	}

	private static XfProjDashboard dashboard(boolean weather) throws Exception {
		Context c = RuntimeEnvironment.getApplication();
		XfProjDashboard d = new XfProjDashboard(c, host(c));
		if (weather) {
			d.showWeather(XfWeather.parse(XfWeatherTileTest.forecastJson()), XfWeather.Status.READY);
		}
		return d;
	}

	private static void layout(View v, int w, int h) {
		v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
				View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
		v.layout(0, 0, w, h);
	}

	@Test
	public void heroHeightIsTheSpaceLeftWithinItsLimits() {
		assertEquals(262, XfProjDashboardViews.heroHeight(400, 1, 132, 262));
		assertEquals(200, XfProjDashboardViews.heroHeight(200, 1, 132, 262));
		assertEquals(132, XfProjDashboardViews.heroHeight(90, 1, 132, 262));
		assertEquals(120, XfProjDashboardViews.heroHeight(240, 2, 104, 136));
		assertEquals(104, XfProjDashboardViews.heroHeight(-50, 2, 104, 136));
	}

	@Test
	public void unreadCountsCapAt99() {
		assertEquals("", XfProjDashboardViews.unreadLabel(0));
		assertEquals("7", XfProjDashboardViews.unreadLabel(7));
		assertEquals("99+", XfProjDashboardViews.unreadLabel(120));
	}

	@Test
	public void helperDotFollowsTheServerState() {
		assertEquals(XfProjDashboard.HELPER_HIDDEN, XfProjDashboard.helperState(CarDisplayClient.State.IDLE, PhoneAppsStatus.OFF));
		assertEquals(XfProjDashboard.HELPER_HIDDEN, XfProjDashboard.helperState(CarDisplayClient.State.READY, PhoneAppsStatus.NOT_SUPPORTED));
		assertEquals(XfProjDashboard.HELPER_OK, XfProjDashboard.helperState(CarDisplayClient.State.READY, PhoneAppsStatus.READY_ADB));
		assertEquals(XfProjDashboard.HELPER_WAIT, XfProjDashboard.helperState(CarDisplayClient.State.STARTING, PhoneAppsStatus.READY_ROOT));
		assertEquals(XfProjDashboard.HELPER_WAIT, XfProjDashboard.helperState(CarDisplayClient.State.IDLE, PhoneAppsStatus.NEEDS_SETUP));
		assertEquals(XfProjDashboard.HELPER_FAILED, XfProjDashboard.helperState(CarDisplayClient.State.FAILED, PhoneAppsStatus.READY_ADB));
		assertEquals(XfProjDashboard.HELPER_FAILED, XfProjDashboard.helperState(CarDisplayClient.State.IDLE, PhoneAppsStatus.FAILED));
	}

	/** Everything shown is inside the screen, and nothing touchable lies over another. */
	private static void check(XfProjDashboard d, int w, int h) {
		layout(d, w, h);
		String at = w + "x" + h;
		XfProjDock dock = ReflectionHelpers.getField(d, "dock");
		List<View> cards = new ArrayList<>();
		for (String button : new String[]{"mic", "settings", "more"}) cards.add(ReflectionHelpers.getField(d, button));
		for (int i = 0; i < dock.getChildCount(); i++) cards.add(dock.getChildAt(i));
		cards.removeIf(v -> v.getVisibility() == View.GONE);
		List<Rect> places = new ArrayList<>();
		for (View v : cards) {
			Rect r = new Rect(0, 0, v.getWidth(), v.getHeight());
			d.offsetDescendantRectToMyCoords(v, r);
			assertTrue(at + ": " + r, !r.isEmpty() && new Rect(d.getPaddingLeft(), 0, w, h).contains(r));
			for (Rect other : places) assertFalse(at + ": " + r + " on " + other, Rect.intersects(r, other));
			places.add(r);
		}
		View horizon = ReflectionHelpers.getField(d, "horizon");
		assertEquals(at, w, horizon.getWidth());
		assertEquals(at, h, horizon.getHeight());
		assertTrue(at + ": the dock is under the hours", dock.getTop() > h * .6f);
	}

	@Test
	@Config(qualifiers = "hdpi")
	public void theDashboardFitsTheTaycanAndASplitBesideWaze() throws Exception {
		XfProjDashboard d = dashboard(true);
		d.setPadding(102, 0, 0, 0);
		check(d, 1602, 720);
		XfProjDock dock = ReflectionHelpers.getField(d, "dock");
		assertEquals(138, dock.getLeft());
		assertEquals(546, dock.getTop());
		assertEquals(View.GONE, ((View) ReflectionHelpers.getField(d, "more")).getVisibility());
		check(d, 1069, 720);
		check(d, 961, 720);
		// Its own right half: Library is a button above, the player alone below.
		check(d, 533, 720);
		assertEquals(View.VISIBLE, ((View) ReflectionHelpers.getField(d, "more")).getVisibility());
		// And back.
		check(d, 1602, 720);
		assertEquals(View.GONE, ((View) ReflectionHelpers.getField(d, "more")).getVisibility());
	}

	@Test
	public void theDashboardFitsSmallScreens() throws Exception {
		XfProjDashboard d = dashboard(true);
		check(d, 800, 480);
		check(d, 800, 900);
		check(d, 480, 480);
		check(d, 1280, 720);
		check(d, 1280, 400);
	}

	@Test
	@Config(qualifiers = "hdpi")
	public void theDashboardFitsA1920x1080ScreenWithoutAForecast() throws Exception {
		XfProjDashboard d = dashboard(false);
		d.showWeather(null, XfWeather.Status.NO_PERMISSION);
		check(d, 1920, 1080);
		check(d, 960, 1080);
	}

	@Test
	public void backClosesLibraryAndNothingElse() throws Exception {
		XfProjDashboard d = dashboard(true);
		layout(d, 1280, 720);
		assertFalse(d.back());
		XfProjDock dock = ReflectionHelpers.getField(d, "dock");
		((View) ReflectionHelpers.getField(dock, "library")).performClick();
		layout(d, 1280, 720);
		View library = ReflectionHelpers.getField(d, "library");
		assertEquals(View.VISIBLE, library.getVisibility());
		assertEquals(1280, library.getWidth());
		assertTrue(d.back());
		assertFalse(d.back());
	}

	@Test
	public void theDockGivesAMessageItsPlace() {
		// The Taycan: the player, two videos, Library.
		assertEquals(new XfProjDock.Plan(758, 270, 2, 0, 132), XfProjDock.plan(1416, false, false, 0, 4));
		assertEquals(new XfProjDock.Plan(1012, 270, 1, 0, 132), XfProjDock.plan(1416, false, false, 0, 1));
		assertEquals(new XfProjDock.Plan(758, 270, 0, 490, 132), XfProjDock.plan(1416, false, false, 490, 4));
		// One that can be answered has a Reply button as well.
		assertEquals(new XfProjDock.Plan(718, 270, 0, 530, 132), XfProjDock.plan(1416, false, false, 530, 4));
		// Beside Waze.
		assertEquals(new XfProjDock.Plan(758, 226, 0, 0, 126), XfProjDock.plan(902, true, false, 0, 4));
		assertEquals(new XfProjDock.Plan(454, 0, 0, 430, 0), XfProjDock.plan(902, true, false, 490, 4));
		// No room for a message beside the player.
		assertEquals(new XfProjDock.Plan(656, 226, 0, 0, 126), XfProjDock.plan(800, true, false, 490, 4));
		assertEquals(new XfProjDock.Plan(500, 0, 0, 0, 0), XfProjDock.plan(500, true, true, 490, 4));
	}

	@Test
	public void theTimeLeftIsRoundedUpToMinutes() {
		assertEquals("1 min left", XfProjDock.left(0));
		assertEquals("1 min left", XfProjDock.left(60_000));
		assertEquals("2 min left", XfProjDock.left(60_001));
		assertEquals("1 h left", XfProjDock.left(3_600_000));
		assertEquals("1 h 5 min left", XfProjDock.left(3_900_000));
	}

	@Test
	public void arrivalComesFromTheClockOrFromTheTimeLeft() {
		assertEquals(17 * 60 + 5, XfHorizon.arrival("17:05", "", 16 * 60 + 23.5, true), .001);
		// Past midnight.
		assertEquals(1440 + 20, XfHorizon.arrival("0:20", "", 23 * 60 + 50, true), .001);
		// A 12-hour clock doesn't say which: the next one.
		assertEquals(17 * 60 + 5, XfHorizon.arrival("5:05", "", 16 * 60, false), .001);
		assertEquals(1000 + 65, XfHorizon.arrival("", "1 h 5 min", 1000, true), .001);
		assertEquals(1000 + 18, XfHorizon.arrival("", "18 min", 1000, true), .001);
		assertTrue(Double.isNaN(XfHorizon.arrival("", "", 1000, true)));
	}

	@Test
	public void theSkyStaysClearOfTheMenuAndKeepsItsHeight() {
		assertEquals(new XfDashGeo(1, 1602, 720, 138, 48, false, false), XfDashGeo.of(1602, 720, 102, 1.5f));
		assertEquals(new XfDashGeo(1, 1069, 720, 138, 29, true, false), XfDashGeo.of(1069, 720, 102, 1.5f));
		XfDashGeo big = XfDashGeo.of(1920, 1080, 0, 1.5f);
		assertEquals(1.35f, big.s(), .001f);
		assertEquals(80, big.off(), .1f);
		assertTrue(XfDashGeo.of(533, 720, 102, 1.5f).tiny());
	}

	@Test
	public void theDelayChipShowsTheSign() {
		assertEquals("+466 ms", XfProjDashboard.delayLabel(466));
		assertEquals("0 ms", XfProjDashboard.delayLabel(0));
		assertEquals("−120 ms", XfProjDashboard.delayLabel(-120));
	}
}
