package me.app.fermatax.auto.projui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.time.Duration;

/** The car window never keeps the phone's screen on (2026-12-25: the phone at 43 °C). */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = me.aap.fermata.FermataApplication.class)
public class XfCarRootTest {
	private Activity a;
	private XfCarRoot root;
	private FrameLayout page;

	@Before
	public void show() {
		a = Robolectric.buildActivity(Activity.class).setup().get();
		root = new XfCarRoot(a);
		page = new FrameLayout(a);
		root.addView(page);
		a.setContentView(root);
		Shadows.shadowOf(Looper.getMainLooper()).idle();
	}

	/** The web view's way: a view is added, then asks for the screen while the video plays. */
	@Test
	public void aViewThatAsksForTheScreenIsRefusedAtOnce() {
		View anchor = new View(a);
		page.addView(anchor);
		Shadows.shadowOf(Looper.getMainLooper()).idle();
		anchor.setKeepScreenOn(true);
		assertFalse(anchor.getKeepScreenOn());
		// The web view lets it go when the video ends: nothing to it.
		anchor.setKeepScreenOn(false);
		assertFalse(anchor.getKeepScreenOn());
	}

	/** Two in a row: Android tells the root of the first only, the second is found by the check. */
	@Test
	public void aRequestWhileAnotherWaitsIsFoundLater() {
		View first = new View(a);
		page.addView(first);
		Shadows.shadowOf(Looper.getMainLooper()).idle();
		first.setKeepScreenOn(true);
		page.setKeepScreenOn(true);
		Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11));
		assertFalse(first.getKeepScreenOn());
		assertFalse(page.getKeepScreenOn());
	}

	@Test
	public void aViewAddedWithTheRequestIsFoundLater() {
		View v = new View(a);
		v.setKeepScreenOn(true);
		page.addView(v);
		Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11));
		assertFalse(v.getKeepScreenOn());
	}

	@Test
	public void outsideTheCarWindowItIsLeftAlone() {
		FrameLayout phone = new FrameLayout(a);
		View v = new View(a);
		phone.addView(v);
		a.setContentView(phone);
		v.setKeepScreenOn(true);
		assertTrue(v.getKeepScreenOn());
	}

	@Test
	public void theWindowsOwnFlagGoesAndTheOthersStay() {
		WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
		lp.flags = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
		XfCarRoot.release(lp);
		assertEquals(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, lp.flags);
	}
}
