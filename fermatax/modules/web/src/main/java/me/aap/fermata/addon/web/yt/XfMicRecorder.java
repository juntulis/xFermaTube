package me.aap.fermata.addon.web.yt;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTimestamp;
import android.media.MediaRecorder;

import androidx.core.content.ContextCompat;

import java.util.Locale;

import me.aap.fermata.addon.web.FermataWebView;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.utils.log.Log;

/**
 * xFermata: mikrofono įrašas A/V delsos matavimui.
 *
 * <p>Naršyklės getUserMedia Android'e elgiasi kaip pokalbis (paima garso fokusą), todėl Android Auto
 * sustabdo video. AudioRecord fokuso neima ir garso režimo nekeičia: video groja toliau.</p>
 *
 * <p>Į puslapį grąžinama tik garsumo kreivė (RMS kas 10 ms) ir pirmo įrašo kadro laikas
 * (epochos ms), ne pats garsas.</p>
 */
public final class XfMicRecorder {
	private static final int BIN_MS = 10;
	static volatile boolean busy;   // ir kameros testui (XfCamSync): mikrofonas vienas
	/** Why a measurement is not made / was dropped while the voice assistant listens. */
	public static final String ASSISTANT = "voice assistant listening";
	/** A recording may take this much longer than its length before it is given up (a stalled microphone). */
	private static final int STALL_MS = 3000;
	private static final Object LOCK = new Object();
	/** The local player's recording in progress (curve()), null: none. Guarded by LOCK. */
	@androidx.annotation.Nullable
	private static Cancel local;

	/**
	 * Stops a recording of the local player before its time: the read loop ends at its next block,
	 * the microphone is closed and a playing sync signal is cut, all on the recording's own thread.
	 */
	private static final class Cancel implements Runnable {
		final java.util.concurrent.atomic.AtomicBoolean flag = new java.util.concurrent.atomic.AtomicBoolean();
		final java.util.concurrent.CountDownLatch ended = new java.util.concurrent.CountDownLatch(1);
		@androidx.annotation.Nullable
		volatile Mic mic;
		/** Stopped from outside (the flag itself is also set by the recording when it ends). */
		volatile boolean stopped;

		@Override
		public void run() {
			stopped = true;
			flag.set(true);
			// A read that waits for samples returns at once.
			Mic m = mic;
			if (m != null) m.abort();
		}

		boolean awaitEnd(long ms) {
			try {
				return ended.await(ms, java.util.concurrent.TimeUnit.MILLISECONDS);
			} catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				return false;
			}
		}
	}

	private XfMicRecorder() {
	}

	/** The voice assistant (Gemini Live) listens or just ended: the microphone is all its (XfCallState). */
	private static boolean assistantNear() {
		return me.aap.fermata.xf.XfCallState.assistantNear();
	}

	/**
	 * Paleidžia įrašą fone; rezultatas perduodamas į window.__xfDelay._mic(json).
	 *
	 * @param arg sekundės, pasirinktinai su „;ask“ (ranka paleistas matavimas: telefone be leidimo
	 *            parodoma leidimo užklausa; šis matavimas vis tiek grąžina klaidą, kitas jau veiks).
	 */
	public static void record(FermataWebView web, String arg) {
		record(web, arg, null);
	}

	/**
	 * @param deliver asked on the main thread when the recording is done: false = the result is
	 *                dropped (the page that asked for it is gone). null = always delivered.
	 */
	public static void record(FermataWebView web, String arg,
			@androidx.annotation.Nullable java.util.function.BooleanSupplier deliver) {
		// A page goes first: a recording of the local player in progress is stopped and this one
		// starts as soon as its microphone is closed. Any other recording: as before, nothing.
		Cancel yield;
		synchronized (LOCK) {
			yield = local;
			if (busy && (yield == null)) return;
		}
		if (assistantNear()) {
			refuse(web, ASSISTANT);
			return;
		}
		String secondsArg = (arg == null) ? "" : arg;
		int sep = secondsArg.indexOf(';');
		if (sep >= 0) {
			if (secondsArg.substring(sep + 1).equals("ask")) askPermission(web);
			secondsArg = secondsArg.substring(0, sep);
		}
		double sec;
		try {
			sec = Double.parseDouble(secondsArg);
		} catch (Exception ex) {
			sec = 11.5;
		}
		double seconds = Math.max(3, Math.min(20, sec));
		Context ctx = web.getContext().getApplicationContext();
		int probe = probeMode();
		synchronized (LOCK) {
			if (yield == null) {
				if (busy) return;
			} else if (local == yield) {
				local = null;   // "busy" is this recording's from now on: the local one will not clear it
			} else if (busy) {
				return;         // the local one ended meanwhile and another recording began
			}
			busy = true;
		}
		if (yield != null) yield.run();
		Thread t = new Thread(() -> {
			String json;
			try {
				if ((yield != null) && !yield.awaitEnd(5000)) json = err(me.aap.fermata.xf.XfMicSync.BUSY);
				else json = run(ctx, seconds, probe, null);
			} catch (Throwable ex) {
				Log.e(ex, "xF mic measure failed");
				json = err(ex.getClass().getSimpleName());
			} finally {
				busy = false;
			}
			String js = "window.__xfDelay&&window.__xfDelay._mic(" + json + ")";
			web.post(() -> {
				if ((deliver == null) || deliver.getAsBoolean()) web.evaluateJavascript(js, null);
			});
		}, "xf-mic");
		t.setDaemon(true);
		t.start();
	}

	/**
	 * The same recording for the local video player (me.aap.fermata.xf.XfMicSync in the main module,
	 * which cannot see this one; YoutubeAddon hands this method over). Nothing differs from a page's
	 * measurement: one at a time, never while the voice assistant listens, the sync signal as the
	 * setting says, a fixed length, the microphone closed when done. No permission is asked for here.
	 * <p>
	 * It can be stopped before its time (the video paused, left the car screen, the player closed),
	 * and a page's measurement stops it too (record()): the answer is "microphone busy" then.
	 *
	 * @param done gets the JSON a page would get (a loudness curve or {"err":…}), on any thread
	 * @return run it to stop the recording and close the microphone at once; null: none was started
	 */
	@androidx.annotation.Nullable
	public static Runnable curve(Context context, double sec, java.util.function.Consumer<String> done) {
		if (assistantNear()) {
			done.accept(err(ASSISTANT));
			return null;
		}
		double seconds = Math.max(3, Math.min(20, sec));
		Context ctx = context.getApplicationContext();
		int probe = probeMode();
		Cancel c = new Cancel();
		synchronized (LOCK) {
			if (busy) c = null;
			else {
				busy = true;
				local = c;
			}
		}
		if (c == null) {
			done.accept(err(me.aap.fermata.xf.XfMicSync.BUSY));
			return null;
		}
		Cancel stop = c;
		Thread t = new Thread(() -> {
			String json;
			try {
				json = run(ctx, seconds, probe, stop);
			} catch (Throwable ex) {
				Log.e(ex, "xF mic measure failed");
				json = err(ex.getClass().getSimpleName());
			} finally {
				synchronized (LOCK) {
					// (a page that stopped this recording has taken "busy" over: it is its own now)
					if (local == stop) {
						local = null;
						busy = false;
					}
				}
				stop.mic = null;
				stop.ended.countDown();
			}
			done.accept(stop.stopped ? err(me.aap.fermata.xf.XfMicSync.BUSY) : json);
		}, "xf-mic");
		t.setDaemon(true);
		t.start();
		return stop;
	}

	/** The measurement is not made: the page is told why, so it does not wait for a result. */
	public static void refuse(FermataWebView web, String msg) {
		String js = "window.__xfDelay&&window.__xfDelay._mic(" + err(msg) + ")";
		web.post(() -> web.evaluateJavascript(js, null));
	}

	/** Leidimo užklausa tik telefone: automobilio ekrane Android Auto jos parodyti negali. */
	private static void askPermission(FermataWebView web) {
		try {
			Context ctx = web.getContext();
			if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
					PackageManager.PERMISSION_GRANTED) return;
			MainActivityDelegate a = MainActivityDelegate.get(ctx);
			if ((a == null) || a.isCarActivity()) return;
			a.getAppActivity().checkPermissions(Manifest.permission.RECORD_AUDIO).onFailure(err ->
					Log.e(err, "Failed to request RECORD_AUDIO permission"));
		} catch (RuntimeException ex) {
			Log.e(ex, "xF mic permission request failed");
		}
	}

	/** The "Sound link test" setting (XfLinkProbe), OFF when it cannot be read. */
	private static int probeMode() {
		// With no helper the car gets the page's own sound (XfPlayerSound), and the signal would play
		// on the phone's own speaker: it would measure the phone (59 ms on the station), not the car.
		if (me.aap.fermata.xf.XfPlayerSound.wantedRate() != 0) return XfLinkProbe.OFF;
		try {
			YoutubeAddon yt = me.aap.fermata.addon.AddonManager.get().getAddon(YoutubeAddon.class);
			return (yt == null) ? XfLinkProbe.OFF : yt.xfLinkProbe();
		} catch (RuntimeException ex) {
			return XfLinkProbe.OFF;
		}
	}

	private static String run(Context ctx, double seconds, int probeMode, @androidx.annotation.Nullable Cancel stop) {
		if ((stop != null) && stop.flag.get()) return err("cancelled");
		if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) !=
				PackageManager.PERMISSION_GRANTED) return err("no microphone permission");

		// A locked phone (or its screen off): Android silences the app's own microphone, the shell
		// server's still hears. Otherwise the app's own, with the server's as the second choice.
		// The car's own microphone is the last choice on a locked phone, and only once this car's
		// constant is known (how much later its sound reaches the phone, learned below).
		boolean locked = phoneLocked(ctx);
		boolean shellFirst = shellMicForced(ctx) ||
				shellFirst(locked, android.os.SystemClock.elapsedRealtime(), appMutedAt, shellMutedAt);
		Integer carLate = carMicLate(ctx);
		Mic rec = shellFirst ? ShellMic.open() : null;
		if ((rec == null) && locked && (carLate != null) && (probeMode == XfLinkProbe.AUDIBLE)) rec = CarMicIn.open(carLate);
		if (rec == null) rec = AppMic.open();
		if ((rec == null) && !shellFirst) rec = ShellMic.open();
		if (rec == null) return err("microphone unavailable");
		if (stop != null) {
			stop.mic = rec;
			if (stop.flag.get()) {
				rec.close();
				return err("cancelled");
			}
		}
		int sr = rec.rate();
		// The signal is never made audible here (owner 2026-12-11: it annoys): it is what the setting says.
		// The car's microphone (16 kHz) hears only the audible signal, so it is used, and listens along
		// with the phone's to learn this car's constant, only when the setting itself is "audible".
		Mic car = null;
		if (!(rec instanceof CarMicIn) && (probeMode == XfLinkProbe.AUDIBLE) && (seconds >= XfLinkProbe.MIN_SEC) &&
				!(locked && (rec instanceof AppMic)) && (me.aap.fermata.xf.XfCarMic.get() != null)) {
			car = CarMicIn.open(0);
		}
		try {
			return run(ctx, rec, sr, car, seconds, probeMode,
					(stop != null) ? stop.flag : new java.util.concurrent.atomic.AtomicBoolean());
		} finally {
			try {
				rec.close();
			} finally {
				if (car != null) car.close();
			}
		}
	}

	/** When a recording of the app's own / the server's microphone last was all zeros (elapsedRealtime), 0: it was not. */
	private static volatile long appMutedAt, shellMutedAt;
	static final long MUTED_KEEP_MS = 10 * 60_000L;

	/**
	 * The server's microphone before the app's own? On a locked phone yes. On an unlocked one Android silences the app's
	 * own too when the app is not on the phone's screen, and it opens as if all were well (Taycan 2026-12-25: 17 minutes
	 * of silent recordings, one every 10 s, and the server's was never asked). So one that came back silent gives way to
	 * the other for a while; both silent: in turns.
	 */
	static boolean shellFirst(boolean locked, long now, long appMutedAt, long shellMutedAt) {
		boolean app = (appMutedAt != 0) && (now - appMutedAt < MUTED_KEEP_MS);
		boolean shell = (shellMutedAt != 0) && (now - shellMutedAt < MUTED_KEEP_MS);
		if (app && shell) return appMutedAt >= shellMutedAt;
		return app || (!shell && locked);
	}

	private static void noteMuted(Mic rec, boolean muted) {
		long at = muted ? android.os.SystemClock.elapsedRealtime() : 0;
		long was;
		if (rec instanceof AppMic) {
			was = appMutedAt;
			appMutedAt = at;
		} else if (rec instanceof ShellMic) {
			was = shellMutedAt;
			shellMutedAt = at;
		} else {
			return;
		}
		if (muted && ((was == 0) || (at - was >= MUTED_KEEP_MS))) {
			me.aap.fermata.xf.XfLog.i("xfSync", (rec instanceof AppMic) ?
					"Android silenced the app's microphone: the helper's is next" :
					"Android silenced the helper's microphone: the app's own is next");
		}
	}

	private static final String CAR_LATE = "r_";

	/** How much later the car's microphone sound reaches the phone (ms), null when not learned for this car. */
	@androidx.annotation.Nullable
	private static Integer carMicLate(Context ctx) {
		try {
			android.content.SharedPreferences p = me.aap.fermata.xf.XfSyncPrefs.prefs(ctx);
			String k = me.aap.fermata.xf.XfSyncPrefs.prefName(ctx, CAR_LATE, me.aap.fermata.xf.XfSyncPrefs.PROJ);
			return p.contains(k) ? Integer.valueOf(p.getInt(k, 0)) : null;
		} catch (RuntimeException ex) {
			return null;
		}
	}

	/**
	 * Both microphones heard the signal clearly. The car's samples are timed by their arrival at the
	 * phone, so its result is later by the way from the car: that difference is the constant.
	 * A new value moves the saved one by a third (one odd measurement does not spoil it).
	 */
	private static void learnCarMicLate(Context ctx, double phoneMs, double carMs) {
		long late = Math.round(carMs - phoneMs);
		if ((late < -100) || (late > 1000)) {
			me.aap.fermata.xf.XfLog.i("xfProbe", "car microphone: " + late + " ms later than the phone's? not taken");
			return;
		}
		Integer old = carMicLate(ctx);
		int v = (old == null) ? (int) late : Math.round(old + (late - old) / 3f);
		me.aap.fermata.xf.XfSyncPrefs.prefs(ctx).edit().putInt(me.aap.fermata.xf.XfSyncPrefs.prefName(ctx, CAR_LATE,
				me.aap.fermata.xf.XfSyncPrefs.PROJ), v).apply();
		me.aap.fermata.xf.XfLog.i("xfProbe", "car microphone: its sound reaches the phone " + late + " ms later" +
				((old == null) ? " (first time for this car)" : ", kept " + v));
	}

	private static String run(Context ctx, Mic rec, int sr, @androidx.annotation.Nullable Mic car, double seconds,
			int probeMode, java.util.concurrent.atomic.AtomicBoolean cancel) {
		int bins = (int) Math.round(seconds * 1000 / BIN_MS);
		// xFermaTube: the app's own short sync signal during the same recording (XfLinkProbe): how late
		// the car plays the app's sound, whatever the page is (it also works where the page cannot
		// hand out its video sound: DRM, other-origin streams).
		XfLinkProbe probe = null;
		Thread carThread = null;
		String probeErr = null;
		if (probeMode == XfLinkProbe.OFF) probeErr = "off";
		else if (seconds < XfLinkProbe.MIN_SEC) probeErr = "recording too short";
		else {
			XfLinkProbe p = new XfLinkProbe(probeMode, cancel);
			if (p.canHear(sr)) {
				probe = p;
				probe.start(XfLinkProbe.START_MS);
			} else probeErr = "mic rate " + sr;
		}
		try {
			Track mic = new Track();
			if (probe != null) mic.raw = new short[bins * (sr * BIN_MS / 1000)];
			// The car's microphone records the same seconds on its own thread.
			Track carTrack = null;
			String[] carErr = {null};
			if ((car != null) && (probe != null)) {
				Track ct = carTrack = new Track();
				int csr = car.rate();
				ct.raw = new short[bins * (csr * BIN_MS / 1000)];
				carThread = new Thread(() -> {
					try {
						carErr[0] = ct.record(car, csr, bins, cancel);
					} catch (Throwable ex) {
						carErr[0] = ex.getClass().getSimpleName();
					} finally {
						car.close(); // not a second longer than its recording
					}
				}, "xf-mic-car");
				carThread.setDaemon(true);
				carThread.start();
			}
			// (cancel is set from outside only for the local player's recording; a page's runs to its end)
			String e = mic.record(rec, sr, bins, cancel);
			if (e != null) return err(e);
			noteMuted(rec, mic.silent());
			String probeJson = (probeErr != null) ? ",\"probeErr\":" + quote(probeErr) : "";
			if (probe != null) {
				probe.join();
				XfLinkProbe.Result pr = probe.find(mic.raw, sr, mic.t0Nano);
				mic.raw = null;
				if (carThread != null) {
					try {
						carThread.join(3000);
					} catch (InterruptedException ex) {
						Thread.currentThread().interrupt();
					}
					if (carThread.isAlive() || (carErr[0] != null)) {
						me.aap.fermata.xf.XfLog.i("xfProbe", "car microphone: no recording (" +
								(carThread.isAlive() ? "no sound from it" : carErr[0]) + ")");
					} else if ((pr != null) && pr.ok()) {
						// (after the phone's own result: a failed search leaves its reason in the probe)
						XfLinkProbe.Result pc = probe.find(carTrack.raw, car.rate(), carTrack.t0Nano);
						if ((pc != null) && pc.ok()) learnCarMicLate(ctx, pr.ms, pc.ms);
						else me.aap.fermata.xf.XfLog.i("xfProbe", "car microphone: signal not heard clearly (" +
								((pc != null) ? pc.toString() : probe.error()) + ")");
					}
				}
				if (pr != null) {
					// The sync line that follows repeats the value ("signal N"): the details only to the system log
					android.util.Log.i("xfProbe", "link " + pr + (mic.ts ? "" : ", mic time from reads"));
					probeJson = ",\"probe\":" + pr.json();
				} else {
					me.aap.fermata.xf.XfLog.i("xfProbe", "link not measured: " + probe.error());
					probeJson = ",\"probeErr\":" + quote(String.valueOf(probe.error()));
				}
			}

			String dev = rec.dev();

			StringBuilder sb = new StringBuilder(bins * 16 + 256);
			sb.append(String.format(Locale.ROOT, "{\"t0\":%.3f,\"bin\":%d,\"sr\":%d,\"ts\":%b,\"dev\":%s,\"env\":",
					mic.t0, BIN_MS, sr, mic.ts, quote(dev)));
			mic.appendEnv(sb);
			sb.append(probeJson);
			return sb.append('}').toString();
		} finally {
			// The signal ends with the measurement (also when the microphone failed): the next one
			// starts only after it is released (busy stays set until then).
			// Stopped from outside (the local player's recording): the microphone is closed first, not
			// held open while a signal that has begun (about a second) plays out.
			if (cancel.getAndSet(true)) rec.close();
			if (probe != null) probe.join();
			// The car's microphone and its thread end here too: the next measurement must not share them.
			if (car != null) car.close();
			if (carThread != null) {
				try {
					carThread.join(2500);
				} catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
			}
		}
	}

	/**
	 * For the desk test with the phone unlocked: adb shell run-as <package> touch files/xf-shell-mic
	 * (holds for half an hour) makes the shell server's microphone the first choice.
	 */
	private static boolean shellMicForced(Context ctx) {
		try {
			long set = new java.io.File(ctx.getFilesDir(), "xf-shell-mic").lastModified();
			long age = System.currentTimeMillis() - set;
			return (set != 0) && (age >= 0) && (age < 30 * 60_000L);
		} catch (RuntimeException ex) {
			return false;
		}
	}

	/** The phone is locked or its screen is off: Android silences the app's own microphone. */
	private static boolean phoneLocked(Context ctx) {
		try {
			android.app.KeyguardManager km = (android.app.KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
			if ((km != null) && km.isKeyguardLocked()) return true;
			android.os.PowerManager pm = (android.os.PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
			return (pm != null) && !pm.isInteractive();
		} catch (RuntimeException ex) {
			return false;
		}
	}

	/** Where the measurement's samples come from: 16-bit mono. */
	private interface Mic {
		int rate();

		/** false: the microphone is busy. */
		boolean start();

		/** As AudioRecord.read: the number of samples read, zero or less on an error. */
		int read(short[] buf, int off, int len);

		/** The driver's time of a frame of this recording (counted from its start), false when not known. */
		boolean stamp(AudioTimestamp out);

		/**
		 * The first sample's monotonic time as the recorder itself estimated it when it read its first
		 * block, 0 = not known (then the time of our own first read is used).
		 */
		long firstReadNano();

		String dev();

		void close();

		/** From another thread: a read that waits returns now (the recording is being stopped). */
		default void abort() {
		}
	}

	/**
	 * The car's own microphone (XfCarMic): chunks as they arrive over the link. Their arrival times
	 * give the time of the first sample (the chunk that came with the least delay counts), less the
	 * car's constant.
	 */
	private static final class CarMicIn implements Mic {
		private final me.aap.fermata.xf.XfCarMic.Source src;
		private final int rate;
		private final long lateNano;
		private final long[] at = new long[1];
		private short[] chunk;
		private int pos;
		private long taken;          // samples in the chunks taken so far
		private long est = Long.MAX_VALUE;

		private CarMicIn(me.aap.fermata.xf.XfCarMic.Source src, int rate, int lateMs) {
			this.src = src;
			this.rate = rate;
			lateNano = lateMs * 1_000_000L;
		}

		@androidx.annotation.Nullable
		static CarMicIn open(int lateMs) {
			me.aap.fermata.xf.XfCarMic.Source s = me.aap.fermata.xf.XfCarMic.get();
			if (s == null) return null;
			int rate = s.rate();
			if ((rate != 16000) && (rate != 44100) && (rate != 48000)) return null;
			return s.open() ? new CarMicIn(s, rate, lateMs) : null;
		}

		private boolean next(long timeoutMs) {
			short[] c = src.read(timeoutMs, at);
			if ((c == null) || (c.length == 0)) return false;
			chunk = c;
			pos = 0;
			taken += c.length;
			est = Math.min(est, at[0] - Math.round(taken * 1e9 / rate));
			return true;
		}

		@Override
		public int rate() {
			return rate;
		}

		@Override
		public boolean start() {
			return next(2500);
		}

		@Override
		public int read(short[] buf, int off, int len) {
			if (((chunk == null) || (pos >= chunk.length)) && !next(1000)) return -1;
			int n = Math.min(len, chunk.length - pos);
			System.arraycopy(chunk, pos, buf, off, n);
			pos += n;
			return n;
		}

		@Override
		public boolean stamp(AudioTimestamp out) {
			return false;
		}

		@Override
		public long firstReadNano() {
			return (est == Long.MAX_VALUE) ? 0 : est - lateNano;
		}

		@Override
		public String dev() {
			return "car/mic";
		}

		@Override
		public void close() {
			src.close();
		}
	}

	/** The app's own microphone. */
	private static final class AppMic implements Mic {
		private final AudioRecord rec;
		private final int rate;
		private boolean closed;

		private AppMic(AudioRecord rec, int rate) {
			this.rec = rec;
			this.rate = rate;
		}

		@androidx.annotation.Nullable
		static AppMic open() {
			for (int rate : new int[]{48000, 44100, 16000}) {
				int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO,
						AudioFormat.ENCODING_PCM_16BIT);
				if (min <= 0) continue;
				try {
					AudioRecord r = new AudioRecord(MediaRecorder.AudioSource.MIC, rate,
							AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, rate / 2));
					if (r.getState() == AudioRecord.STATE_INITIALIZED) return new AppMic(r, rate);
					r.release();
				} catch (Exception ignored) {
				}
			}
			return null;
		}

		@Override
		public int rate() {
			return rate;
		}

		@Override
		public boolean start() {
			rec.startRecording();
			return rec.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING;
		}

		@Override
		public int read(short[] buf, int off, int len) {
			return rec.read(buf, off, len);
		}

		@Override
		public boolean stamp(AudioTimestamp out) {
			return rec.getTimestamp(out, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS;
		}

		@Override
		public long firstReadNano() {
			return 0;
		}

		@Override
		public String dev() {
			AudioDeviceInfo d = rec.getRoutedDevice();
			return (d == null) ? "?" : d.getProductName() + "/" + typeName(d.getType());
		}

		@Override
		public synchronized void close() {
			if (closed) return;
			closed = true;
			try {
				rec.stop();
			} catch (Exception ignored) {
			}
			rec.release();
		}

		/** Stopped (not released: that is close(), on the recording's thread), so a waiting read returns. */
		@Override
		public synchronized void abort() {
			if (closed) return;
			try {
				rec.stop();
			} catch (Exception ignored) {
			}
		}
	}

	/**
	 * The phone's microphone as the shell server records it (XfShellMic): blocks of a long (the
	 * monotonic time of the recording's first sample; below zero = only estimated) and 10 ms of
	 * little endian samples. It records from the moment it is opened.
	 */
	private static final class ShellMic implements Mic {
		private static final int RATE = 48000;
		private final java.io.DataInputStream in;
		private final byte[] block = new byte[RATE * me.aap.fermata.xf.XfShellMic.BLOCK_MS / 1000 * 2];
		private int pos = block.length;
		private long t0, est;

		private ShellMic(android.os.ParcelFileDescriptor pfd) {
			in = new java.io.DataInputStream(new java.io.BufferedInputStream(
					new android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd), 4 * (block.length + 8)));
		}

		@androidx.annotation.Nullable
		static ShellMic open() {
			android.os.ParcelFileDescriptor pfd = me.aap.fermata.xf.XfShellMic.open(RATE);
			return (pfd == null) ? null : new ShellMic(pfd);
		}

		@Override
		public int rate() {
			return RATE;
		}

		@Override
		public boolean start() {
			return true;
		}

		@Override
		public int read(short[] buf, int off, int len) {
			try {
				if (pos >= block.length) {
					long t = in.readLong();
					if (t > 0) t0 = t;
					else if (t < 0) est = -t;
					in.readFully(block);
					pos = 0;
				}
				int n = Math.min(len, (block.length - pos) / 2);
				for (int i = 0; i < n; i++, pos += 2) {
					buf[off + i] = (short) ((block[pos] & 0xff) | (block[pos + 1] << 8));
				}
				return n;
			} catch (java.io.IOException ex) {
				return -1;
			}
		}

		@Override
		public boolean stamp(AudioTimestamp out) {
			if (t0 == 0) return false;
			out.framePosition = 0;
			out.nanoTime = t0;
			return true;
		}

		@Override
		public long firstReadNano() {
			return est;
		}

		@Override
		public String dev() {
			return "shell/mic";
		}

		@Override
		public void close() {
			try {
				in.close();
			} catch (java.io.IOException ignored) {
			}
		}

		@Override
		public void abort() {
			close();
		}
	}

	/** A loudness curve (RMS every BIN_MS) and the time of its first sample (epoch ms). */
	private static final class Track {
		float[] env;
		double t0;
		long t0Nano;     // the first sample's monotonic time
		boolean ts;
		short[] raw;     // when set (bins × bin samples): the samples themselves are kept too

		/** @return null when done, or why not */
		String record(Mic rec, int sr, int bins,
				@androidx.annotation.Nullable java.util.concurrent.atomic.AtomicBoolean cancel) {
			int bin = sr * BIN_MS / 1000;
			float[] e = new float[bins];
			short[] buf = new short[bin];
			AudioTimestamp ats = new AudioTimestamp();
			long tsFrame = -1, tsNano = 0, firstReadNano = 0;

			if (!rec.start()) return "busy";
			// Bounded by the clock too, not only by the samples: a microphone that hands out too few
			// (or none) must not keep the recording, and with it "busy", alive.
			long deadline = System.nanoTime() + (bins * (long) BIN_MS + STALL_MS) * 1_000_000L;

			for (int i = 0; i < bins; i++) {
				if ((cancel != null) && cancel.get()) return "cancelled";
				if (assistantNear()) return ASSISTANT;
				int got = 0;
				while (got < bin) {
					if (System.nanoTime() > deadline) return "microphone stalled";
					int n = rec.read(buf, got, bin - got);
					if ((n <= 0) && (cancel != null) && cancel.get()) return "cancelled";
					if (n <= 0) return "read error " + n;
					got += n;
				}
				if (i == 0) firstReadNano = System.nanoTime();
				if (raw != null) System.arraycopy(buf, 0, raw, i * bin, bin);
				double sum = 0;
				for (short s : buf) {
					double v = s / 32768.0;
					sum += v * v;
				}
				e[i] = (float) Math.sqrt(sum / bin);
				// Tikslus kadro laikas iš garso tvarkyklės (paimamas kartą, kai stabilizuojasi).
				if ((tsFrame < 0) && (i >= 20) && rec.stamp(ats)) {
					tsFrame = ats.framePosition;
					tsNano = ats.nanoTime;
				}
			}

			// Pirmo įrašyto kadro laikas monotoniniu laikrodžiu, tada epochos ms (kaip JS Date.now()).
			// (The shell server's microphone: its own first read; ours is later by what waited in the pipe.)
			long recNano = rec.firstReadNano();
			long readNano = (recNano != 0) ? recNano : firstReadNano - (long) BIN_MS * 1_000_000L;
			long t0Nano = (tsFrame >= 0) ? tsNano - Math.round(tsFrame * 1e9 / sr) : readNano;
			// Kai kurios tvarkyklės framePosition skaičiuoja ne nuo įrašo pradžios: tada laikas nepatikimas.
			if (Math.abs(t0Nano - readNano) > 300_000_000L) {
				t0Nano = readNano;
				tsFrame = -1;
			}
			t0 = System.currentTimeMillis() - (System.nanoTime() - t0Nano) / 1e6;
			this.t0Nano = t0Nano;
			ts = tsFrame >= 0;
			env = e;
			return null;
		}

		/** Every sample exactly zero: silenced by Android, not a quiet car. */
		boolean silent() {
			for (float v : env) {
				if (v != 0) return false;
			}
			return true;
		}

		void appendEnv(StringBuilder sb) {
			sb.append('[');
			for (int i = 0; i < env.length; i++) {
				if (i > 0) sb.append(',');
				sb.append(String.format(Locale.ROOT, "%.5f", env[i]));
			}
			sb.append(']');
		}
	}

	private static String typeName(int type) {
		return switch (type) {
			case AudioDeviceInfo.TYPE_BUILTIN_MIC -> "phone";
			case AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "bluetooth";
			case AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "usb";
			case AudioDeviceInfo.TYPE_BUS -> "bus";
			case AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> "submix";
			default -> "tipas " + type;
		};
	}

	private static String err(String msg) {
		return "{\"err\":" + quote(msg) + "}";
	}

	private static String quote(String s) {
		StringBuilder sb = new StringBuilder("\"");
		for (char c : s.toCharArray()) {
			if ((c == '"') || (c == '\\')) sb.append('\\').append(c);
			else if (c < 0x20) sb.append(' ');
			else sb.append(c);
		}
		return sb.append('"').toString();
	}
}
