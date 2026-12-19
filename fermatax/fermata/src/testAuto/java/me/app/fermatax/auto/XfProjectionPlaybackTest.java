package me.app.fermatax.auto;

import static android.support.v4.media.session.PlaybackStateCompat.STATE_PAUSED;
import static android.support.v4.media.session.PlaybackStateCompat.STATE_PLAYING;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** The dashboard mini player's position: what the session said, moved on while playing. */
public class XfProjectionPlaybackTest {
	@Test
	public void pausedStaysWherePaused() {
		assertEquals(5_000L, XfProjectionUi.livePosition(STATE_PAUSED, 5_000L, 1_000L, 1f, 9_000L, 60_000L));
	}

	@Test
	public void playingMovesOnAtItsSpeed() {
		assertEquals(13_000L, XfProjectionUi.livePosition(STATE_PLAYING, 5_000L, 1_000L, 1f, 9_000L, 60_000L));
		assertEquals(17_000L, XfProjectionUi.livePosition(STATE_PLAYING, 5_000L, 1_000L, 1.5f, 9_000L, 60_000L));
	}

	@Test
	public void staysWithinTheItem() {
		assertEquals(60_000L, XfProjectionUi.livePosition(STATE_PLAYING, 59_000L, 1_000L, 1f, 9_000L, 60_000L));
		assertEquals(0L, XfProjectionUi.livePosition(STATE_PAUSED, -1L, 0L, 1f, 9_000L, 0L));
		// Unknown duration: no upper limit.
		assertEquals(13_000L, XfProjectionUi.livePosition(STATE_PLAYING, 5_000L, 1_000L, 1f, 9_000L, 0L));
	}

	@Test
	public void titlesLoseTheSiteSuffix() {
		assertEquals("Song", XfProjectionUi.cleanTitle(" Song - YouTube "));
		assertEquals("Song", XfProjectionUi.cleanTitle("Song"));
		assertEquals(null, XfProjectionUi.cleanTitle(" - YouTube"));
		assertEquals(null, XfProjectionUi.cleanTitle(null));
	}
}
