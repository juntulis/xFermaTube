package me.aap.fermata.xf;

import androidx.annotation.Nullable;

/**
 * xFermaTube: how late the car plays the sound, found from two loudness curves (RMS every 10 ms):
 * what the player played and what the microphone heard. A port of correlate / peakAt / prep of the
 * pages' sync script (assets/xf-video-delay.js in the web module), kept line by line so both give
 * the same answer for the same curves.
 * <p>
 * Plain numbers only (no Android): covered by JVM tests.
 */
final class XfMicSyncMath {
	static final int BIN_MS = 10;
	/** The search window: test videos beep once a second, a wider one would be ambiguous. */
	static final int MAX_LAG_MS = 1000;
	static final int HINT_MS = 80;
	static final double HINT_KEEP = 0.95;

	private XfMicSyncMath() {
	}

	/** One measurement (the script's result object). */
	static final class Peak {
		/** Why there is no result; then the other fields mean nothing. */
		@Nullable
		String err;
		int ms;
		double conf, ratio;
		boolean ok;
		/** The peak near the current delay was kept instead of a slightly higher one elsewhere. */
		boolean kept;
		/** The same for every equal part of the recording (null: not asked). */
		@Nullable
		Peak[] parts;
		/** From the app's sync signal, not from the curves. */
		boolean signal, backed;
		/** The sync signal's own value, when it was heard. */
		@Nullable
		Integer sig;
		/** Set by the signal's result only; null: decided from ms. */
		@Nullable
		Boolean edge;
		/** What the signal replaced. */
		@Nullable
		String instead;
		/** Mean levels "played/heard", for the log. */
		String lv = "?";

		static Peak err(String why) {
			Peak p = new Peak();
			p.err = why;
			return p;
		}
	}

	/** Loudness changes: log(RMS) less its moving mean (~0.5 s), so a steady hum has no say. */
	static double[] prep(float[] e) {
		int n = e.length, w = 25;
		double[] lg = new double[n], ps = new double[n + 1], out = new double[n];
		for (int i = 0; i < n; i++) {
			lg[i] = Math.log(e[i] + 1e-4);
			ps[i + 1] = ps[i] + lg[i];
		}
		for (int i = 0; i < n; i++) {
			int a = Math.max(0, i - w), b = Math.min(n, i + w + 1);
			out[i] = lg[i] - (ps[b] - ps[a]) / (b - a);
		}
		return out;
	}

	/**
	 * @param refE  what was played, the first value at r0 (epoch ms), one every BIN_MS
	 * @param micE  what was heard, the first value at m0
	 * @param parts above 1: the same is found for each equal part of the recording too
	 * @param hint  the delay in use (ms): a peak next to it that is almost the highest is kept
	 */
	static Peak correlate(float[] refE, double r0, float[] micE, double m0, int parts,
			@Nullable Integer hint) {
		int maxLag = Math.round((float) MAX_LAG_MS / BIN_MS);
		double shift = (r0 - m0) / BIN_MS;
		int iStart = Math.max(0, (int) Math.ceil(-shift));
		int iEnd = Math.min(refE.length - 1, (int) Math.floor(micE.length - 2 - shift - maxLag));
		int n = iEnd - iStart + 1;
		if (n < 200) return Peak.err("recording too short");
		float loud = 0;
		for (float v : refE) loud = Math.max(loud, v);
		if (loud < 0.003) return Peak.err("video too quiet");
		double[] a = prep(refE), b = prep(micE);
		Double hb = ((hint != null) && (hint >= 0)) ? Double.valueOf(hint / (double) BIN_MS) : null;
		Peak res = peakAt(a, b, shift, iStart, iEnd, maxLag, hb);
		if (parts > 1) {
			int len = n / parts;
			res.parts = new Peak[parts];
			for (int k = 0; k < parts; k++) {
				res.parts[k] = peakAt(a, b, shift, iStart + k * len, iStart + (k + 1) * len - 1, maxLag, hb);
			}
		}
		return res;
	}

	/** The correlation peak over iStart..iEnd of the prepared curves; hb: the hint in steps. */
	static Peak peakAt(double[] a, double[] b, double shift, int iStart, int iEnd, int maxLag,
			@Nullable Double hb) {
		double[] cs = new double[maxLag + 1];
		for (int lag = 0; lag <= maxLag; lag++) {
			double sab = 0, saa = 0, sbb = 0;
			for (int i = iStart; i <= iEnd; i++) {
				double j = i + shift + lag;
				int j0 = (int) Math.floor(j);
				double f = j - j0;
				double x = a[i], y = b[j0] * (1 - f) + b[j0 + 1] * f;
				sab += x * y;
				saa += x * x;
				sbb += y * y;
			}
			cs[lag] = ((saa != 0) && (sbb != 0)) ? sab / Math.sqrt(saa * sbb) : 0;
		}
		int top = 0;
		for (int lag = 1; lag <= maxLag; lag++) if (cs[lag] > cs[top]) top = lag;
		int best = top;
		if (hb != null) {
			int lo = (int) Math.max(0, Math.round(hb - (double) HINT_MS / BIN_MS));
			int hi = (int) Math.min(maxLag, Math.round(hb + (double) HINT_MS / BIN_MS));
			if (lo <= hi) {
				int loc = lo;
				for (int lag = lo + 1; lag <= hi; lag++) if (cs[lag] > cs[loc]) loc = lag;
				boolean isPeak = ((loc == 0) || (cs[loc] >= cs[loc - 1])) &&
						((loc == maxLag) || (cs[loc] >= cs[loc + 1]));
				if (isPeak && (Math.abs(loc - top) > 5) && (cs[loc] > 0) && (cs[loc] >= HINT_KEEP * cs[top])) {
					best = loc;
				}
			}
		}
		double second = 0;
		for (int lag = 0; lag <= maxLag; lag++) {
			if ((Math.abs(lag - best) > 5) && (cs[lag] > second)) second = cs[lag];
		}
		double off = 0;
		if ((best > 0) && (best < maxLag)) {
			double y0 = cs[best - 1], y1 = cs[best], y2 = cs[best + 1], d = y0 - 2 * y1 + y2;
			if (d < 0) off = 0.5 * (y0 - y2) / d;
		}
		double conf = cs[best], ratio = (second > 0) ? conf / second : 9;
		Peak res = new Peak();
		res.ms = (int) Math.round((best + off) * BIN_MS);
		res.conf = Math.round(conf * 100) / 100.0;
		res.ratio = Math.round(ratio * 100) / 100.0;
		res.ok = (conf >= 0.25) && (ratio >= 1.25);
		res.kept = best != top;
		return res;
	}

	/** The mean level of a curve, for the log (whether the microphone heard anything at all). */
	static String level(@Nullable float[] env) {
		if ((env == null) || (env.length == 0)) return "?";
		double s = 0;
		for (float v : env) s += v;
		return String.valueOf(Math.round(s / env.length * 10000) / 10000.0);
	}

	/** Every sample exactly 0: Android silenced the recording, it is not silence in the car. */
	static boolean allZero(@Nullable float[] env) {
		if ((env == null) || (env.length == 0)) return false;
		for (float v : env) if (v != 0) return false;
		return true;
	}
}
