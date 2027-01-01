package me.app.fermatax.auto.projui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.app.Notification;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.graphics.Rect;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserHandle;
import android.service.notification.StatusBarNotification;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import me.aap.fermata.projection.CarLinkState;
import me.aap.fermata.xf.XfCallState;
import me.aap.fermata.xf.XfNotifState;
import me.app.fermatax.auto.carapps.CarDisplayClient;
import me.app.fermatax.auto.carapps.XfPhoneSound;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = me.aap.fermata.FermataApplication.class, qualifiers = "w1602dp-h720dp-mdpi")
public class XfProjLibraryTest {
	private static final String WAZE = "com.waze", CHAT = "com.example.chat", DIALER = "com.example.dialer";
	/** 76 dp on the Taycan's 1.5 density. */
	private static final int TOUCH = 114, INSET = 114;

	private final List<String> calls = new ArrayList<>();
	private Context c;
	private SharedPreferences prefs;
	private FrameLayout root;
	private String playing, sideApp;

	@Before
	public void setUp() {
		c = RuntimeEnvironment.getApplication();
		prefs = c.getSharedPreferences("xf_projection_library_test", Context.MODE_PRIVATE);
		prefs.edit().clear().putString(XfProjHost.PREF_DASH_APPS, WAZE + "," + CHAT + "," + DIALER + ",com.example.gone")
				.commit();
		for (String pkg : new String[]{WAZE, CHAT, DIALER}) install(pkg);
	}

	@After
	public void tearDown() {
		XfSideDrop.cancel();
		XfNotifState.get().clear();
		XfCallState.get().clear();
		XfCallState.get().clearMissed();
		idle(0);
	}

	private void install(String pkg) {
		PackageInfo info = new PackageInfo();
		info.packageName = pkg;
		info.applicationInfo = new ApplicationInfo();
		info.applicationInfo.packageName = pkg;
		info.applicationInfo.nonLocalizedLabel = pkg.substring(pkg.lastIndexOf('.') + 1);
		shadowOf(c.getPackageManager()).installPackage(info);
	}

	private static void idle(long ms) {
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms));
	}

	private XfProjHost host() {
		return (XfProjHost) Proxy.newProxyInstance(XfProjHost.class.getClassLoader(), new Class<?>[]{XfProjHost.class},
				(proxy, method, args) -> {
					String name = method.getName();
					switch (name) {
						case "prefs": return prefs;
						case "overlayRoot": return root;
						case "syncProfile": return "USB";
						case "dialerApp": return DIALER;
						case "sideApp": return sideApp;
						case "nowPlayingTitle": return playing;
					}
					if (name.startsWith("open") || name.startsWith("show")) {
						calls.add(args == null ? name : name + Arrays.toString(args));
					}
					Class<?> r = method.getReturnType();
					if (r == boolean.class) return false;
					if (r == int.class) return 0;
					if (r == long.class) return 0L;
					if (r == float.class) return 0f;
					return null;
				});
	}

	private XfProjLibrary library(Context ctx) {
		XfProjLibrary l = new XfProjLibrary(ctx, host(), () -> calls.add("close"));
		l.setFrame(INSET, 1f);
		return l;
	}

	/** In the car's window, over everything. */
	private XfProjLibrary shown() {
		Activity a = Robolectric.buildActivity(Activity.class).setup().get();
		root = new FrameLayout(a);
		a.setContentView(root);
		XfProjLibrary l = library(a);
		root.addView(l, new FrameLayout.LayoutParams(-1, -1));
		// Robolectric leaves the app's window hidden: without this nothing in it counts as on screen.
		Object window = ReflectionHelpers.callInstanceMethod(View.class, root, "getViewRootImpl");
		ReflectionHelpers.callInstanceMethod(window, "dispatchAppVisibility",
				ReflectionHelpers.ClassParameter.from(boolean.class, true));
		idle(50);
		assertEquals(View.VISIBLE, l.getWindowVisibility());
		return l;
	}

	private static void layout(View v, int w, int h) {
		v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
				View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
		v.layout(0, 0, w, h);
	}

	private static Rect in(ViewGroup root, View v) {
		Rect r = new Rect(0, 0, v.getWidth(), v.getHeight());
		root.offsetDescendantRectToMyCoords(v, r);
		return r;
	}

	private static List<View> tiles(XfProjLibrary l) {
		List<View> tiles = new ArrayList<>();
		for (String grid : new String[]{"play", "phones"}) {
			ViewGroup g = ReflectionHelpers.getField(l, grid);
			for (int i = 0; i < g.getChildCount(); i++) tiles.add(g.getChildAt(i));
		}
		return tiles;
	}

	private static View tile(XfProjLibrary l, String name) {
		for (View v : tiles(l)) if (v.getContentDescription().toString().startsWith(name)) return v;
		throw new AssertionError("no tile " + name);
	}

	/** Every tile inside the content's width, big enough and apart from the others; the header and status clear. */
	private static void checkLayout(XfProjLibrary l, int w, int h, int left, int right) {
		layout(l, w, h);
		String at = " at " + w + "x" + h;
		List<Rect> all = new ArrayList<>();
		for (View v : tiles(l)) {
			Rect r = in(l, v);
			String what = v.getContentDescription() + " " + r + at;
			assertTrue(what, r.left >= left && r.right <= right);
			assertTrue(what, r.width() >= TOUCH && r.height() >= TOUCH);
			for (Rect o : all) assertFalse(what + " over " + o, Rect.intersects(r, o));
			all.add(r);
		}
		assertEquals("no tile for the app that is gone", 5 + 3 + 1, all.size());
		View scroll = ReflectionHelpers.getField(l, "scroll"), close = ReflectionHelpers.getField(l, "closeButton");
		View status = ReflectionHelpers.getField(l, "status"), title = ReflectionHelpers.getField(l, "title");
		Rect x = in(l, close);
		assertTrue("close " + x + at, x.width() >= TOUCH && x.height() >= TOUCH && x.right <= w && x.top >= 0);
		assertFalse(Rect.intersects(x, in(l, title)));
		assertTrue(in(l, title).left == left && in(l, status).bottom <= h);
		assertTrue("status over the tiles" + at, in(l, scroll).bottom <= in(l, status).top);
		ViewGroup items = (ViewGroup) status;
		for (int i = 0; i < items.getChildCount(); i++) {
			if (items.getChildAt(i).getVisibility() == View.VISIBLE) {
				assertTrue("status item " + i + at, in(l, items.getChildAt(i)).right <= right);
			}
		}
	}

	@Test
	public void theTilesFitEveryWidth() {
		XfProjLibrary l = library(c);
		checkLayout(l, 1602, 720, 138, 1602 - 48);
		ViewGroup play = ReflectionHelpers.getField(l, "play"), phones = ReflectionHelpers.getField(l, "phones");
		View scroll = ReflectionHelpers.getField(l, "scroll");
		assertEquals("our pages in one row", play.getChildAt(0).getTop(), play.getChildAt(4).getTop());
		assertFalse("two rows need no scrolling", scroll.canScrollVertically(1));
		// Beside Waze, and narrower still.
		checkLayout(l, 1069, 720, 138, 1069 - 29);
		assertEquals(play.getChildAt(0).getTop(), play.getChildAt(4).getTop());
		assertFalse(scroll.canScrollVertically(1));
		checkLayout(l, 780, 720, 138, 780 - 29);
		assertTrue("the rest scrolls", scroll.canScrollVertically(1));
		assertEquals("one grid", play.getChildAt(1).getLeft(), phones.getChildAt(1).getLeft());
		// And back.
		checkLayout(l, 1602, 720, 138, 1602 - 48);
	}

	@Test
	public void theSideMenuAndTheScaleMoveTheContent() {
		XfProjLibrary l = library(c);
		layout(l, 1602, 720);
		l.setFrame(300, 1f);
		checkLayout(l, 1602, 720, 324, 1602 - 48);
		l.setFrame(0, .8f);
		layout(l, 1280, 576);
		Rect first = in(l, tiles(l).get(0));
		assertEquals(19, first.left);
		assertEquals(120, first.height());
	}

	@Test
	public void everyTileOpensItsPageAndClosesThePanel() {
		XfProjLibrary l = library(c);
		String[][] expected = {{"YouTube", "openYoutube"}, {"Web", "openWeb"}, {"History", "openYoutubeHistory"},
				{"Bookmarks", "openWebBookmarks"}, {"Files", "openFiles"}, {"waze", "openAppAt[" + WAZE + ", 0]"},
				{"chat", "openAppAt[" + CHAT + ", 0]"}, {"dialer", "openAppAt[" + DIALER + ", 0]"},
				{"Edit apps", "showSettings[" + XfProjSettingsSheet.PAGE_DASH_APPS + "]"}};
		assertEquals(expected.length, tiles(l).size());
		for (String[] e : expected) {
			calls.clear();
			View tile = tile(l, e[0]);
			assertTrue(e[0], tile.isFocusable());
			tile.performClick();
			assertEquals(Arrays.asList(e[1], "close"), calls);
		}
		// With a video loaded: back to it as it is.
		playing = "A video";
		calls.clear();
		tile(l, "YouTube").performClick();
		assertEquals(Arrays.asList("showYoutube", "close"), calls);
	}

	@Test
	public void onlyTheCrossClosesNotATapBetweenTheTiles() {
		XfProjLibrary l = shown();
		Rect a = in(l, tiles(l).get(0)), b = in(l, tiles(l).get(1));
		assertTrue("the sky under it gets nothing", tap(l, (a.right + b.left) / 2f, a.centerY()));
		assertTrue(tap(l, l.getWidth() / 2f, l.getHeight() - 4));
		assertEquals(Collections.emptyList(), calls);
		View close = ReflectionHelpers.getField(l, "closeButton");
		assertNotNull(close.getContentDescription());
		assertEquals("its glyph's box", 56, close.getWidth() - close.getPaddingLeft() - close.getPaddingRight());
		close.performClick();
		assertEquals(Collections.singletonList("close"), calls);
	}

	private static boolean tap(View v, float x, float y) {
		boolean taken = touch(v, MotionEvent.ACTION_DOWN, x, y);
		touch(v, MotionEvent.ACTION_UP, x, y);
		idle(50);
		return taken;
	}

	private static boolean touch(View v, int action, float x, float y) {
		long now = SystemClock.uptimeMillis();
		MotionEvent e = MotionEvent.obtain(now, now, action, x, y, 0);
		boolean taken = v.dispatchTouchEvent(e);
		e.recycle();
		return taken;
	}

	@Test
	public void aTileDroppedOnAHalfOpensThereAndClosesThePanel() {
		XfProjLibrary l = shown();
		Rect r = in(l, tile(l, "waze"));
		touch(l, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY());
		touch(l, MotionEvent.ACTION_MOVE, r.centerX() + 60, r.centerY());
		touch(l, MotionEvent.ACTION_MOVE, 1200, 300);
		touch(l, MotionEvent.ACTION_UP, 1200, 300);
		assertEquals(Arrays.asList("openAppAt[" + WAZE + ", " + XfProjHost.SIDE_RIGHT + "]", "close"), calls);
		// Held without moving: only the preview, nothing opens and the panel stays.
		calls.clear();
		touch(l, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY());
		idle(400);
		touch(l, MotionEvent.ACTION_UP, r.centerX(), r.centerY());
		assertEquals(Collections.emptyList(), calls);
	}

	private void post(String pkg, String key) {
		Notification n = new Notification.Builder(c, "c").setContentTitle("Someone").setContentText(key)
				.setCategory(Notification.CATEGORY_MESSAGE).setWhen(100).build();
		XfNotifState.get().posted(new StatusBarNotification(pkg, pkg, key.hashCode(), key, 0, 0, 0, n,
				UserHandle.getUserHandleForUid(0), 1000L), "me.app.fermatax");
		idle(50);
	}

	@Test
	public void unreadMessagesAndAMissedCallShowOnTheirTiles() {
		XfProjLibrary l = shown();
		Object chat = badge(l, CHAT), dialer = badge(l, DIALER);
		TextView bubble = ReflectionHelpers.getField(chat, "bubble");
		View dot = ReflectionHelpers.getField(dialer, "dot");
		assertEquals(View.GONE, bubble.getVisibility());
		assertEquals(View.GONE, dot.getVisibility());
		post(CHAT, "one");
		post(CHAT, "two");
		assertEquals(View.VISIBLE, bubble.getVisibility());
		assertEquals("2", bubble.getText().toString());
		assertEquals("chat, 2 unread messages", tile(l, "chat").getContentDescription().toString());
		Rect in = in((ViewGroup) tile(l, "chat"), bubble);
		assertTrue("inside its tile: " + in, in.top >= 0 && in.right + bubble.getTranslationX() <= tile(l, "chat").getWidth());
		XfCallState.get().missedPosted("missed", 10, false);
		idle(50);
		assertEquals(View.VISIBLE, dot.getVisibility());
		assertEquals("dialer, missed call", tile(l, "dialer").getContentDescription().toString());
		XfCallState.get().clearMissed();
		XfNotifState.get().clear();
		idle(50);
		assertEquals(View.GONE, dot.getVisibility());
		assertEquals(View.GONE, bubble.getVisibility());

		// Hidden: left as it is; shown again it catches up.
		l.setVisibility(View.GONE);
		post(CHAT, "three");
		assertEquals(View.GONE, bubble.getVisibility());
		l.setVisibility(View.VISIBLE);
		assertEquals(View.VISIBLE, bubble.getVisibility());
	}

	private static Object badge(XfProjLibrary l, String pkg) {
		java.util.Map<String, ?> badges = ReflectionHelpers.getField(l, "badges");
		return badges.get(pkg);
	}

	@Test
	public void thePhoneTilesAreBuiltAgainOnlyWhenTheyChange() {
		XfProjLibrary l = library(c);
		View waze = tile(l, "waze");
		l.refresh();
		assertTrue(waze == tile(l, "waze"));
		prefs.edit().putString(XfProjHost.PREF_DASH_APPS, CHAT).commit();
		l.refresh();
		ViewGroup phones = ReflectionHelpers.getField(l, "phones");
		assertEquals(2, phones.getChildCount());
		assertEquals("chat", phones.getChildAt(0).getContentDescription().toString());
		// No apps chosen: the way to choose them stays.
		prefs.edit().putString(XfProjHost.PREF_DASH_APPS, "").commit();
		l.refresh();
		assertEquals(1, phones.getChildCount());
		assertEquals("Edit apps", phones.getChildAt(0).getContentDescription().toString());
	}

	/** Who listens now: the client, the captured sound, the link, the messages, the missed calls, the receivers. */
	private int[] listeners() {
		Object link = ReflectionHelpers.getStaticField(CarLinkState.class, "INSTANCE");
		return new int[]{size(ReflectionHelpers.getField(CarDisplayClient.get(), "stateListeners")),
				size(ReflectionHelpers.getStaticField(XfPhoneSound.class, "listeners")),
				size(ReflectionHelpers.getField(link, "listeners")),
				size(ReflectionHelpers.getField(XfNotifState.get(), "listeners")),
				size(ReflectionHelpers.getField(XfCallState.get(), "missedListeners")),
				shadowOf(RuntimeEnvironment.getApplication()).getRegisteredReceivers().size()};
	}

	private static int size(Object c) {
		return ((Collection<?>) c).size();
	}

	@Test
	public void itListensOnlyWhileAttached() {
		int[] before = listeners();
		XfProjLibrary l = shown();
		int[] on = listeners();
		for (int i = 0; i < before.length; i++) assertTrue("source " + i, on[i] > before[i]);
		root.removeView(l);
		idle(50);
		int[] after = listeners();
		for (int i = 0; i < before.length; i++) assertEquals("source " + i, on[i] - 1, after[i]);
	}

	@Test
	public void comesInAndGoesOut() {
		XfProjLibrary l = shown();
		l.enter();
		idle(400);
		assertEquals(1f, l.getAlpha(), 0f);
		View panel = ReflectionHelpers.getField(l, "panel");
		assertEquals(0f, panel.getTranslationY(), 0f);

		l.exit(() -> calls.add("end"));
		tile(l, "Web").performClick();
		assertEquals("no taps on the way out", Collections.emptyList(), calls);
		idle(400);
		assertEquals(Collections.singletonList("end"), calls);
		assertEquals(0f, l.getAlpha(), 0f);

		// Opened again before it was gone: it stays.
		calls.clear();
		l.enter();
		idle(400);
		l.exit(() -> calls.add("end"));
		l.enter();
		idle(400);
		assertEquals(Collections.emptyList(), calls);
		assertEquals(1f, l.getAlpha(), 0f);
	}
}
