package me.app.fermatax.auto.projui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** The 2026-12 side menu and its app drawer: built in a window and pressed through. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = me.aap.fermata.FermataApplication.class, qualifiers = "w1280dp-h575dp-mdpi")
public class XfProjRailTest {
	private final Map<String, Integer> calls = new HashMap<>();
	private SharedPreferences prefs;
	private FrameLayout root;
	private XfProjRail rail;

	@org.junit.After
	public void tearDown() {
		animatorScale(1f);
	}

	private static void animatorScale(float scale) {
		org.robolectric.util.ReflectionHelpers.callStaticMethod(android.animation.ValueAnimator.class, "setDurationScale",
				org.robolectric.util.ReflectionHelpers.ClassParameter.from(float.class, scale));
	}

	@Before
	public void setUp() {
		// No animations (as with the phone's turned off): a running countdown bar would move the test's clock.
		animatorScale(0f);
		android.app.Activity a = Robolectric.buildActivity(android.app.Activity.class).setup().get();
		prefs = a.getSharedPreferences("xf_projection_rail_test", Context.MODE_PRIVATE);
		prefs.edit().clear().putString(XfProjRail.PREF_PINS, XfProjDrawer.YOUTUBE).commit();
		root = new FrameLayout(a);
		FrameLayout content = new FrameLayout(a);
		content.addView(root, new FrameLayout.LayoutParams(1280, 575));
		a.setContentView(content);
		XfProjHost host = (XfProjHost) Proxy.newProxyInstance(XfProjHost.class.getClassLoader(),
				new Class<?>[]{XfProjHost.class}, (proxy, method, args) -> {
					calls.merge(method.getName(), 1, Integer::sum);
					switch (method.getName()) {
						case "prefs": return prefs;
						case "overlayRoot": return root;
					}
					Class<?> r = method.getReturnType();
					if (r == boolean.class) return false;
					if (r == int.class) return 0;
					if (r == float.class) return 0f;
					return null;
				});
		rail = new XfProjRail(a, host);
		rail.attach();
		ShadowLooper.idleMainLooper();
	}

	private int count(String name) {
		Integer n = calls.get(name);
		return (n == null) ? 0 : n;
	}

	/** The shown view with this description or text, searched from the top layer down. */
	private View find(View v, String what) {
		if (v.getVisibility() != View.VISIBLE) return null;
		if (v instanceof ViewGroup) {
			ViewGroup g = (ViewGroup) v;
			for (int i = g.getChildCount() - 1; i >= 0; i--) {
				View f = find(g.getChildAt(i), what);
				if (f != null) return f;
			}
		}
		boolean named = what.contentEquals(String.valueOf(v.getContentDescription()))
				|| ((v instanceof TextView) && what.contentEquals(((TextView) v).getText()));
		return (named && v.hasOnClickListeners()) ? v : null;
	}

	private boolean shows(View v, String text) {
		if (v.getVisibility() != View.VISIBLE) return false;
		if ((v instanceof TextView) && text.contentEquals(((TextView) v).getText())) return true;
		if (v instanceof ViewGroup) {
			ViewGroup g = (ViewGroup) v;
			for (int i = 0; i < g.getChildCount(); i++) if (shows(g.getChildAt(i), text)) return true;
		}
		return false;
	}

	private void press(String what) {
		View v = find(root, what);
		assertNotNull(what, v);
		v.performClick();
		ShadowLooper.idleMainLooper();
	}

	@Test
	public void theMenuFoldsByItselfAndBackAndExpandWork() {
		int whole = rail.inset();
		assertNotNull(find(root, "Apps"));
		ShadowLooper.idleMainLooper(7, TimeUnit.SECONDS);
		assertTrue(rail.inset() < whole);
		assertEquals(1, count("railInsetChanged"));
		assertNull(find(root, "Apps"));
		press("Back");
		assertEquals(1, count("backActive"));
		press("Show the menu");
		assertEquals(whole, rail.inset());
		// Held, the apps button starts Gemini.
		View apps = find(root, "Apps");
		assertNotNull(apps);
		assertTrue(apps.performLongClick());
		assertEquals(1, count("startVoiceAssistant"));
	}

	@Test
	public void anAppFromTheDrawerAsksForItsSide() {
		press("Apps");
		assertTrue(rail.isShowing());
		// Open, the menu doesn't fold.
		ShadowLooper.idleMainLooper(20, TimeUnit.SECONDS);
		assertNotNull(find(root, "Back"));
		press("Web");
		press("Whole screen");
		assertEquals(1, count("openWeb"));
		assertEquals(1, count("closeSplit"));
		assertFalse(rail.isShowing());
	}

	@Test
	public void aPinnedAppAsksForItsSideAndBackCancels() {
		press("YouTube");
		assertTrue(rail.isShowing());
		assertTrue(rail.onBackKey());
		assertFalse(rail.isShowing());
		assertEquals(0, count("showYoutube"));
		press("YouTube");
		press("Left");
		assertEquals(1, count("showYoutube"));
		assertFalse(rail.isShowing());
	}

	@Test
	public void theStatusBlockOpensTheNotificationListAndBackClosesIt() {
		press("Notifications");
		assertTrue(rail.isShowing());
		assertTrue(shows(root, "Nothing new"));
		assertTrue(rail.onBackKey());
		assertFalse(rail.isShowing());
		assertFalse(shows(root, "Nothing new"));
	}

	@Test
	public void whilePinningTheMenusIconsAreCarriedIntoOrder() {
		prefs.edit().putString(XfProjRail.PREF_PINS, "xf:youtube,xf:web").commit();
		press("Apps");
		press("Pin");
		// The finger let go of the first icon over the second one's place.
		rail.movePin(0, 1);
		assertEquals("xf:web,xf:youtube", prefs.getString(XfProjRail.PREF_PINS, null));
		press("Done");
		assertTrue(rail.onBackKey());
		// Out of pinning the icons open their apps again.
		press("Web");
		assertTrue(rail.isShowing());
	}

	@Test
	public void pinningInTheDrawerChangesTheMenu() {
		press("Apps");
		press("Pin");
		press("Web");
		assertEquals("xf:youtube,xf:web", prefs.getString(XfProjRail.PREF_PINS, null));
		press("Done");
		assertTrue(rail.onBackKey());
		assertFalse(rail.isShowing());
		// The menu shows the new pin beside the old one.
		assertNotNull(find(root, "Web"));
		assertNotNull(find(root, "YouTube"));
	}
}
