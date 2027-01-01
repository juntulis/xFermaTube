package me.app.fermatax.auto.carapps.adb;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.os.Looper;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

import me.aap.utils.async.FutureSupplier;

/** The port is asked for anew while it is waited for: the system answers each look once, maybe with one just gone. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = me.aap.fermata.FermataApplication.class)
public class AdbConnectPortTest {
	private static final long TIMEOUT_MS = 60_000; // (by the real clock: none here waits for it)
	private final List<IntConsumer> begun = new ArrayList<>();
	private final List<Integer> stopped = new ArrayList<>();
	private AdbConnectPort.Looks looks;
	private Context ctx;
	private boolean refuse;

	@Before public void setUp() {
		ctx = RuntimeEnvironment.getApplication();
		looks = AdbConnectPort.looks;
		AdbConnectPort.looks = (c, type, onPort) -> {
			if (refuse) throw new IllegalArgumentException("too many");
			int n = begun.size();
			begun.add(onPort);
			return () -> stopped.add(n);
		};
	}

	@After public void tearDown() {
		AdbConnectPort.looks = looks;
	}

	private static void pass(long ms) {
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms));
	}

	@Test public void theFirstAnswerIsEnough() {
		FutureSupplier<Integer> port = AdbConnectPort.find(ctx, TIMEOUT_MS);
		begun.get(0).accept(-1); // (gone: no answer)
		assertFalse(port.isDone());
		begun.get(0).accept(40000);
		assertEquals(40000, (int) port.peek());
		assertEquals(List.of(0), stopped);
		pass(20_000);
		assertEquals("no more looks", 1, begun.size());
	}

	@Test public void askedAnewUntilThePortIsThere() {
		FutureSupplier<Integer> port = AdbConnectPort.find(ctx, TIMEOUT_MS);
		pass(2 * AdbConnectPort.LOOK_MS + 100);
		assertEquals(3, begun.size());
		assertEquals("one at a time", List.of(0, 1), stopped);
		begun.get(2).accept(41000);
		assertEquals(41000, (int) port.peek());
		assertEquals(List.of(0, 1, 2), stopped);
	}

	@Test public void givenUpItLooksNoMore() {
		FutureSupplier<Integer> port = AdbConnectPort.find(ctx, TIMEOUT_MS);
		port.cancel();
		pass(20_000);
		assertEquals(1, begun.size());
		assertEquals(List.of(0), stopped);
	}

	@Test public void aLookTheSystemRefusesLeavesTheOneBefore() {
		FutureSupplier<Integer> port = AdbConnectPort.find(ctx, TIMEOUT_MS);
		refuse = true;
		pass(AdbConnectPort.LOOK_MS + 100);
		assertTrue(stopped.isEmpty());
		refuse = false;
		pass(AdbConnectPort.LOOK_MS);
		assertEquals(2, begun.size());
		assertEquals(List.of(0), stopped);
		begun.get(1).accept(42000);
		assertEquals(42000, (int) port.peek());
	}

	@Test public void aLookThatDoesNotStopIsNotReplacedTwice() {
		AdbConnectPort.looks = (c, type, onPort) -> {
			begun.add(onPort);
			return () -> {
				throw new IllegalArgumentException("not registered");
			};
		};
		FutureSupplier<Integer> port = AdbConnectPort.find(ctx, TIMEOUT_MS);
		pass(4 * AdbConnectPort.LOOK_MS + 100);
		assertEquals(5, begun.size());
		begun.get(4).accept(43000);
		assertEquals(43000, (int) port.peek());
	}
}
