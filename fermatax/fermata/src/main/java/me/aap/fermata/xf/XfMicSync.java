package me.aap.fermata.xf;

import static me.aap.fermata.xf.XfMicSyncAuto.AUTO_PARTS;
import static me.aap.fermata.xf.XfMicSyncAuto.AUTO_SEC;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.function.Consumer;

import me.aap.fermata.xf.XfMicSyncMath.Peak;

/**
 * xFermaTube: the microphone measurement of a player engine (local video files): the same auto
 * mode the web pages have (assets/xf-video-delay.js in the web module), so the delay is found
 * without setting it by hand, and it is the one delay both use ({@link XfSyncPrefs}, "d_…").
 * <p>
 * While a video with sound plays on the car screen, every now and then the microphone records a
 * few seconds (the web module's recorder, reached through {@link Mic}: only a loudness curve comes
 * back), the curve is compared with the loudness of what the engine played ({@link XfMicSyncRef})
 * and several agreeing results move the delay ({@link XfMicSyncAuto}). The running engine takes a
 * moved delay from the prefs by itself ({@link XfEngineSync}).
 * <p>
 * Never on the phone's own screen, never without playing sound, and the microphone is open only
 * for a recording of a fixed length (the recorder closes it). No Android dialog is shown from here:
 * without the permission this stops and says so in the badge.
 * <p>
 * The correction ("microphone − correction" is applied) starts from the pages' one and is this
 * player's own ("oe_…") once the delay was set by hand with this player's badge ({@link #byHand}):
 * the player's sound takes another way through the phone than a page's, so the two may differ.
 * A delay changed by anything else (a page saving its own, the car screen's −/+) is taken as it
 * is: the votes start anew, nothing is learned from it and measuring goes on.
 * <p>
 * One per engine; main thread only.
 */
public final class XfMicSync implements SharedPreferences.OnSharedPreferenceChangeListener {
	/** The recorder (XfMicRecorder in the web module, which this module cannot see). */
	public interface Mic {
		/**
		 * Records for the given seconds and closes the microphone. The result (any thread): the
		 * recorder's JSON, {"t0": epoch ms of the first value, "env": [RMS every 10 ms], "probe": {…}}
		 * or {"err": "why not"}.
		 *
		 * @return run it (any thread) to stop the recording before its time: the microphone is closed
		 * and a playing sync signal cut at once; null: no recording was started
		 */
		@Nullable
		Runnable record(Context app, double seconds, Consumer<String> done);
	}

	private static final String TAG = "xfSync";
	private static final double MIC_EXTRA_SEC = 1.5;
	private static final String OWN_OFFSET = "oe_";
	/** The recorder's answer while another recording is on. */
	public static final String BUSY = "microphone busy";
	/** The recorder answers "busy" while a page measures (it goes first): asked again after this. */
	private static final int BUSY_RETRY_MS = 3000;
	@Nullable
	private static volatile Mic mic;
	/** Above zero: the delay is being changed by hand right now ({@link #byHand}). Main thread. */
	private static int hand;

	private final Context app;
	private final SharedPreferences prefs;
	private final XfMicSyncRef ref;
	private final Consumer<String> status;
	private final Handler main = new Handler(Looper.getMainLooper());
	private final Runnable tick = this::tick, ramp = this::rampStep;
	@Nullable
	private Runnable timeout;
	/** Stops the recording in progress and closes its microphone. */
	@Nullable
	private Runnable stopRec;
	@Nullable
	private Context view;
	private String conn = XfPictureDelay.PHONE;
	@Nullable
	private String dKey;
	/** null: not on a car screen. */
	@Nullable
	private XfMicSyncAuto auto;
	private boolean playing, paused, blocked, measuring, closed;
	private int run, delayMs, rampTarget, rampBy;
	private long quietLogAt;
	private String text = "";

	/** The web module hands over its recorder when it is installed. */
	public static void setMic(@Nullable Mic m) {
		mic = m;
	}

	/**
	 * A change of the delay made by hand over a local video (the badge's −/+): run inside this, it
	 * pauses auto and teaches this player's correction. Only this does; any other change of the
	 * saved delay is just taken. Main thread (the prefs tell their listeners within the write there).
	 */
	public static void byHand(Runnable change) {
		hand++;
		try {
			change.run();
		} finally {
			hand--;
		}
	}

	/**
	 * @param ref    the loudness of what the engine plays (fed by the engine's sound tap)
	 * @param status told the short text for the badge whenever it changes ("" none)
	 */
	public XfMicSync(Context ctx, XfMicSyncRef ref, Consumer<String> status) {
		app = ctx.getApplicationContext();
		prefs = XfSyncPrefs.prefs(app);
		this.ref = ref;
		this.status = status;
		prefs.registerOnSharedPreferenceChangeListener(this);
	}

	/** The picture is shown in a view of this context now; null: no picture. */
	public void setView(@Nullable Context viewContext) {
		view = viewContext;
		look();
	}

	/** The engine plays (sound is going out) or not. */
	public void setPlaying(boolean p) {
		if (playing == p) return;
		playing = p;
		if (!p) {
			// Paused: a recording in progress is of no use (and the microphone is not held for it).
			main.removeCallbacks(tick);
			if (measuring) {
				drop();
				say("");
			}
		} else if (!look() && (auto != null)) schedule(auto.startDelay());
	}

	/** Another video: measured anew; auto paused by a delay set by hand goes on. */
	public void newVideo() {
		if (auto == null) return;
		if (!auto.recent.isEmpty()) log("new video", false);
		auto.newVideo();
		drop();
		paused = blocked = false;
		say("");
		if (playing) schedule(auto.startDelay());
	}

	/** After a seek or a stall the delay may have changed: measured again at once. */
	public void unsettled() {
		if ((auto == null) || paused) return;
		if (!auto.loose) log("after seek or stall", false);
		auto.unsettled();
		if (playing) schedule(XfMicSyncAuto.AUTO_STALL_MS);
	}

	/** The badge's 🎤: auto goes on after it was paused by a delay set by hand (or had no permission). */
	public void resume() {
		if (auto == null) return;
		if (paused || blocked) log("auto on", false);
		paused = blocked = false;
		auto.stableN = 0;
		if (!measuring) say("");
		schedule(playing ? 1000 : XfMicSyncAuto.AUTO_START_MS);
	}

	/** The badge's text now. */
	public String text() {
		return text;
	}

	public void close() {
		closed = true;
		drop();
		main.removeCallbacks(tick);
		main.removeCallbacks(ramp);
		prefs.unregisterOnSharedPreferenceChangeListener(this);
		ref.setActive(false);
		view = null;
		auto = null;
	}

	// ---- the connection and its saved values ----

	/** Looks how the car is connected; true: it has changed (everything starts anew). */
	private boolean look() {
		if (closed) return false;
		String c = (view == null) ? XfPictureDelay.PHONE : XfEngineSync.connection(view);
		boolean car = XfPictureDelay.isCar(c);
		if (c.equals(conn) && (car == (auto != null))) return false;
		conn = c;
		drop();
		main.removeCallbacks(tick);
		main.removeCallbacks(ramp);
		paused = blocked = false;
		ref.setActive(car);
		if (!car) {
			auto = null;
			dKey = null;
			say("");
			return true;
		}
		auto = new XfMicSyncAuto(XfSyncPrefs.PROJ.equals(c));
		dKey = XfSyncPrefs.prefName(app, "d_", c);
		load();
		say("");
		if (playing) schedule(auto.startDelay());
		return true;
	}

	private void load() {
		if (auto == null) return;
		delayMs = savedDelay();
		String own = XfSyncPrefs.prefName(app, OWN_OFFSET, conn), pages = XfSyncPrefs.prefName(app, "o_", conn);
		auto.micOffset = Math.max(-500, Math.min(500, prefs.getInt(prefs.contains(own) ? own : pages, 0)));
		// The pages' signal constant, as they are given it (XfWebSync.seed): this connection's, else another's.
		String k = XfSyncPrefs.prefName(app, "k_", conn);
		Integer v = prefs.contains(k) ? Integer.valueOf(prefs.getInt(k, 0)) : null;
		for (String o : new String[]{XfPictureDelay.USB, XfPictureDelay.WIFI, XfPictureDelay.PHONE}) {
			if ((v == null) && prefs.contains("k_" + o)) v = prefs.getInt("k_" + o, 0);
		}
		auto.kPages = (v == null) ? null : Integer.valueOf(Math.max(-500, Math.min(500, v)));
	}

	private boolean proj() {
		return XfSyncPrefs.PROJ.equals(conn);
	}

	private int savedDelay() {
		if (proj()) return XfSyncPrefs.projectionDelayMs(app);
		return Math.max(0, Math.min(XfSyncPrefs.MAX_MS, prefs.getInt(dKey, 0)));
	}

	/** Projection, a delay below zero: the sound itself waits this long (the microphone hears it so). */
	private int soundWait() {
		return proj() ? Math.max(0, -delayMs) : 0;
	}

	/** Saves the delay where the pages keep theirs; the running engine takes it from there. */
	private void apply(int ms) {
		int min = proj() ? XfSyncPrefs.PROJ_MIN_MS : 0;
		delayMs = Math.max(min, Math.min(XfSyncPrefs.MAX_MS, ms));
		String ok = XfSyncPrefs.prefName(app, "o_", conn);
		SharedPreferences.Editor e = prefs.edit().putInt(dKey, delayMs);
		// (the pages read the delay and their correction as a pair)
		if (!prefs.contains(ok)) e.putInt(ok, 0);
		e.apply();
		if (proj()) XfSoundDelay.set(app, Math.max(0, -delayMs));
	}

	@Override
	public void onSharedPreferenceChanged(SharedPreferences p, @Nullable String key) {
		if (closed || (auto == null)) return;
		String name = XfSyncPrefs.prefName(app, "d_", conn);
		if (!name.equals(dKey)) {
			// Projection on another car: its own values, measured anew.
			dKey = name;
			boolean was = measuring;
			drop();
			main.removeCallbacks(ramp);
			auto.newVideo();
			load();
			if (was) say("");
			if (playing) schedule(auto.startDelay());
			return;
		}
		int d = savedDelay();
		if (d == delayMs) return;
		delayMs = d;
		main.removeCallbacks(ramp);
		boolean was = measuring;
		drop();
		if (hand <= 0) {
			// Saved by something else (a page reporting its own delay, the car screen's −/+): taken as
			// it is. What was measured against the old one does not count, nothing is learned, auto goes on.
			auto.newVideo();
			auto.fastStart = false;
			if (was) say("");
			if (!paused) log("delay set elsewhere, measuring anew", true);
			if (playing) schedule(auto.startDelay());
			return;
		}
		// By hand with this player's badge: that is the truth. Auto's steps stop, and what the
		// microphone said lately tells the correction.
		main.removeCallbacks(tick);
		Integer off = auto.manual(System.currentTimeMillis(), d);
		if (off != null) {
			prefs.edit().putInt(XfSyncPrefs.prefName(app, OWN_OFFSET, conn), off).apply();
			log("offset " + off, false);
		}
		if (!paused) log("auto paused by manual delay", false);
		paused = true;
		say("\uD83C\uDFA4 paused");
	}

	// ---- measuring ----

	private void schedule(long ms) {
		main.removeCallbacks(tick);
		if ((auto != null) && !paused && !blocked && !closed) main.postDelayed(tick, ms);
	}

	private void tick() {
		if ((auto == null) || paused || blocked || closed) return;
		if (look()) return;
		if (!playing || measuring || !ref.hasSound()) {
			schedule(5000);
			return;
		}
		auto.fastStart = false;
		measure();
	}

	private void measure() {
		XfMicSyncAuto a = auto;
		Mic m = mic;
		if (a == null) return;
		if (m == null) {
			blocked = true;
			log("stopped: no recorder", false);
			say("\uD83C\uDFA4 unavailable");
			return;
		}
		load();
		int my = ++run, gen = ref.generation(), wait = soundWait();
		int hint = delayMs + a.micOffset + wait;
		long startNs = System.nanoTime();
		double secs = AUTO_SEC + MIC_EXTRA_SEC;
		measuring = true;
		say("\uD83C\uDFA4 listening\u2026");
		timeout = () -> done(my, null, "recorder did not reply", wait);
		main.postDelayed(timeout, (long) (secs * 1000) + 8000);
		try {
			Runnable stop = m.record(app, secs, json -> main.post(() -> heard(my, gen, wait, startNs, hint, json)));
			// (an answer given within the call has not been looked at yet: it is posted)
			if (my == run) stopRec = stop;
			else if (stop != null) stop.run();
		} catch (RuntimeException ex) {
			done(my, null, ex.getClass().getSimpleName(), wait);
		}
	}

	/**
	 * A running measurement is forgotten: its result will not be looked at, and its recording is
	 * stopped, so the microphone is closed now and not after the seconds that were left.
	 */
	private void drop() {
		run++;
		measuring = false;
		if (timeout != null) main.removeCallbacks(timeout);
		timeout = null;
		Runnable stop = stopRec;
		stopRec = null;
		if (stop != null) {
			try {
				stop.run();
			} catch (RuntimeException ex) {
				me.aap.utils.log.Log.d(ex, "xF mic sync stop");
			}
		}
	}

	private void heard(int my, int gen, int wait, long startNs, int hint, String json) {
		XfMicSyncAuto a = auto;
		if ((my != run) || !measuring || (a == null)) return;
		Peak r = null;
		String err = null;
		try {
			JSONObject o = new JSONObject(json);
			if (o.has("err")) {
				err = o.optString("err", "error");
			} else if (ref.generation() != gen) {
				// Sought, paused or another video while recording: the result is a mix, no good.
				err = "video changed";
			} else {
				JSONArray arr = o.getJSONArray("env");
				float[] env = new float[arr.length()];
				for (int i = 0; i < env.length; i++) env[i] = (float) arr.getDouble(i);
				if (XfMicSyncMath.allZero(env)) {
					err = XfMicSyncAuto.MIC_MUTED;
				} else {
					float[] played = ref.curve(startNs, AUTO_SEC * 1000 / XfMicSyncMath.BIN_MS);
					// (the recorder's t0 is made the same way from the monotonic clock)
					double r0 = System.currentTimeMillis() - (System.nanoTime() - startNs) / 1e6;
					Peak c = (played == null) ? Peak.err("player sound not seen") :
							XfMicSyncMath.correlate(played, r0, env, o.getDouble("t0"), AUTO_PARTS, hint);
					String heardLv = XfMicSyncMath.level(env);
					if (c.err == null) c.lv = XfMicSyncMath.level(played) + "/" + heardLv;
					r = a.judge(c, signal(o.optJSONObject("probe")), o.isNull("probeErr") ? null : o.optString("probeErr"),
							heardLv, System.currentTimeMillis(), soundWait());
				}
			}
		} catch (JSONException | RuntimeException ex) {
			r = null;
			err = "bad reply";
		}
		done(my, r, err, wait);
	}

	@Nullable
	private static XfMicSyncAuto.Sig signal(@Nullable JSONObject p) {
		if (p == null) return null;
		XfMicSyncAuto.Sig s = new XfMicSyncAuto.Sig();
		s.ms = p.optDouble("ms", Double.NaN);
		s.conf = p.optDouble("conf", 0);
		s.db = p.optDouble("db", -200);
		s.ok = p.optBoolean("ok", false);
		return Double.isNaN(s.ms) ? null : s;
	}

	private void done(int my, @Nullable Peak res, @Nullable String err, int wait) {
		XfMicSyncAuto a = auto;
		if ((my != run) || !measuring || (a == null)) return;
		drop();
		if ((res != null) && (res.err != null)) {
			err = res.err;
			res = null;
		}
		if (BUSY.equals(err)) {
			// Another recording is on, or a page's measurement stopped ours (it goes first): not an
			// attempt, asked again soon.
			say("");
			schedule(BUSY_RETRY_MS);
			return;
		}
		XfMicSyncAuto.Step s = a.result(res, err, System.currentTimeMillis(), delayMs, wait, soundWait());
		if (res != null) say("\uD83C\uDFA4 " + res.ms + " ms " + (res.ok ? "\u2713" : "?"));
		else say("\uD83C\uDFA4 " + ((err != null) ? err : "no result"));
		if (s.log != null) log(s.log, s.quiet);
		if (s.blocked) {
			blocked = true;
			return;
		}
		if (s.target != null) rampTo(s.target);
		schedule(s.nextMs);
	}

	// ---- a found delay is reached in small steps, so the picture does not jump ----

	private void rampTo(int target) {
		main.removeCallbacks(ramp);
		rampTarget = target;
		// A large change is done within about a second (larger steps), a small one in steps of RAMP_STEP.
		rampBy = Math.max(XfMicSyncAuto.RAMP_STEP, (int) Math.ceil(Math.abs(target - delayMs) / 10.0));
		main.postDelayed(ramp, 100);
	}

	private void rampStep() {
		if (closed || (auto == null)) return;
		int d = rampTarget - delayMs;
		if (Math.abs(d) <= rampBy) {
			apply(rampTarget);
			return;
		}
		apply(delayMs + ((d > 0) ? rampBy : -rampBy));
		main.postDelayed(ramp, 100);
	}

	// ---- what is told ----

	private void say(String s) {
		if (s.equals(text)) return;
		text = s;
		try {
			status.accept(s);
		} catch (RuntimeException ex) {
			me.aap.utils.log.Log.d(ex, "xF mic sync status");
		}
	}

	/** States and numbers only: never what plays or what was heard. */
	private void log(String s, boolean quiet) {
		if (quiet) {
			long now = System.currentTimeMillis();
			if (now - quietLogAt < 300000) return;
			quietLogAt = now;
		}
		XfLog.i(TAG, "player " + conn + ": " + s);
	}
}
