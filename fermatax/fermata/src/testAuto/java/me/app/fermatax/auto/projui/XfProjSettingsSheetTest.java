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

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import me.aap.fermata.ui.activity.MainActivityPrefs;
import me.aap.utils.pref.PreferenceStore;
import me.aap.utils.pref.SharedPreferenceStore;
import me.app.fermatax.auto.assistant.AssistantChoice;
import me.app.fermatax.auto.assistant.XfAssistant;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = me.aap.fermata.FermataApplication.class, qualifiers = "w1000dp-h500dp-mdpi")
public class XfProjSettingsSheetTest {
	private Context c;
	private SharedPreferences prefs;
	private PreferenceStore yt, app;
	private FrameLayout root;
	private final List<Integer> syncSteps = new ArrayList<>();
	private int changed;
	private Supplier<PreferenceStore> ytBefore, appBefore;

	@Before
	public void setUp() {
		c = RuntimeEnvironment.getApplication();
		prefs = c.getSharedPreferences("xf_projection_sheet_test", Context.MODE_PRIVATE);
		prefs.edit().clear().commit();
		SharedPreferences ytPrefs = c.getSharedPreferences("yt_sheet_test", Context.MODE_PRIVATE);
		ytPrefs.edit().clear().commit();
		SharedPreferences appPrefs = c.getSharedPreferences("app_sheet_test", Context.MODE_PRIVATE);
		appPrefs.edit().clear().commit();
		yt = SharedPreferenceStore.create(ytPrefs);
		app = SharedPreferenceStore.create(appPrefs);
		ytBefore = XfProjSettingsSheet.youtubeStore;
		appBefore = XfProjSettingsSheet.appStore;
		XfProjSettingsSheet.youtubeStore = () -> yt;
		XfProjSettingsSheet.appStore = () -> app;
		root = new FrameLayout(c);
	}

	@After
	public void tearDown() {
		XfProjSettingsSheet.youtubeStore = ytBefore;
		XfProjSettingsSheet.appStore = appBefore;
	}

	private XfProjHost host() {
		return (XfProjHost) Proxy.newProxyInstance(XfProjHost.class.getClassLoader(), new Class<?>[]{XfProjHost.class},
				(proxy, method, args) -> {
					switch (method.getName()) {
						case "prefs": return prefs;
						case "overlayRoot": return root;
						case "syncLabel": return "+" + (210 + 10 * syncSteps.stream().mapToInt(Integer::intValue).sum()) + " ms";
						case "syncProfile": return "USB";
						case "adjustSync":
							syncSteps.add((Integer) args[0] / 10);
							return 0;
						case "onSettingsChanged":
							changed++;
							return null;
					}
					Class<?> r = method.getReturnType();
					if (r == boolean.class) return false;
					if (r == int.class) return 0;
					if (r == long.class) return 0L;
					if (r == float.class) return 0f;
					return null;
				});
	}

	private XfProjSettingsSheet open(String tab) {
		XfProjSettingsSheet.show(c, host(), tab);
		return sheet();
	}

	private XfProjSettingsSheet sheet() {
		for (int i = 0; i < root.getChildCount(); i++) {
			if (root.getChildAt(i) instanceof XfProjSettingsSheet s) return s;
		}
		return null;
	}

	private static FrameLayout pane(XfProjSettingsSheet s) {
		return ReflectionHelpers.getField(s, "pane");
	}

	private static TextView find(View v, String text) {
		if (v instanceof TextView t && text.contentEquals(t.getText())) return t;
		if (v instanceof ViewGroup g) {
			for (int i = 0; i < g.getChildCount(); i++) {
				TextView t = find(g.getChildAt(i), text);
				if (t != null) return t;
			}
		}
		return null;
	}

	private static String heading(XfProjSettingsSheet s) {
		ViewGroup scrollOrColumn = (ViewGroup) pane(s).getChildAt(0);
		ViewGroup body = scrollOrColumn instanceof android.widget.ScrollView ? (ViewGroup) scrollOrColumn.getChildAt(0)
				: scrollOrColumn;
		return ((TextView) body.getChildAt(0)).getText().toString();
	}

	/** The row a control's view is in (GONE when the row is hidden). */
	private static View rowOf(View v) {
		while (!(v instanceof XfProjSettingsSheet.Row)) v = (View) v.getParent();
		return v;
	}

	private void tab(XfProjSettingsSheet s, String name) {
		ViewGroup tabs = ReflectionHelpers.getField(s, "tabs");
		TextView label = find(tabs, name);
		assertNotNull(name, label);
		View tab = (View) label.getParent().getParent();
		tab.performClick();
	}

	@Test
	public void opensOnSyncWithSixTabs() {
		XfProjSettingsSheet s = open(null);
		ViewGroup tabs = ReflectionHelpers.getField(s, "tabs");
		assertEquals(1 + 6, tabs.getChildCount()); // the title row and the six tabs
		assertEquals("Sync", heading(s));
		assertTrue(tabs.getChildAt(1).isSelected());
		// A second show() moves the open sheet to its tab instead of adding one.
		XfProjSettingsSheet.show(c, host(), XfProjSettingsSheet.TAB_LOOK);
		assertEquals(1, root.getChildCount());
		assertEquals("Look", heading(s));
	}

	@Test
	public void withoutTheYoutubeAddonItsRowsAreLeftOut() {
		yt = null;
		XfProjSettingsSheet s = open(null);
		ViewGroup tabs = ReflectionHelpers.getField(s, "tabs");
		assertEquals(1 + 5, tabs.getChildCount());
		assertNull(find(tabs, "YouTube"));
		assertNull(find(pane(s), "Sync signal"));
	}

	@Test
	public void syncStepsTheProjectionDelayAndWritesTheAddonKeys() {
		XfProjSettingsSheet s = open(null);
		TextView value = find(pane(s), "+210 ms");
		assertNotNull(value);
		find(pane(s), "+").performClick();
		assertEquals(List.of(1), syncSteps);
		assertEquals("+220 ms", value.getText().toString());
		assertNotNull(find(pane(s), "Picture later than sound by · USB"));
		find(rowOf(find(pane(s), "⏱ badge on the video")), "Off").performClick();
		assertFalse(yt.getBooleanPref(XfProjSettingsSheet.YT_SYNC_BADGE));
		find(rowOf(find(pane(s), "Sync signal")), "Audible").performClick();
		assertEquals(2, yt.getIntPref(XfProjSettingsSheet.YT_LINK_PROBE));
	}

	@Test
	public void menuAndBackWritesTheRailKeys() {
		XfProjSettingsSheet s = open(XfProjSettingsSheet.TAB_RAIL);
		assertEquals("Menu & Back", heading(s));
		assertFalse(XfProjHost.menuIsland(prefs));
		find(pane(s), "Floating").performClick();
		assertEquals(XfProjHost.MENU_STYLE_ISLAND, prefs.getString(XfProjHost.PREF_MENU_STYLE, null));
		assertTrue(XfProjHost.menuIsland(prefs));
		find(pane(s), "Edge").performClick();
		assertFalse(XfProjHost.menuIsland(prefs));
		find(pane(s), "Right").performClick();
		assertEquals("right", prefs.getString(XfProjHost.PREF_MENU_EDGE, null));
		find(pane(s), "XL").performClick();
		assertEquals(140, prefs.getInt(XfProjHost.PREF_MENU_RAIL_SIZE, 0));
		find(pane(s), "Solid").performClick();
		assertEquals(100, prefs.getInt(XfProjHost.PREF_MENU_RAIL_ALPHA, 0));
		find(pane(s), "10 s").performClick();
		assertEquals(10, prefs.getInt(XfProjHost.PREF_MENU_TIMEOUT_S, 0));
		find(pane(s), "Bottom").performClick();
		assertEquals(1f, prefs.getFloat(XfProjHost.PREF_MENU_RAIL_Y, 0f), 0f);
		assertTrue(changed >= 5);
	}

	@Test
	public void voiceShowsGeminiRowsOnlyForGemini() {
		XfProjSettingsSheet s = open(XfProjSettingsSheet.TAB_VOICE);
		// Our own Gemini conversation is the default: its rows show, and go with Off.
		View key = rowOf(find(pane(s), "On the phone ›"));
		View lang = rowOf(find(pane(s), "Lietuvių"));
		assertEquals(View.VISIBLE, key.getVisibility());
		find(pane(s), "Lietuvių").performClick();
		assertEquals("lt", prefs.getString(XfAssistant.PREF_LIVE_LANG, null));
		find(pane(s), "Gemini 2.5").performClick();
		assertEquals(me.aap.fermata.projection.live.LiveProtocol.SPARE_MODEL, prefs.getString(XfAssistant.PREF_LIVE_MODEL, null));
		find(pane(s), "Newest").performClick();
		assertEquals("", prefs.getString(XfAssistant.PREF_LIVE_MODEL, null));
		find(pane(s), "Off").performClick();
		assertEquals(AssistantChoice.OFF, prefs.getString(AssistantChoice.PREF_ASSISTANT, null));
		assertEquals(View.GONE, key.getVisibility());
		assertEquals(View.GONE, lang.getVisibility());
		find(pane(s), "Gemini").performClick();
		assertEquals(AssistantChoice.LIVE, prefs.getString(AssistantChoice.PREF_ASSISTANT, null));
		assertEquals(View.VISIBLE, key.getVisibility());
	}

	@Test
	public void youtubeUpToFollowsHighestQuality() {
		XfProjSettingsSheet s = open(XfProjSettingsSheet.TAB_YOUTUBE);
		View upTo = rowOf(find(pane(s), "1080p"));
		assertEquals(View.GONE, upTo.getVisibility());
		find(rowOf(find(pane(s), "Highest quality")), "On").performClick();
		assertTrue(yt.getBooleanPref(XfProjSettingsSheet.YT_HIGHEST));
		assertEquals(View.VISIBLE, upTo.getVisibility());
		find(pane(s), "720p").performClick();
		assertEquals(0, yt.getIntPref(XfProjSettingsSheet.YT_MAX_QUALITY));
		find(rowOf(find(pane(s), "SponsorBlock")), "On").performClick();
		assertTrue(yt.getBooleanPref(XfProjSettingsSheet.YT_SPONSOR_BLOCK));
	}

	@Test
	public void lookSetsControlsAndMotion() {
		XfProjSettingsSheet s = open(XfProjSettingsSheet.TAB_LOOK);
		View controls = rowOf(find(pane(s), "Player controls"));
		find(controls, "+").performClick();
		assertEquals(110, app.getIntPref(MainActivityPrefs.XF_CAR_CONTROLS_SIZE));
		assertNotNull(find(controls, "110 %"));
		find(pane(s), "Reduced").performClick();
		assertTrue(prefs.getBoolean(XfMotion.PREF_REDUCE_MOTION, false));
	}

	@Test
	public void backClosesThePageThenTheSheet() {
		XfProjSettingsSheet s = open(XfProjSettingsSheet.PAGE_DASH_APPS);
		assertEquals("Dashboard apps", heading(s));
		assertTrue(XfProjSettingsSheet.onBackKey(root));
		assertEquals("Car screen", heading(s));
		find(pane(s), "Edit ›").performClick();
		assertEquals("Dashboard apps", heading(s));
		// Another tab drops the page.
		tab(s, "Look");
		assertEquals("Look", heading(s));
		assertTrue(XfProjSettingsSheet.onBackKey(root));
		ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS);
		assertNull(sheet());
		assertFalse(XfProjSettingsSheet.onBackKey(root));
	}

	@Test
	public void videoSideWidthStepsByFivePercentWithinItsRange() {
		prefs.edit().putFloat(XfProjHost.PREF_SPLIT_FRACTION, .8f).commit();
		XfProjSettingsSheet s = open(XfProjSettingsSheet.TAB_SCREEN);
		View row = rowOf(find(pane(s), "80 %"));
		TextView plus = find(row, "+");
		assertFalse(plus.isEnabled());
		find(row, "−").performClick();
		assertEquals(.75f, prefs.getFloat(XfProjHost.PREF_SPLIT_FRACTION, 0f), 1e-4f);
		assertNotNull(find(row, "75 %"));
		assertTrue(plus.isEnabled());
	}

	@Test
	public void framesPerSecondAreSixtyUntilThirtyIsChosen() {
		assertEquals(60, me.aap.fermata.projection.ProjectionPrefs.fps(c));
		XfProjSettingsSheet s = open(XfProjSettingsSheet.TAB_SCREEN);
		View row = rowOf(find(pane(s), "Frames per second"));
		assertTrue(find(row, "60").isSelected());
		find(row, "30").performClick();
		assertEquals(30, me.aap.fermata.projection.ProjectionPrefs.fps(c));
		find(row, "60").performClick();
		assertEquals(60, me.aap.fermata.projection.ProjectionPrefs.fps(c));
	}

	@Test
	public void rowsStackTheirControlWhenNarrow() {
		XfProjSettingsSheet s = open(XfProjSettingsSheet.TAB_VOICE);
		XfProjSettingsSheet.Row row = (XfProjSettingsSheet.Row) rowOf(find(pane(s), "Voice channel"));
		row.measure(View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
				View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
		assertFalse(row.isStacked());
		assertTrue(row.getMeasuredHeight() >= 72);
		row.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
				View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
		assertTrue(row.isStacked());
	}
}
