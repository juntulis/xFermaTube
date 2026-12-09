package me.app.fermatax.auto.projui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.lang.reflect.Proxy;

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
			XfProjWeatherTile tile = ReflectionHelpers.getField(d, "weather");
			tile.setForecast(XfWeather.parse(XfWeatherTileTest.forecastJson()), XfWeather.Status.READY);
		}
		return d;
	}

	private static void layout(View v, int w, int h) {
		v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
				View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
		v.layout(0, 0, w, h);
	}

	/** v's bottom edge in root's coordinates. */
	private static int bottomIn(View v, View root) {
		int y = v.getHeight();
		for (View p = v; p != root; p = (View) p.getParent()) y += p.getTop();
		return y;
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

	@Test
	public void the800x480ScreenIsCompactAndShowsTheTilesWithoutScrolling() throws Exception {
		XfProjDashboard d = dashboard(true);
		layout(d, 800, 480);
		ViewGroup phones = ReflectionHelpers.getField(d, "phones");
		assertTrue("tiles end at " + bottomIn(phones, d), bottomIn(phones, d) <= 480);
		ViewGroup launchers = ReflectionHelpers.getField(d, "launchers");
		int hero = launchers.getChildAt(0).getHeight();
		assertTrue("hero " + hero, hero >= 104 && hero <= 150);
		// Under 1000 dp: the weather goes under the tiles (scrolled to), not beside them.
		View weather = ReflectionHelpers.getField(d, "weather");
		LinearLayout bottom = ReflectionHelpers.getField(d, "bottom");
		assertEquals(View.VISIBLE, weather.getVisibility());
		assertEquals(LinearLayout.VERTICAL, bottom.getOrientation());

		// Taller again: the heroes grow back to full height.
		layout(d, 800, 900);
		assertEquals(262, launchers.getChildAt(0).getHeight());
	}

	@Test
	public void moreAppsStillKeepTheTilesAboveTheFold() throws Exception {
		XfProjDashboard d = dashboard(true);
		ViewGroup phones = ReflectionHelpers.getField(d, "phones");
		Context c = RuntimeEnvironment.getApplication();
		for (int i = 0; i < 3; i++) phones.addView(new View(c), 0);
		layout(d, 800, 480);
		assertTrue("tiles end at " + bottomIn(phones, d), bottomIn(phones, d) <= 480);
	}

	@Test
	public void aTallScreenKeepsTheFullHeroAndTheWeatherBelow() throws Exception {
		XfProjDashboard d = dashboard(true);
		layout(d, 800, 900);
		ViewGroup launchers = ReflectionHelpers.getField(d, "launchers");
		assertEquals(262, launchers.getChildAt(0).getHeight());
		View weather = ReflectionHelpers.getField(d, "weather");
		assertEquals(View.VISIBLE, weather.getVisibility());
	}

	@Test
	public void a1280x720ScreenPutsTheWeatherBesideTheTiles() throws Exception {
		XfProjDashboard d = dashboard(true);
		layout(d, 1280, 720);
		LinearLayout bottom = ReflectionHelpers.getField(d, "bottom");
		LinearLayout side = ReflectionHelpers.getField(d, "side");
		assertEquals(LinearLayout.HORIZONTAL, bottom.getOrientation());
		assertEquals(LinearLayout.VERTICAL, side.getOrientation());
		assertSame(bottom, side.getParent());
		View weather = ReflectionHelpers.getField(d, "weather");
		assertEquals(View.VISIBLE, weather.getVisibility());
		assertTrue("weather at x " + side.getLeft(), side.getLeft() > 400);
		ViewGroup launchers = ReflectionHelpers.getField(d, "launchers");
		assertEquals(262, launchers.getChildAt(0).getHeight());
		ViewGroup phones = ReflectionHelpers.getField(d, "phones");
		assertTrue(bottomIn(phones, d) <= 720);

		// Back to a narrow screen: the weather goes under the tiles.
		layout(d, 800, 900);
		assertEquals(LinearLayout.VERTICAL, bottom.getOrientation());
	}

	@Test
	@Config(qualifiers = "hdpi")
	public void a1920x1080ScreenAt1_5xHasThreeColumns() throws Exception {
		XfProjDashboard d = dashboard(true);
		layout(d, 1920, 1080);
		LinearLayout bottom = ReflectionHelpers.getField(d, "bottom");
		LinearLayout side = ReflectionHelpers.getField(d, "side");
		assertEquals(LinearLayout.HORIZONTAL, bottom.getOrientation());
		assertEquals(LinearLayout.HORIZONTAL, side.getOrientation());
	}

	@Test
	public void theDelayChipShowsTheSign() {
		assertEquals("+466 ms", XfProjDashboard.delayLabel(466));
		assertEquals("0 ms", XfProjDashboard.delayLabel(0));
		assertEquals("−120 ms", XfProjDashboard.delayLabel(-120));
	}
}
