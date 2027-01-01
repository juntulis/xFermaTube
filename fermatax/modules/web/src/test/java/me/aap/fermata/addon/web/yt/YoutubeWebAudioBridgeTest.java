package me.aap.fermata.addon.web.yt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import me.aap.fermata.addon.web.audio.WebAudioProfile;

public class YoutubeWebAudioBridgeTest {
	@Test
	public void isLimitedToTheTwoSupportedTopLevelYoutubeOrigins() {
		assertTrue(YoutubeWebAudioBridge.isAllowedOrigin("https://m.youtube.com"));
		assertTrue(YoutubeWebAudioBridge.isAllowedOrigin("https://www.youtube.com"));
		assertFalse(YoutubeWebAudioBridge.isAllowedOrigin("https://music.youtube.com"));
		assertFalse(YoutubeWebAudioBridge.isAllowedOrigin("http://m.youtube.com"));
		assertTrue(YoutubeWebAudioBridge.isHostedDocument("https://m.youtube.com/watch?v=abc"));
		assertTrue(YoutubeWebAudioBridge.isHostedDocument("https://www.youtube.com/watch?v=abc"));
		assertFalse(YoutubeWebAudioBridge.isHostedDocument("https://m.youtube.com.evil/watch?v=abc"));
		assertFalse(YoutubeWebAudioBridge.isHostedDocument("https://m.youtube.com:8443/watch?v=abc"));
	}

	@Test
	public void scriptHasOneSourceClaimAndNeutralAfterClaimFailureBehavior() {
		String source = YoutubeWebAudioBridge.shimSource(7L, WebAudioProfile.unity());
		assertTrue(source.contains("window.top !== window"));
		assertTrue(source.contains("fermataActiveContentVideo"));
		assertTrue(source.contains("new WeakMap()"));
		assertTrue(source.contains("encrypted"));
		assertTrue(source.contains("neutral(owner)"));
		assertTrue(source.contains("ownership.get(media) || (profile.m && profile.e)"));
		assertTrue(source.contains("SUPPORTED_ACTIVE"));
		assertTrue(source.contains("addEventListener('pagehide'"));
		assertTrue(source.contains("lowshelf"));
		assertTrue(source.contains("highshelf"));
		assertTrue(source.contains("createDynamicsCompressor()"));
		assertTrue(source.contains("dinhDb"));
		assertFalse(source.contains("setInterval("));
		assertFalse(source.contains("googlevideo"));
		assertFalse(source.contains("addJavascriptInterface"));
		assertEquals(1, occurrences(source, "createMediaElementSource("));
	}

	@Test
	public void profileUpdateAndTeardownAreGenerationBound() {
		assertTrue(YoutubeWebAudioBridge.updateProfileSource(7L,
				WebAudioProfile.unity()).contains("updateProfile(7,"));
		assertTrue(YoutubeWebAudioBridge.teardownSource(7L).contains("teardown(7)"));
	}

	@Test
	public void carSoundTapIsPartOfTheScriptAndGenerationBound() throws Exception {
		String source = YoutubeWebAudioBridge.shimSource(7L, WebAudioProfile.unity(), 48_000);
		assertTrue(source.contains("var tapRate = 48000;"));
		assertTrue(source.contains("new Context({sampleRate: tapRate > 0 ? tapRate : 48000})"));
		assertTrue(source.contains("owner !== active"));
		assertTrue(source.contains("(profile.m && profile.e) || tapRate > 0"));
		assertTrue(source.contains("window[TAP_PORT]"));
		assertTrue(source.contains("location.origin + TAP_MODULE"));
		assertTrue(source.contains("createScriptProcessor(2048, 2, 2)"));
		assertTrue(source.contains("setCarTap: function(messageGeneration, value)"));
		assertEquals(1, occurrences(source, "createMediaElementSource("));
		assertTrue(YoutubeWebAudioBridge.shimSource(7L, WebAudioProfile.unity()).contains("var tapRate = 0;"));
		assertTrue(YoutubeCarSound.setTapSource(7L, 48_000).contains("setCarTap(7,48000)"));
		assertTrue(source.contains("'" + YoutubeCarSound.PORT + "'"));
		assertTrue(source.contains("'" + YoutubeCarSound.MODULE_PATH + "'"));
		assertTrue(YoutubeCarSound.MODULE.contains("registerProcessor('xf-car-sound'"));
		// For the check in a real browser (NOTES.lt.md): the script and the worklet as the page gets them.
		java.io.File dir = new java.io.File("build/xf");
		if (dir.isDirectory() || dir.mkdirs()) {
			java.nio.file.Files.write(new java.io.File(dir, "youtube-audio-shim.js").toPath(),
					source.getBytes(java.nio.charset.StandardCharsets.UTF_8));
			java.nio.file.Files.write(new java.io.File(dir, "xf-car-sound-worklet.js").toPath(),
					YoutubeCarSound.MODULE.getBytes(java.nio.charset.StandardCharsets.UTF_8));
		}
	}

	/** Car, 2026-12-23: the helper took the sound over while the page was loading, and the page never heard of it. */
	@Test
	public void aPageThatMissedTheCarsChangeOfMindIsToldAgain() {
		assertTrue(YoutubeWebAudioBridge.missedTapChange("ready", 48_000, 0));
		assertTrue(YoutubeWebAudioBridge.missedTapChange("on", 48_000, 0));
		assertTrue(YoutubeWebAudioBridge.missedTapChange("ready", 0, 48_000));
		assertTrue(YoutubeWebAudioBridge.missedTapChange("on", 44_100, 48_000));
		assertFalse(YoutubeWebAudioBridge.missedTapChange("ready", 48_000, 48_000));
		assertFalse(YoutubeWebAudioBridge.missedTapChange("ready", 0, 0));
		assertFalse(YoutubeWebAudioBridge.missedTapChange("on", 48_000, 48_000));
		// The answers to what the page was just told: no second round.
		assertFalse(YoutubeWebAudioBridge.missedTapChange("off", 48_000, 0));
		assertFalse(YoutubeWebAudioBridge.missedTapChange("rate", 44_100, 48_000));
		assertFalse(YoutubeWebAudioBridge.missedTapChange("failed", 48_000, 48_000));
	}

	@Test
	public void theScriptReportsTheRateItWasWrittenWithOnceItCanBeTold() {
		String source = YoutubeWebAudioBridge.shimSource(7L, WebAudioProfile.unity(), 48_000);
		int ready = source.indexOf("s:'ready', r:tapRate");
		assertTrue(ready > source.indexOf("window.__fermataYoutubeWebAudioV1 = Object.freeze("));
		assertEquals(1, occurrences(source, "s:'ready'"));
	}

	@Test
	public void carSoundWorkletIsServedOnlyAtItsPathOnTheTwoOrigins() {
		assertTrue(YoutubeCarSound.isModuleUrl("https://m.youtube.com/xf-car-sound-worklet.js"));
		assertTrue(YoutubeCarSound.isModuleUrl("https://www.youtube.com/xf-car-sound-worklet.js"));
		assertFalse(YoutubeCarSound.isModuleUrl("https://music.youtube.com/xf-car-sound-worklet.js"));
		assertFalse(YoutubeCarSound.isModuleUrl("http://m.youtube.com/xf-car-sound-worklet.js"));
		assertFalse(YoutubeCarSound.isModuleUrl("https://m.youtube.com/a/xf-car-sound-worklet.js"));
		assertFalse(YoutubeCarSound.isModuleUrl("https://m.youtube.com/xf-car-sound-worklet.js?x=1"));
		assertFalse(YoutubeCarSound.isModuleUrl("https://m.youtube.com/watch?v=abc"));
		assertFalse(YoutubeCarSound.isModuleUrl(null));
	}

	@Test
	public void onlyKnownWordsOfThePagesReportReachTheLog() {
		assertEquals("on", YoutubeCarSound.known("on", "on", "off"));
		assertEquals("?", YoutubeCarSound.known("<script>", "on", "off"));
		assertEquals("?", YoutubeCarSound.known(null, "on", "off"));
	}

	private static int occurrences(String value, String needle) {
		int count = 0, index = 0;
		while ((index = value.indexOf(needle, index)) >= 0) {
			count++;
			index += needle.length();
		}
		return count;
	}
}
