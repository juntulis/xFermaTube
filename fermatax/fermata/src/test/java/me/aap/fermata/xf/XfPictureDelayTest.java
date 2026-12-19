package me.aap.fermata.xf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class XfPictureDelayTest {
	/** ExoPlayer's renderer positions start at this offset, in µs. */
	private static final long OFFSET_US = 1_000_000_000_000L;

	@Test
	public void onlyCarConnectionsHaveADelay() {
		assertTrue(XfPictureDelay.isCar("usb"));
		assertTrue(XfPictureDelay.isCar("wifi"));
		assertTrue(XfPictureDelay.isCar("proj"));
		assertFalse(XfPictureDelay.isCar("phone"));
		assertFalse(XfPictureDelay.isCar(null));
		assertFalse(XfPictureDelay.isCar(""));

		assertEquals(350, XfPictureDelay.pictureMs("usb", true, 350));
		assertEquals(420, XfPictureDelay.pictureMs("wifi", true, 420));
		assertEquals(120, XfPictureDelay.pictureMs("proj", true, 120));
		// A value left in the prefs for the phone is never used: off the car screen nothing waits.
		assertEquals(0, XfPictureDelay.pictureMs("phone", true, 350));
		assertEquals(0, XfPictureDelay.pictureMs(null, true, 350));
	}

	@Test
	public void nothingSavedIsNoDelay() {
		assertEquals(0, XfPictureDelay.pictureMs("usb", false, 350));
		assertEquals(0, XfPictureDelay.pictureMs("proj", false, 0));
	}

	@Test
	public void theDelayIsKeptWithinThePagesLimits() {
		assertEquals(XfSyncPrefs.MAX_MS, XfPictureDelay.pictureMs("usb", true, 99_999));
		assertEquals(XfSyncPrefs.MAX_MS, XfPictureDelay.pictureMs("wifi", true, Integer.MAX_VALUE));
		assertEquals(0, XfPictureDelay.pictureMs("usb", true, -1));
		assertEquals(0, XfPictureDelay.pictureMs("wifi", true, Integer.MIN_VALUE));
	}

	@Test
	public void belowZeroTheSoundWaitsSoThePictureDoesNot() {
		// The projection delays its sound itself (XfSoundDelay); the engine must not add anything.
		assertEquals(0, XfPictureDelay.pictureMs("proj", true, -300));
		assertEquals(0, XfPictureDelay.pictureMs("proj", true, XfSyncPrefs.PROJ_MIN_MS));
	}

	@Test
	public void theShiftIsRealTimeAtAnySpeed() {
		assertEquals(300_000, XfPictureDelay.shiftUs(300, 1f));
		assertEquals(600_000, XfPictureDelay.shiftUs(300, 2f));
		assertEquals(150_000, XfPictureDelay.shiftUs(300, 0.5f));
		assertEquals(0, XfPictureDelay.shiftUs(0, 2f));
		assertEquals(0, XfPictureDelay.shiftUs(-50, 1f));
		// A speed that makes no sense counts as normal speed.
		assertEquals(300_000, XfPictureDelay.shiftUs(300, 0f));
		assertEquals(300_000, XfPictureDelay.shiftUs(300, -1f));
		assertEquals(300_000, XfPictureDelay.shiftUs(300, Float.NaN));
	}

	@Test
	public void thePositionMovesBackAndNeverBelowZero() {
		assertEquals(OFFSET_US + 5_000_000 - 300_000,
				XfPictureDelay.position(OFFSET_US + 5_000_000, 300_000));
		// Start of playback: the player's position is smaller than the delay.
		assertEquals(OFFSET_US - 300_000, XfPictureDelay.position(OFFSET_US, 300_000));
		assertEquals(0, XfPictureDelay.position(100_000, 300_000));
		assertEquals(0, XfPictureDelay.position(0, 3_000_000));
	}

	@Test
	public void noDelayLeavesThePositionUntouched() {
		for (long pos : new long[]{0, 1, OFFSET_US, OFFSET_US + 123_456_789, Long.MAX_VALUE, -5}) {
			assertEquals(pos, XfPictureDelay.position(pos, 0));
			assertEquals(pos, XfPictureDelay.position(pos, -1));
		}
	}

	@Test
	public void aChangedDelayIsReachedAtHalfTheRealTimePassed() {
		// 10 ms between two passes of the renderer: 5 ms closer each time.
		assertEquals(305_000, XfPictureDelay.slew(300_000, 400_000, 10_000));
		assertEquals(295_000, XfPictureDelay.slew(300_000, 200_000, 10_000));
		// Never past the wanted value.
		assertEquals(400_000, XfPictureDelay.slew(399_000, 400_000, 10_000));
		assertEquals(200_000, XfPictureDelay.slew(201_000, 200_000, 10_000));
		assertEquals(0, XfPictureDelay.slew(3_000, 0, 1_000_000));
		// Nothing to do, no time passed, a clock that went back.
		assertEquals(300_000, XfPictureDelay.slew(300_000, 300_000, 10_000));
		assertEquals(300_000, XfPictureDelay.slew(300_000, 400_000, 0));
		assertEquals(300_000, XfPictureDelay.slew(300_000, 400_000, -10_000));
		// A long pause between two passes: there at once, no overflow.
		assertEquals(3_000_000, XfPictureDelay.slew(0, 3_000_000, Long.MAX_VALUE));
		assertEquals(0, XfPictureDelay.slew(3_000_000, 0, Long.MAX_VALUE));
	}

	@Test
	public void aFullChangeTakesTwiceItsSizeAndThePictureNeverRunsBackwards() {
		// The delay goes from 0 to 500 ms while playing at 100 passes a second.
		long shift = 0, pos = OFFSET_US, last = XfPictureDelay.position(pos, shift);
		int passes = 0;
		while (shift != 500_000) {
			pos += 10_000;
			shift = XfPictureDelay.slew(shift, 500_000, 10_000);
			long shown = XfPictureDelay.position(pos, shift);
			assertTrue("the picture went back", shown > last);
			last = shown;
			passes++;
		}
		assertEquals(100, passes); // 1 s for 500 ms
		assertEquals(pos - 500_000, last);
	}

	@Test
	public void theControlKeepsEachConnectionInItsRange() {
		assertEquals(310, XfPictureDelay.adjusted("usb", 300, 10));
		assertEquals(290, XfPictureDelay.adjusted("wifi", 300, -10));
		assertEquals(0, XfPictureDelay.adjusted("usb", 5, -10));
		assertEquals(XfSyncPrefs.MAX_MS, XfPictureDelay.adjusted("wifi", 2995, 10));
		assertEquals(XfSyncPrefs.MAX_MS, XfPictureDelay.adjusted("usb", 300, Integer.MAX_VALUE));
		assertEquals(0, XfPictureDelay.adjusted("usb", 300, Integer.MIN_VALUE));
		// Only the projection can make the sound wait.
		assertEquals(-5, XfPictureDelay.adjusted("proj", 5, -10));
		assertEquals(XfSyncPrefs.PROJ_MIN_MS, XfPictureDelay.adjusted("proj", -995, -10));
	}
}
