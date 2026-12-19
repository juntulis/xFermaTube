package me.aap.fermata.xf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

public class XfPlayerSoundTest {
	private static final int RATE = 48_000;
	private static final int BLOCK = 8192; // 2048 stereo frames, what the page hands over at once
	private static final int MS = RATE * 4 / 1000; // bytes in a millisecond
	private long now = 1_000;
	private final Object car = new Object();
	private final Object page = new Object();
	private byte next = 1;

	@Before
	public void setUp() {
		XfPlayerSound.clock = () -> now;
	}

	@After
	public void tearDown() {
		XfPlayerSound.close(car);
		XfPlayerSound.clock = android.os.SystemClock::elapsedRealtime;
	}

	/** A block whose bytes count up, so the order and the place of what is read can be told. */
	private byte[] block(int len) {
		byte[] b = new byte[len];
		for (int i = 0; i < len; i++) b[i] = next++;
		return b;
	}

	private void write(Object from, int len) {
		XfPlayerSound.write(from, block(len), len, RATE);
	}

	@Test
	public void opensForStereoOnlyAndTellsTheListeners() {
		AtomicInteger told = new AtomicInteger();
		Runnable l = told::incrementAndGet;
		XfPlayerSound.addListener(l);
		try {
			assertFalse(XfPlayerSound.open(car, RATE, 1));
			assertEquals(0, XfPlayerSound.wantedRate());
			assertEquals(0, told.get());
			assertTrue(XfPlayerSound.open(car, RATE, 2));
			assertEquals(RATE, XfPlayerSound.wantedRate());
			assertEquals(1, told.get());
			XfPlayerSound.close(car);
			assertEquals(0, XfPlayerSound.wantedRate());
			assertEquals(2, told.get());
		} finally {
			XfPlayerSound.removeListener(l);
		}
	}

	@Test
	public void nothingIsKeptWhileNobodyReads() {
		write(page, BLOCK);
		assertTrue(XfPlayerSound.open(car, RATE, 2));
		assertEquals(0, XfPlayerSound.read(car, new byte[BLOCK], 0, BLOCK));
	}

	@Test
	public void handsThePlayersSoundOverInOrder() {
		XfPlayerSound.open(car, RATE, 2);
		write(page, BLOCK);
		byte[] buf = new byte[BLOCK];
		assertEquals(4096, XfPlayerSound.read(car, buf, 0, 4096));
		assertEquals(4096, XfPlayerSound.read(car, buf, 4096, 4098)); // whole frames only
		for (int i = 0; i < BLOCK; i++) assertEquals((byte) (i + 1), buf[i]);
		assertEquals(0, XfPlayerSound.read(car, buf, 0, BLOCK));
		assertNull(XfPlayerSound.takeStats());
	}

	@Test
	public void silenceComesAtTheClocksPaceOnceThePlayerIsQuiet() {
		XfPlayerSound.open(car, RATE, 2);
		byte[] buf = new byte[BLOCK];
		java.util.Arrays.fill(buf, (byte) 7);
		now += XfPlayerSound.GAP_MS - 1;
		assertEquals(0, XfPlayerSound.read(car, buf, 0, BLOCK));
		now += 1;
		assertEquals(0, XfPlayerSound.read(car, buf, 0, BLOCK));
		now += 10;
		assertEquals(10 * MS, XfPlayerSound.read(car, buf, 0, BLOCK));
		for (int i = 0; i < 10 * MS; i++) assertEquals(0, buf[i]);
		assertEquals(7, buf[10 * MS]);
		assertEquals(0, XfPlayerSound.read(car, buf, 0, BLOCK));
		now += 1_000; // more than fits: the rest comes with the next reads
		assertEquals(BLOCK, XfPlayerSound.read(car, buf, 0, BLOCK));
		assertEquals(BLOCK, XfPlayerSound.read(car, buf, 0, BLOCK));
	}

	@Test
	public void soundThatArrivesLateAfterSilenceIsSkippedDownToTheNewestPart() {
		XfPlayerSound.open(car, RATE, 2);
		byte[] buf = new byte[400_000];
		now += 1_000;
		assertEquals(0, XfPlayerSound.read(car, buf, 0, buf.length)); // quiet for too long: silence from here
		now += 700;
		assertEquals(700 * MS, XfPlayerSound.read(car, buf, 0, buf.length));
		// A stalled page hands a second of sound over at once.
		byte[] last = null;
		for (int i = 0; i < 23; i++) {
			last = block(BLOCK);
			XfPlayerSound.write(page, last, BLOCK, RATE);
		}
		int fresh = XfPlayerSound.FRESH_MS * MS;
		assertEquals(fresh, XfPlayerSound.read(car, buf, 0, buf.length));
		for (int i = 1; i <= BLOCK; i++) assertEquals(last[BLOCK - i], buf[fresh - i]);
		String stats = XfPlayerSound.takeStats();
		assertNotNull(stats);
		assertTrue(stats, stats.contains("skipped " + (23 * BLOCK - fresh) / MS + " ms"));
		assertNull(XfPlayerSound.takeStats());
	}

	@Test
	public void aPausedPlayersFirstBlockIsNotSkipped() {
		XfPlayerSound.open(car, RATE, 2);
		byte[] buf = new byte[BLOCK];
		now += 5_000;
		assertEquals(0, XfPlayerSound.read(car, buf, 0, BLOCK));
		now += 20;
		assertEquals(20 * MS, XfPlayerSound.read(car, buf, 0, BLOCK));
		write(page, BLOCK);
		assertEquals(BLOCK, XfPlayerSound.read(car, buf, 0, BLOCK));
		assertEquals(1, buf[0]);
		// And the stream goes on without silence in between.
		now += 43;
		assertEquals(0, XfPlayerSound.read(car, buf, 0, BLOCK));
		write(page, BLOCK);
		assertEquals(BLOCK, XfPlayerSound.read(car, buf, 0, BLOCK));
	}

	@Test
	public void soundAtAnotherRateIsRefused() {
		XfPlayerSound.open(car, RATE, 2);
		XfPlayerSound.write(page, block(BLOCK), BLOCK, 44_100);
		assertEquals(0, XfPlayerSound.read(car, new byte[BLOCK], 0, BLOCK));
		String stats = XfPlayerSound.takeStats();
		assertNotNull(stats);
		assertTrue(stats, stats.contains("refused 44100 Hz"));
	}

	@Test
	public void aSecondPageWaitsUntilTheFirstIsQuiet() {
		XfPlayerSound.open(car, RATE, 2);
		Object other = new Object();
		byte[] buf = new byte[4 * BLOCK];
		write(page, BLOCK);
		write(other, BLOCK);
		assertEquals(BLOCK, XfPlayerSound.read(car, buf, 0, buf.length));
		now += XfPlayerSound.WRITER_IDLE_MS;
		write(other, BLOCK);
		assertEquals(BLOCK, XfPlayerSound.read(car, buf, 0, buf.length));
	}

	@Test
	public void aNewerReaderEndsTheOlderOne() {
		Object newer = new Object();
		XfPlayerSound.open(car, RATE, 2);
		XfPlayerSound.open(newer, RATE, 2);
		try {
			assertEquals(-1, XfPlayerSound.read(car, new byte[BLOCK], 0, BLOCK));
			XfPlayerSound.close(car); // late: the newer one stays
			assertEquals(RATE, XfPlayerSound.wantedRate());
			write(page, BLOCK);
			assertEquals(BLOCK, XfPlayerSound.read(newer, new byte[BLOCK], 0, BLOCK));
		} finally {
			XfPlayerSound.close(newer);
		}
	}

	@Test
	public void whenNobodyReadsFastEnoughTheOldestGoes() {
		XfPlayerSound.open(car, RATE, 2);
		byte[] last = null;
		for (int i = 0; i < 60; i++) { // 2.56 s into a 2 s buffer
			last = block(BLOCK);
			XfPlayerSound.write(page, last, BLOCK, RATE);
		}
		byte[] buf = new byte[600_000];
		int n = XfPlayerSound.read(car, buf, 0, buf.length);
		assertEquals(2_000 * MS, n);
		for (int i = 1; i <= BLOCK; i++) assertEquals(last[BLOCK - i], buf[n - i]);
		String stats = XfPlayerSound.takeStats();
		assertNotNull(stats);
		assertTrue(stats, stats.contains("overflowed " + (60 * BLOCK - 2_000 * MS) / MS + " ms"));
	}
}
