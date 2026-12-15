package me.aap.fermata.xf;

import android.os.SystemClock;

import androidx.annotation.Nullable;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.function.LongSupplier;

/**
 * xFermaTube Projection: the sound of the app's own player for the car, with no helper.
 * <p>
 * The YouTube page hands over what it plays (the web module's audio bridge: 16-bit stereo, the
 * page itself goes quiet), the projection's sound source reads it here and sends it to the car.
 * Used while the "Phone apps" shell server is not running, so the car has the video's sound with
 * no Wi-Fi and no debugging. Other apps' sound (Waze, Gemini) stays on the phone then.
 */
public final class XfPlayerSound {
	public static final int CHANNELS = 2;
	private static final int FRAME = 2 * CHANNELS;
	private static final int RING_MS = 2_000;
	/** No sound from the player for this long: it stopped, the car gets silence from now on. */
	static final int GAP_MS = 300;
	/** What is kept of the sound that arrived late, after silence went out in its place. */
	static final int FRESH_MS = 100;
	/** A second page may take over only after the first one was quiet for this long. */
	static final int WRITER_IDLE_MS = 500;
	private static final int STALL_MS = 100;
	private static final Set<Runnable> listeners = new CopyOnWriteArraySet<>();
	private static final Object lock = new Object();
	static LongSupplier clock = SystemClock::elapsedRealtime;

	@Nullable
	private static Object reader;
	private static volatile int rate;
	private static byte[] ring = new byte[0];
	private static int head;
	private static int size;
	private static long lastDataMs;
	private static long silenceSince;
	private static long silenceBytes;
	@Nullable
	private static Object writer;
	private static long lastWriteMs;
	// What went wrong since the last takeStats()
	private static int stalls;
	private static long longestStallMs;
	private static long skippedBytes;
	private static long overflowBytes;
	private static int wrongRate;

	private XfPlayerSound() {
	}

	/** The sample rate the car wants the player's sound at, 0 while nobody reads it. */
	public static int wantedRate() {
		return rate;
	}

	/** [l] runs (any thread) when {@link #wantedRate} changes. */
	public static void addListener(Runnable l) {
		listeners.add(l);
	}

	public static void removeListener(Runnable l) {
		listeners.remove(l);
	}

	/** The car's sound source [by] starts reading. False when the format can't be served. */
	public static boolean open(Object by, int sampleRate, int channels) {
		if ((channels != CHANNELS) || (sampleRate <= 0)) return false;
		boolean changed;
		synchronized (lock) {
			changed = rate != sampleRate;
			reader = by;
			rate = sampleRate;
			ring = new byte[(int) bytes(RING_MS)];
			head = size = 0;
			lastDataMs = clock.getAsLong();
			silenceSince = silenceBytes = 0;
			writer = null;
			lastWriteMs = 0;
			stalls = wrongRate = 0;
			longestStallMs = skippedBytes = overflowBytes = 0;
		}
		if (changed) for (Runnable l : listeners) l.run();
		return true;
	}

	/** [by] is done. A late close of an older source leaves the newer one alone. */
	public static void close(Object by) {
		synchronized (lock) {
			if (reader != by) return;
			reader = null;
			rate = 0;
			ring = new byte[0];
			head = size = 0;
			writer = null;
		}
		for (Runnable l : listeners) l.run();
	}

	/** The page [from] hands over [len] bytes of 16-bit little-endian stereo at [sampleRate]. */
	public static void write(Object from, byte[] pcm, int len, int sampleRate) {
		synchronized (lock) {
			if (reader == null) return;
			long now = clock.getAsLong();
			if ((writer != from) && (writer != null) && (now - lastWriteMs < WRITER_IDLE_MS)) return;
			// Only sound that is taken makes its page the writer: a page at another rate, or one that
			// hands over nothing, must not keep the right one out.
			if (sampleRate != rate) {
				wrongRate = sampleRate;
				return;
			}
			len = Math.min(len, pcm.length);
			len -= len % FRAME;
			if (len <= 0) return;
			if (writer != from) {
				writer = from;
				lastWriteMs = 0;
			}
			// Longer than a second is a pause or the next video, not a hiccup.
			if ((lastWriteMs != 0) && (now - lastWriteMs > STALL_MS) && (now - lastWriteMs < 1_000)) {
				stalls++;
				longestStallMs = Math.max(longestStallMs, now - lastWriteMs);
			}
			lastWriteMs = now;
			int from0 = 0;
			if (len > ring.length) {
				from0 = len - ring.length;
				overflowBytes += from0;
				len = ring.length;
			}
			int over = size + len - ring.length;
			if (over > 0) {
				head = (head + over) % ring.length;
				size -= over;
				overflowBytes += over;
			}
			int tail = (head + size) % ring.length;
			int first = Math.min(len, ring.length - tail);
			System.arraycopy(pcm, from0, ring, tail, first);
			System.arraycopy(pcm, from0 + first, ring, 0, len - first);
			size += len;
		}
	}

	/**
	 * Up to [len] bytes for the car: the player's sound, or silence at the clock's pace once the
	 * player has been quiet for {@link #GAP_MS} (the car's stream needs a steady flow to notice the
	 * silence and close). 0: nothing yet. -1: [by] is no longer the reader.
	 */
	public static int read(Object by, byte[] buf, int off, int len) {
		synchronized (lock) {
			if (reader != by) return -1;
			len -= len % FRAME;
			if (len <= 0) return 0;
			long now = clock.getAsLong();
			if (size > 0) {
				if (silenceSince != 0) {
					// Silence went out while this waited (a stalled page hands its sound over late, in one
					// piece): what is older than the newest FRESH_MS is skipped, or the sound would lag from
					// now on. A player that really was paused has only its newest block here, and nothing is
					// skipped. (Station, 2026-12-10: keeping as much as the silence that went out instead left
					// the sound 211 ms late after a busy start; this rule measured -6 ms.)
					int skip = (int) Math.min(bytes(now - lastDataMs), size - bytes(FRESH_MS));
					if (skip > 0) {
						head = (head + skip) % ring.length;
						size -= skip;
						skippedBytes += skip;
					}
					silenceSince = 0;
				}
				int n = Math.min(len, size);
				int first = Math.min(n, ring.length - head);
				System.arraycopy(ring, head, buf, off, first);
				System.arraycopy(ring, 0, buf, off + first, n - first);
				head = (head + n) % ring.length;
				size -= n;
				lastDataMs = now;
				return n;
			}
			if (now - lastDataMs < GAP_MS) return 0;
			if (silenceSince == 0) {
				silenceSince = now;
				silenceBytes = 0;
			}
			int n = (int) Math.min(len, bytes(now - silenceSince) - silenceBytes);
			n -= n % FRAME;
			if (n <= 0) return 0;
			Arrays.fill(buf, off, off + n, (byte) 0);
			silenceBytes += n;
			return n;
		}
	}

	/** What went wrong since the last call, for the log; null when nothing did. */
	@Nullable
	public static String takeStats() {
		synchronized (lock) {
			if ((stalls == 0) && (skippedBytes == 0) && (overflowBytes == 0) && (wrongRate == 0)) return null;
			int r = Math.max(rate, 1);
			String s = String.format(Locale.US, "player sound: %d stalls over %d ms (longest %d ms), skipped %d ms, " +
							"overflowed %d ms%s", stalls, STALL_MS, longestStallMs, skippedBytes * 1000 / FRAME / r,
					overflowBytes * 1000 / FRAME / r, wrongRate == 0 ? "" : ", refused " + wrongRate + " Hz");
			stalls = wrongRate = 0;
			longestStallMs = skippedBytes = overflowBytes = 0;
			return s;
		}
	}

	/** [ms] of sound in whole frames' bytes. */
	private static long bytes(long ms) {
		return Math.max(0, ms) * rate / 1000 * FRAME;
	}
}
