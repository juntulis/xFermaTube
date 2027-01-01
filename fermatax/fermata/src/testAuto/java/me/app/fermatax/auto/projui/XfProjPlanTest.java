package me.app.fermatax.auto.projui;

import static me.app.fermatax.auto.projui.XfProjPlan.HOME;
import static me.app.fermatax.auto.projui.XfProjPlan.LEFT;
import static me.app.fermatax.auto.projui.XfProjPlan.NAV;
import static me.app.fermatax.auto.projui.XfProjPlan.ONE_LEFT;
import static me.app.fermatax.auto.projui.XfProjPlan.ONE_RIGHT;
import static me.app.fermatax.auto.projui.XfProjPlan.OTHER;
import static me.app.fermatax.auto.projui.XfProjPlan.RIGHT;
import static me.app.fermatax.auto.projui.XfProjPlan.TWO;
import static me.app.fermatax.auto.projui.XfProjPlan.VIDEO;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class XfProjPlanTest {
	@Test
	public void aNotificationOpensNarrowBesideAVideoOrTheNavigationAlone() {
		XfProjPlan.Place p = XfProjPlan.forNotification(ONE_LEFT, VIDEO, HOME);
		assertEquals(RIGHT, p.side);
		assertTrue(p.narrow);
		assertFalse(p.full);
		p = XfProjPlan.forNotification(ONE_RIGHT, HOME, NAV);
		assertEquals(LEFT, p.side);
		assertTrue(p.narrow);
	}

	@Test
	public void aNotificationTakesTheScreenFromTheHomeScreenOrAnotherApp() {
		XfProjPlan.Place p = XfProjPlan.forNotification(ONE_LEFT, HOME, NAV);
		assertEquals(LEFT, p.side);
		assertTrue(p.full);
		p = XfProjPlan.forNotification(ONE_RIGHT, NAV, OTHER);
		assertEquals(RIGHT, p.side);
		assertTrue(p.full);
	}

	@Test
	public void ofTwoWindowsANotificationReplacesTheLessNeededOne() {
		assertEquals(LEFT, XfProjPlan.forNotification(TWO, VIDEO, NAV).side);
		assertEquals(RIGHT, XfProjPlan.forNotification(TWO + 1, NAV, VIDEO).side);
		assertEquals(LEFT, XfProjPlan.forNotification(TWO, HOME, OTHER).side);
		XfProjPlan.Place same = XfProjPlan.forNotification(TWO, VIDEO, VIDEO);
		assertEquals(RIGHT, same.side);
		assertFalse(same.narrow);
		assertFalse(same.full);
	}

	@Test
	public void fullScreenPressedAgainGoesBackToTheLayoutBefore() {
		XfProjPlan.FullScreen f = new XfProjPlan.FullScreen();
		assertEquals(ONE_RIGHT, f.toggle(TWO + 2, ONE_RIGHT));
		assertEquals(TWO + 2, f.toggle(ONE_RIGHT, ONE_RIGHT));
		// From one window alone to the other alone: still back to the two there were.
		assertEquals(ONE_LEFT, f.toggle(TWO + 1, ONE_LEFT));
		assertEquals(ONE_RIGHT, f.toggle(ONE_LEFT, ONE_RIGHT));
		assertEquals(TWO + 1, f.toggle(ONE_RIGHT, ONE_RIGHT));
		// Nothing remembered: the plain two windows.
		assertEquals(TWO, f.toggle(ONE_LEFT, ONE_LEFT));
		f.toggle(TWO + 1, ONE_LEFT);
		f.forget();
		assertEquals(TWO, f.toggle(ONE_LEFT, ONE_LEFT));
	}

	@Test
	public void pinsAreTakenOffOrAddedWhileThereIsRoom() {
		List<String> pins = Arrays.asList("a", "b", "c");
		assertEquals(Arrays.asList("a", "c"), XfProjPlan.togglePin(pins, "b"));
		List<String> four = XfProjPlan.togglePin(pins, "d");
		assertEquals(Arrays.asList("a", "b", "c", "d"), four);
		assertSame(four, XfProjPlan.togglePin(four, "e"));
	}

	@Test
	public void theAppUsedLastLeadsTheRecentOnes() {
		List<String> r = Arrays.asList("a", "b", "c", "d", "e");
		assertEquals(Arrays.asList("c", "a", "b", "d", "e"), XfProjPlan.used(r, "c"));
		assertEquals(Arrays.asList("x", "a", "b", "c", "d"), XfProjPlan.used(r, "x"));
		assertEquals(Collections.singletonList("x"), XfProjPlan.used(Collections.emptyList(), "x"));
	}

	@Test
	public void listsAreKeptAsCommaSeparatedText() {
		assertEquals(Arrays.asList("a", "b"), XfProjPlan.parse(" a, b,,a "));
		assertTrue(XfProjPlan.parse(null).isEmpty());
		assertTrue(XfProjPlan.parse("").isEmpty());
		assertEquals("a,b", XfProjPlan.format(Arrays.asList("a", "b")));
	}

	@Test
	public void aPinnedAppMovesOnePlaceAndStopsAtTheEnds() {
		List<String> pins = Arrays.asList("a", "b", "c");
		assertEquals(Arrays.asList("b", "a", "c"), XfProjPlan.movePin(pins, "b", -1));
		assertEquals(Arrays.asList("a", "c", "b"), XfProjPlan.movePin(pins, "b", 1));
		assertSame(pins, XfProjPlan.movePin(pins, "a", -1));
		assertSame(pins, XfProjPlan.movePin(pins, "c", 1));
		assertSame(pins, XfProjPlan.movePin(pins, "x", 1));
		assertSame(pins, XfProjPlan.movePin(pins, "b", 0));
	}

	@Test
	public void theSearchIgnoresCaseAndAccents() {
		assertTrue(XfProjPlan.matches("\u017dinut\u0117s", "zin"));
		assertTrue(XfProjPlan.matches("YouTube Music", "TUBE m"));
		assertTrue(XfProjPlan.matches("Waze", ""));
		assertTrue(XfProjPlan.matches("Waze", "  "));
		assertFalse(XfProjPlan.matches("Waze", "maps"));
	}

	@Test
	public void aRememberedShareIsTheNearestStepAndOnlyWithinTheLimits() {
		for (int pct : XfProjPlan.SHARES) assertEquals(pct / 100f, XfProjPlan.share(pct / 100f), 0f);
		assertEquals(.4f, XfProjPlan.share(.38f), 0f);
		assertEquals(.6f, XfProjPlan.share(.62f), 0f);
		assertEquals(.4f, XfProjPlan.share(.351f), 0f);
		assertEquals(.3f, XfProjPlan.share(.349f), 0f);
		assertEquals(.3f, XfProjPlan.share(.2f), 0f);
		assertEquals(.7f, XfProjPlan.share(.8f), 0f);
		assertEquals(0f, XfProjPlan.share(0f), 0f);
		assertEquals(0f, XfProjPlan.share(.1f), 0f);
		assertEquals(0f, XfProjPlan.share(.95f), 0f);
		assertEquals(0f, XfProjPlan.share(Float.NaN), 0f);
	}
}
