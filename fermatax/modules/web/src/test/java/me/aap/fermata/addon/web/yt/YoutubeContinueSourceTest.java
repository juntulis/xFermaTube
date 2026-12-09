package me.aap.fermata.addon.web.yt;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import me.aap.fermata.xf.XfContinueSource.Entry;

public class YoutubeContinueSourceTest {
	private static YoutubeItem item(String id, long playedAt, long duration, long position) {
		return new YoutubeItem(id, "https://m.youtube.com/watch?v=" + id, "Title " + id, "",
				duration, playedAt, position);
	}

	private static List<String> ids(List<Entry> entries) {
		return entries.stream().map(e -> e.id).toList();
	}

	@Test
	public void newestFirstAndFinishedSkipped() {
		List<YoutubeItem> items = List.of(
				item("old", 10L, 100_000L, 50_000L),
				item("done", 40L, 100_000L, 96_000L),
				item("newest", 30L, 100_000L, 20_000L),
				item("almost", 20L, 100_000L, 95_000L));

		List<Entry> recent = YoutubeContinueSource.select(items, 3);

		assertEquals(List.of("newest", "almost", "old"), ids(recent));
		assertEquals(.2f, recent.get(0).fraction, 1e-6f);
		assertEquals(20_000L, recent.get(0).positionMs);
		assertTrue(recent.get(0).thumbUrl.endsWith("/vi/newest/hqdefault.jpg"));
	}

	@Test
	public void unknownPositionOrDurationIsKeptWithoutProgress() {
		List<Entry> recent = YoutubeContinueSource.select(List.of(
				item("nopos", 2L, 100_000L, 0L), item("nodur", 1L, 0L, 30_000L)), 5);

		assertEquals(List.of("nopos", "nodur"), ids(recent));
		assertEquals(0f, recent.get(0).fraction, 0f);
		assertEquals(0f, recent.get(1).fraction, 0f);
		assertEquals(30_000L, recent.get(1).positionMs);
	}

	@Test
	public void shortsAreSkippedAndMaxIsHonoured() {
		YoutubeItem shorts = new YoutubeItem("short1", "https://m.youtube.com/shorts/short1", "S", "",
				60_000L, 99L, 1_000L);
		List<YoutubeItem> items = List.of(shorts, item("a", 5L, 0L, 0L), item("b", 4L, 0L, 0L),
				item("c", 3L, 0L, 0L), item("d", 2L, 0L, 0L));

		assertEquals(List.of("a", "b"), ids(YoutubeContinueSource.select(items, 2)));
		assertEquals(List.of(), YoutubeContinueSource.select(items, 0));
		assertEquals(List.of(), YoutubeContinueSource.select(List.of(), 3));
	}

	@Test
	public void resumeStartsSlightlyEarlierWithTimeParameter() {
		assertEquals(0L, YoutubeContinueSource.startMillis(4_999L));
		assertEquals(118_000L, YoutubeContinueSource.startMillis(120_000L));
		assertEquals("https://m.youtube.com/watch?v=abc&t=118s",
				YoutubeContinueSource.watchUrl("abc", 118_000L));
		assertEquals("https://m.youtube.com/watch?v=abc", YoutubeContinueSource.watchUrl("abc", 0L));
		// The resume URL is still recognised as the same video.
		assertEquals("abc", YoutubeItem.fromPageUrl(
				YoutubeContinueSource.watchUrl("abc", 118_000L), "", 0L).videoId());
	}

	@Test
	public void mergeKeepsTheStoredPosition() {
		YoutubeItem stored = item("v", 10L, 100_000L, 42_000L);
		YoutubeItem stale = item("v", 20L, 0L, 5_000L).withTitle("New title");

		YoutubeItem merged = YoutubeAddon.mergeYoutubeItem(stored, stale);

		assertEquals(42_000L, merged.positionMillis());
		assertEquals(100_000L, merged.durationMillis());
		assertEquals(20L, merged.lastPlayedAtMillis());
		assertEquals("New title", merged.title());
	}

	@Test
	public void positionUpdateKeepsIdentityAndKnownDuration() {
		YoutubeItem stored = item("v", 10L, 100_000L, 0L);

		assertEquals(30_000L, stored.withPosition(30_000L, 0L).positionMillis());
		assertEquals(100_000L, stored.withPosition(30_000L, 0L).durationMillis());
		assertEquals(120_000L, stored.withPosition(30_000L, 120_000L).durationMillis());
		assertEquals(0L, stored.withPosition(-5L, 0L).positionMillis());
		assertEquals(.3f, stored.withPosition(30_000L, 0L).watchedFraction(), 1e-6f);
		assertEquals(1f, stored.withPosition(200_000L, 0L).watchedFraction(), 0f);
	}

	@Test
	public void parsesTheContentPositionScriptResult() {
		assertArrayEquals(new long[]{1_500L, 60_000L}, YoutubeWebView.xfParsePosition("\"1500,60000\""));
		assertArrayEquals(new long[]{60_000L, 60_000L}, YoutubeWebView.xfParsePosition("\"61000,60000\""));
		assertNull(YoutubeWebView.xfParsePosition("\"\""));
		assertNull(YoutubeWebView.xfParsePosition("null"));
		assertNull(YoutubeWebView.xfParsePosition(null));
		assertNull(YoutubeWebView.xfParsePosition("\"5,0\""));
		// Seconds for HTMLMediaElement.currentTime (the id is JSON-quoted by org.json, stubbed here).
		assertTrue(YoutubeWebView.xfResumeSeekScript("abc", 118_000L).endsWith(",118.0)"));
	}
}
