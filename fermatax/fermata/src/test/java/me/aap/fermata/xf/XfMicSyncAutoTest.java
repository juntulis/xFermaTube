package me.aap.fermata.xf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import me.aap.fermata.xf.XfMicSyncAuto.Sig;
import me.aap.fermata.xf.XfMicSyncAuto.Step;
import me.aap.fermata.xf.XfMicSyncMath.Peak;

/** xFermaTube: the delay moves only when several microphone measurements agree. */
public class XfMicSyncAutoTest {
	private long now = 1_700_000_000_000L;

	@Before
	public void forget() {
		XfMicSyncAuto.forgetK();
	}

	/** An ordinary good measurement: one vote. */
	private static Peak ok(int ms) {
		return peak(ms, 0.3, 1.3);
	}

	/** A very clear one: two votes. */
	private static Peak clear(int ms) {
		return peak(ms, 0.6, 2.5);
	}

	private static Peak peak(int ms, double conf, double ratio) {
		Peak p = new Peak();
		p.ms = ms;
		p.conf = conf;
		p.ratio = ratio;
		p.ok = (conf >= 0.25) && (ratio >= 1.25);
		return p;
	}

	private static Sig sig(double ms, boolean ok) {
		Sig s = new Sig();
		s.ms = ms;
		s.ok = ok;
		s.conf = ok ? 8 : 2;
		s.db = -60;
		return s;
	}

	private Step give(XfMicSyncAuto a, Peak p, int delayMs) {
		now += 7000;
		return a.result(p, null, now, delayMs, 0, 0);
	}

	@Test
	public void oneMeasurementElsewhereIsOnlyACandidate() {
		XfMicSyncAuto a = new XfMicSyncAuto(false);
		Step s = give(a, ok(230), 0);
		assertNull(s.target);
		assertEquals(XfMicSyncAuto.AUTO_GAP_MS, s.nextMs);
		assertTrue(s.log, s.log.contains("candidate"));
		// A second one that agrees (±50 ms) moves the delay to their median.
		s = give(a, ok(236), 0);
		assertEquals(Integer.valueOf(233), s.target);
		assertTrue(s.log, s.log.contains("change 0->233"));
	}

	@Test
	public void measurementsThatDisagreeMoveNothing() {
		XfMicSyncAuto a = new XfMicSyncAuto(false);
		for (int ms : new int[]{230, 610, 95, 440, 820}) assertNull(give(a, ok(ms), 0).target);
	}

	@Test
	public void aVeryClearMeasurementMovesAnUnconfirmedDelayAtOnce() {
		XfMicSyncAuto a = new XfMicSyncAuto(false);
		assertEquals(Integer.valueOf(230), give(a, clear(230), 0).target);
	}

	@Test
	public void halvesThatAgreeMakeAWeakPeakCount() {
		XfMicSyncAuto a = new XfMicSyncAuto(false);
		// A strong peak with a close second one (rhythm): counts only when both halves point there.
		Peak p = peak(230, 0.5, 1.1);
		p.parts = new Peak[]{peak(225, 0.5, 1.1), peak(520, 0.5, 1.1)};
		Step s = give(a, p, 0);
		assertTrue(s.log, s.log.contains("halves differ"));
		p = peak(230, 0.5, 1.1);
		p.parts = new Peak[]{peak(225, 0.5, 1.1), peak(240, 0.5, 1.1)};
		assertTrue(give(a, p, 0).log.contains("candidate"));
	}

	@Test
	public void aConfirmedDelayNeedsTwoSeparateMeasurementsToMove() {
		XfMicSyncAuto a = new XfMicSyncAuto(false);
		assertTrue(give(a, ok(232), 230).log.contains("collecting (1/3)"));
		assertTrue(give(a, ok(228), 230).log.contains("collecting (2/3)"));
		Step s = give(a, ok(230), 230);
		assertNull(s.target);
		assertTrue(s.log, s.log.contains("-> ok"));
		assertEquals(XfMicSyncAuto.AUTO_EVERY_MS, s.nextMs);
		// Confirmed. One very clear measurement elsewhere (two votes) is not enough now.
		s = give(a, clear(600), 230);
		assertNull(s.target);
		assertTrue(s.log, s.log.contains("(1/2 meas.)"));
		s = give(a, ok(605), 230);
		assertEquals(Integer.valueOf(600), s.target);
	}

	@Test
	public void nearTheDelayInUseItIsOnlyTunedByTheMedian() {
		XfMicSyncAuto a = new XfMicSyncAuto(false);
		give(a, ok(260), 230);
		give(a, ok(262), 230);
		Step s = give(a, ok(258), 230);
		assertEquals(Integer.valueOf(260), s.target);
		assertTrue(s.log, s.log.contains("adjust 230->260"));
		// Within FINE_MS nothing moves, and the longer it holds the less often it is measured.
		for (int i = 0; i < 3; i++) s = give(a, ok(262), 260);
		assertNull(s.target);
		assertTrue(s.quiet);
		assertEquals(XfMicSyncAuto.AUTO_STABLE_MS, s.nextMs);
		for (int i = 0; i < 10; i++) s = give(a, ok(262), 260);
		assertEquals(XfMicSyncAuto.AUTO_MAX_MS, s.nextMs);
	}

	@Test
	public void silenceIsRetriedLessAndLessOften() {
		XfMicSyncAuto a = new XfMicSyncAuto(false);
		Step s = null;
		for (int i = 0; i < 4; i++) {
			s = a.result(null, "video too quiet", now += 7000, 100, 0, 0);
			assertNull(s.target);
			assertEquals(XfMicSyncAuto.AUTO_GAP_MS, s.nextMs);
		}
		assertEquals(10000, a.result(null, "video too quiet", now += 7000, 100, 0, 0).nextMs);
		assertEquals(20000, a.result(Peak.err("recording too short"), null, now += 7000, 100, 0, 0).nextMs);
		for (int i = 0; i < 10; i++) s = a.result(peak(300, 0.1, 1.0), null, now += 7000, 100, 0, 0);
		assertEquals(XfMicSyncAuto.AUTO_RETRY_MAX_MS, s.nextMs);
		assertTrue(s.log, s.log.contains("unreliable"));
	}

	@Test
	public void aPeakAtTheEdgeOfTheWindowDoesNotCount() {
		XfMicSyncAuto a = new XfMicSyncAuto(false);
		assertTrue(give(a, clear(0), 100).log.contains("edge"));
		assertTrue(give(a, clear(1000), 100).log.contains("edge"));
		assertTrue(a.recent.isEmpty());
	}

	@Test
	public void withoutThePermissionItStopsQuietly() {
		XfMicSyncAuto a = new XfMicSyncAuto(false);
		Step s = a.result(null, XfMicSyncAuto.NO_PERM, now, 100, 0, 0);
		assertTrue(s.blocked);
		assertNull(s.target);
	}

	@Test
	public void aSilencedMicrophoneAndTheAssistantAreNotFailedAttempts() {
		XfMicSyncAuto a = new XfMicSyncAuto(false);
		Step s = a.result(null, XfMicSyncAuto.MIC_MUTED, now, 100, 0, 0);
		assertEquals(XfMicSyncAuto.MUTED_RETRY_MS, s.nextMs);
		assertNotNull(s.log);
		// Said once, and the gap does not grow.
		s = a.result(null, XfMicSyncAuto.MIC_MUTED, now, 100, 0, 0);
		assertNull(s.log);
		assertEquals(XfMicSyncAuto.MUTED_RETRY_MS, s.nextMs);
		assertEquals(XfMicSyncAuto.ASSISTANT_RETRY_MS, a.result(null, XfMicSyncAuto.ASSISTANT, now, 100, 0, 0).nextMs);
		assertEquals(0, a.missN);
	}

	@Test
	public void aDelaySetByHandTeachesTheCorrection() {
		XfMicSyncAuto a = new XfMicSyncAuto(false);
		// Nothing heard yet: nothing to learn from.
		assertNull(a.manual(now, 200));
		for (int i = 0; i < 3; i++) give(a, ok(230), 230);
		// The microphone says 230, the user says 200 looks right: 30 ms is the correction.
		assertEquals(Integer.valueOf(30), a.manual(now, 200));
		Step s = give(a, ok(232), 200);
		assertNull(s.target);
		assertTrue(s.log, s.log.contains("-> ok (200"));
		// The car got later by 100 ms: the correction stays in what is applied.
		give(a, ok(330), 200);
		assertEquals(Integer.valueOf(302), give(a, ok(334), 200).target);
	}

	@Test
	public void aNewVideoStartsItsMeasurementsAnew() {
		XfMicSyncAuto a = new XfMicSyncAuto(false);
		give(a, ok(230), 0);
		a.fastStart = false;
		a.newVideo();
		assertTrue(a.recent.isEmpty());
		assertEquals(XfMicSyncAuto.AUTO_FIRST_MS, a.startDelay());
		// The old video's vote is gone: this one is alone again.
		assertNull(give(a, ok(232), 0).target);
	}

	@Test
	public void afterASeekTwoVotesMoveEvenAConfirmedDelay() {
		XfMicSyncAuto a = new XfMicSyncAuto(false);
		for (int i = 0; i < 3; i++) give(a, ok(230), 230);
		a.unsettled();
		assertEquals(Integer.valueOf(600), give(a, clear(600), 230).target);
	}

	// ---- the sync signal ----

	@Test
	public void onTheProjectionTheSignalDecides() {
		XfMicSyncAuto a = new XfMicSyncAuto(true);
		// The curves found an "ok" 42 ms, the signal clearly says 1035: the car is beyond the window.
		Peak r = a.judge(clear(42), sig(1035, true), "0.01", now, 0);
		assertTrue(r.signal);
		assertEquals(1035 + XfMicSyncAuto.K_DEFAULT, r.ms);
		assertNotNull(r.instead);
		// With the pages' saved constant the result is the one a page would get from this signal.
		a.kPages = 90;
		assertEquals(1125, a.judge(clear(42), sig(1035, true), "0.01", now, 0).ms);
		// The signal's result is one vote however clear: two must agree.
		assertNull(give(a, r, 0).target);
		assertNotNull(give(a, a.judge(clear(42), sig(1030, true), "0.01", now, 0), 0).target);
	}

	@Test
	public void onTheProjectionAnUnclearSignalMeansNoResult() {
		XfMicSyncAuto a = new XfMicSyncAuto(true);
		Peak r = a.judge(clear(110), sig(700, false), "0.01", now, 0);
		assertNotNull(r.err);
		assertTrue(give(a, r, 0).log.contains("unreliable"));
		assertTrue(a.recent.isEmpty());
	}

	@Test
	public void onTheProjectionThereIsNoResultWithoutTheSignal() {
		XfMicSyncAuto a = new XfMicSyncAuto(true);
		// A delay found earlier and confirmed.
		for (int i = 0; i < 3; i++) give(a, a.judge(clear(42), sig(1035, true), null, "0.01", now, 0), 1035 + XfMicSyncAuto.K_DEFAULT);
		int votes = a.recent.size();
		// The signal was played but not found: the curves' clear "110 ms" is a false peak (the car is
		// beyond the window) and must not count, however often it comes.
		for (int i = 0; i < 4; i++) {
			Peak r = a.judge(clear(110), null, "no peak", "0.01", now, 0);
			assertEquals(XfMicSyncAuto.SIG_NONE, r.err);
			Step s = give(a, r, 1035 + XfMicSyncAuto.K_DEFAULT);
			assertNull(s.target);
			assertFalse(s.blocked);
		}
		assertEquals(votes, a.recent.size());
		// Switched off in the settings: nothing to wait for, so no more recordings at all.
		Peak off = a.judge(clear(110), null, "off", "0.01", now, 0);
		assertEquals(XfMicSyncAuto.SIG_OFF, off.err);
		Step s = give(a, off, 1035 + XfMicSyncAuto.K_DEFAULT);
		assertTrue(s.blocked);
		assertNull(s.target);
		// Cable and wireless are as before: the curves decide without a signal.
		assertNull(new XfMicSyncAuto(false).judge(clear(110), null, "off", "0.01", now, 0).err);
	}

	@Test
	public void anUnsureSignalCountsWhenItPointsWhereAClearOneDid() {
		XfMicSyncAuto a = new XfMicSyncAuto(true);
		Sig unsure = sig(1058, false);
		unsure.conf = 5;
		assertNotNull(a.judge(clear(42), unsure, "0.01", now, 0).err);
		give(a, a.judge(clear(42), sig(1053, true), "0.01", now, 0), 0);
		Peak r = a.judge(clear(42), unsure, "0.01", now, 0);
		assertNull(r.err);
		assertTrue(r.backed);
	}

	@Test
	public void onTheProjectionTheSoundsOwnWaitIsTakenOut() {
		XfMicSyncAuto a = new XfMicSyncAuto(true);
		// ⏱ −200: the sound waits 200 ms, the microphone hears it that much later.
		Peak r = a.judge(clear(42), sig(915, true), "0.01", now, 200);
		a.result(r, null, now += 7000, -200, 200, 200);
		assertEquals(915 + XfMicSyncAuto.K_DEFAULT - 200, a.recent.get(0).ms);
		// ⏱ changed while measuring: part was heard with another wait, the result is dropped.
		Step s = a.result(a.judge(clear(42), sig(915, true), "0.01", now, 200), null, now += 7000, -100, 200, 100);
		assertTrue(s.log, s.log.contains("sound delay changed"));
		assertEquals(1, a.recent.size());
		// The delay may go below zero there, not below the sound's limit.
		XfMicSyncAuto b = new XfMicSyncAuto(true);
		b.micOffset = 500;
		Step t = null;
		for (int i = 0; i < 2; i++) t = b.result(fromSignal(b, -1900), null, now += 7000, 0, 0, 0);
		assertNull(t.target);   // below zero on the microphone's scale is the window's edge: no vote
	}

	private Peak fromSignal(XfMicSyncAuto a, double ms) {
		return a.judge(clear(42), sig(ms, true), "0.01", now, 0);
	}

	@Test
	public void onCableAndWirelessTheSignalStandsInOnlyOnceItsConstantIsLearned() {
		XfMicSyncAuto a = new XfMicSyncAuto(false);
		Peak weak = peak(300, 0.1, 1.0);
		// Not learned: the pages' constant is not this player's, so the weak result stays as it is.
		a.kPages = 85;
		assertFalse(a.judge(weak, sig(250, true), "0.01", now, 0).signal);
		// Both heard clearly: the constant is their difference.
		Peak good = a.judge(clear(300), sig(250, true), "0.01", now, 0);
		assertFalse(good.signal);
		assertEquals(Integer.valueOf(250), good.sig);
		assertEquals(Integer.valueOf(50), XfMicSyncAuto.kOwn());
		// Now a quiet place: the signal tells.
		Peak r = a.judge(peak(700, 0.1, 1.0), sig(262, true), "0.01", now, 0);
		assertTrue(r.signal);
		assertEquals(312, r.ms);
		// A clear result of the curves is never replaced there.
		assertFalse(a.judge(clear(300), sig(100, true), "0.01", now, 0).signal);
	}
}
