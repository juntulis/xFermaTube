package me.aap.fermata.xf;

import static me.aap.fermata.xf.XfMicSyncMath.MAX_LAG_MS;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import me.aap.fermata.xf.XfMicSyncMath.Peak;

/**
 * xFermaTube: the auto mode of the microphone measurement, a port of autoResult and its helpers
 * from the pages' sync script (assets/xf-video-delay.js in the web module). It decides from
 * measurements that agree, not from how "clear" one of them looks:
 * <ul>
 * <li>a measurement counts (a vote) when it is ok, or its peak is strong and both halves of the
 * recording point at the same place; a very clear one counts twice;</li>
 * <li>the delay moves when the group of agreeing votes among the last attempts has 2 votes (the
 * delay in use not confirmed) or two separate measurements (confirmed);</li>
 * <li>near the delay in use only a fine adjustment by the group's median, from 3 votes on;</li>
 * <li>what is applied is "microphone − correction"; the correction is learned when the delay is
 * set by hand ({@link #manual}).</li>
 * </ul>
 * One per player; the caller keeps the clock, the timers and the saved values. Plain numbers only
 * (no Android): covered by JVM tests.
 */
final class XfMicSyncAuto {
	static final String NO_PERM = "no microphone permission";
	static final String MIC_MUTED = "microphone silenced by Android";
	/** = XfMicRecorder.ASSISTANT in the web module */
	static final String ASSISTANT = "voice assistant listening";
	/** Projection, no signal result: the sync signal is switched off / was played but not found. */
	static final String SIG_OFF = "signal off", SIG_NONE = "signal not heard";
	static final int MUTED_RETRY_MS = 10000, ASSISTANT_RETRY_MS = 15000;
	static final int AUTO_FIRST_MS = 2500, AUTO_START_MS = 4000, AUTO_STALL_MS = 3000;
	static final int AUTO_SEC = 6, AUTO_PARTS = 2;
	static final int AUTO_GAP_MS = 500;
	static final int AUTO_EVERY_MS = 20000, AUTO_STABLE_MS = 30000, STABLE_N = 3;
	static final int AUTO_MAX_MS = 5 * 60000;
	static final int AUTO_RETRY_MS = 10000, CATCH_MISS = 4, AUTO_RETRY_MAX_MS = 2 * 60000;
	static final double VOTE_CONF = 0.4, CLEAR_CONF = 0.45, CLEAR_RATIO = 1.8;
	static final int FRESH_MS = 3 * 60000, FRESH_N = 3;
	static final int SPLIT_MS = 35, AGREE_MS = 50, NEAR_MS = 80, FINE_MS = 12, LOCK_W = 3;
	static final int POOL_N = 6, POOL_TTL_MS = 5 * 60000, LEARN_MS = 10 * 60000, RAMP_STEP = 20;
	static final int K_DEFAULT = 85, K_N = 7;
	static final int SIG_BACK_MS = 15;
	static final double SIG_BACK_CONF = 4.5, SIG_BACK_DB = -95;
	static final int MAX_MS = 3000;

	/** A measurement that counted. ms: as heard, without the correction (and without the sound's own wait). */
	static final class Vote {
		int ms, w, n, wait;
		long at;
		@Nullable
		Integer sig;
	}

	/** The app's own sync signal as the recorder heard it. */
	static final class Sig {
		double ms, conf, db;
		boolean ok;
	}

	/** What to do after a measurement. */
	static final class Step {
		/** Measure again after this long. */
		long nextMs;
		/** Move the delay to this (smoothly); null: it stays. */
		@Nullable
		Integer target;
		/** No more measurements until something changes (no permission; projection with the signal off). */
		boolean blocked;
		/** A line for the log (numbers and states only); null: nothing new. */
		@Nullable
		String log;
		/** The line repeats while nothing changes: not more often than every 5 minutes. */
		boolean quiet;
	}

	/**
	 * How much later than the app's sync signal this player's own sound is heard, learned where both
	 * were heard clearly. It belongs to the phone and the player, so it is shared by all players of
	 * the process; it is not the pages' constant (their sound takes another way) and is not saved.
	 */
	private static final List<Integer> kList = new ArrayList<>();
	@Nullable
	private static Integer kOwn;

	private final boolean proj;
	private final int minMs;
	final List<Vote> recent = new ArrayList<>();
	int stableN, missN, tryN;
	boolean loose, fastStart = true;
	private boolean mutedSaid, assistantSaid;
	@Nullable
	private Vote lastOk;
	/** The pages' signal constant as saved by them (the projection decides by the signal); null: not known. */
	@Nullable
	Integer kPages;
	/** The microphone correction in use. */
	int micOffset;

	/** @param proj xFermaTube Projection: the delay goes below zero (the sound waits), the signal decides */
	XfMicSyncAuto(boolean proj) {
		this.proj = proj;
		minMs = proj ? XfSyncPrefs.PROJ_MIN_MS : 0;
	}

	// ---- when ----

	long startDelay() {
		return fastStart ? AUTO_FIRST_MS : AUTO_START_MS;
	}

	/** The longer the delay stays confirmed, the less often it is measured (30 s → 1 → 2 → 4 → 5 min). */
	long stableInterval() {
		if (stableN < STABLE_N) return AUTO_EVERY_MS;
		return (long) Math.min(AUTO_MAX_MS, AUTO_STABLE_MS * Math.pow(2, Math.min(5, stableN - STABLE_N)));
	}

	/** Nothing caught for long (a quiet video, noise): 10, 20, 40, 80 s, then every 2 minutes. */
	long retryDelay() {
		if (missN <= CATCH_MISS) return AUTO_GAP_MS;
		return (long) Math.min(AUTO_RETRY_MAX_MS, AUTO_RETRY_MS * Math.pow(2, Math.min(6, missN - CATCH_MISS - 1)));
	}

	/** Another video: its measurements start anew, the delay stays until they say otherwise. */
	void newVideo() {
		recent.clear();
		stableN = missN = tryN = 0;
		loose = false;
		lastOk = null;
		fastStart = true;
	}

	/** After a seek or a stall the delay may have changed: 2 votes are enough to move it. */
	void unsettled() {
		stableN = 0;
		missN = 0;
		loose = true;
	}

	// ---- votes ----

	private static int weight(List<Vote> a) {
		int w = 0;
		for (Vote v : a) w += v.w;
		return w;
	}

	private List<Vote> near(int ms, int tol) {
		List<Vote> r = new ArrayList<>();
		for (Vote v : recent) if (Math.abs(v.ms - ms) <= tol) r.add(v);
		return r;
	}

	@Nullable
	static Integer median(List<Integer> a) {
		List<Integer> s = new ArrayList<>(a);
		Collections.sort(s);
		int n = s.size();
		if (n == 0) return null;
		return ((n % 2) != 0) ? s.get((n - 1) >> 1) : (int) Math.round((s.get(n / 2 - 1) + s.get(n / 2)) / 2.0);
	}

	private static int voteMedian(List<Vote> a) {
		List<Integer> all = new ArrayList<>();
		for (Vote v : a) for (int i = 0; i < v.w; i++) all.add(v.ms);
		Integer m = median(all);
		return (m == null) ? 0 : m;
	}

	/** The median of the last POOL_N votes not older than maxAgeMs; null: none. */
	@Nullable
	private Integer recentMedian(long now, long maxAgeMs) {
		List<Integer> v = new ArrayList<>();
		for (int i = recent.size() - 1; (i >= 0) && (v.size() < POOL_N); i--) {
			if (now - recent.get(i).at <= maxAgeMs) v.add(recent.get(i).ms);
		}
		return median(v);
	}

	private int clamp(long v) {
		return (int) Math.max(minMs, Math.min(MAX_MS, v));
	}

	// ---- the sync signal ----

	@Nullable
	static Integer kOwn() {
		return kOwn;
	}

	static void forgetK() {
		kList.clear();
		kOwn = null;
	}

	private static void learnK(int d) {
		if ((d < -500) || (d > 500)) return;
		kList.add(d);
		if (kList.size() > K_N) kList.remove(0);
		kOwn = median(kList);
	}

	/**
	 * The signal may stand in for a measurement that says nothing. Cable and wireless: once this
	 * player's own constant is learned. Projection: always (the signal decides there), with the
	 * pages' saved constant, so a page and this player get the same delay from the same signal.
	 */
	private boolean kKnown() {
		return proj || (kOwn != null);
	}

	int linkK() {
		if (proj) return (kPages != null) ? kPages : K_DEFAULT;
		return (kOwn != null) ? kOwn : K_DEFAULT;
	}

	/** A result from the signal alone. One vote: only two agreeing measurements move the delay. */
	private Peak fromSignal(Sig sig, String micLevel) {
		Peak p = new Peak();
		p.ms = (int) Math.round(sig.ms + linkK());
		p.conf = 0.9;
		p.ratio = 9;
		p.ok = true;
		p.edge = p.ms <= 0;
		p.signal = true;
		p.sig = (int) Math.round(sig.ms);
		p.backed = !sig.ok;
		p.lv = "-/" + micLevel;
		return p;
	}

	/**
	 * An "unsure" signal that points at the same place as a clear one did lately: a chance wrong
	 * peak does not land within ±15 ms of it, so it counts.
	 */
	private boolean sigBacked(@Nullable Sig sig, long now, int soundWait) {
		if ((sig == null) || sig.ok || !(sig.conf >= SIG_BACK_CONF) || !(sig.db >= SIG_BACK_DB)) return false;
		for (Vote v : recent) {
			if ((v.sig != null) && (v.wait == soundWait) && (now - v.at <= POOL_TTL_MS) &&
					(Math.abs(v.sig - sig.ms) <= SIG_BACK_MS)) return true;
		}
		return false;
	}

	/**
	 * What one recording says (the script's finish()): the curves' result r and the signal heard in
	 * the same recording (null: none played or none found).
	 * <p>
	 * Projection: the car's lateness (~1.0–1.4 s) is beyond the search window, so an "ok" result of
	 * the curves there is a wrong peak: a clear signal decides, an unclear one means no result.
	 * Elsewhere the signal stands in when the curves say nothing (silence, rhythm, the window's edge).
	 * <p>
	 * Projection without any signal result (switched off, or not found): NO result here, the saved
	 * delay stays. This differs from the script on purpose: it takes the curves' result then, which
	 * in the projection can only be a false peak and would replace a right delay shared with the pages.
	 *
	 * @param sigErr    why there is no signal result (the recorder's "probeErr": "off", …), null: not told
	 * @param soundWait how long the sound itself waits now (projection, a delay below zero), ms
	 */
	Peak judge(Peak r, @Nullable Sig sig, @Nullable String sigErr, String micLevel, long now, int soundWait) {
		if (proj && (sig == null)) return Peak.err("off".equals(sigErr) ? SIG_OFF : SIG_NONE);
		return judge(r, sig, micLevel, now, soundWait);
	}

	/** As above with a signal result (the projection must use the one above). */
	Peak judge(Peak r, @Nullable Sig sig, String micLevel, long now, int soundWait) {
		if ((sig != null) && (sig.ok || sigBacked(sig, now, soundWait))) {
			boolean edgeR = (r.err == null) && ((r.ms <= 0) || (r.ms >= MAX_LAG_MS));
			if (r.err == null) {
				r.sig = (int) Math.round(sig.ms);
				if (sig.ok && r.ok && !r.kept && !edgeR && !proj) learnK((int) Math.round(r.ms - sig.ms));
			}
			if (proj || (((r.err != null) || !r.ok || edgeR) && kKnown())) {
				String why = (r.err != null) ? r.err : (r.ms + " ms " + r.conf + "/" + r.ratio);
				r = fromSignal(sig, micLevel);
				r.instead = why;
			}
		} else if (proj && (sig != null) && (r.err == null)) {
			r = Peak.err("signal unclear (" + Math.round(sig.ms) + " ms)");
		}
		return r;
	}

	// ---- the decision ----

	/**
	 * A measurement is done (the script's done() + autoResult()).
	 *
	 * @param res       its result, null with err set when there is none
	 * @param delayMs   the delay in use
	 * @param measWait  how long the sound waited when the measurement started (projection), ms
	 * @param soundWait the same now
	 */
	Step result(@Nullable Peak res, @Nullable String err, long now, int delayMs, int measWait, int soundWait) {
		Step s = new Step();
		if ((res != null) && (res.err != null)) {
			err = res.err;
			res = null;
		}
		if ((res != null) && res.ok) {
			lastOk = new Vote();
			lastOk.ms = res.ms - measWait;
			lastOk.at = now;
		}
		// (the signal off: recording again would open the microphone for nothing)
		if (NO_PERM.equals(err) || SIG_OFF.equals(err)) {
			s.blocked = true;
			s.log = "stopped: " + err;
			return s;
		}
		if (MIC_MUTED.equals(err)) {
			// Not a failed attempt: the microphone comes back, so the gap does not grow.
			if (!mutedSaid) {
				mutedSaid = true;
				s.log = MIC_MUTED + ", asking every " + MUTED_RETRY_MS / 1000 + " s";
			}
			s.nextMs = MUTED_RETRY_MS;
			return s;
		}
		mutedSaid = false;
		if (ASSISTANT.equals(err)) {
			if (!assistantSaid) {
				assistantSaid = true;
				s.log = "paused: " + ASSISTANT + ", asking every " + ASSISTANT_RETRY_MS / 1000 + " s";
			}
			s.nextMs = ASSISTANT_RETRY_MS;
			return s;
		}
		String pre = "";
		if (assistantSaid) {
			assistantSaid = false;
			pre = "resumed: voice assistant done; ";
		}
		int cur = delayMs + micOffset;   // the delay in use on the microphone's scale
		// Projection: the delay was changed while measuring, part was heard with another sound wait.
		if (proj && (res != null) && (measWait != soundWait)) {
			res = null;
			if (err == null) err = "sound delay changed while measuring";
		}
		recent.removeIf(v -> now - v.at > POOL_TTL_MS);
		// Did earlier measurements confirm the delay in use?
		boolean locked = !loose && (weight(near(cur, AGREE_MS)) >= LOCK_W);
		// Do the parts of the recording point at the same place as the whole?
		boolean split = (res != null) && (res.parts != null) && (res.parts.length > 1);
		if (split) {
			for (Peak h : res.parts) {
				if (!((h.ok || (h.conf >= VOTE_CONF)) && (Math.abs(h.ms - res.ms) <= SPLIT_MS))) split = false;
			}
		}
		// A peak at the very edge of the window (0 or MAX_LAG_MS) is a slope, not a peak.
		boolean edge = (res != null) && ((res.edge != null) ? res.edge : ((res.ms <= 0) || (res.ms >= MAX_LAG_MS)));
		if ((res == null) || edge || !(res.ok || ((res.conf >= VOTE_CONF) && split))) {
			// A confirmed delay does not change from one unreliable measurement (a quiet place).
			if (!locked) {
				stableN = 0;
				missN++;
			}
			s.nextMs = locked ? stableInterval() : retryDelay();
			s.log = pre + "unreliable: " + ((err != null) ? err : ((res != null) ? res.ms + " ms " + res.conf + "/" + res.ratio +
					(edge ? ", edge" : (((res.parts != null) && !split) ? ", halves differ" : "")) + ", level " + res.lv : "no result")) +
					(locked ? ", delay kept" : ", try " + missN) + ", next in " + Math.round(s.nextMs / 100.0) / 10.0 + " s";
			return s;
		}
		missN = 0;
		// Only measurements that said something count as attempts: a silent one does not age a candidate.
		tryN++;
		int ms = res.ms;
		// Projection: the microphone heard the sound with our own wait; without it this is the delay at ⏱ 0.
		if (proj && (measWait != 0)) ms -= measWait;
		// The signal's result is always one vote: its "clearness" is made up, and in a car it jumps.
		int w = (!res.signal && res.ok && ((split && (res.conf >= VOTE_CONF)) ||
				((res.conf >= CLEAR_CONF) && (res.ratio >= CLEAR_RATIO)))) ? 2 : 1;
		Vote vote = new Vote();
		vote.ms = ms;
		vote.at = now;
		vote.w = w;
		vote.n = tryN;
		vote.sig = res.signal ? res.sig : null;
		vote.wait = measWait;
		recent.add(vote);
		if (recent.size() > POOL_N) recent.remove(0);
		List<Vote> grp = near(ms, AGREE_MS);
		int sum = weight(grp), med = voteMedian(grp), target = clamp((long) med - micOffset);
		String tag = pre + "mic " + ms + " (" + res.conf + "/" + res.ratio + ", level " + res.lv + ((w > 1) ? ", x2" : "") +
				(res.kept ? ", kept" : "") + (res.backed ? ", unsure but as before" : "") +
				(res.signal ? ", signal " + res.sig + " + k " + linkK() + ((res.instead != null) ? " instead of " + res.instead : "") :
						((res.sig != null) ? ", signal " + res.sig : "")) + ")";

		// Near the delay in use: it is confirmed, and from LOCK_W votes on tuned by the median.
		if (Math.abs(med - cur) <= NEAR_MS) {
			loose = false;
			if (sum >= LOCK_W) {
				// Confirmed: single measurements that pointed elsewhere (wrong peaks) are forgotten, so they
				// do not pile up into a "group" over a long video.
				List<Vote> keep = grp;
				recent.removeIf(v -> !keep.contains(v) && (Math.abs(v.ms - cur) > AGREE_MS));
			}
			if (sum < LOCK_W) {
				s.log = tag + " -> collecting (" + sum + "/" + LOCK_W + ")";
				s.nextMs = AUTO_GAP_MS;
			} else if (Math.abs(target - delayMs) > FINE_MS) {
				s.log = tag + " -> adjust " + delayMs + "->" + target + " (median)";
				stableN = 0;
				s.target = target;
				s.nextMs = AUTO_EVERY_MS;
			} else {
				stableN++;
				s.log = tag + " -> ok (" + delayMs + ", median " + target + ")";
				s.quiet = true;
				s.nextMs = stableInterval();
			}
			return s;
		}

		// Another place than the delay in use. It moves when the group has enough votes and the delay
		// in use got no more since the group began (else it is one wrong peak among right ones).
		stableN = 0;
		// Candidates only from the last attempts: in silence single chance results do not pile up.
		// The group: the largest heap of agreeing votes that holds the newest measurement.
		List<Vote> fresh = new ArrayList<>();
		for (Vote v : recent) {
			if ((tryN - v.n <= FRESH_N) && (now - v.at <= FRESH_MS) && (Math.abs(v.ms - cur) > AGREE_MS)) fresh.add(v);
		}
		sum = 0;
		grp = new ArrayList<>();
		for (Vote c : fresh) {
			if (Math.abs(c.ms - ms) > AGREE_MS) continue;
			List<Vote> g = new ArrayList<>();
			for (Vote v : fresh) if (Math.abs(v.ms - c.ms) <= AGREE_MS) g.add(v);
			int gw = weight(g);
			if (gw > sum) {
				sum = gw;
				grp = g;
			}
		}
		med = grp.isEmpty() ? ms : voteMedian(grp);
		target = clamp((long) med - micOffset);
		// A delay not confirmed moves on 2 votes (one double measurement); a confirmed one on two
		// separate measurements.
		int have = locked ? grp.size() : sum;
		long first = now;
		for (Vote v : grp) first = Math.min(first, v.at);
		int since = 0;
		for (Vote v : near(cur, AGREE_MS)) if (v.at > first) since += v.w;
		if ((have >= 2) && (sum > since) && (Math.abs(target - delayMs) <= FINE_MS)) {
			// The delay is at its limit already (a large correction): nothing to move, no hurry.
			s.log = tag + " -> at limit (" + delayMs + ")";
			recent.retainAll(grp);
			s.nextMs = AUTO_EVERY_MS;
			return s;
		}
		if ((have >= 2) && (sum > since)) {
			s.log = tag + " -> change " + delayMs + "->" + target + " (" + sum + ")";
			recent.retainAll(grp);   // the other measurements do not fit any more
			loose = false;
			s.target = target;
		} else {
			s.log = tag + " -> candidate " + target + " (" + have + "/2" + (locked ? " meas." : "") + "), checking again";
		}
		s.nextMs = AUTO_GAP_MS;
		return s;
	}

	/**
	 * The delay was set by hand: that is the truth. With a reliable measurement not long ago the
	 * difference is the microphone correction from now on (the median of the last ones: a single
	 * one has ±20–30 ms of noise).
	 *
	 * @return the new correction (−500..500), null: nothing to learn it from
	 */
	@Nullable
	Integer manual(long now, int delayMs) {
		Integer med = recentMedian(now, LEARN_MS);
		if ((med == null) && (lastOk != null) && (now - lastOk.at < LEARN_MS)) med = lastOk.ms;
		stableN = 0;
		if (med == null) return null;
		micOffset = Math.max(-500, Math.min(500, med - delayMs));
		return micOffset;
	}
}
