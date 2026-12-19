package me.aap.fermata.xf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import me.aap.fermata.xf.XfMicSyncMath.Peak;

/** xFermaTube: the loudness of what the engine played, by the real time the phone put it out. */
public class XfMicSyncRefTest {
	/** ExoPlayer's renderer positions start at this offset, in µs. */
	private static final long BASE_US = 1_000_000_000_000L;
	private static final long T0_NS = 5_000_000_000_000L;
	private static final int RATE = 48000;

	/** Feeds seconds of sound as the sink gets it (buffers of 1024 samples, ahead of their playing). */
	private static void feed(XfMicSyncRef ref, double seconds, java.util.function.DoubleUnaryOperator levelAtSec) {
		float[] buf = new float[1024];
		long frames = (long) (seconds * RATE);
		for (long at = 0; at < frames; at += buf.length) {
			int n = (int) Math.min(buf.length, frames - at);
			for (int i = 0; i < n; i++) {
				double t = (at + i) / (double) RATE;
				// A square wave: its RMS is its level.
				buf[i] = (float) (levelAtSec.applyAsDouble(t) * ((((at + i) / 24) % 2 == 0) ? 1 : -1));
			}
			ref.pcm(BASE_US + at * 1_000_000L / RATE, RATE, buf, n);
		}
	}

	/** The positions the sink reports every 10 ms while playing at this speed. */
	private static void play(XfMicSyncRef ref, double seconds, double speed) {
		for (long ms = 0; ms <= seconds * 1000; ms += 10) {
			ref.position(T0_NS + ms * 1_000_000L, BASE_US + (long) (ms * 1000 * speed));
		}
	}

	private static double burst(double t) {
		return ((t >= 1.0) && (t < 1.2)) ? 0.5 : 0.01;
	}

	@Test
	public void theCurveIsByTheTimeTheSoundWasPutOut() {
		XfMicSyncRef ref = new XfMicSyncRef();
		ref.setActive(true);
		feed(ref, 10, XfMicSyncRefTest::burst);
		play(ref, 8, 1);
		assertTrue(ref.hasSound());
		float[] c = ref.curve(T0_NS + 500_000_000L, 200);
		assertNotNull(c);
		// The burst of media 1.0–1.2 s was put out 0.5–0.7 s after the curve's start.
		assertEquals(0.01, c[40], 0.002);
		assertEquals(0.5, c[55], 0.01);
		assertEquals(0.5, c[68], 0.01);
		assertEquals(0.01, c[75], 0.002);
		assertTrue(c[49] < 0.3);
		assertTrue(c[51] > 0.3);
	}

	@Test
	public void atAnotherSpeedMediaTimePassesFaster() {
		XfMicSyncRef ref = new XfMicSyncRef();
		ref.setActive(true);
		feed(ref, 10, XfMicSyncRefTest::burst);
		play(ref, 4, 2);
		float[] c = ref.curve(T0_NS, 200);
		assertNotNull(c);
		// At double speed media 1.0–1.2 s is put out at 0.5–0.6 s.
		assertEquals(0.01, c[45], 0.002);
		assertEquals(0.5, c[55], 0.02);
		assertEquals(0.01, c[65], 0.002);
	}

	@Test
	public void aSeekOrAPauseThrowsTheMeasurementAway() {
		XfMicSyncRef ref = new XfMicSyncRef();
		ref.setActive(true);
		feed(ref, 10, XfMicSyncRefTest::burst);
		play(ref, 8, 1);
		int gen = ref.generation();
		ref.broke();   // a pause
		assertNotEquals(gen, ref.generation());
		assertNull(ref.curve(T0_NS + 500_000_000L, 200));
		// Playing again: the loudness is still there, the positions are new.
		play(ref, 8, 1);
		assertNotNull(ref.curve(T0_NS + 500_000_000L, 200));
		gen = ref.generation();
		ref.reset();   // a seek
		assertNotEquals(gen, ref.generation());
		assertFalse(ref.hasSound());
		play(ref, 8, 1);
		assertNull(ref.curve(T0_NS + 500_000_000L, 200));
	}

	@Test
	public void timeNotCoveredGivesNoCurve() {
		XfMicSyncRef ref = new XfMicSyncRef();
		ref.setActive(true);
		feed(ref, 10, XfMicSyncRefTest::burst);
		play(ref, 3, 1);
		// Before playback began, and beyond what was played so far.
		assertNull(ref.curve(T0_NS - 2_000_000_000L, 200));
		assertNull(ref.curve(T0_NS + 2_000_000_000L, 200));
		assertNotNull(ref.curve(T0_NS + 1_000_000_000L, 200));
	}

	@Test
	public void nothingIsKeptOffTheCarScreen() {
		XfMicSyncRef ref = new XfMicSyncRef();
		feed(ref, 10, XfMicSyncRefTest::burst);
		play(ref, 8, 1);
		assertFalse(ref.hasSound());
		assertNull(ref.curve(T0_NS + 500_000_000L, 200));
	}

	@Test
	public void aSilentTrackIsNoSound() {
		XfMicSyncRef ref = new XfMicSyncRef();
		ref.setActive(true);
		// Samples pass, all zero (or far below what a microphone could find): nothing to measure.
		feed(ref, 5, t -> 0);
		assertFalse(ref.hasSound());
		feed(ref, 5, t -> 0.001);
		assertFalse(ref.hasSound());
		feed(ref, 1, t -> 0.05);
		assertTrue(ref.hasSound());
		// A short quiet place does not end it, a long silence does.
		feed(ref, 5, t -> 0);
		assertTrue(ref.hasSound());
		feed(ref, 6, t -> 0);
		assertFalse(ref.hasSound());
	}

	@Test
	public void theCarsLatenessIsFoundFromTheTapAndTheMicrophone() {
		float[] played = XfMicSyncMathTest.loudness(21, 1500);
		XfMicSyncRef ref = new XfMicSyncRef();
		ref.setActive(true);
		feed(ref, 15, t -> played[Math.min(played.length - 1, (int) (t * 100))]);
		play(ref, 12, 1);
		// The measurement began 2 s into playback; the microphone opened 60 ms later and heard the
		// car 180 ms late.
		long startNs = T0_NS + 2_000_000_000L;
		float[] refE = ref.curve(startNs, 600);
		assertNotNull(refE);
		float[] mic = XfMicSyncMathTest.heard(played, 180, 2060, 750, 0.004f, 3);
		double r0 = 1_700_000_000_000.0;
		Peak r = XfMicSyncMath.correlate(refE, r0, mic, r0 + 60, 2, null);
		assertNull(r.err);
		assertTrue("found " + r.ms + " " + r.conf + "/" + r.ratio, Math.abs(r.ms - 180) <= 10);
		assertTrue(r.ok);
	}
}
