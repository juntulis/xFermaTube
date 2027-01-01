package me.app.fermatax.auto.projui;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = me.aap.fermata.FermataApplication.class)
public class XfFocusScopeTest {
	private Activity a;
	private ViewGroup window;
	private FrameLayout overlay;
	/** Our screen's two buttons, always behind the layers. */
	private View behind1, behind2;

	@Before
	public void screen() {
		a = Robolectric.buildActivity(Activity.class).setup().get();
		overlay = new FrameLayout(a);
		a.setContentView(overlay);
		window = (ViewGroup) a.getWindow().getDecorView();
		LinearLayout row = column();
		behind1 = button(row);
		behind2 = button(row);
		overlay.addView(row, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
		// A floating card: takes touches, but isn't a layer.
		FrameLayout card = new FrameLayout(a);
		card.setClickable(true);
		overlay.addView(card, new FrameLayout.LayoutParams(300, WRAP_CONTENT));
		new XfFocusRing(a).attachTo(overlay);
		layout();
	}

	@Test
	public void withoutALayerTheWholeWindowIsWalked() {
		assertNull(XfFocusScope.layer(overlay));
		assertFalse(XfFocusScope.isBehind(window, overlay));
		focus(behind1);
		assertTrue(XfFocusScope.move(window, overlay, View.FOCUS_FORWARD));
		assertSame(behind2, window.findFocus());
		assertTrue(XfFocusScope.move(window, overlay, View.FOCUS_UP));
		assertSame(behind1, window.findFocus());
	}

	@Test
	public void theFocusComesIntoAnOpenLayerAndStaysThere() {
		focus(behind2);
		FrameLayout layer = layer();
		LinearLayout card = (LinearLayout) layer.getChildAt(0);
		View first = button(card), second = button(card);
		layout();
		assertSame(layer, XfFocusScope.layer(overlay));
		assertTrue(XfFocusScope.isBehind(window, overlay));
		assertTrue(XfFocusScope.move(window, overlay, View.FOCUS_FORWARD));
		assertSame(first, window.findFocus());
		assertFalse(XfFocusScope.isBehind(window, overlay));
		for (int dir : new int[]{View.FOCUS_FORWARD, View.FOCUS_FORWARD, View.FOCUS_BACKWARD, View.FOCUS_DOWN,
				View.FOCUS_DOWN, View.FOCUS_LEFT, View.FOCUS_UP, View.FOCUS_UP, View.FOCUS_RIGHT}) {
			XfFocusScope.move(window, overlay, dir);
			View f = window.findFocus();
			assertTrue("left the layer, direction " + dir, (f == first) || (f == second));
		}
	}

	@Test
	public void aLayerThatHasTheFocusItselfHandsItToItsViews() {
		FrameLayout layer = layer();
		layer.setFocusable(true);
		layer.setFocusableInTouchMode(true);
		LinearLayout card = (LinearLayout) layer.getChildAt(0);
		View first = button(card), second = button(card);
		layout();
		for (int dir : new int[]{View.FOCUS_DOWN, View.FOCUS_FORWARD}) {
			// A press on the layer itself would be a tap beside its card: it closes.
			layer.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
			assertTrue(layer.requestFocus());
			layer.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
			assertTrue(XfFocusScope.isBehind(window, overlay));
			assertTrue(XfFocusScope.move(window, overlay, dir));
			assertSame(first, window.findFocus());
		}
		// Round and round: never the layer.
		assertTrue(XfFocusScope.move(window, overlay, View.FOCUS_FORWARD));
		assertSame(second, window.findFocus());
		assertTrue(XfFocusScope.move(window, overlay, View.FOCUS_FORWARD));
		assertSame(first, window.findFocus());
		assertTrue(XfFocusScope.move(window, overlay, View.FOCUS_BACKWARD));
		assertSame(second, window.findFocus());
	}

	@Test
	public void backgroundsAreNoStopsButButtonsMadeOfViewsAre() {
		FrameLayout layer = layer();
		LinearLayout card = (LinearLayout) layer.getChildAt(0);
		LinearLayout tile = column(); // an app's tile: an icon and a name in a clickable column
		tile.addView(new View(a), 50, 30);
		tile.setOnClickListener(v -> {
		});
		card.addView(tile, 200, 60);
		View last = button(card);
		layout();
		assertTrue(card.isFocusable()); // Android's own doing
		assertTrue(XfFocusScope.move(window, overlay, View.FOCUS_FORWARD));
		assertSame(tile, window.findFocus());
		assertFalse(card.isFocusable());
		assertFalse(layer.isFocusable());
		assertTrue(layer.isClickable()); // a tap beside the card still closes
		assertTrue(XfFocusScope.move(window, overlay, View.FOCUS_FORWARD));
		assertSame(last, window.findFocus());
	}

	@Test
	public void theTopmostOpenLayerCountsAndAClosingOneDoesNot() {
		FrameLayout drawer = layer(), where = layer();
		assertSame(where, XfFocusScope.layer(overlay));
		overlay.removeView(where);
		assertSame(drawer, XfFocusScope.layer(overlay));
		// The drawer sliding out: only its picture is left.
		drawer.setClickable(false);
		assertNull(XfFocusScope.layer(overlay));
	}

	@Test
	public void anEmptyLayerKeepsTheFocusFromGoingBehindIt() {
		focus(behind1);
		layer();
		layout();
		assertFalse(XfFocusScope.move(window, overlay, View.FOCUS_FORWARD));
		assertSame(behind1, window.findFocus());
		assertTrue(XfFocusScope.isBehind(window, overlay)); // and the key is swallowed (XfProjectionUi.onCarKey)
	}

	private FrameLayout layer() {
		FrameLayout l = new FrameLayout(a);
		l.setOnClickListener(v -> {
		});
		LinearLayout card = column();
		card.setClickable(true);
		l.addView(card, new FrameLayout.LayoutParams(400, MATCH_PARENT));
		overlay.addView(l, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
		return l;
	}

	private LinearLayout column() {
		LinearLayout l = new LinearLayout(a);
		l.setOrientation(LinearLayout.VERTICAL);
		return l;
	}

	private View button(LinearLayout parent) {
		View v = new View(a);
		v.setFocusable(true);
		v.setClickable(true);
		parent.addView(v, 200, 60);
		return v;
	}

	private void focus(View v) {
		assertTrue(v.requestFocusFromTouch() || v.requestFocus());
		assertSame(v, window.findFocus());
	}

	private void layout() {
		window.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY),
				View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY));
		window.layout(0, 0, 1280, 720);
	}
}
