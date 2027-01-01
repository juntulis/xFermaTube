package me.aap.fermata.addon.web.yt;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class XfMicChoiceTest {
	private static final long KEEP = XfMicRecorder.MUTED_KEEP_MS;

	@Test
	public void theServersMicrophoneIsFirstOnlyOnALockedPhone() {
		assertFalse(XfMicRecorder.shellFirst(false, 1_000_000, 0, 0));
		assertTrue(XfMicRecorder.shellFirst(true, 1_000_000, 0, 0));
	}

	/** Taycan 2026-12-25: the phone's screen on, another app on it, the app's own microphone all zeros. */
	@Test
	public void aSilencedMicrophoneGivesWayForAWhile() {
		assertTrue(XfMicRecorder.shellFirst(false, 1_010_000, 1_000_000, 0));
		assertTrue(XfMicRecorder.shellFirst(false, 1_000_000 + KEEP - 1, 1_000_000, 0));
		assertFalse(XfMicRecorder.shellFirst(false, 1_000_000 + KEEP, 1_000_000, 0));
		assertFalse(XfMicRecorder.shellFirst(true, 1_010_000, 0, 1_000_000));
	}

	@Test
	public void bothSilencedTakeTurns() {
		assertFalse(XfMicRecorder.shellFirst(false, 1_020_000, 1_000_000, 1_010_000));
		assertTrue(XfMicRecorder.shellFirst(false, 1_030_000, 1_020_000, 1_010_000));
	}
}
