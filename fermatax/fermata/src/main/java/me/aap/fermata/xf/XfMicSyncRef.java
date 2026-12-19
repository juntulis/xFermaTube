package me.aap.fermata.xf;

import androidx.annotation.Nullable;

import java.util.Arrays;

/**
 * xFermaTube: the loudness curve of what a player engine plays, for the microphone measurement
 * ({@link XfMicSync}). The engine's sound tap hands in the samples on their way to the speaker with
 * their media time, and the media position the phone is putting out right now; from the two comes
 * the curve by real time: how loud the phone's output was in every 10 ms.
 * <p>
 * Only loudness is kept (a sum of squares per 10 ms of media, about the last 40 s), never the
 * sound, and only in memory. A seek, a pause, another track or another speed breaks the link
 * between media time and real time: {@link #generation()} changes then, and a measurement that
 * began before it is thrown away.
 * <p>
 * Any thread (the tap writes on the playback thread, the measurement reads on the main one).
 * Plain numbers only (no Android): covered by JVM tests.
 */
public final class XfMicSyncRef {
	private static final int BIN_US = XfMicSyncMath.BIN_MS * 1000;
	private static final long BIN_NS = BIN_US * 1000L;
	private static final int BINS = 4096;
	private static final int POS = 512;
	/** Positions are kept this far apart: over less the reported position's own jitter would tilt the line. */
	private static final long POS_GAP_NS = 100_000_000L;
	/** A curve may reach this far beyond the known positions. */
	private static final long REACH_NS = 500_000_000L;
	/** Below this (RMS) the sound is too quiet to be found by the microphone: the script's "video too quiet". */
	static final double QUIET = 0.003;
	/** After this much media below {@link #QUIET} there is no sound to measure. */
	private static final int QUIET_SEC = 10;
	private final double[] sum = new double[BINS];
	private final int[] cnt = new int[BINS];
	private final long[] id = new long[BINS];
	private final long[] posNs = new long[POS], posUs = new long[POS];
	private int posN;
	private long quietFrames;
	private volatile boolean active;
	private volatile boolean sound;
	private volatile int gen;

	public XfMicSyncRef() {
		Arrays.fill(id, Long.MIN_VALUE);
	}

	/** Nothing is kept while off (the picture is not on a car screen). */
	public void setActive(boolean on) {
		if (active == on) return;
		active = on;
		reset();
	}

	/** Changes whenever what was kept no longer tells when the sound was played. */
	public int generation() {
		return gen;
	}

	public boolean isActive() {
		return active;
	}

	/**
	 * Sound that can be measured is passing through: samples (an encoded stream handed to the device
	 * as it is cannot be looked at), and loud enough in the last seconds. A silent track is no reason
	 * to open the microphone.
	 */
	public boolean hasSound() {
		return sound;
	}

	/** A seek, a new stream: everything is forgotten. */
	public synchronized void reset() {
		Arrays.fill(id, Long.MIN_VALUE);
		posN = 0;
		sound = false;
		quietFrames = 0;
		gen++;
	}

	/** A pause, a start, another speed: the loudness stays, the positions begin anew. */
	public synchronized void broke() {
		posN = 0;
		gen++;
	}

	/**
	 * Samples on their way out.
	 *
	 * @param mediaUs the media time of the first one
	 * @param mono    the samples (−1..1), the channels mixed to one
	 */
	public void pcm(long mediaUs, int rate, float[] mono, int frames) {
		if (!active || (rate <= 0) || (frames <= 0)) return;
		synchronized (this) {
			double all = 0;
			for (int i = 0; i < frames; i++) {
				long bin = Math.floorDiv(mediaUs + (i * 1_000_000L) / rate, (long) BIN_US);
				int slot = (int) (bin & (BINS - 1));
				if (id[slot] != bin) {
					id[slot] = bin;
					sum[slot] = 0;
					cnt[slot] = 0;
				}
				double sq = (double) mono[i] * mono[i];
				sum[slot] += sq;
				cnt[slot]++;
				all += sq;
			}
			if (Math.sqrt(all / frames) >= QUIET) {
				quietFrames = 0;
				sound = true;
			} else if ((quietFrames += frames) > (long) QUIET_SEC * rate) {
				sound = false;
			}
		}
	}

	/** The phone is putting out this media time now. */
	public void position(long nowNs, long mediaUs) {
		if (!active) return;
		synchronized (this) {
			if ((posN > 0) && (nowNs - posNs[posN - 1] < POS_GAP_NS)) return;
			if (posN == POS) {
				System.arraycopy(posNs, POS / 2, posNs, 0, POS / 2);
				System.arraycopy(posUs, POS / 2, posUs, 0, POS / 2);
				posN = POS / 2;
			}
			posNs[posN] = nowNs;
			posUs[posN++] = mediaUs;
		}
	}

	/**
	 * How loud the phone's output was: one value (RMS) for every 10 ms of real time from fromNs
	 * (System.nanoTime). null: that time is not covered (playback began later, was broken, or the
	 * sound of it was not seen).
	 */
	@Nullable
	public synchronized float[] curve(long fromNs, int bins) {
		int n = posN;
		if ((n < 2) || (bins <= 0)) return null;
		if ((fromNs < posNs[0] - REACH_NS) || (fromNs + bins * BIN_NS > posNs[n - 1] + REACH_NS)) return null;
		float[] out = new float[bins];
		int seg = 0, missing = 0;
		for (int k = 0; k < bins; k++) {
			// (the middle of the 10 ms, between the middles of the two media steps around it)
			long t = fromNs + k * BIN_NS + BIN_NS / 2;
			while ((seg < n - 2) && (t > posNs[seg + 1])) seg++;
			double m = posUs[seg] + (double) (t - posNs[seg]) * (posUs[seg + 1] - posUs[seg]) / (posNs[seg + 1] - posNs[seg]);
			double x = m / BIN_US - 0.5;
			long b0 = (long) Math.floor(x);
			double f = x - b0, v0 = rms(b0), v1 = rms(b0 + 1);
			if ((v0 < 0) || (v1 < 0)) {
				missing++;
				v0 = Math.max(0, v0);
				v1 = Math.max(0, v1);
			}
			out[k] = (float) (v0 * (1 - f) + v1 * f);
		}
		return (missing > bins / 20) ? null : out;
	}

	/** Below zero: not seen. */
	private double rms(long bin) {
		int slot = (int) (bin & (BINS - 1));
		return ((id[slot] != bin) || (cnt[slot] == 0)) ? -1 : Math.sqrt(sum[slot] / cnt[slot]);
	}
}
