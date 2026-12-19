package me.app.fermatax.auto.projui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Robolectric;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = me.aap.fermata.FermataApplication.class, qualifiers = "w1200dp-h800dp-mdpi")
public class XfProjMenuIslandTest {
	private final Map<String, Integer> calls = new HashMap<>();
	private SharedPreferences prefs;
	private FrameLayout root;
	private XfProjMenu menu;

	@Before
	public void setUp() {
		android.app.Activity a = Robolectric.buildActivity(android.app.Activity.class).setup().get();
		Context c = a;
		prefs = c.getSharedPreferences("xf_projection_island_test", Context.MODE_PRIVATE);
		// The older menu's island: the 2026-12 side menu (the default) is off.
		prefs.edit().clear().putBoolean(XfProjRail.PREF_ON, false)
				.putString(XfProjHost.PREF_MENU_STYLE, XfProjHost.MENU_STYLE_ISLAND).commit();
		root = new FrameLayout(c);
		// In a window: clicks run (they are posted) and window coordinates are real.
		FrameLayout content = new FrameLayout(c);
		content.addView(root, new FrameLayout.LayoutParams(1068, 720));
		a.setContentView(content);
		XfProjHost host = (XfProjHost) Proxy.newProxyInstance(XfProjHost.class.getClassLoader(),
				new Class<?>[]{XfProjHost.class}, (proxy, method, args) -> {
					calls.merge(method.getName(), 1, Integer::sum);
					switch (method.getName()) {
						case "prefs": return prefs;
						case "overlayRoot": return root;
						case "syncLabel": return "+466 ms";
					}
					Class<?> r = method.getReturnType();
					if (r == boolean.class) return false;
					if (r == int.class) return 0;
					if (r == long.class) return 0L;
					if (r == float.class) return 0f;
					return null;
				});
		menu = new XfProjMenu(c, host);
		menu.attach();
		layout();
	}

	private void layout() {
		ShadowLooper.idleMainLooper();
		assertEquals(1068, root.getWidth());
	}

	/** The island's rect relative to the root (the window may put the content below a status bar). */
	private Rect isle() {
		Rect r = menu.islandRect();
		if (r == null) return null;
		int[] at = new int[2];
		root.getLocationInWindow(at);
		r.offset(-at[0], -at[1]);
		return r;
	}

	private int count(String name) {
		Integer n = calls.get(name);
		return (n == null) ? 0 : n;
	}

	private View dock() {
		return root.getChildAt(0);
	}

	private void touch(int action, float x, float y) {
		MotionEvent e = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), action, x, y, 0);
		dock().dispatchTouchEvent(e);
		e.recycle();
	}

	private void tap(float x, float y) {
		touch(MotionEvent.ACTION_DOWN, x, y);
		touch(MotionEvent.ACTION_UP, x, y);
		ShadowLooper.idleMainLooper();
	}

	@Test
	public void islandIsOnePillAtTheTopCorner() {
		LinearLayout tab = ReflectionHelpers.getField(menu, "tab");
		assertEquals(LinearLayout.HORIZONTAL, tab.getOrientation());
		assertEquals(4, tab.getChildCount());
		Rect r = isle();
		assertNotNull(r);
		// Back 84 + gap 14 + Menu 84, 76 high, 6 from the left edge and 4 from the top: the note between them
		// shows only for a notification or a sync change.
		assertEquals(new Rect(6, 4, 6 + 182, 4 + 76), r);
		assertEquals(View.GONE, tab.getChildAt(2).getVisibility());
	}

	@Test
	public void backTapGoesBackAndASecondQuickOneIsIgnored() {
		tap(40, 30);
		assertEquals(1, count("backActive"));
		ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS);
		tap(40, 30);
		assertEquals(1, count("backActive"));
		ShadowLooper.idleMainLooper(400, java.util.concurrent.TimeUnit.MILLISECONDS);
		tap(40, 30);
		assertEquals(2, count("backActive"));
	}

	@Test
	public void backHeldGoesToTheDashboardOnly() {
		touch(MotionEvent.ACTION_DOWN, 40, 30);
		ShadowLooper.idleMainLooper(650, java.util.concurrent.TimeUnit.MILLISECONDS);
		assertEquals(1, count("showDashboard"));
		touch(MotionEvent.ACTION_UP, 40, 30);
		ShadowLooper.idleMainLooper();
		assertEquals(0, count("backActive"));
	}

	@Test
	public void menuTapOpensAndADriftingFingerDoesNothing() {
		float menuX = 6 + 182 - 40;
		touch(MotionEvent.ACTION_DOWN, menuX, 30);
		touch(MotionEvent.ACTION_MOVE, menuX - 40, 30);
		touch(MotionEvent.ACTION_UP, menuX - 40, 30);
		ShadowLooper.idleMainLooper();
		assertFalse(menu.isShowing());
		tap(menuX, 30);
		assertTrue(menu.isShowing());
	}

	@Test
	public void touchesBesideTheIslandGoToTheAppBelow() {
		MotionEvent e = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 600, 300, 0);
		assertFalse(dock().dispatchTouchEvent(e));
		e.recycle();
	}

	@Test
	public void sideRailIsBackWhenChosen() {
		prefs.edit().putString(XfProjHost.PREF_MENU_STYLE, XfProjHost.MENU_STYLE_RAIL).commit();
		menu.applySettings();
		layout();
		LinearLayout tab = ReflectionHelpers.getField(menu, "tab");
		assertEquals(LinearLayout.VERTICAL, tab.getOrientation());
		assertNull(isle());
	}
}
