package me.aap.fermata.xf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = Application.class)
public class XfReserveSyncTest {
	private final Application app = RuntimeEnvironment.getApplication();
	private final SharedPreferences prefs = app.getSharedPreferences(XfSyncPrefs.PREFS, Context.MODE_PRIVATE);
	private final List<Integer> shifts = new ArrayList<>(), sets = new ArrayList<>();
	private final IntConsumer onShift = shifts::add, onSet = sets::add;
	private XfReserveSync sync;

	@Before
	public void start() {
		prefs.edit().clear().commit();
		XfSyncPrefs.setCar(app, "Taycan");
		XfSyncPrefs.addShiftListener(onShift);
		XfSyncPrefs.addProjectionListener(onSet);
		sync = new XfReserveSync(app);
	}

	@After
	public void end() {
		XfSyncPrefs.removeShiftListener(onShift);
		XfSyncPrefs.removeProjectionListener(onSet);
		prefs.edit().clear().commit();
		XfSoundDelay.set(app, 0);
	}

	/** As a page or the microphone saves it. */
	private void saved(int delay) {
		prefs.edit().putInt("d_proj@taycan", delay).putInt("o_proj@taycan", 0).commit();
		idle();
	}

	private void stream(int reserve) {
		sync.onReserve(-1);
		idle();
		sync.onReserve(reserve);
		idle();
	}

	private int delay() {
		return XfSyncPrefs.projectionDelayMs(app);
	}

	private static void idle() {
		Shadows.shadowOf(Looper.getMainLooper()).idle();
	}

	/** The drive of 2026-12-21: 939 ms held with the delay 989, after a reconnect 853 (927 measured a minute later). */
	@Test
	public void theDelayFollowsTheReserveOfANewStream() {
		stream(939);
		saved(989);
		assertEquals(939, prefs.getInt("b_proj@taycan", -1));
		stream(853);
		assertEquals(903, delay());
		assertEquals(853, prefs.getInt("b_proj@taycan", -1));
		// The microphone's own correction belongs to this reserve.
		saved(927);
		stream(939);
		assertEquals(1013, delay());
		assertEquals(List.of(-86, 86), shifts);
		assertEquals("a shift is not a delay set by hand", List.of(), sets);
	}

	/** 2026-12-21: 939 ms at the start of a stream, 811 ms 17 minutes later. */
	@Test
	public void theDelayFollowsAReserveThatMovesWithinTheStream() {
		stream(939);
		saved(989);
		sync.onReserve(853);
		idle();
		assertEquals(903, delay());
		sync.onReserve(768);
		idle();
		assertEquals(818, delay());
		// Found by the microphone meanwhile: tied to what the car holds now.
		saved(800);
		stream(939);
		assertEquals(971, delay());
		assertEquals(List.of(-86, -85, 171), shifts);
	}

	/** 2026-12-25: found on 853 ms, measured right on 811, then a stream of 896 ms: 85 ms, not one block. */
	@Test
	public void aDelayMeasuredRightAsItIsBelongsToTheReserveNow() {
		stream(853);
		saved(898);
		stream(811);
		assertEquals(898, delay());
		sync.onConfirmed();
		idle();
		assertEquals(811, prefs.getInt("b_proj@taycan", -1));
		stream(896);
		assertEquals(983, delay());
		assertEquals(List.of(85), shifts);
	}

	@Test
	public void aDelayConfirmedWithoutAKnownReserveChangesNothing() {
		stream(853);
		saved(898);
		sync.onReserve(-1);
		idle();
		sync.onConfirmed();
		idle();
		assertEquals(853, prefs.getInt("b_proj@taycan", -1));
	}

	@Test
	public void oneBlockOfDifferenceIsNoiseAndDoesNotAddUp() {
		stream(939);
		saved(989);
		stream(896);
		assertEquals(989, delay());
		stream(981);
		assertEquals(989, delay());
		assertEquals(939, prefs.getInt("b_proj@taycan", -1));
		stream(853);
		assertEquals(903, delay());
	}

	@Test
	public void aDelayOfUnknownReserveIsTakenAsItIs() {
		// Saved by an older version.
		saved(989);
		stream(853);
		assertEquals(989, delay());
		assertEquals(853, prefs.getInt("b_proj@taycan", -1));
		// Set while the new stream's reserve is not known yet: tied to the one known next.
		sync.onReserve(-1);
		saved(950);
		assertFalse(prefs.contains("b_proj@taycan"));
		sync.onReserve(939);
		assertEquals(950, delay());
		assertEquals(939, prefs.getInt("b_proj@taycan", -1));
	}

	@Test
	public void withoutASavedDelayThereIsNothingToMove() {
		stream(939);
		stream(853);
		assertFalse(XfSyncPrefs.hasProjectionDelay(app));
		assertEquals(List.of(), shifts);
	}

	@Test
	public void belowZeroTheSoundWaits() {
		stream(500);
		saved(40);
		stream(400);
		assertEquals(-60, delay());
		assertEquals(60, XfSoundDelay.get(app));
	}

	/** The last session's sound thread told its reserve just before the next car's session began. */
	@Test
	public void aLateReserveOfTheLastSessionIsForgotten() throws Exception {
		stream(939);
		saved(989);
		Thread t = new Thread(() -> sync.onReserve(300));
		t.start();
		t.join();
		sync.onReserve(-1);
		idle();
		assertEquals(989, delay());
		assertEquals(939, prefs.getInt("b_proj@taycan", -1));
	}

	@Test
	public void anotherCarHasItsOwnReserve() {
		stream(939);
		saved(989);
		sync.onReserve(-1);
		XfSyncPrefs.setCar(app, "Desk");
		idle();
		stream(300);
		assertEquals("a new car starts from the last delay", 989, delay());
		assertEquals(300, prefs.getInt("b_proj@desk", -1));
		sync.onReserve(-1);
		XfSyncPrefs.setCar(app, "Taycan");
		idle();
		assertEquals(939, prefs.getInt("b_proj@taycan", -1));
		stream(853);
		assertEquals(903, delay());
	}
}
