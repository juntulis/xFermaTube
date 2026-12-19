package me.aap.fermata.xf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;

/** The phone Settings write the car screen's own keys, in the types the car reads them with. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = Application.class)
public class XfCarPrefsStoreTest {
	private SharedPreferences sp;
	private final List<Integer> edges = new ArrayList<>();
	private XfCarPrefsStore store;

	@Before
	public void setUp() {
		Context ctx = RuntimeEnvironment.getApplication();
		sp = ctx.getSharedPreferences(XfCarPrefKeys.PREFS, Context.MODE_PRIVATE);
		sp.edit().clear().commit();
		store = new XfCarPrefsStore(sp, edges::add);
	}

	@Test
	public void defaultsMatchTheCarScreen() {
		assertEquals(0, store.getIntPref(XfCarPrefsStore.START));
		assertEquals(50, store.getIntPref(XfCarPrefsStore.SPLIT));
		assertEquals(0, store.getIntPref(XfCarPrefsStore.EDGE));
		assertEquals(1, store.getIntPref(XfCarPrefsStore.PLACE));
		assertEquals(100, store.getIntPref(XfCarPrefsStore.SIZE));
		assertEquals(25, store.getIntPref(XfCarPrefsStore.IDLE));
		assertEquals(6, store.getIntPref(XfCarPrefsStore.TIMEOUT));
		assertEquals(0, store.getIntPref(XfCarPrefsStore.ASSISTANT_PREF));
		assertEquals(1, store.getIntPref(XfCarPrefsStore.GEMINI_NAV));
		assertFalse(store.getBooleanPref(XfCarPrefsStore.MOTION));
		assertEquals("com.waze", store.sideApp());
		assertTrue(store.getBooleanPref(XfCarPrefsStore.menuItem("youtube")));
		assertFalse("sync is never in the car menu", store.getBooleanPref(XfCarPrefsStore.menuItem("sync")));
	}

	@Test
	public void writesTheCarKeysInTheCarTypes() {
		store.applyIntPref(XfCarPrefsStore.START, 1);
		store.applyIntPref(XfCarPrefsStore.SPLIT, 60);
		store.applyIntPref(XfCarPrefsStore.EDGE, 1);
		store.applyIntPref(XfCarPrefsStore.PLACE, 0);
		store.applyIntPref(XfCarPrefsStore.SIZE, 140);
		store.applyIntPref(XfCarPrefsStore.IDLE, 100);
		store.applyIntPref(XfCarPrefsStore.TIMEOUT, 10);
		store.applyIntPref(XfCarPrefsStore.ASSISTANT_PREF, 2);
		store.applyIntPref(XfCarPrefsStore.GEMINI_NAV, 0);
		store.applyBooleanPref(XfCarPrefsStore.MOTION, true);

		assertEquals("split", sp.getString("start_mode", null));
		assertEquals(0.6f, sp.getFloat("split_fraction", 0f), 0.001f);
		assertEquals("right", sp.getString("menu_edge", null));
		assertEquals(-1f, sp.getFloat("menu_rail_y", 0f), 0f);
		assertEquals(140, sp.getInt("menu_rail_size", 0));
		assertEquals(100, sp.getInt("menu_rail_alpha", 0));
		assertEquals(10, sp.getInt("menu_timeout_s", 0));
		assertEquals("system", sp.getString("assistant", null));
		assertFalse(sp.getBoolean("gemini_nav_waze", true));
		assertTrue(sp.getBoolean("reduce_motion", false));
		assertEquals("the phone's nav bar follows the edge", List.of(1), edges);

		assertEquals(1, store.getIntPref(XfCarPrefsStore.START));
		assertEquals(60, store.getIntPref(XfCarPrefsStore.SPLIT));
		assertEquals(0, store.getIntPref(XfCarPrefsStore.PLACE));
		assertEquals(2, store.getIntPref(XfCarPrefsStore.ASSISTANT_PREF));
	}

	@Test
	public void readsWhatTheCarSheetSaved() {
		sp.edit().putFloat("menu_rail_y", 0.7f).putFloat("split_fraction", 0.43f).putInt("menu_rail_size", 115)
				.putString("assistant", "nonsense").commit();
		assertEquals("a dragged rail near the bottom", 2, store.getIntPref(XfCarPrefsStore.PLACE));
		assertEquals(40, store.getIntPref(XfCarPrefsStore.SPLIT));
		assertEquals(120, store.getIntPref(XfCarPrefsStore.SIZE));
		assertEquals(0, store.getIntPref(XfCarPrefsStore.ASSISTANT_PREF));
	}

	@Test
	public void menuItemsKeepTheCarOrder() {
		store.applyBooleanPref(XfCarPrefsStore.menuItem("web"), false);
		assertEquals("back,dashboard,youtube,history,bookmarks,phone,recent,settings",
				sp.getString("menu_items", null));
		assertFalse(store.getBooleanPref(XfCarPrefsStore.menuItem("web")));
		store.applyBooleanPref(XfCarPrefsStore.menuItem("web"), true);
		assertEquals("back,dashboard,youtube,web,history,bookmarks,phone,recent,settings",
				sp.getString("menu_items", null));
		store.applyBooleanPref(XfCarPrefsStore.menuItem("back"), false);
		assertTrue("Back cannot be turned off", sp.getString("menu_items", "").startsWith("back,"));
	}

	@Test
	public void keysHelpers() {
		assertEquals(0, XfCarPrefKeys.railPlaceIndex(-0.5f));
		assertEquals(1, XfCarPrefKeys.railPlaceIndex(0.2f));
		assertEquals(2, XfCarPrefKeys.railPlaceIndex(1f));
		assertEquals(80, XfCarPrefKeys.splitPercent(0.8f));
		assertEquals(30, XfCarPrefKeys.splitPercent(0.1f));
		assertEquals("back,youtube", XfCarPrefKeys.toggleMenuItem("youtube,back,sync", "youtube", true));
		assertEquals("back", XfCarPrefKeys.toggleMenuItem("back,youtube", "youtube", false));
	}
}
