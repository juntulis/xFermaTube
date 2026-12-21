package me.app.fermatax.auto.projui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Path;
import android.os.Looper;
import android.view.View;
import android.widget.FrameLayout;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import me.aap.fermata.ui.glass.nav.NavTurnInfo;
import me.aap.fermata.ui.glass.nav.NavTurnInfo.TurnDirection;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class XfProjNavCardTest {
	private final List<String> opened = new ArrayList<>();
	private XfProjNavCard card;

	@Before
	public void setUp() {
		XfProjHost host = (XfProjHost) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[]{XfProjHost.class}, (proxy, method, args) -> {
					// The card opens its app by the one rule for every path (its own place and width).
					if ("openAppAt".equals(method.getName())) opened.add(args[0] + "@" + args[1]);
					Class<?> r = method.getReturnType();
					if (r == boolean.class) return false;
					if (r == int.class) return 0;
					return null;
				});
		Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
		card = new XfProjNavCard(activity, host);
		FrameLayout root = new FrameLayout(activity);
		root.addView(card, new FrameLayout.LayoutParams(600, FrameLayout.LayoutParams.WRAP_CONTENT));
		activity.setContentView(root);
		shadowOf(Looper.getMainLooper()).idle();
	}

	private static NavTurnInfo turn(TurnDirection d, String dist, String what, String eta, String pkg) {
		return new NavTurnInfo(true, d, what, dist, eta, "", null, pkg);
	}

	@Test
	public void hiddenWithoutNavigation() {
		assertEquals(View.GONE, card.getVisibility());
		card.onNavTurnUpdated(NavTurnInfo.inactive());
		assertEquals(View.GONE, card.getVisibility());
		// Active but nothing to show.
		card.onNavTurnUpdated(turn(TurnDirection.STRAIGHT, "", "", "", "com.waze"));
		assertEquals(View.GONE, card.getVisibility());
	}

	@Test
	public void showsTheTurnAndOpensItsApp() {
		card.onNavTurnUpdated(turn(TurnDirection.TURN_LEFT, "300 m", "Turn left", "14:05", "com.google.android.apps.maps"));
		assertEquals(View.VISIBLE, card.getVisibility());
		assertEquals(TurnDirection.TURN_LEFT, card.shownDirection());
		assertNotNull(card.shownInfo());
		card.performClick();
		assertEquals(List.of("com.google.android.apps.maps@" + XfProjHost.SIDE_DEFAULT), opened);
	}

	@Test
	public void unknownAppOpensWaze() {
		card.onNavTurnUpdated(turn(TurnDirection.STRAIGHT, "2 km", "", "", null));
		assertEquals(View.VISIBLE, card.getVisibility());
		card.performClick();
		assertEquals(List.of(XfProjNavCard.DEFAULT_NAV_APP + "@" + XfProjHost.SIDE_DEFAULT), opened);
	}

	@Test
	public void endedNavigationHidesIt() {
		card.onNavTurnUpdated(turn(TurnDirection.TURN_RIGHT, "100 m", "Turn right", "", "com.waze"));
		assertEquals(View.VISIBLE, card.getVisibility());
		card.onNavTurnUpdated(NavTurnInfo.inactive());
		assertEquals(View.GONE, card.getVisibility());
		assertNull(card.shownInfo());
	}

	@Test
	public void staleInfoIsNotShown() {
		NavTurnInfo i = turn(TurnDirection.STRAIGHT, "1 km", "Go", "", "com.waze");
		assertTrue(XfProjNavCard.showable(i, i.getTimestamp() + XfProjNavCard.STALE_MS - 1));
		assertFalse(XfProjNavCard.showable(i, i.getTimestamp() + XfProjNavCard.STALE_MS));
		assertFalse(XfProjNavCard.showable(null, 0));
	}

	@Test
	public void showsThePrototypeFields() {
		card.onNavTurnUpdated(new NavTurnInfo(true, TurnDirection.TURN_RIGHT, "300 m · Main Street", "300 m",
				"14:32", "18 min · 12 km", null, "com.waze"));
		assertEquals("300 m|Main Street|WAZE|14:32 · 18 min", card.shownText().toString());
		// Unknown app: no tag; no distance: the instruction is the big line.
		card.onNavTurnUpdated(turn(TurnDirection.STRAIGHT, "", "Keep going", "", null));
		assertEquals("Keep going|||", card.shownText().toString());
	}

	@Test
	public void textHelpers() {
		assertEquals("Turn right onto Main St", XfProjNavCard.street("300 m", "300 m - Turn right onto Main St"));
		assertEquals("Turn right", XfProjNavCard.street("", " Turn right "));
		assertEquals("Turn right", XfProjNavCard.street("1 km", "Turn right"));
		assertEquals("18 min", XfProjNavCard.timeLeft("18 min · 12 km", "14:32"));
		assertEquals("1 h 5 min", XfProjNavCard.timeLeft("1 h 5 min left", ""));
		assertEquals("1 hr 30 mins", XfProjNavCard.timeLeft("1 hr 30 mins", ""));
		assertEquals("18 minutes", XfProjNavCard.timeLeft("18 minutes · 12 km", ""));
		assertEquals("", XfProjNavCard.timeLeft("12 km", "14:32"));
		assertEquals("", XfProjNavCard.timeLeft("", ""));
	}

	@Test
	public void everyDirectionDraws() {
		Bitmap bmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
		Canvas canvas = new Canvas(bmp);
		for (TurnDirection d : TurnDirection.values()) {
			Path p = new Path();
			XfProjNavCard.Arrow.build(p, d);
			assertFalse(d.name(), p.isEmpty());
			card.onNavTurnUpdated(turn(d, "50 m", "", "", "com.waze"));
			assertEquals(d, card.shownDirection());
			card.draw(canvas);
		}
		assertTrue(XfProjNavCard.Arrow.mirrored(TurnDirection.SHARP_LEFT));
		assertFalse(XfProjNavCard.Arrow.mirrored(TurnDirection.U_TURN));
	}
}
