package me.app.fermatax.auto.projui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = me.aap.fermata.FermataApplication.class)
public class XfFocusRingTest {

	@Test
	public void attachesAsTheLastFullSizeChildAndNeverTakesTouchOrFocus() {
		Activity a = Robolectric.buildActivity(Activity.class).setup().get();
		FrameLayout overlay = new FrameLayout(a);
		a.setContentView(overlay);
		overlay.addView(new View(a));
		XfFocusRing ring = new XfFocusRing(a);
		ring.attachTo(overlay);
		assertSame(ring, overlay.getChildAt(overlay.getChildCount() - 1));
		assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, ring.getLayoutParams().width);
		assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, ring.getLayoutParams().height);
		assertFalse(ring.isClickable());
		assertFalse(ring.isFocusable());
		assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, ring.getImportantForAccessibility());
		// Attaching twice doesn't add it twice.
		ring.attachTo(overlay);
		assertEquals(2, overlay.getChildCount());
	}

	@Test
	public void detachRemovesItAndFocusChangesAfterwardAreHarmless() {
		Activity a = Robolectric.buildActivity(Activity.class).setup().get();
		FrameLayout overlay = new FrameLayout(a);
		a.setContentView(overlay);
		View button = new View(a);
		button.setFocusable(true);
		XfFocusRing.setRadius(button, 24);
		overlay.addView(button, 200, 100);
		XfFocusRing ring = new XfFocusRing(a);
		ring.attachTo(overlay);
		button.requestFocus();
		ring.detach();
		assertNull(ring.getParent());
		assertEquals(1, overlay.getChildCount());
		button.clearFocus();
		button.requestFocus();
		ring.detach(); // twice is fine
	}
}
