package me.app.fermatax.auto.carapps.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;

public class LiveButtonMatcherTest {

	private static boolean label(String desc) {
		return LiveButtonMatcher.matches(null, desc, null, true) && LiveButtonMatcher.matches(null, null, desc, true);
	}

	@Test
	public void viewIdsWithTheWordLiveMatch() {
		for (String id : new String[]{"com.google.android.apps.bard:id/live_button",
				"com.google.android.googlequicksearchbox:id/gemini_live_entry", "x:id/start_live", "x:id/liveButton",
				"x:id/startLiveButton", "x:id/LIVE", "x:id/geminilive_button", "live"}) {
			assertTrue(id, LiveButtonMatcher.matches(id, null, null, true));
		}
	}

	@Test
	public void viewIdsWithLiveInsideAnotherWordDoNotMatch() {
		for (String id : new String[]{"x:id/deliver_button", "x:id/olive", "x:id/liverpool", "x:id/delivery",
				"x:id/live_captions", "x:id/end_live_button", "x:id/stopLive", "x:id/live_caption_toggle", "x:id/send"}) {
			assertFalse(id, LiveButtonMatcher.matches(id, null, null, true));
		}
	}

	@Test
	public void livePhrasesMatch() {
		for (String s : new String[]{"Live", "live", " LIVE ", "Gemini Live", "Start Live", "Go Live", "Talk Live",
				"Start Gemini Live", "Live su Gemini", "Tiesiogiai", "Live, button", "Gemini Live.",
				"Pradėti „Gemini Live“", "Talk to Gemini Live"}) {
			assertTrue(s, label(s));
		}
	}

	@Test
	public void wordsContainingLiveAndOtherLiveFeaturesDoNotMatch() {
		for (String s : new String[]{"Deliver", "Olive", "Liverpool", "Live captions", "Live Caption",
				"Live Transcribe", "Live Translate", "Live wallpaper", "Lively", "Alive", "Oliver", "Delivered", "",
				"Send", "Microphone"}) {
			assertFalse(s, label(s));
		}
	}

	/** Already in Live: tapping its end or stop button must never happen. */
	@Test
	public void buttonsThatEndLiveDoNotMatch() {
		for (String s : new String[]{"End Live", "Stop Live", "Exit Live", "Close Live", "Leave Live", "Pause Live",
				"Live: end", "Baigti Live", "Sustabdyti Live", "Išeiti iš Live", "Uždaryti Live"}) {
			assertFalse(s, label(s));
		}
		assertFalse(LiveButtonMatcher.matches("x:id/live_button", "End", null, true));
		assertFalse(LiveButtonMatcher.matches("x:id/live_button", null, "Stop", true));
	}

	@Test
	public void aMentionInPlainTextIsNotAButton() {
		String msg = "You can talk to me in Live";
		assertFalse(LiveButtonMatcher.matches(null, null, msg, false));
		assertFalse(LiveButtonMatcher.matches(null, null, msg, true)); // a sentence, not a label
		assertFalse("a short text that only mentions it", LiveButtonMatcher.matches(null, null, "Try Live", false));
		assertTrue("the same on something tappable", LiveButtonMatcher.matches(null, null, "Try Live", true));
	}

	@Test
	public void aNonClickableLabelStillMatchesSoItsAncestorCanBeTapped() {
		assertTrue(LiveButtonMatcher.matches(null, null, "Live", false));
		assertTrue(LiveButtonMatcher.matches(null, "Gemini Live", null, false));
	}

	/** Gemini's button as seen on 2026-12-09 (Lithuanian, a Compose node that is not marked clickable). */
	@Test
	public void geminiOpenLiveButtonMatchesWhenNotClickable() {
		assertTrue(LiveButtonMatcher.matches(null, "Atidaryti „Gemini Live“", null, false));
		assertTrue(LiveButtonMatcher.matches(null, "Open Gemini Live", null, false));
		assertFalse(LiveButtonMatcher.matches(null, "Uždaryti „Gemini Live“", null, false));
		assertFalse(LiveButtonMatcher.matches(null, null, "Ar galiu kalbėtis su Gemini Live automobilyje", false));
	}

	@Test
	public void surerMatchesScoreHigher() {
		int idAndExact = LiveButtonMatcher.score("x:id/live_button", "Live", null, true);
		int exact = LiveButtonMatcher.score(null, "Live", null, true);
		int prefix = LiveButtonMatcher.score(null, "Live mode", null, true);
		int mention = LiveButtonMatcher.score(null, "Try Live", null, true);
		assertTrue(idAndExact > exact);
		assertTrue(exact > prefix);
		assertTrue(prefix > mention);
		assertTrue(mention > 0);
		assertTrue(LiveButtonMatcher.score(null, "Live", null, true) > LiveButtonMatcher.score(null, "Live", null, false));
		assertEquals(0, LiveButtonMatcher.score(null, null, null, true));
	}

	/** Live's End button (Gemini 2026-12-10: content-desc only, no view id), never its other buttons. */
	@Test
	public void endButtonIsFoundAndNothingElse() {
		assertTrue(LiveButtonMatcher.endScore(null, "Baigti „Live“ režimą", null, true) > 0);
		assertTrue(LiveButtonMatcher.endScore(null, "End Live", null, true) > 0);
		assertTrue(LiveButtonMatcher.endScore("x:id/end_live_button", null, null, true) > 0);
		assertTrue(LiveButtonMatcher.endScore(null, "End Live", null, true) > LiveButtonMatcher.endScore(null, "End Live", null, false));
		for (String other : new String[]{"Perjungti mikrofoną", "Perjungti fotoaparatą", "Atidaryti įvesties meniu",
				"Subtitrai realiuoju laiku", "Live", "Gemini Live", "End", "Stop live captions", "Mute Live", "Hold Live",
				"Perjungti į teksto atsakymus"}) {
			assertEquals(other, 0, LiveButtonMatcher.endScore(null, other, null, true));
		}
		// The start matcher never takes the End button.
		assertEquals(0, LiveButtonMatcher.score(null, "Baigti „Live“ režimą", null, true));
	}

	@Test
	public void wordsAndIdWordsSplitAsExpected() {
		assertEquals(Arrays.asList("pradėti", "gemini", "live"), LiveButtonMatcher.words("Pradėti „Gemini Live“"));
		assertEquals(Arrays.asList("start", "live", "button"), LiveButtonMatcher.idWords("pkg:id/startLive_button"));
		assertTrue(LiveButtonMatcher.idWords(null).isEmpty());
	}
}
