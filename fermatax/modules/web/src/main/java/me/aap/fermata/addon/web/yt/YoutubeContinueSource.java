package me.aap.fermata.addon.web.yt;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import me.aap.fermata.xf.XfContinueSource;
import me.aap.utils.log.Log;

/**
 * xFermaTube: the car dashboard's "Continue watching" from the YouTube history (YT_ITEM_HISTORY),
 * with the positions YoutubeMediaEngine saves.
 */
final class YoutubeContinueSource implements XfContinueSource {
	/** Played past this share: finished, not offered. */
	static final float FINISHED = .95f;
	/** Under this, resume from the start (no t=). */
	static final long MIN_RESUME_MS = 5_000L;
	/** Resume a little before where it stopped, to pick up the thread. */
	static final long REWIND_MS = 2_000L;
	private static final int RESUME_TRIES = 12;
	private static final long RESUME_RETRY_MS = 250L;
	private final YoutubeAddon addon;
	private final Handler main = new Handler(Looper.getMainLooper());
	private Runnable pending;

	YoutubeContinueSource(YoutubeAddon addon) {
		this.addon = addon;
	}

	@NonNull
	@Override
	public List<Entry> recent(int max) {
		return select(addon.getYoutubeItems(), max);
	}

	/** Unfinished videos (not Shorts), most recently played first, at most max. */
	static List<Entry> select(List<YoutubeItem> items, int max) {
		if (max <= 0 || items.isEmpty()) return List.of();
		List<YoutubeItem> sorted = new ArrayList<>(items);
		sorted.sort(Comparator.comparingLong(YoutubeItem::lastPlayedAtMillis).reversed());
		List<Entry> out = new ArrayList<>(Math.min(max, sorted.size()));
		for (YoutubeItem item : sorted) {
			if (item.pageUrl().contains("/shorts/")) continue;
			float fraction = item.watchedFraction();
			if (fraction > FINISHED) continue;
			out.add(new Entry(item.videoId(), item.title(), item.thumbnailUrl(), fraction,
					item.positionMillis()));
			if (out.size() == max) break;
		}
		return out;
	}

	/** Where the resumed video starts: a little before the saved position, or 0 near the start. */
	static long startMillis(long positionMs) {
		return (positionMs < MIN_RESUME_MS) ? 0L : Math.max(0L, positionMs - REWIND_MS);
	}

	static String watchUrl(String videoId, long startMs) {
		long s = startMs / 1000L;
		return "https://m.youtube.com/watch?v=" + videoId + ((s > 0L) ? "&t=" + s + "s" : "");
	}

	/**
	 * Opens the video on the car's YouTube page. The caller switches the car pane to YouTube first
	 * (host.openYoutube()); its page can need a moment to come up, so this tries for ~3 s.
	 */
	@Override
	public void resume(@NonNull String id) {
		YoutubeItem item = null;
		for (YoutubeItem i : addon.getYoutubeItems()) {
			if (i.videoId().equals(id)) {
				item = i;
				break;
			}
		}
		if (item == null) return;
		String videoId = item.videoId();
		long position = (item.watchedFraction() > FINISHED) ? 0L : item.positionMillis();
		if (pending != null) main.removeCallbacks(pending);
		int[] tries = {0};
		pending = new Runnable() {
			@Override
			public void run() {
				YoutubeFragment f = YoutubeFragment.xfCarFragment();
				if ((f != null) && f.xfResume(videoId, position)) {
					pending = null;
				} else if (++tries[0] < RESUME_TRIES) {
					main.postDelayed(this, RESUME_RETRY_MS);
				} else {
					pending = null;
					Log.d("Continue watching: the car YouTube page did not come up");
				}
			}
		};
		// Posted: openYoutube() may have just switched pages or reset YouTube to its home page.
		main.post(pending);
	}
}
