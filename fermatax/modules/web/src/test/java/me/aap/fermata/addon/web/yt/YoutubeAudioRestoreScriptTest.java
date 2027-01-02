package me.aap.fermata.addon.web.yt;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class YoutubeAudioRestoreScriptTest {
	private final String script = YoutubeWebView.audibleRestoreScript("video-id");

	@Test
	public void restoreIsScopedToExpectedVideo() {
		assertTrue(script.contains("fermataPageVideoId()!==expectedId"));
		assertTrue(script.contains("unMute"));
		assertTrue(script.startsWith("(function(expectedId){"));
		assertFalse(script.contains("location.reload"));
	}

	/**
	 * YouTube puts its loudness normalization into video.volume (player 100 %, element 0.56). Written back
	 * as the player's volume it made each next video of a playlist quieter: 100, 67, 32, 17, 8, 5, 2.
	 */
	@Test
	public void restoreLeavesAnAudibleVolumeToYoutube() {
		assertTrue(script.contains("if(p.getVolume()<=0)p.setVolume(100);"));
		assertTrue(script.contains("else if(v.volume<=0)v.volume=1;"));
		// No other write to either volume.
		assertTrue(script.indexOf("setVolume(") == script.lastIndexOf("setVolume("));
		assertTrue(script.indexOf("v.volume=") == script.lastIndexOf("v.volume="));
	}
}
