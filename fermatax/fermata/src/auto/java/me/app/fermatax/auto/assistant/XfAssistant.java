package me.app.fermatax.auto.assistant;

import android.app.KeyguardManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import me.aap.fermata.xf.XfCallState;
import me.aap.fermata.xf.XfLog;
import me.app.fermatax.auto.assistant.AssistantController.Card;
import me.app.fermatax.auto.carapps.CarDisplayClient;
import me.app.fermatax.auto.projui.XfProjHost;

/**
 * The car screen's voice assistant (the car's voice key and the dashboard's mic): the Android side of
 * {@link AssistantController}, and its card. One per projected car UI; main thread.
 * <p>
 * Gemini is its own overlay on the phone (ASSIST and its microphone, the lock screen included; never Live in the
 * car); Claude and the system assistant open on the side. Gemini's own navigation (Google Maps) is turned into
 * Waze by the server when the setting is on: that is the car's route by voice.
 * <p>
 * "Gemini API" is our own conversation instead (the owner's key, see the Live part below): the car's microphone
 * to Gemini, its voice as the phone's sound, routes through its navigate_to function. No Gemini app, no lock screen.
 * <p>
 * Privacy: the log has states and result codes only, never what was said or where to.
 */
public final class XfAssistant implements AssistantController.Env, XfCallState.AssistantListener {
	private static final String TAG = "XfAssistant";
	/**
	 * xf_projection preference: the apps Gemini opens (a Waze route, a call…) come to the car screen's side (true,
	 * default) or stay on the phone (false). Set in the car Settings, Voice and apps.
	 */
	public static final String PREF_APPS_TO_CAR = "assistant_apps_to_car";
	/**
	 * Car-UI preference (boolean): while Gemini is on, the phone's sound goes to the car on its voice channel
	 * (where the car's own assistant and navigation speak) instead of the media one. Off by default: a trial.
	 */
	public static final String PREF_CAR_VOICE = "assistant_car_voice";
	/** Car-UI preference (boolean): in our own Gemini conversation the driver may talk over Gemini. Off by default. */
	public static final String PREF_LIVE_BARGE_IN = "assistant_live_barge_in";
	/** One of {@link XfLiveTools#LANG_VALUES}: the language our own Gemini conversation speaks. */
	public static final String PREF_LIVE_LANG = "assistant_live_lang";
	/** One of {@link XfLiveTools#VOICES}: how our own Gemini conversation sounds. */
	public static final String PREF_LIVE_VOICE = "assistant_live_voice";
	/**
	 * Which of Gemini's models our own conversation asks for first: a name of LiveModels.CHAIN to start with that
	 * one, anything else (the default) for the newest. The older ones follow when the server refuses (the day's limit).
	 */
	public static final String PREF_LIVE_MODEL = "assistant_live_model";
	/** Our own Gemini conversation listens through the phone's microphone, not the car's. */
	public static final String PREF_LIVE_PHONE_MIC = "assistant_live_phone_mic";
	private static final String VOICE_COMMAND = "android.intent.action.VOICE_COMMAND";
	/** How long the side display may take to be there after the split opened. */
	private static final long SIDE_WAIT_MS = 6_000;
	private static final long SERVER_WAIT_MS = 8_000;

	private final Context app;
	private final XfProjHost host;
	private final Handler main = new Handler(Looper.getMainLooper());
	private final ExecutorService bg = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "xf-assistant");
		t.setDaemon(true);
		return t;
	});
	private final AssistantController controller = new AssistantController(this);
	private final VoiceKeyGate gate = new VoiceKeyGate();
	@Nullable private XfProjAssistantCard card;
	@Nullable private PendingIntent liveEnd;
	@Nullable private BroadcastReceiver unlockReceiver;
	private boolean navRedirect;
	/** The last setAssistantApps sent, null none yet. */
	@Nullable private Boolean assistantApps;
	private volatile boolean disposed;
	/** Drops a late result of a Gemini start that was stopped meanwhile. */
	private int geminiRun;
	/** A Gemini start is with the server now. */
	private boolean geminiStarting;
	/** When a start was ended before its result (uptime), -1 none: its late Live gets ended, not shown. */
	private long abandonedStart = -1;
	/** Only the latest side request may report its failure. */
	private int sideRequest;
	/** How long after End a Live that its start still entered is ended at once. */
	private static final long ABANDONED_LIVE_MS = 25_000;

	public XfAssistant(@NonNull Context windowContext, @NonNull XfProjHost host, @NonNull FrameLayout overlay) {
		this.app = windowContext.getApplicationContext();
		this.host = host;
		XfProjAssistantCard c = card = new XfProjAssistantCard(windowContext);
		float density = windowContext.getResources().getDisplayMetrics().density;
		FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
				ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
		lp.topMargin = Math.round(10 * density);
		overlay.addView(c, lp);
		XfCallState.get().addAssistantListener(this);
		hfp = new CarHfpGuard(app);
		watchMode(true);
		applySettings();
	}

	/**
	 * A call rings or starts: everything we asked of the voice route is given back at once, or our speaker request
	 * (held after Live, see onVoiceRoute) could keep the call on the phone instead of the car (2026-12-10).
	 */
	private final Object modeWatch = (android.os.Build.VERSION.SDK_INT >= 31)
			? (android.media.AudioManager.OnModeChangedListener) this::onAudioMode : null;
	private boolean modeWatched;

	private void watchMode(boolean on) {
		if (android.os.Build.VERSION.SDK_INT < 31 || modeWatched == on) return;
		android.media.AudioManager am = app.getSystemService(android.media.AudioManager.class);
		if (am == null) return;
		try {
			android.media.AudioManager.OnModeChangedListener l = (android.media.AudioManager.OnModeChangedListener) modeWatch;
			if (on) am.addOnModeChangedListener(ContextCompat.getMainExecutor(app), l);
			else am.removeOnModeChangedListener(l);
			modeWatched = on;
		} catch (RuntimeException e) {
			XfLog.w(TAG, "audio mode watch failed: " + e.getClass().getSimpleName());
		}
	}

	private void onAudioMode(int mode) {
		if (disposed || !isCallMode(mode)) return;
		if (liveOn) {
			XfLog.i(TAG, "gemini api: a call (mode " + mode + ") ends it");
			controller.end();
		}
		// Live itself may take the communication mode: only a ringing or phone call ends its speaker route.
		if (voiceOnPhone && mode == android.media.AudioManager.MODE_IN_COMMUNICATION) return;
		boolean held = voiceOnPhone || scoGuards > 0;
		// With the hands-free state: 2026-12-18 a call's sound stayed on the phone instead of the car.
		XfLog.i(TAG, "call audio mode " + mode + ", " + hfp.state()
				+ (held ? ": voice route given back to the call" : ""));
		if (!held || android.os.Build.VERSION.SDK_INT < 31) return;
		android.media.AudioManager am = app.getSystemService(android.media.AudioManager.class);
		if (am == null) return;
		voiceOnPhone = false;
		// Not again for this car UI: the guard was for a channel with no call, and now there is one.
		scoGuards = MAX_VOICE_ROUTE_FIXES;
		voiceRouteFixes = MAX_VOICE_ROUTE_FIXES;
		routeKeeper.stop();
		try {
			am.clearCommunicationDevice();
		} catch (RuntimeException e) {
			XfLog.w(TAG, "gemini voice route failed: " + e.getClass().getSimpleName());
		}
	}

	/** Ringing or a phone or app call: the call app owns the route then. */
	static boolean isCallMode(int mode) {
		return mode == android.media.AudioManager.MODE_RINGTONE || mode == android.media.AudioManager.MODE_IN_CALL
				|| mode == android.media.AudioManager.MODE_IN_COMMUNICATION
				|| mode == 4 /* MODE_CALL_SCREENING */ || mode == 5 /* MODE_CALL_REDIRECT */
				|| mode == 6 /* MODE_COMMUNICATION_REDIRECT */;
	}

	/** The car's Bluetooth voice mode, which mutes our sound in the car (see CarHfpGuard). */
	private final CarHfpGuard hfp;

	// ------------------------------------------------------------ the car UI's calls

	/**
	 * A car key: the voice keys (SEARCH, VOICE_ASSIST, ASSIST) start or stop the assistant, on a short
	 * or a long press, once per press. True when the key was ours.
	 */
	/** The voice key event last logged as one that fired nothing (1 down, 2 long), -1 none. */
	private int keyLogged = -1;
	/** The card last logged. */
	@Nullable private Card cardLogged;

	public boolean onCarKey(@NonNull KeyEvent e) {
		if (disposed || !isVoiceKey(e.getKeyCode())) return false;
		boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
		boolean longPress = (e.getFlags() & KeyEvent.FLAG_LONG_PRESS) != 0;
		int fired = gate.onKey(down, longPress, e.getEventTime());
		// Every event the car sends, a held key's repeats once (2026-12-18, the owner: a press sometimes shows
		// nothing): with the line below it tells a press the car never sent from one that fired nothing here.
		int kind = (down ? 1 : 0) | (longPress ? 2 : 0);
		if ((fired == VoiceKeyGate.NONE) && (kind != keyLogged)) {
			XfLog.i(TAG, "voice key event: " + (down ? "down" : "up") + (longPress ? ", long" : ""));
		}
		keyLogged = (fired == VoiceKeyGate.NONE) ? kind : -1;
		if (fired != VoiceKeyGate.NONE) {
			XfLog.i(TAG, "voice key " + (fired == VoiceKeyGate.LONG ? "long" : "short") + ", state " + controller.state());
			// The car's own long press can start its Bluetooth voice mode too (2026-12-10).
			hfp.check("voice key");
			controller.onVoiceKey(fired == VoiceKeyGate.LONG);
		}
		return true;
	}

	public static boolean isVoiceKey(int keyCode) {
		return keyCode == KeyEvent.KEYCODE_SEARCH || keyCode == KeyEvent.KEYCODE_VOICE_ASSIST
				|| keyCode == KeyEvent.KEYCODE_ASSIST;
	}

	/**
	 * The dashboard's mic button: exactly what a press of the car's voice key does (starts the assistant chosen in
	 * the settings, or stops what runs; with the assistant Off a short note says so).
	 */
	public void voiceButton() {
		if (disposed) return;
		XfLog.i(TAG, "voice button, state " + controller.state());
		controller.onVoiceKey(false);
	}

	/** Back: cancels the wait for an unlock. True if it did. */
	public boolean back() {
		return !disposed && controller.back();
	}

	/** The car settings changed: Gemini's navigation to Waze, and its apps to the car, on or off. */
	public void applySettings() {
		if (disposed) return;
		// Gemini's apps come to the car while Gemini is the assistant (unless the setting keeps them on the phone).
		// Sent the first time too: a former car UI's listener (gone with it) must not stay on the server.
		boolean apps = AssistantChoice.GEMINI.equals(choice()) && host.prefs().getBoolean(PREF_APPS_TO_CAR, true);
		if (assistantApps == null || apps != assistantApps) {
			assistantApps = apps;
			onBg(() -> CarDisplayClient.get().setAssistantApps(apps, apps ? this::assistantAppMoved : null));
		}
		boolean on = AssistantChoice.navToWaze(host.prefs());
		if (on == navRedirect) return;
		navRedirect = on;
		onBg(() -> CarDisplayClient.get().setNavRedirect(on, on ? this::navRedirected : null));
	}

	/**
	 * The link to the car is gone for now (a cable plugged in or pulled): a voice key held then is never released,
	 * and our own conversation, which hears and speaks through the car, ends.
	 */
	public void linkLost() {
		if (disposed) return;
		gate.reset();
		if (liveOn) controller.end();
	}

	/** Something else plays on the phone now: what a conversation paused is not played again after it. */
	public void forgetPaused() {
		main.removeCallbacks(resumeMedia);
		resumeAfterGemini = false;
	}

	/** The car UI is going away. */
	public void dispose() {
		if (disposed) return;
		XfCallState.setAssistantListening(false);
		XfCallState.setAssistantLiveShown(false);
		releaseVoiceRoute();
		watchMode(false);
		hfp.close();
		controller.dispose();
		stopLive();
		disposed = true;
		XfCallState.get().removeAssistantListener(this);
		watchUnlock(false);
		XfProjAssistantCard c = card;
		card = null;
		if (c != null) {
			c.animate().cancel();
			ViewGroup p = (ViewGroup) c.getParent();
			if (p != null) p.removeView(c);
		}
		// Queued server calls of this car UI go with it (a next one must not get them). The redirect is not
		// turned off here: the server stops it with the side display, and a next car UI's own setting would
		// race with a late "off".
		bg.shutdownNow();
	}

	// ------------------------------------------------------------ XfCallState.AssistantListener

	@Override
	public void onAssistantLiveChanged(boolean live, @Nullable PendingIntent end) {
		if (disposed) return;
		XfCallState.setAssistantLiveShown(live);
		liveEnd = live ? end : null;
		XfLog.i(TAG, "gemini live " + (live ? "on" : "off") + (live && end == null ? " (no end action)" : ""));
		if (live && abandonedStart >= 0 && controller.state() == AssistantController.State.IDLE
				&& SystemClock.uptimeMillis() - abandonedStart < ABANDONED_LIVE_MS) {
			// Live from a start the driver already ended (it was still with the server): ended, not shown.
			abandonedStart = -1;
			XfLog.i(TAG, "gemini live after end: ending it");
			stopGemini(true);
			return;
		}
		controller.onLiveChanged(live);
	}

	// ------------------------------------------------------------ Env

	@NonNull
	@Override
	public String choice() {
		return AssistantChoice.of(host.prefs());
	}

	@Override
	public boolean isPhoneLocked() {
		try {
			KeyguardManager km = app.getSystemService(KeyguardManager.class);
			return (km != null) && km.isDeviceLocked();
		} catch (RuntimeException e) {
			return false;
		}
	}

	@Override
	public void watchUnlock(boolean on) {
		BroadcastReceiver r = unlockReceiver;
		if (on == (r != null)) return;
		if (r != null) {
			unlockReceiver = null;
			main.removeCallbacks(unlockPoll);
			try {
				app.unregisterReceiver(r);
			} catch (RuntimeException ignore) {
			}
			return;
		}
		if (disposed) return;
		r = unlockReceiver = new BroadcastReceiver() {
			@Override
			public void onReceive(Context context, Intent intent) {
				if (Intent.ACTION_USER_PRESENT.equals(intent.getAction())) controller.onUnlocked();
			}
		};
		ContextCompat.registerReceiver(app, r, new IntentFilter(Intent.ACTION_USER_PRESENT),
				ContextCompat.RECEIVER_NOT_EXPORTED);
		// USER_PRESENT did not come on the Fold when unlocked (2026-12-09): also look once a second.
		main.postDelayed(unlockPoll, UNLOCK_POLL_MS);
	}

	private static final long UNLOCK_POLL_MS = 1_000;
	private final Runnable unlockPoll = new Runnable() {
		@Override
		public void run() {
			if (disposed || unlockReceiver == null) return;
			if (!isPhoneLocked()) controller.onUnlocked();
			else main.postDelayed(this, UNLOCK_POLL_MS);
		}
	};

	@Override
	public void startGemini() {
		startGemini(false);
	}

	@Override
	public void startGeminiLocked() {
		startGemini(true);
	}

	/** Our video or music played when Gemini started: played again after it if it is still paused then. */
	private boolean resumeAfterGemini;
	private final Runnable resumeMedia = this::resumeMediaNow;

	/**
	 * 2026-12-16 Taycan: one try 1.5 s after the stop left the video paused. Gemini still held the phone's sound
	 * then (its conversation mode), and the try was a play/pause toggle, which pauses a player that is between
	 * states. Now: a plain "play", only once the phone's sound is free, looked at again until it really plays.
	 */
	private static final long RESUME_WATCH_MS = 60_000, RESUME_LOOK_MS = 2_000, RESUME_GAP_MS = 5_000;
	private static final long RESUME_GEMINI_WAIT_MS = 12_000;
	private static final int RESUME_MAX_TRIES = 3;
	private int resumeTries;
	private long resumeUntil, resumeLastTry;

	private void resumeMediaNow() {
		if (disposed || geminiStarting || !resumeAfterGemini) return;
		long now = SystemClock.uptimeMillis();
		boolean playing;
		try {
			playing = host.isPlaying();
		} catch (RuntimeException e) {
			playing = false;
		}
		if (playing) {
			if (resumeTries > 0) XfLog.i(TAG, "gemini over: plays again after " + resumeTries + " tries");
			resumeAfterGemini = false;
			return;
		}
		if (now > resumeUntil || resumeTries >= RESUME_MAX_TRIES) {
			XfLog.i(TAG, "gemini over: still not playing, given up after " + resumeTries + " tries");
			resumeAfterGemini = false;
			return;
		}
		android.media.AudioManager am = app.getSystemService(android.media.AudioManager.class);
		int mode = (am == null) ? 0 : am.getMode();
		// A call or a ring: the phone's sound is theirs. Gemini still in its conversation: a play would be refused
		// or cut, but its mode can outlast it (2026-12-17: still 7 after 15 s), so that is waited for only so long.
		boolean call = mode == android.media.AudioManager.MODE_RINGTONE || mode == android.media.AudioManager.MODE_IN_CALL
				|| mode == android.media.AudioManager.MODE_IN_COMMUNICATION;
		boolean gemini = mode == MODE_ASSISTANT_CONVERSATION || (am != null && assistantSpeaking(am));
		boolean busy = call || (gemini && now < resumeUntil - RESUME_WATCH_MS + RESUME_GEMINI_WAIT_MS);
		if (!busy && now - resumeLastTry >= RESUME_GAP_MS) {
			resumeTries++;
			resumeLastTry = now;
			resumeTried = true;
			XfLog.i(TAG, "gemini over: playing again what played before it (try " + resumeTries + ")");
			try {
				host.resumePlay();
			} catch (RuntimeException e) {
				XfLog.w(TAG, "gemini over: could not play again: " + e.getClass().getSimpleName());
			}
		}
		main.postDelayed(resumeMedia, RESUME_LOOK_MS);
	}

	private void startGemini(boolean locked) {
		main.removeCallbacks(resumeMedia);
		// A press while Gemini runs finds the video already paused: keep what the first press saw.
		try {
			resumeAfterGemini |= host.isPlaying();
		} catch (RuntimeException ignored) {
		}
		int run = ++geminiRun;
		geminiStarting = true;
		abandonedStart = -1;
		geminiStartAt = SystemClock.uptimeMillis();
		geminiStopAt = -1;
		int no = ++geminiNo;
		resumeTried = false;
		main.removeCallbacksAndMessages(POST_GEMINI);
		// The overlay is used unlocked too: the log says which it was (a route that waits for the unlock shows here).
		XfLog.i(TAG, (locked ? "gemini start (lock screen)" : "gemini start") + " #" + no + ", phone "
				+ (isPhoneLocked() ? "locked" : "unlocked"));
		XfCallState.setAssistantListening(true);
		voiceOnPhone(true);
		carVoice(true);
		onBg(() -> {
			int code = (disposed || !serverReady() || disposed) ? -1
					: locked ? CarDisplayClient.get().startGeminiOnLockScreen() : CarDisplayClient.get().startGeminiLive();
			String trace = (code == -1) ? "" : CarDisplayClient.get().lastGeminiTrace();
			main.post(() -> {
				XfLog.i(TAG, "gemini start: " + code + (trace.isEmpty() ? "" : " (" + trace + ")"));
				if (run != geminiRun) return;
				geminiStarting = false;
				if (!disposed) controller.onGeminiStarted(code);
			});
		});
	}

	/**
	 * 2026-12-14: the car's sound is sometimes gone after Gemini and nothing proved why. Three things can hold it:
	 * the car's Bluetooth call audio, the car's audio focus for our stream, our player left paused. These lines
	 * say which, 2, 7 and 15 s after each stop, under the session's number. States and counts only.
	 */
	private static final Object POST_GEMINI = new Object();
	private static final int[] POST_GEMINI_S = {2, 7, 15};
	private int geminiNo;
	private boolean resumeTried;

	private void logPostGemini(int no, int s, boolean played) {
		if (disposed) return;
		String at = "post-gemini #" + no + " +" + s + " s ";
		android.media.AudioManager am = app.getSystemService(android.media.AudioManager.class);
		android.media.AudioDeviceInfo dev = (am == null || android.os.Build.VERSION.SDK_INT < 31) ? null : am.getCommunicationDevice();
		XfLog.i(TAG, at + "hfp: mode " + ((am == null) ? -1 : am.getMode()) + ", communication device type "
				+ ((dev == null) ? -1 : dev.getType()) + ", " + hfp.state());
		XfLog.i(TAG, at + "aap: " + me.aap.fermata.projection.ProjectionDiag.audioTrace());
		boolean now;
		try {
			now = host.isPlaying();
		} catch (RuntimeException e) {
			now = false;
		}
		XfLog.i(TAG, at + "resume: played before " + played + ", tried " + resumeTried + ", playing now " + now);
	}

	/** When Gemini was last started and stopped (uptime), -1 not yet: for the log's "N s after" (see navRedirected). */
	private long geminiStartAt = -1, geminiStopAt = -1;

	/** After Gemini stops, this long before our paused media is played again (see resumeMedia). */
	private static final long RESUME_AFTER_GEMINI_MS = 1_500;
	/** The lock screen Gemini is looked for after this, then each LOCKED_LOOK_MS; gone after two looks without it. */
	private static final long LOCKED_FIRST_LOOK_MS = 3_000, LOCKED_LOOK_MS = 1_000;
	/** AudioManager.MODE_ASSISTANT_CONVERSATION (API 33): Gemini's while it listens and answers. */
	private static final int MODE_ASSISTANT_CONVERSATION = 7;
	/** At most this long, then it counts as gone (the overlay goes by itself well before). */
	private static final long LOCKED_MAX_MS = 120_000;
	private int lockedWatch;

	@Override
	public void watchLockedGemini(boolean on) {
		int watch = ++lockedWatch;
		if (!on || disposed) return;
		long start = SystemClock.uptimeMillis();
		// [0] looks without the overlay, [1] conversation mode seen, [2] looks without it since,
		// [3] Gemini's microphone or voice seen, [4] looks without either since, [5] last state logged.
		int[] seen = {0, 0, 0, 0, 0, -1};
		android.media.AudioManager am = app.getSystemService(android.media.AudioManager.class);
		Runnable look = new Runnable() {
			@Override
			public void run() {
				if (disposed || watch != lockedWatch) return;
				Runnable self = this;
				onBg(() -> {
					int shown = CarDisplayClient.get().geminiOnLockScreen();
					main.post(() -> {
						if (disposed || watch != lockedWatch) return;
						seen[0] = (shown == 0) ? seen[0] + 1 : 0;
						// 2026-12-10 in the car: the card said "listening" while the phone's Gemini had stopped.
						// What Gemini really does: a microphone (not our capture of the phone's sound) or its voice.
						boolean mic = am != null && othersRecording(am);
						boolean voice = am != null && assistantSpeaking(am);
						int mode = (am == null) ? -1 : am.getMode();
						long ms = SystemClock.uptimeMillis() - start;
						int state = (mic ? 1 : 0) | (voice ? 2 : 0) | (mode == MODE_ASSISTANT_CONVERSATION ? 4 : 0);
						if (state != seen[5]) {
							seen[5] = state;
							// With the time: tells whether it listened at all and how soon (2026-12-12: never seen in a car log).
							XfLog.i(TAG, "gemini overlay: " + (mic ? "listening" : voice ? "answering" : "quiet")
									+ (mode == MODE_ASSISTANT_CONVERSATION ? ", in conversation" : "") + " at " + (ms / 1000) + " s");
						}
						if (mic || voice) {
							seen[3] = 1;
							seen[4] = 0;
						} else if (seen[3] == 1) {
							seen[4]++;
						}
						// The overlay stays ~30 s after its answer, no longer listening: its conversation mode (7)
						// ending is the answer's end where the microphone and voice can't be seen.
						if (mode == MODE_ASSISTANT_CONVERSATION) {
							seen[1] = 1;
							seen[2] = 0;
						} else if (seen[1] == 1) {
							seen[2]++;
						}
						String why = (seen[0] >= 2) ? "gone"
								// Between the question and the answer it thinks quietly, still in its conversation mode.
								: (seen[4] >= LOCKED_QUIET_LOOKS && mode != MODE_ASSISTANT_CONVERSATION) ? "done"
								: (seen[4] >= LOCKED_THINK_LOOKS) ? "quiet too long"
								: (seen[3] == 0 && seen[2] >= 2) ? "answered"
								: (seen[3] == 0 && ms > LOCKED_NOT_LISTENING_MS && mode != MODE_ASSISTANT_CONVERSATION) ? "not listening"
								: (ms > LOCKED_MAX_MS) ? "timed out" : null;
						if (why != null) {
							XfLog.i(TAG, "gemini lock screen " + why + " after " + (ms / 1000) + " s, phone "
									+ (isPhoneLocked() ? "locked" : "unlocked") + ", heard listening " + (seen[3] == 1)
									+ ", conversation " + (seen[1] == 1));
							controller.onLockedGeminiGone();
						} else {
							main.postDelayed(self, LOCKED_LOOK_MS);
						}
					});
				});
			}
		};
		main.postDelayed(look, LOCKED_FIRST_LOOK_MS);
	}

	/** Looks without Gemini's microphone or voice, after either was seen: it is done. */
	private static final int LOCKED_QUIET_LOOKS = 3;
	/** The same in its conversation mode (thinking): longer, but bounded (the mode can outlast the listening). */
	private static final int LOCKED_THINK_LOOKS = 10;
	/** Never heard listening nor seen in its conversation mode by then: it does not listen. */
	private static final long LOCKED_NOT_LISTENING_MS = 8_000;

	/** A microphone is in use by someone (sources other than the phone's sound captured for the car). */
	private static boolean othersRecording(@NonNull android.media.AudioManager am) {
		try {
			for (android.media.AudioRecordingConfiguration c : am.getActiveRecordingConfigurations()) {
				int src = c.getClientAudioSource();
				if (src != android.media.MediaRecorder.AudioSource.REMOTE_SUBMIX && !c.isClientSilenced()) return true;
			}
		} catch (RuntimeException ignore) {
		}
		return false;
	}

	/** Something plays as the assistant (USAGE_ASSISTANT): Gemini's answer. */
	private static boolean assistantSpeaking(@NonNull android.media.AudioManager am) {
		try {
			for (android.media.AudioPlaybackConfiguration c : am.getActivePlaybackConfigurations()) {
				if (c.getAudioAttributes().getUsage() == android.media.AudioAttributes.USAGE_ASSISTANT) return true;
			}
		} catch (RuntimeException ignore) {
		}
		return false;
	}

	@Override
	public void stopGemini(boolean endLive) {
		geminiRun++;
		PendingIntent end = liveEnd;
		// Still starting, or Live tapped but its (late) notification not seen yet: a notification that comes
		// after this stop is from this start and is ended, not shown.
		if (geminiStarting || end == null) {
			geminiStarting = false;
			abandonedStart = SystemClock.uptimeMillis();
		}
		if (endLive && end != null) {
			try {
				end.send();
			} catch (PendingIntent.CanceledException | RuntimeException e) {
				XfLog.w(TAG, "gemini live end action failed");
			}
		}
		XfLog.i(TAG, "gemini stop #" + geminiNo);
		if (geminiStartAt >= 0 && geminiStopAt < 0) {
			geminiStopAt = SystemClock.uptimeMillis();
			int no = geminiNo;
			boolean played = resumeAfterGemini;
			main.removeCallbacksAndMessages(POST_GEMINI);
			for (int s : POST_GEMINI_S)
				main.postAtTime(() -> logPostGemini(no, s, played), POST_GEMINI, geminiStopAt + s * 1000L);
		}
		XfCallState.setAssistantListening(false);
		voiceOnPhone(false);
		carVoice(false);
		hfp.check("gemini stop #" + geminiNo);
		main.removeCallbacks(logAudioAfterStop);
		main.postDelayed(logAudioAfterStop, 5_000);
		// 2026-12-10 Taycan: after Gemini the page video stayed paused (no picture, no sound). Gemini hands the
		// phone's audio focus back a moment after its window goes: then ours plays again if it is still paused.
		main.removeCallbacks(resumeMedia);
		resumeTries = 0;
		resumeLastTry = 0;
		resumeUntil = SystemClock.uptimeMillis() + RESUME_WATCH_MS;
		if (resumeAfterGemini) main.postDelayed(resumeMedia, RESUME_AFTER_GEMINI_MS);
		// Not behind a start in the queue: the server stops a start in progress when this comes.
		new Thread(() -> CarDisplayClient.get().stopHiddenAssistant(), "xf-assistant-stop").start();
	}

	// ------------------------------------------------------------ Gemini through its API (our own conversation)

	/** The conversation that runs, null none. Main thread. */
	@Nullable private me.aap.fermata.projection.live.GeminiLiveSession live;
	/** Started and not stopped yet (the key may still be being read, or it may have ended by itself). */
	private boolean liveOn;
	/** Drops what a conversation that is over still says. */
	private int liveRun;
	@Nullable private android.media.AudioFocusRequest liveFocus;
	/** After our own conversation the phone's sound is free at once (nobody else held it). */
	private static final long RESUME_AFTER_LIVE_MS = 400;

	@Override
	public void startLive() {
		main.removeCallbacks(resumeMedia);
		try {
			resumeAfterGemini |= host.isPlaying();
		} catch (RuntimeException ignored) {
		}
		int run = ++liveRun;
		liveOn = true;
		geminiStartAt = SystemClock.uptimeMillis();
		geminiStopAt = -1;
		int no = ++geminiNo;
		resumeTried = false;
		main.removeCallbacksAndMessages(POST_GEMINI);
		XfLog.i(TAG, "gemini api start #" + no + ", phone " + (isPhoneLocked() ? "locked" : "unlocked")
				+ ", our player " + (resumeAfterGemini ? "played" : "did not play"));
		// The encrypted file takes a while to open, and the server queue may be waiting for the car apps server.
		new Thread(() -> {
			String key = XfLiveKey.get(app);
			main.post(() -> {
				if (disposed || run != liveRun) return;
				liveWithKey(run, key);
			});
		}, "xf-live-key").start();
	}

	private void liveWithKey(int run, @Nullable String key) {
		if (key == null) {
			XfLog.i(TAG, "gemini api: no key");
			controller.onLiveEnded(app.getString(me.aap.fermata.R.string.xf_assistant_no_key));
			return;
		}
		android.media.AudioManager am = app.getSystemService(android.media.AudioManager.class);
		if (am != null && isCallMode(am.getMode())) {
			XfLog.i(TAG, "gemini api: not during a call (mode " + am.getMode() + ")");
			controller.onLiveEnded(app.getString(me.aap.fermata.R.string.xf_assistant_in_call));
			return;
		}
		// The phone's sound first: when Android does not give it (a call holds it), nothing is opened at all.
		if (!liveFocus(true)) {
			liveFocus(false);
			controller.onLiveEnded(app.getString(me.aap.fermata.R.string.xf_assistant_in_call));
			return;
		}
		XfCallState.setAssistantListening(true);
		liveConversation(true);
		liveSession(run, key, me.aap.fermata.projection.live.LiveModels.pick(host.prefs().getString(PREF_LIVE_MODEL, null),
				XfLiveKey.spare(app), XfLiveKey.usedUpUntil(app), System.currentTimeMillis()), -1, NEW_SETUP);
	}

	/**
	 * Opens the conversation with one of Gemini's models. The newest one first; when the server refuses it before
	 * anything was said (a free key's daily limit, mostly), the same conversation is opened with the next older one
	 * at once (the driver sees a second longer wait and nothing else), and the one that took it is remembered
	 * until the limits start again. {@code refusedFor}: why the first model of this conversation refused, -1 while
	 * none has. {@code setup}: {@link #NEW_SETUP}, or the same model is asked again without the thinking limit.
	 */
	private void liveSession(int run, @NonNull String key, @NonNull String model, int refusedFor, int setup) {
		Integer budget = (liveNoBudget || (setup != NEW_SETUP)) ? null : me.aap.fermata.projection.live.LiveModels.thinkingBudget(model);
		String lang = host.prefs().getString(PREF_LIVE_LANG, null);
		String now = new java.text.SimpleDateFormat("EEEE, yyyy-MM-dd HH:mm", java.util.Locale.ENGLISH).format(new java.util.Date());
		me.aap.fermata.projection.live.GeminiLiveSession.Config cfg = new me.aap.fermata.projection.live.GeminiLiveSession.Config(
				key, model, me.aap.fermata.projection.live.LiveModels.language(model, XfLiveTools.languageCode(lang)),
				XfLiveTools.voice(host.prefs().getString(PREF_LIVE_VOICE, null)),
				XfLiveTools.instruction(lang, now), XfLiveTools.tools(), true,
				host.prefs().getBoolean(PREF_LIVE_BARGE_IN, false), host.prefs().getBoolean(PREF_LIVE_PHONE_MIC, false),
				budget);
		me.aap.fermata.projection.live.GeminiLiveSession s = live =
				new me.aap.fermata.projection.live.GeminiLiveSession(cfg, new me.aap.fermata.projection.live.GeminiLiveSession.Listener() {
					@Override
					public void onState(boolean speaking) {
						main.post(() -> {
							if (disposed || run != liveRun) return;
							if (chimedRun != run) {
								chimedRun = run;
								if (!speaking) liveChime();
								if (setup == REFUSED_SETUP) liveNoBudget = true;
								if (refusedFor >= 0) {
									XfLiveKey.setSpare(app, model, me.aap.fermata.projection.live.LiveModels.nextReset(System.currentTimeMillis()));
									XfLog.i(TAG, "gemini api: " + model + " took the conversation, it is asked first until the limits start again");
								}
							}
							controller.onLiveState(speaking);
						});
					}

					@NonNull
					@Override
					public org.json.JSONObject onTool(@NonNull String name, @NonNull org.json.JSONObject args) {
						return liveTool(run, name, args);
					}

					@Override
					public void onEnded(int reason, @NonNull String detail) {
						main.post(() -> {
							if (disposed || run != liveRun) return;
							me.aap.fermata.projection.live.GeminiLiveSession was = live;
							live = null;
							boolean ran = (was != null) && was.ran();
							if ((was != null) && me.aap.fermata.projection.live.LiveModels.againWithoutBudget(reason, ran, budget)) {
								XfLog.i(TAG, "gemini api: " + model + " did not take the setup, asking again without the thinking limit");
								liveSession(run, key, model, refusedFor,
										me.aap.fermata.projection.live.LiveModels.setupRefused(detail) ? REFUSED_SETUP : ONCE_MORE);
								return;
							}
							String next = (was == null) ? null
									: me.aap.fermata.projection.live.LiveModels.next(reason, ran, model, refusedFor >= 0);
							if (next != null) {
								XfLog.i(TAG, "gemini api: " + model + " did not take the conversation (reason " + reason + "), asking " + next);
								liveSession(run, key, next, (refusedFor >= 0) ? refusedFor : reason, NEW_SETUP);
								return;
							}
							// None took it: the driver is told why the first one did not (the key's limit), not the last.
							controller.onLiveEnded(liveEndNote(((refusedFor >= 0) && !ran) ? refusedFor : reason));
						});
					}

					@Override
					public void onLog(@NonNull String line) {
						XfLog.i(TAG, line);
					}
				});
		s.start();
	}

	/** How {@link #liveSession} asks: as usual, once more after trouble, once more after the setup was refused. */
	private static final int NEW_SETUP = 0, ONCE_MORE = 1, REFUSED_SETUP = 2;
	/**
	 * The server refused the setup that says how long to think and took the one without it: left out from then on
	 * (until the app restarts).
	 */
	private boolean liveNoBudget;

	/** The conversation ([liveRun]) whose "listening" tone was played. */
	private int chimedRun;

	/**
	 * Two short rising notes when Gemini starts to listen (2026-12-18, the owner in the car: after a press it was
	 * not clear whether it listens, the player's sound just went). As Gemini's own voice it goes to the car through
	 * our sound bridge, so it also opens the car's voice channel before the first answer.
	 */
	private void liveChime() {
		try {
			int rate = 24_000, n = rate * 260 / 1000, half = n / 2, fade = rate * 12 / 1000;
			short[] pcm = new short[n];
			for (int i = 0; i < n; i++) {
				int j = (i < half) ? i : i - half;
				double env = Math.min(1.0, Math.min(j, half - 1 - j) / (double) fade);
				pcm[i] = (short) (Math.sin(2 * Math.PI * ((i < half) ? 660 : 880) * j / rate) * env * 0.22 * Short.MAX_VALUE);
			}
			android.media.AudioTrack t = new android.media.AudioTrack.Builder()
					.setAudioAttributes(new android.media.AudioAttributes.Builder()
							.setUsage(android.media.AudioAttributes.USAGE_ASSISTANT)
							.setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
					.setAudioFormat(new android.media.AudioFormat.Builder().setSampleRate(rate)
							.setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
							.setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO).build())
					.setTransferMode(android.media.AudioTrack.MODE_STATIC)
					.setBufferSizeInBytes(n * 2)
					.build();
			t.write(pcm, 0, n);
			t.play();
			main.postDelayed(() -> {
				try {
					t.release();
				} catch (RuntimeException ignored) {
				}
			}, 1_500);
		} catch (RuntimeException e) {
			XfLog.w(TAG, "gemini api: no listening tone: " + e.getClass().getSimpleName());
		}
	}

	/** What the card says when the conversation ended by itself, null for an ordinary end. */
	@Nullable
	private String liveEndNote(int reason) {
		int id;
		switch (reason) {
			case me.aap.fermata.projection.live.GeminiLiveSession.END_KEY:
				id = me.aap.fermata.R.string.xf_assistant_bad_key;
				break;
			case me.aap.fermata.projection.live.GeminiLiveSession.END_QUOTA:
				id = me.aap.fermata.R.string.xf_assistant_quota;
				break;
			case me.aap.fermata.projection.live.GeminiLiveSession.END_NETWORK:
				id = me.aap.fermata.R.string.xf_assistant_no_network;
				break;
			case me.aap.fermata.projection.live.GeminiLiveSession.END_MIC:
				id = me.aap.fermata.R.string.xf_assistant_no_mic;
				break;
			case me.aap.fermata.projection.live.GeminiLiveSession.END_REFUSED:
			case me.aap.fermata.projection.live.GeminiLiveSession.END_AUDIO:
			// The server closing a conversation that ran: said too (2026-12-18 in the car one was closed after
			// 8 s and the card just went, which looked like a press that did nothing).
			case me.aap.fermata.projection.live.GeminiLiveSession.END_SERVER:
				id = me.aap.fermata.R.string.xf_assistant_refused;
				break;
			default: // the driver, a goodbye, silence, the time limit
				return null;
		}
		return app.getString(id);
	}

	/**
	 * Gemini calls one of our functions (the connection's thread): what is told back to it at once, the doing on
	 * the main thread. The log gets the function's name only, never where to.
	 */
	@NonNull
	private org.json.JSONObject liveTool(int run, @NonNull String name, @NonNull org.json.JSONObject args) {
		org.json.JSONObject r = new org.json.JSONObject();
		try {
			if (XfLiveTools.NAVIGATE.equals(name)) {
				String link = XfLiveTools.wazeLink(args.optString("kind", ""), args.optString("destination", ""));
				if (link == null) return r.put("error", "no destination was given");
				if (!installed(AssistantChoice.WAZE_PKG)) return r.put("error", "Waze is not installed on the phone");
				XfLog.i(TAG, "gemini api: a route to Waze");
				main.post(() -> {
					if (disposed || run != liveRun) return;
					// The side app's own display, not a second app's place: the route's link starts there.
					if (!AssistantChoice.WAZE_PKG.equals(host.sideApp())) {
						host.openSideApp(AssistantChoice.WAZE_PKG, XfProjHost.SIDE_DEFAULT);
					}
					startOnSide("android.intent.action.VIEW", link, AssistantChoice.WAZE_PKG, () -> {
					});
				});
				return r.put("status", "the route is starting in Waze on the car screen");
			}
			if (XfLiveTools.MEDIA.equals(name)) {
				String action = args.optString("action", "");
				boolean play = XfLiveTools.PLAY.equals(action);
				if (!play && !XfLiveTools.PAUSE.equals(action)) return r.put("error", "the action is play or pause");
				XfLog.i(TAG, "gemini api: media");
				main.post(() -> {
					if (disposed || run != liveRun) return;
					resumeAfterGemini = play;
					try {
						if (!play && host.isPlaying()) host.togglePlay();
					} catch (RuntimeException ignored) {
					}
				});
				return r.put("status", play ? "it plays again when this conversation ends" : "paused, and it stays paused");
			}
			XfLog.i(TAG, "gemini api: an unknown function");
			return r.put("error", "there is no such function");
		} catch (org.json.JSONException e) {
			return r;
		}
	}

	private boolean installed(String pkg) {
		try {
			app.getPackageManager().getPackageInfo(pkg, 0);
			return true;
		} catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException e) {
			return false;
		}
	}

	@Override
	public void stopLive() {
		if (!liveOn) return;
		liveOn = false;
		liveRun++;
		me.aap.fermata.projection.live.GeminiLiveSession s = live;
		live = null;
		if (s != null) s.stop();
		liveFocus(false);
		XfLog.i(TAG, "gemini api stop #" + geminiNo + ", to play again: " + resumeAfterGemini);
		geminiStopAt = SystemClock.uptimeMillis();
		XfCallState.setAssistantListening(false);
		liveConversation(false);
		// The phone's sound is ours to give back: what played before plays again (the same watcher as after the
		// Gemini app, which looks until it really plays; a call that came in is waited for).
		main.removeCallbacks(resumeMedia);
		resumeTries = 0;
		resumeLastTry = 0;
		resumeUntil = SystemClock.uptimeMillis() + RESUME_WATCH_MS;
		if (resumeAfterGemini && !disposed) main.postDelayed(resumeMedia, RESUME_AFTER_LIVE_MS);
	}

	/**
	 * The phone's sound for Gemini's voice, as a call takes it: our player (and any other app's) pauses, and plays
	 * again when it is given back. Lost to someone else (a call rings, another assistant): the conversation ends.
	 */
	private boolean liveFocus(boolean on) {
		android.media.AudioManager am = app.getSystemService(android.media.AudioManager.class);
		if (am == null) return false;
		try {
			if (on) {
				if (liveFocus != null) return true;
				android.media.AudioFocusRequest r = new android.media.AudioFocusRequest.Builder(
						android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
						.setAudioAttributes(new android.media.AudioAttributes.Builder()
								.setUsage(android.media.AudioAttributes.USAGE_ASSISTANT)
								.setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
						.setOnAudioFocusChangeListener(change -> {
							if (change != android.media.AudioManager.AUDIOFOCUS_LOSS
									&& change != android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) return;
							if (disposed || liveFocus == null) return;
							XfLog.i(TAG, "gemini api: the phone's sound was taken (" + change + "): ending");
							controller.end();
						}, main)
						.build();
				int res = am.requestAudioFocus(r);
				XfLog.i(TAG, "gemini api: audio focus " + res);
				liveFocus = r; // abandoned at the stop whatever the answer
				return res == android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
			} else {
				android.media.AudioFocusRequest r = liveFocus;
				liveFocus = null;
				if (r != null) am.abandonAudioFocusRequest(r);
				return true;
			}
		} catch (RuntimeException e) {
			XfLog.w(TAG, "gemini api: audio focus failed: " + e.getClass().getSimpleName());
			return false;
		}
	}

	/**
	 * Our own conversation starts (before anything is opened) or is over (its microphone is closed by then). The car
	 * is told about the whole of it, as Android Auto tells it about its assistant: its sound is asked for once and
	 * kept, and what played before gets it straight back. 2026-12-18 in the Taycan the player stayed silent after
	 * Gemini while the car took the sound back and was asked for it again around every answer.
	 */
	private void liveConversation(boolean on) {
		boolean voice = on && host.prefs().getBoolean(PREF_CAR_VOICE, false);
		if (voice) {
			XfLog.i(TAG, "gemini voice: the car's voice channel "
					+ (me.aap.fermata.projection.ProjectionVoice.offered ? "asked for" : "not offered by this car"));
		}
		me.aap.fermata.projection.ProjectionVoice.conversation(on, voice);
	}

	/** Whether this assistant asked Android to keep voice-call audio on the phone (main thread). */
	private boolean voiceOnPhone;

	/**
	 * a4784a: with the car's Bluetooth "Phone calls" connected, Gemini Live's voice (communication audio) went
	 * to the car's HFP channel (narrowband, and the car took our sound's focus). On the desk, without HFP, it
	 * stayed on the phone, where our bridge captures it and it sounded right. While Live runs ask for the
	 * phone's speaker as the communication device: a call app that owns the audio mode and picks its own
	 * device (a real call) still wins. Undone when Live stops or the car UI goes.
	 */
	private void carVoice(boolean on) {
		if (on) {
			if (!host.prefs().getBoolean(PREF_CAR_VOICE, false)) return;
			XfLog.i(TAG, "gemini voice: the car's voice channel "
					+ (me.aap.fermata.projection.ProjectionVoice.offered ? "asked for" : "not offered by this car"));
		}
		// Off always: the setting may have changed while Gemini was on.
		me.aap.fermata.projection.ProjectionVoice.set(on);
	}

	private void voiceOnPhone(boolean on) {
		if (android.os.Build.VERSION.SDK_INT < 31 || voiceOnPhone == on) return;
		android.media.AudioManager am = app.getSystemService(android.media.AudioManager.class);
		if (am == null) return;
		try {
			if (on) {
				int mode = am.getMode();
				if (mode == android.media.AudioManager.MODE_RINGTONE || mode == android.media.AudioManager.MODE_IN_CALL) {
					XfLog.i(TAG, "gemini voice left to the call (mode " + mode + ")");
					return;
				}
				// Android honours our device only while our app plays or records something: in the morning
				// auto sync's microphone did that, once it left the microphone to Gemini the voice went to
				// the earpiece (device type 1, 2026-12-10), which the car bridge does not hear.
				routeKeeper.start();
				voiceOnPhone = toSpeaker(am);
				voiceRouteFixes = 0;
				XfLog.i(TAG, "gemini voice on the phone: " + voiceOnPhone);
				if (voiceOnPhone) {
					watchRoute(am, true);
					main.postDelayed(this::logVoiceRoute, 8_000);
				} else {
					routeKeeper.stop();
				}
			} else {
				// The watcher stays until the car UI goes: after Live the route is logged, and a Bluetooth
				// "call" channel with no call is turned back (see onVoiceRoute).
				voiceOnPhone = false;
				scoGuards = 0;
				routeKeeper.stop();
				am.clearCommunicationDevice();
				XfLog.i(TAG, "gemini voice route given back");
			}
		} catch (RuntimeException e) {
			XfLog.w(TAG, "gemini voice route failed: " + e.getClass().getSimpleName());
		}
	}

	/** Asks for the phone's speaker as the communication device; false when there is none or Android said no. */
	@androidx.annotation.RequiresApi(31)
	private static boolean toSpeaker(android.media.AudioManager am) {
		for (android.media.AudioDeviceInfo d : am.getAvailableCommunicationDevices()) {
			if (d.getType() == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) return am.setCommunicationDevice(d);
		}
		return false;
	}

	/** Times the voice was taken back to the speaker during this Live (a few at most: no tug of war). */
	private int voiceRouteFixes;
	private static final int MAX_VOICE_ROUTE_FIXES = 3;

	/**
	 * While Live runs: the voice moved off the speaker (Gemini asked for its own device, or ours lapsed). Back to the
	 * speaker, a few times at most; not in a real call (the call app owns the route then).
	 */
	private final android.media.AudioManager.OnCommunicationDeviceChangedListener routeWatch = this::onVoiceRoute;

	/** The route watcher is registered (main thread). */
	private boolean routeWatched;
	/** Times a Bluetooth call channel with no call was turned back after Live. */
	private int scoGuards;

	private void watchRoute(android.media.AudioManager am, boolean on) {
		if (android.os.Build.VERSION.SDK_INT < 31 || routeWatched == on) return;
		routeWatched = on;
		if (on) am.addOnCommunicationDeviceChangedListener(ContextCompat.getMainExecutor(app), routeWatch);
		else am.removeOnCommunicationDeviceChangedListener(routeWatch);
	}

	/** The car UI goes: stop watching, give back anything still held. */
	private void releaseVoiceRoute() {
		if (android.os.Build.VERSION.SDK_INT < 31) return;
		android.media.AudioManager am = app.getSystemService(android.media.AudioManager.class);
		if (am == null) return;
		try {
			boolean held = voiceOnPhone || scoGuards > 0;
			voiceOnPhone = false;
			watchRoute(am, false);
			routeKeeper.stop();
			if (held) am.clearCommunicationDevice();
		} catch (RuntimeException e) {
			XfLog.w(TAG, "gemini voice route failed: " + e.getClass().getSimpleName());
		}
	}

	private void onVoiceRoute(@Nullable android.media.AudioDeviceInfo d) {
		if (android.os.Build.VERSION.SDK_INT < 31) return;
		int type = (d == null) ? -1 : d.getType();
		android.media.AudioManager am = app.getSystemService(android.media.AudioManager.class);
		if (am == null) return;
		if (!voiceOnPhone) {
			// After Live (2026-12-10: no car sound after Gemini, which had asked for the car's Bluetooth call channel):
			// that channel with no call going on is taken back to the speaker, held until the car UI goes.
			int mode = am.getMode();
			boolean sco = type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO;
			if (sco && mode == android.media.AudioManager.MODE_NORMAL && scoGuards < MAX_VOICE_ROUTE_FIXES) {
				scoGuards++;
				routeKeeper.start();
				try {
					XfLog.i(TAG, "after gemini: Bluetooth call channel with no call, speaker taken: " + toSpeaker(am));
				} catch (RuntimeException e) {
					XfLog.w(TAG, "gemini voice route failed: " + e.getClass().getSimpleName());
				}
			} else {
				XfLog.i(TAG, "communication device type " + type + " (mode " + mode + ")");
			}
			return;
		}
		if (type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) return;
		if (am.getMode() == android.media.AudioManager.MODE_IN_CALL || voiceRouteFixes >= MAX_VOICE_ROUTE_FIXES) {
			XfLog.i(TAG, "gemini voice moved to device type " + type + ", left there (mode " + am.getMode() + ")");
			return;
		}
		voiceRouteFixes++;
		try {
			XfLog.i(TAG, "gemini voice moved to device type " + type + ", back to the speaker: " + toSpeaker(am));
		} catch (RuntimeException e) {
			XfLog.w(TAG, "gemini voice route failed: " + e.getClass().getSimpleName());
		}
	}

	/** Keeps our app "playing" while Live runs, so Android keeps our speaker request (see voiceOnPhone). */
	private final SilentVoiceTrack routeKeeper = new SilentVoiceTrack();

	/**
	 * A silent communication-audio track looped in place: Android follows an app's communication device only while
	 * that app has audio running. Silent and on the voice path, so nothing reaches the car or the phone's speaker.
	 */
	private static final class SilentVoiceTrack {
		private static final int RATE = 16_000;
		@Nullable private android.media.AudioTrack track;

		void start() {
			if (track != null) return;
			try {
				int frames = RATE / 2; // 0.5 s of silence, looped
				android.media.AudioTrack t = new android.media.AudioTrack.Builder()
						.setAudioAttributes(new android.media.AudioAttributes.Builder()
								.setUsage(android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION)
								.setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
						.setAudioFormat(new android.media.AudioFormat.Builder()
								.setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
								.setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO).build())
						.setTransferMode(android.media.AudioTrack.MODE_STATIC)
						.setBufferSizeInBytes(frames * 2).build();
				t.write(new short[frames], 0, frames);
				t.setLoopPoints(0, frames, -1);
				t.play();
				track = t;
			} catch (RuntimeException e) {
				XfLog.w(TAG, "gemini voice keeper failed: " + e.getClass().getSimpleName());
			}
		}

		void stop() {
			android.media.AudioTrack t = track;
			track = null;
			if (t == null) return;
			try {
				t.stop();
			} catch (RuntimeException ignored) {
			}
			t.release();
		}
	}

	/**
	 * For the car log, 5 s after a stop (2026-12-10: no sound anywhere after Gemini): is something still
	 * recording (Live left running) or playing, and in which audio mode. Usages and sources only, no apps.
	 */
	private final Runnable logAudioAfterStop = this::logAudioAfterStop;

	private void logAudioAfterStop() {
		android.media.AudioManager am = app.getSystemService(android.media.AudioManager.class);
		if (am == null) return;
		StringBuilder play = new StringBuilder(), rec = new StringBuilder();
		try {
			for (android.media.AudioPlaybackConfiguration c : am.getActivePlaybackConfigurations())
				play.append(play.length() == 0 ? "" : ",").append(c.getAudioAttributes().getUsage());
			for (android.media.AudioRecordingConfiguration c : am.getActiveRecordingConfigurations())
				rec.append(rec.length() == 0 ? "" : ",").append(c.getClientAudioSource())
						.append(c.isClientSilenced() ? "(silenced)" : "");
		} catch (RuntimeException e) {
			play.append("?");
		}
		android.media.AudioDeviceInfo dev = (android.os.Build.VERSION.SDK_INT >= 31) ? am.getCommunicationDevice() : null;
		XfLog.i(TAG, "after gemini: mode " + am.getMode() + ", communication device type " + ((dev == null) ? -1 : dev.getType()) +
				", playing usages [" + play + "], recording sources [" + rec + "], live " + (liveEnd != null ? "still on" : "off"));
		// What the server's navigation redirect saw so far (counts): why a route did or did not reach Waze.
		onBg(() -> {
			String trace = disposed ? "" : CarDisplayClient.get().lastGeminiTrace();
			if (!trace.isEmpty()) main.post(() -> XfLog.i(TAG, "after gemini: server " + trace));
		});
	}

	/** For the car log: where communication audio actually goes once Live runs (a device type, no names). */
	private void logVoiceRoute() {
		if (!voiceOnPhone || android.os.Build.VERSION.SDK_INT < 31) return;
		android.media.AudioManager am = app.getSystemService(android.media.AudioManager.class);
		if (am == null) return;
		android.media.AudioDeviceInfo d = am.getCommunicationDevice();
		XfLog.i(TAG, "gemini voice route: mode " + am.getMode() + ", device type " + ((d == null) ? -1 : d.getType()));
	}

	@Override
	public void openClaude() {
		XfLog.i(TAG, "open claude");
		host.openAppAt(AssistantChoice.CLAUDE_PKG, XfProjHost.SIDE_DEFAULT);
	}

	@Override
	public void openSystemAssistant() {
		XfLog.i(TAG, "open system assistant");
		// The side needs to be there to show it: the split opens with its app first if closed.
		if (!host.isSplitOpen()) host.moveOurSide(XfProjHost.SIDE_DEFAULT);
		startOnSide(VOICE_COMMAND, null, null, () -> render(Card.FAILED, "System assistant", null));
	}

	@Override
	public void render(@NonNull Card c, @Nullable String assistant, @Nullable String text) {
		XfProjAssistantCard v = card;
		if (v == null) return;
		// The card's name only (never its text): whether a press showed anything is then in the log.
		if (c != cardLogged) {
			cardLogged = c;
			XfLog.i(TAG, "card: " + c);
		}
		if (c != Card.HIDDEN) v.bringToFront();
		v.show(c, assistant, text, controller::end);
	}

	@Override
	public void schedule(@NonNull Runnable r, long delayMs) {
		main.postDelayed(r, delayMs);
	}

	@Override
	public void cancel(@NonNull Runnable r) {
		main.removeCallbacks(r);
	}

	// ------------------------------------------------------------ internals

	/** Gemini's navigation was turned into Waze (on the side display): the side shows it. */
	private void navRedirected() {
		if (disposed) return;
		// Locked or not, and how long after Gemini: a route that came only once the phone was unlocked shows here.
		long now = SystemClock.uptimeMillis();
		XfLog.i(TAG, "nav redirect: waze on the side, phone " + (isPhoneLocked() ? "locked" : "unlocked")
				+ ((geminiStartAt < 0) ? "" : ", " + ((now - geminiStartAt) / 1000) + " s after gemini's start")
				+ ((geminiStopAt < 0) ? "" : ", " + ((now - geminiStopAt) / 1000) + " s after its stop"));
		if (!AssistantChoice.WAZE_PKG.equals(host.sideApp())) {
			host.openSideApp(AssistantChoice.WAZE_PKG, XfProjHost.SIDE_DEFAULT);
		}
	}

	/**
	 * An app Gemini opened ("open Spotify") was moved by the server from where Gemini started it to the side display:
	 * the split shows it (opened if closed). Already the side's app: its moved task is on top there, nothing to do.
	 */
	private void assistantAppMoved(@NonNull String pkg) {
		if (disposed) return;
		boolean there = pkg.equals(host.sideApp());
		XfLog.i(TAG, "assistant app on the side" + (there ? " (already there)" : ""));
		if (!there) host.openSideApp(pkg, XfProjHost.SIDE_DEFAULT);
	}

	/** An intent on the side display, once it is there (the split may have just opened); failed on main. */
	private void startOnSide(String action, @Nullable String data, @Nullable String pkg, Runnable failed) {
		int request = ++sideRequest;
		onBg(() -> {
			int res = -1;
			if (!disposed && serverReady()) {
				// The side app's own launch goes first: ours then lands on top of it.
				sleep(700);
				long until = SystemClock.uptimeMillis() + SIDE_WAIT_MS;
				do {
					if (disposed) break;
					res = CarDisplayClient.get().startIntentHere(action, data, pkg);
					if (res != -1) break;
					sleep(400);
				} while (SystemClock.uptimeMillis() < until);
			}
			int r = res;
			main.post(() -> {
				XfLog.i(TAG, "side intent: " + r);
				// Not over a newer card: a later request or flow has the card now.
				if (r != 0 && !disposed && request == sideRequest
						&& controller.state() == AssistantController.State.IDLE) failed.run();
			});
		});
	}

	/** Background thread: the car apps server is up (started if needed). */
	private boolean serverReady() {
		CarDisplayClient cl = CarDisplayClient.get();
		if (cl.state() == CarDisplayClient.State.READY) return true;
		cl.ensureRunning(app, "assistant");
		long until = SystemClock.uptimeMillis() + SERVER_WAIT_MS;
		while (SystemClock.uptimeMillis() < until) {
			if (cl.state() == CarDisplayClient.State.READY) return true;
			sleep(200);
		}
		return false;
	}

	/** On the server thread; nothing after dispose. */
	private void onBg(Runnable r) {
		try {
			bg.execute(r);
		} catch (java.util.concurrent.RejectedExecutionException ignore) {
		}
	}

	private static void sleep(long ms) {
		try {
			Thread.sleep(ms);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
}
