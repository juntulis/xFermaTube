package me.app.fermatax.auto.carapps.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.os.Handler;
import android.os.Looper;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = android.app.Application.class)
public class DelayedCloseTest {
	private final ArrayDeque<Runnable> worker = new ArrayDeque<>();
	private boolean carHere;
	private int closed;
	private final DelayedClose c =
			new DelayedClose(new Handler(Looper.getMainLooper()), worker::add, () -> carHere, () -> closed++);

	/** Time goes on, the worker does what it was given. */
	private void pass(long ms) {
		Shadows.shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS);
		work();
	}

	private void work() {
		for (Runnable r; (r = worker.poll()) != null; ) r.run();
	}

	@Test
	public void closesOnceAfterTheTime() {
		assertTrue(c.in(60_000));
		pass(59_000);
		assertEquals(0, closed);
		pass(1_000);
		assertEquals(1, closed);
		pass(600_000);
		assertEquals(1, closed);
	}

	@Test
	public void theCarBackMeanwhileClosesNothing() {
		c.in(60_000);
		pass(30_000);
		c.cancel();
		pass(600_000);
		assertEquals(0, closed);
	}

	@Test
	public void alsoWhenTheCloseIsAlreadyOnItsWay() {
		c.in(60_000);
		Shadows.shadowOf(Looper.getMainLooper()).idleFor(60_000, TimeUnit.MILLISECONDS);
		assertEquals(1, worker.size());
		c.cancel();
		work();
		assertEquals(0, closed);
	}

	@Test
	public void nothingIsClosedWhileTheCarShowsApps() {
		c.in(60_000);
		carHere = true;
		pass(60_000);
		assertEquals(0, closed);
	}

	@Test
	public void goneAgainCountsAnew() {
		c.in(60_000);
		pass(50_000);
		c.cancel();
		c.in(60_000);
		pass(50_000);
		assertEquals(0, closed);
		c.in(60_000);
		pass(50_000);
		assertEquals(0, closed);
		pass(10_000);
		assertEquals(1, closed);
	}
}
