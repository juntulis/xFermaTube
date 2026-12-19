package me.aap.fermata.addon.web.yt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

public class YoutubeItemCodecTest {
	@Test
	public void roundTripsEscapedFieldsInOrder() {
		List<YoutubeItem> items = List.of(
				YoutubeItem.fromPageUrl("https://m.youtube.com/watch?v=first", "One | two\nthree", 20L),
				YoutubeItem.fromPageUrl("https://m.youtube.com/shorts/second", "Second + title", 10L));

		assertEquals(items, YoutubeItemCodec.decode(YoutubeItemCodec.encode(items)));
	}

	@Test
	public void pinnedDescriptorSurvivesProcessRestartWithAllPlaybackMetadata() {
		YoutubeItem pinned = new YoutubeItem("favorite", "https://m.youtube.com/watch?v=favorite",
				"Favorite title", "https://img.example/favorite.jpg", 123_456L, 987L);

		List<YoutubeItem> restored = YoutubeItemCodec.decode(
				YoutubeItemCodec.encode(List.of(pinned)));

		assertEquals(List.of(pinned), restored);
		assertEquals(123_456L, restored.get(0).durationMillis());
		assertEquals("https://img.example/favorite.jpg", restored.get(0).thumbnailUrl());
	}

	@Test
	public void damagedEntryDoesNotDiscardValidEntries() {
		YoutubeItem valid = YoutubeItem.fromPageUrl(
				"https://m.youtube.com/watch?v=valid", "Valid", 50L);
		String data = YoutubeItemCodec.encode(List.of(valid)) +
				"\nbroken|https%3A%2F%2Fexample.com|Broken|not-a-time";

		assertEquals(List.of(valid), YoutubeItemCodec.decode(data));
	}

	@Test
	public void unknownVersionIsIgnored() {
		assertEquals(List.of(), YoutubeItemCodec.decode("yt-items-v99\nrecord"));
		assertEquals(List.of(), YoutubeItemCodec.decode("yt-items-v2\n%ZZ|bad|record|fields|0|0"));
		assertEquals(List.of(), YoutubeItemCodec.decode(null));
		assertTrue(YoutubeItemCodec.decodeResult("yt-items-v99\nrecord").isUnsupported());
		assertFalse(YoutubeItemCodec.decodeResult("yt-items-v2\n%ZZ|bad|record|fields|0|0")
				.isUnsupported());
	}

	@Test
	public void v3RoundTripsThePlaybackPosition() {
		YoutubeItem item = new YoutubeItem("pos", "https://m.youtube.com/watch?v=pos", "Pos",
				"https://img.example/pos.jpg", 600_000L, 77L, 123_000L);

		String data = YoutubeItemCodec.encode(List.of(item));
		List<YoutubeItem> restored = YoutubeItemCodec.decode(data);

		assertTrue(data.startsWith("yt-items-v3\n"));
		assertEquals(List.of(item), restored);
		assertEquals(123_000L, restored.get(0).positionMillis());
	}

	@Test
	public void olderFormatsStillReadWithoutPosition() {
		List<YoutubeItem> v2 = YoutubeItemCodec.decode(
				"yt-items-v2\nold|https%3A%2F%2Fm.youtube.com%2Fwatch%3Fv%3Dold|Old|" +
						"https%3A%2F%2Fimg.example%2Fold.jpg|90000|55");
		List<YoutubeItem> v1 = YoutubeItemCodec.decode(
				"yt-items-v1\nfirst|https%3A%2F%2Fm.youtube.com%2Fwatch%3Fv%3Dfirst|First|12");

		assertEquals(1, v2.size());
		assertEquals(90_000L, v2.get(0).durationMillis());
		assertEquals(55L, v2.get(0).lastPlayedAtMillis());
		assertEquals(0L, v2.get(0).positionMillis());
		assertEquals(1, v1.size());
		assertEquals(0L, v1.get(0).positionMillis());
		// Re-saved, the old entries move to v3 unchanged.
		assertEquals(v2, YoutubeItemCodec.decode(YoutubeItemCodec.encode(v2)));
	}

	@Test
	public void damagedV3PositionDropsOnlyThatEntry() {
		YoutubeItem valid = new YoutubeItem("ok", "https://m.youtube.com/watch?v=ok", "Ok", "",
				1_000L, 1L, 500L);
		String data = YoutubeItemCodec.encode(List.of(valid)) +
				"\nbad|https%3A%2F%2Fm.youtube.com%2Fwatch%3Fv%3Dbad|Bad||1000|1|-5" +
				"\nworse|https%3A%2F%2Fm.youtube.com%2Fwatch%3Fv%3Dworse|Worse||1000|1";

		assertEquals(List.of(valid), YoutubeItemCodec.decode(data));
	}

	@Test(expected = UnsupportedOperationException.class)
	public void decodedHistoryIsImmutable() {
		YoutubeItemCodec.decode(YoutubeItemCodec.encode(List.of(
				YoutubeItem.fromPageUrl("https://youtu.be/item", "Item", 1L)))).clear();
	}
}
