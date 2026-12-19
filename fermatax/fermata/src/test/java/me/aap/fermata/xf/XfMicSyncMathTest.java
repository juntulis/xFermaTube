package me.aap.fermata.xf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Random;

import org.junit.Test;

import me.aap.fermata.xf.XfMicSyncMath.Peak;

/** xFermaTube: the microphone measurement finds how late a loudness curve was heard. */
public class XfMicSyncMathTest {
	private static final double R0 = 1_700_000_000_000.0;

	/** Speech-like loudness: a new level every 50–300 ms, one value per 10 ms. */
	static float[] loudness(long seed, int bins) {
		Random rnd = new Random(seed);
		float[] e = new float[bins];
		for (int i = 0; i < bins; ) {
			float level = rnd.nextBoolean() ? 0.02f + 0.3f * rnd.nextFloat() : 0.005f;
			for (int n = 5 + rnd.nextInt(26); (n > 0) && (i < bins); n--, i++) e[i] = level * (0.9f + 0.2f * rnd.nextFloat());
		}
		return e;
	}

	/**
	 * What a microphone hears of the played loudness: lateMs later, quieter, with noise, in a
	 * recording that began startMs after the played curve's first value.
	 */
	static float[] heard(float[] played, int lateMs, int startMs, int bins, float noise, long seed) {
		Random rnd = new Random(seed);
		float[] m = new float[bins];
		for (int j = 0; j < bins; j++) {
			double x = (startMs + j * 10.0 - lateMs) / 10.0;
			int i = (int) Math.floor(x);
			double f = x - i;
			double v = ((i >= 0) && (i + 1 < played.length)) ? played[i] * (1 - f) + played[i + 1] * f : 0;
			m[j] = (float) (0.4 * v + noise * rnd.nextFloat());
		}
		return m;
	}

	@Test
	public void findsHowLateTheSoundWasHeard() {
		for (int late : new int[]{40, 125, 230, 480, 905}) {
			float[] played = loudness(late, 1000);
			float[] ref = java.util.Arrays.copyOf(played, 600);
			// The recording began 370 ms after the played curve and is 1.5 s longer.
			float[] mic = heard(played, late, 370, 750, 0.004f, 7);
			Peak r = XfMicSyncMath.correlate(ref, R0, mic, R0 + 370, 2, null);
			assertNull(r.err);
			assertTrue("late " + late + " found " + r.ms, Math.abs(r.ms - late) <= 10);
			assertTrue("late " + late + " " + r.conf + "/" + r.ratio, r.ok);
			assertNotNull(r.parts);
			assertEquals(2, r.parts.length);
			for (Peak h : r.parts) assertTrue(Math.abs(h.ms - late) <= XfMicSyncAuto.SPLIT_MS);
		}
	}

	@Test
	public void aRecordingThatBeganBeforeThePlayedCurveIsAlignedByItsTime() {
		float[] played = loudness(3, 1000);
		float[] ref = java.util.Arrays.copyOfRange(played, 100, 700);
		// The recording began 200 ms before the reference's first value.
		float[] mic = heard(played, 310, 800, 800, 0.004f, 9);
		Peak r = XfMicSyncMath.correlate(ref, R0 + 1000, mic, R0 + 800, 1, null);
		assertNull(r.err);
		assertTrue("found " + r.ms, Math.abs(r.ms - 310) <= 10);
		assertNull(r.parts);
	}

	@Test
	public void silenceGivesNoResult() {
		float[] quiet = new float[600];
		java.util.Arrays.fill(quiet, 0.001f);
		float[] mic = heard(loudness(1, 1000), 100, 0, 750, 0.004f, 2);
		assertEquals("video too quiet", XfMicSyncMath.correlate(quiet, R0, mic, R0, 2, null).err);
	}

	@Test
	public void aMicrophoneThatHeardSomethingElseIsNotTrusted() {
		float[] ref = java.util.Arrays.copyOf(loudness(11, 1000), 600);
		// Only noise in the car: no clear single peak.
		float[] noise = heard(new float[1000], 0, 0, 750, 0.02f, 5);
		Peak r = XfMicSyncMath.correlate(ref, R0, noise, R0, 2, null);
		assertNull(r.err);
		assertFalse(r.conf + "/" + r.ratio, r.ok && (r.conf >= XfMicSyncAuto.VOTE_CONF));
	}

	@Test
	public void aShortRecordingGivesNoResult() {
		float[] played = loudness(1, 1000);
		assertEquals("recording too short", XfMicSyncMath.correlate(java.util.Arrays.copyOf(played, 600), R0,
				heard(played, 100, 0, 250, 0.004f, 2), R0, 2, null).err);
	}

	@Test
	public void inARhythmThePeakNextToTheDelayInUseIsKept() {
		// A beat every 400 ms: the peaks repeat every 400 ms and are almost equal.
		float[] played = new float[1000];
		for (int i = 0; i < played.length; i++) played[i] = ((i % 40) < 6) ? 0.3f : 0.01f;
		float[] ref = java.util.Arrays.copyOf(played, 600);
		float[] mic = heard(played, 230, 0, 750, 0.002f, 4);
		Peak far = XfMicSyncMath.correlate(ref, R0, mic, R0, 1, 630);
		assertTrue("found " + far.ms, Math.abs(far.ms - 630) <= 10);
		Peak near = XfMicSyncMath.correlate(ref, R0, mic, R0, 1, 230);
		assertTrue("found " + near.ms, Math.abs(near.ms - 230) <= 10);
		// One of the two was not the highest peak: it was kept for the hint.
		assertTrue(far.kept || near.kept);
	}

	@Test
	public void theLevelIsForTheLogAndAllZeroMeansSilencedByAndroid() {
		assertEquals("?", XfMicSyncMath.level(null));
		assertEquals("0.25", XfMicSyncMath.level(new float[]{0.25f, 0.25f}));
		assertTrue(XfMicSyncMath.allZero(new float[]{0, 0, 0}));
		assertFalse(XfMicSyncMath.allZero(new float[]{0, 0.0001f}));
		assertFalse(XfMicSyncMath.allZero(new float[0]));
	}
}
