package me.aap.fermata.xf;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * xFermaTube: "Continue watching" on the car dashboard. The YouTube addon (optional web module)
 * implements it and registers itself; the projection UI only knows this interface.
 */
public interface XfContinueSource {

	/** One partly watched video, newest first in {@link #recent(int)}. */
	final class Entry {
		@NonNull
		public final String id;
		@NonNull
		public final String title;
		/** May be empty (no artwork). */
		@NonNull
		public final String thumbUrl;
		/** Watched share 0..1; 0 when the position or the duration is unknown. */
		public final float fraction;
		/** Where playback resumes; 0 = from the start. */
		public final long positionMs;

		public Entry(@NonNull String id, @NonNull String title, @NonNull String thumbUrl, float fraction,
				long positionMs) {
			this.id = id;
			this.title = title;
			this.thumbUrl = thumbUrl;
			this.fraction = Math.max(0f, Math.min(1f, fraction));
			this.positionMs = Math.max(0L, positionMs);
		}
	}

	/** Up to max unfinished videos, most recently played first. */
	@NonNull
	List<Entry> recent(int max);

	/** Opens the video id (from an {@link Entry}) on the car screen at its saved position. */
	void resume(@NonNull String id);

	// ------------------------------------------------------------------ registry

	/** Holder for the static state (interfaces can't have private static fields). */
	final class Registry {
		private static volatile XfContinueSource source;
		private static final List<Runnable> listeners = new CopyOnWriteArrayList<>();
		private static Handler main;

		private Registry() {
		}

		private static synchronized Handler main() {
			if (main == null) main = new Handler(Looper.getMainLooper());
			return main;
		}

		static void fire() {
			if (listeners.isEmpty()) return;
			if (Looper.myLooper() == Looper.getMainLooper()) {
				for (Runnable l : listeners) l.run();
			} else {
				main().post(() -> {
					for (Runnable l : listeners) l.run();
				});
			}
		}
	}

	static void set(@Nullable XfContinueSource source) {
		if (Registry.source == source) return;
		Registry.source = source;
		Registry.fire();
	}

	@Nullable
	static XfContinueSource get() {
		return Registry.source;
	}

	/** Listeners run on the main thread when the list may have changed. */
	static void addListener(@NonNull Runnable l) {
		if (!Registry.listeners.contains(l)) Registry.listeners.add(l);
	}

	static void removeListener(@NonNull Runnable l) {
		Registry.listeners.remove(l);
	}

	/** For the implementation: the list changed (any thread). */
	static void notifyChanged() {
		Registry.fire();
	}
}
