package me.aap.fermata.ui.glass.speedo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;

import java.time.Duration;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = Application.class)
public class TripStoreTest {
	private Context context;

	@Before
	public void setUp() {
		context = RuntimeEnvironment.getApplication();
		context.getSharedPreferences("speedo_trip_v2", Context.MODE_PRIVATE).edit().clear().commit();
		ShadowSystemClock.advanceBy(Duration.ofMinutes(10));
	}

	private static TripEngine.State running(long totalMs) {
		return new TripEngine.State(totalMs / 10.0, 0, totalMs, totalMs, 50, 40,
				TripEngine.Signal.TRACKING, false, true);
	}

	private static TripEngine.State suspended(long totalMs) {
		return new TripEngine.State(totalMs / 10.0, 0, 0, 0, totalMs, totalMs, 50, -1,
				TripEngine.Signal.PAUSED, false, false, false, true);
	}

	private long storedTotal() {
		return new TripStore(context).load().totalTimeMs();
	}

	@Test
	public void routineCheckpointsReachTheDiskOncePerMinute() {
		TripStore store = new TripStore(context);
		assertTrue(store.save(running(10_000), null));
		assertEquals(10_000, storedTotal());
		for (long t = 20_000; t <= 60_000; t += 10_000) {
			ShadowSystemClock.advanceBy(Duration.ofSeconds(10));
			assertTrue(store.save(running(t), null));
		}
		assertEquals("checkpoints inside the minute are not written", 10_000, storedTotal());
		ShadowSystemClock.advanceBy(Duration.ofSeconds(10));
		assertTrue(store.save(running(70_000), null));
		assertEquals(70_000, storedTotal());
	}

	@Test
	public void stopIsWrittenAtOnce() {
		TripStore store = new TripStore(context);
		store.save(running(10_000), null);
		ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
		store.save(suspended(15_000), null);
		assertEquals(15_000, storedTotal());
		assertTrue(new TripStore(context).load().suspended());
	}

	@Test
	public void resetIsWrittenAtOnce() {
		TripStore store = new TripStore(context);
		store.save(running(10_000), null);
		ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
		TripEngine.State previous = running(15_000);
		store.save(running(0), previous);
		assertEquals(0, storedTotal());
		assertEquals(15_000, new TripStore(context).loadPrevious().totalTimeMs());
	}

	@Test
	public void totalsThatGoDownAreWrittenAtOnce() {
		TripStore store = new TripStore(context);
		store.save(running(30_000), null);
		ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
		store.save(running(0), null);
		assertEquals(0, storedTotal());
	}

	@Test
	public void resumeAfterPauseIsWrittenAtOnce() {
		TripStore store = new TripStore(context);
		store.save(suspended(10_000), null);
		ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
		store.save(running(10_000), null);
		assertTrue(context.getSharedPreferences("speedo_trip_v2", Context.MODE_PRIVATE).getBoolean("active", false));
	}
}
