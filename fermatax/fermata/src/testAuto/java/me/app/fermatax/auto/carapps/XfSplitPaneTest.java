package me.app.fermatax.auto.carapps;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import me.aap.fermata.ui.carapps.PhoneAppsReasonText;
import me.app.fermatax.auto.carapps.CarDisplayClient.State;
import me.app.fermatax.auto.carapps.XfSplitPane.Status;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class XfSplitPaneTest {
	private static final String[] FAILURES = {"no_channel", "adb_pairing_required", "no_wifi", "adb_wifi_refused",
			"adb_failed", "root_failed", "max_retries_exceeded", "startup_timeout", "none", null};

	private static Status describe(State s, String failure) {
		return XfSplitPane.describe(true, s, failure, false, false, false, false, XfSplitPane.LAUNCH_OK, "Waze");
	}

	/** The side app is drawn 140 % of the car's dpi (big buttons), lower to stay ≥ 420 dp wide: narrower, smaller. */
	@Test
	public void sideDpiFollowsTheWidthWithinBounds() {
		// Taycan car UI at 240 dpi: a wide side (960 px = half) gets 336 dpi, 48 dp buttons ≈ 14 mm
		assertEquals(336, XfSplitPane.sideDpi(960, 240, 100));
		// 768 px (40 %): 768 * 160 / 420 = 292 -> step of 10 down: 290
		assertEquals(290, XfSplitPane.sideDpi(768, 240, 100));
		// 576 px (30 %): 219 -> 210
		assertEquals(210, XfSplitPane.sideDpi(576, 240, 100));
		// 384 px: 140
		assertEquals(140, XfSplitPane.sideDpi(384, 240, 100));
		// the narrower the window, the smaller its content
		org.junit.Assert.assertTrue(XfSplitPane.sideDpi(730, 240, 100) < XfSplitPane.sideDpi(960, 240, 100));
		org.junit.Assert.assertTrue(XfSplitPane.sideDpi(540, 240, 100) < XfSplitPane.sideDpi(730, 240, 100));
		// 200 px: 120, the lowest; narrower can't go lower
		assertEquals(120, XfSplitPane.sideDpi(200, 240, 100));
		// unknown width: 140 % of the car's dpi
		assertEquals(336, XfSplitPane.sideDpi(0, 240, 100));
		// the per-app size scales it, within 120..480
		assertEquals(252, XfSplitPane.sideDpi(576, 240, 120));
		assertEquals(120, XfSplitPane.sideDpi(384, 240, 60));
		assertEquals(224, XfSplitPane.sideDpi(384, 240, 160));
		assertEquals(480, XfSplitPane.sideDpi(4000, 640, 160));
		// out-of-range sizes are clamped to 60..160 %
		assertEquals(XfSplitPane.sideDpi(576, 240, 160), XfSplitPane.sideDpi(576, 240, 500));
	}

	/** S2: every helper failure has a button that really starts the helper again; never a raw code on screen. */
	@Test
	public void everyHelperFailureOffersARealRetry() {
		for (String f : FAILURES) {
			Status st = describe(State.FAILED, f);
			assertNotNull(f, st);
			assertEquals(f, Status.START_HELPER, st.action);
			assertNotNull(f, Status.label(st.action));
			if (f != null && f.contains("_")) {
				assertFalse(f, st.headline.contains(f) || st.line.contains(f));
			}
		}
	}

	/** I3/I7: the car says what the phone row says, and a queued job means "starts by itself". */
	@Test
	public void carTextComesFromTheSharedMappingAndSaysWhenTheJobWillStartIt() {
		for (String f : FAILURES) {
			for (boolean pending : new boolean[]{false, true}) {
				Status st = XfSplitPane.describe(true, State.FAILED, f, pending, false, false, false,
						XfSplitPane.LAUNCH_OK, "Waze");
				PhoneAppsReasonText.Kind k = PhoneAppsReasonText.kind(true, f, pending);
				assertEquals(f, PhoneAppsReasonText.carHeadline(k), st.headline);
				assertEquals(f, PhoneAppsReasonText.carLine(k), st.line);
			}
		}
		Status waiting = XfSplitPane.describe(true, State.FAILED, "no_wifi", true, false, false, false,
				XfSplitPane.LAUNCH_OK, "Waze");
		assertEquals("Car sound and Waze start by themselves when the phone is next on Wi‑Fi.", waiting.line);
		Status noJob = XfSplitPane.describe(true, State.FAILED, "no_wifi", false, false, false, false,
				XfSplitPane.LAUNCH_OK, "Waze");
		assertEquals("Needs Wi‑Fi to start", noJob.headline);
		// not started yet in this process, the job queued at app start: the car says it starts by itself
		Status idleQueued = XfSplitPane.describe(true, State.IDLE, null, true, false, false, false,
				XfSplitPane.LAUNCH_OK, "Waze");
		assertEquals("Starts by itself on Wi‑Fi", idleQueued.headline);
		assertEquals(Status.START_HELPER, idleQueued.action);
		Status idle = XfSplitPane.describe(true, State.IDLE, null, false, false, false, false,
				XfSplitPane.LAUNCH_OK, "Waze");
		assertEquals("Phone apps aren't running", idle.headline);
	}

	@Test
	public void startingAndTurnedOffHaveNoButton() {
		assertEquals(Status.NONE, describe(State.STARTING, "none").action);
		assertEquals(Status.NONE, describe(State.RETRYING, "none").action);
		Status off = XfSplitPane.describe(false, State.FAILED, "no_wifi", false, false, false, false, XfSplitPane.LAUNCH_OK, "Waze");
		assertEquals("Phone apps are off", off.headline);
		assertEquals(Status.NONE, off.action);
		assertTrue(off.line.startsWith("When parked"));
	}

	@Test
	public void idleHelperCanBeStarted() {
		assertEquals(Status.START_HELPER, describe(State.IDLE, "none").action);
	}

	/** With a READY helper the tap re-runs what failed: the display attach, or the launch. */
	@Test
	public void readyFailuresRetryTheRightStep() {
		Status attach = XfSplitPane.describe(true, State.READY, "none", false, true, false, false, XfSplitPane.LAUNCH_OK, "Waze");
		assertEquals(Status.REATTACH, attach.action);
		assertEquals("Couldn't show Waze", attach.headline);

		Status launch = XfSplitPane.describe(true, State.READY, "none", false, false, false, false, XfSplitPane.LAUNCH_FAILED,
				"Waze");
		assertEquals(Status.RELAUNCH, launch.action);
		assertEquals(Status.CHOOSE_APP, launch.secondary);

		Status gone = XfSplitPane.describe(true, State.READY, "none", false, false, false, false,
				XfSplitPane.LAUNCH_NOT_INSTALLED, "this app");
		assertEquals(Status.CHOOSE_APP, gone.action);
		assertFalse(gone.headline.contains("com."));
	}

	@Test
	public void lockedPhoneHasNoButtonAndSleepingPhoneCanBeWoken() {
		Status locked = XfSplitPane.describe(true, State.READY, "none", false, false, true, true, XfSplitPane.LAUNCH_OK, "Waze");
		assertEquals("Unlock the phone", locked.headline);
		assertEquals(Status.NONE, locked.action);
		Status asleep = XfSplitPane.describe(true, State.READY, "none", false, false, false, true, XfSplitPane.LAUNCH_OK, "Waze");
		assertEquals(Status.WAKE_PHONE, asleep.action);
	}

	@Test
	public void readyAndLaunchedShowsNothing() {
		assertNull(describe(State.READY, "none"));
	}

	/** Every action a status can carry has a label, so no state shows an empty, dead button. */
	@Test
	public void everyActionHasALabel() {
		for (int a = Status.START_HELPER; a <= Status.WAKE_PHONE; a++) assertNotNull(String.valueOf(a), Status.label(a));
		assertNull(Status.label(Status.NONE));
	}

	// ------------------------------------------------------------------ veil

	/** A pane whose app is showing (no status message over the surface). */
	private static XfSplitPane pane() {
		Context ctx = RuntimeEnvironment.getApplication();
		XfSplitPane p = new XfSplitPane(ctx, "com.example.none");
		p.statusView().setVisibility(View.GONE);
		return p;
	}

	/** Over an opaque message there is nothing to wait for: the veil lifts after two frames, not the cap. */
	@Test
	public void veilOverAMessageLiftsWithoutWaitingForTheCap() {
		XfSplitPane p = pane();
		p.statusView().setVisibility(View.VISIBLE);
		p.showVeil();
		p.liftVeilAfterFirstFrame(0);
		idle(XfSplitPane.VEIL_FRAME_CAP_MS - 50);
		assertEquals(View.GONE, p.veilView().getVisibility());
	}

	private static void idle(long ms) {
		ShadowLooper.idleMainLooper(ms, java.util.concurrent.TimeUnit.MILLISECONDS);
	}

	@Test
	public void veilShowsAtOnceAndLiftsAfterTheCap() {
		XfSplitPane p = pane();
		View veil = p.veilView();
		assertEquals(View.GONE, veil.getVisibility());
		p.showVeil();
		assertEquals(View.VISIBLE, veil.getVisibility());
		assertEquals(1f, veil.getAlpha(), 0f);

		p.liftVeilAfterFirstFrame(0);
		idle(XfSplitPane.VEIL_FRAME_CAP_MS - 50);
		assertEquals(View.VISIBLE, veil.getVisibility());
		assertEquals(1f, veil.getAlpha(), 0f);
		idle(400); // cap reached, then the 150 ms fade
		assertEquals(View.GONE, veil.getVisibility());
	}

	@Test
	public void showVeilAgainCancelsAPendingLift() {
		XfSplitPane p = pane();
		View veil = p.veilView();
		p.showVeil();
		p.liftVeilAfterFirstFrame(0);
		idle(100);
		p.showVeil(); // a new resize: the old lift is stale
		idle(XfSplitPane.VEIL_FRAME_CAP_MS + 400);
		assertEquals(View.VISIBLE, veil.getVisibility());
		// ... but a veil never stays.
		idle(XfSplitPane.VEIL_FAILSAFE_MS);
		assertEquals(View.GONE, veil.getVisibility());
	}

	@Test
	public void liftIsIdempotentAndHidingTheVeilIsInstant() {
		XfSplitPane p = pane();
		View veil = p.veilView();
		p.showVeil();
		p.liftVeilAfterFirstFrame(0);
		p.liftVeilAfterFirstFrame(0);
		idle(XfSplitPane.VEIL_FRAME_CAP_MS + 400);
		assertEquals(View.GONE, veil.getVisibility());

		p.showVeil();
		p.setVisibility(View.GONE);
		assertEquals(View.GONE, veil.getVisibility());
	}

	/** Only a surfaceChanged under this veil and at the pane's new size counts as the resize. */
	@Test
	public void staleSizeSurfaceChangeDoesNotLiftTheVeil() {
		XfSplitPane p = pane();
		p.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
				View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY));
		p.layout(0, 0, 400, 300);
		android.view.SurfaceHolder holder = new android.view.SurfaceView(RuntimeEnvironment.getApplication()).getHolder();

		p.surfaceChanged(holder, 0, 400, 300); // before showVeil: belongs to no veil
		p.showVeil();
		p.surfaceChanged(holder, 0, 200, 300); // the old size, late
		p.liftVeilAfterFirstFrame(0);
		idle(XfSplitPane.VEIL_FRAME_CAP_MS - 50);
		assertEquals(View.VISIBLE, p.veilView().getVisibility());
		idle(400); // the cap still lifts it
		assertEquals(View.GONE, p.veilView().getVisibility());

		p.showVeil();
		p.liftVeilAfterFirstFrame(0);
		p.surfaceChanged(holder, 0, 400, 300); // the new size: two frames, then the fade
		idle(XfSplitPane.VEIL_FRAME_CAP_MS - 50);
		assertEquals(View.GONE, p.veilView().getVisibility());
	}

	@Test
	public void statusIsBelowTheVeilAndCatchesTouches() {
		XfSplitPane p = pane();
		assertTrue(p.indexOfChild(p.veilView()) > p.indexOfChild(p.statusView()));
		assertTrue(p.statusView().isClickable());
		assertTrue(XfSplitPane.VEIL_FRAME_CAP_MS <= 250);
	}
}
