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
import me.app.fermatax.auto.projui.XfProjReplyComposer;

/**
 * The car screen's voice assistant (the car's voice key and the dashboard's mic) and "Where to?": the
 * Android side of {@link AssistantController}, and its card. One per projected car UI; main thread.
 * <p>
 * Gemini starts out of sight on the car apps server's hidden display and enters Live there; Claude
 * and the system assistant open on the side. "Where to?" uses our own speech recognizer and Waze.
 * Gemini's own navigation (Google Maps) is turned into Waze by the server when the setting is on.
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
	private static final String VOICE_COMMAND = "android.intent.action.VOICE_COMMAND";
	private static final String VIEW = "android.intent.action.VIEW";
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
	@Nullable private XfProjReplyComposer.Input speech;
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
		applySettings();
	}

	// ------------------------------------------------------------ the car UI's calls

	/**
	 * A car key: the voice keys (SEARCH, VOICE_ASSIST, ASSIST) start or stop the assistant, on a short
	 * or a long press, once per press. True when the key was ours.
	 */
	public boolean onCarKey(@NonNull KeyEvent e) {
		if (disposed || !isVoiceKey(e.getKeyCode())) return false;
		boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
		boolean longPress = (e.getFlags() & KeyEvent.FLAG_LONG_PRESS) != 0;
		int fired = gate.onKey(down, longPress);
		if (fired != VoiceKeyGate.NONE) {
			XfLog.i(TAG, "voice key " + (fired == VoiceKeyGate.LONG ? "long" : "short") + ", state " + controller.state());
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
	 * the settings, or stops what runs; "Where to?" with the assistant Off).
	 */
	public void voiceButton() {
		if (disposed) return;
		XfLog.i(TAG, "voice button, state " + controller.state());
		controller.onVoiceKey(false);
	}

	/** Back: cancels "Where to?" or the unlock wait. True if it did. */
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

	/** The car UI is going away. */
	public void dispose() {
		if (disposed) return;
		XfCallState.setAssistantListening(false);
		XfCallState.setAssistantLiveShown(false);
		releaseVoiceRoute();
		controller.dispose();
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
		int run = ++geminiRun;
		geminiStarting = true;
		abandonedStart = -1;
		XfLog.i(TAG, "gemini start");
		XfCallState.setAssistantListening(true);
		voiceOnPhone(true);
		onBg(() -> {
			int code = (!disposed && serverReady() && !disposed) ? CarDisplayClient.get().startGeminiLive() : -1;
			String trace = (code == -1) ? "" : CarDisplayClient.get().lastGeminiTrace();
			main.post(() -> {
				XfLog.i(TAG, "gemini start: " + code + (trace.isEmpty() ? "" : " (" + trace + ")"));
				if (run != geminiRun) return;
				geminiStarting = false;
				if (!disposed) controller.onGeminiStarted(code);
			});
		});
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
		XfLog.i(TAG, "gemini stop");
		XfCallState.setAssistantListening(false);
		voiceOnPhone(false);
		main.removeCallbacks(logAudioAfterStop);
		main.postDelayed(logAudioAfterStop, 5_000);
		// Not behind a start in the queue: the server stops a start in progress when this comes.
		new Thread(() -> CarDisplayClient.get().stopHiddenAssistant(), "xf-assistant-stop").start();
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
	private void voiceOnPhone(boolean on) {
		if (android.os.Build.VERSION.SDK_INT < 31 || voiceOnPhone == on) return;
		android.media.AudioManager am = app.getSystemService(android.media.AudioManager.class);
		if (am == null) return;
		try {
			if (on) {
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
		host.openSideApp(AssistantChoice.CLAUDE_PKG, XfProjHost.SIDE_DEFAULT);
	}

	@Override
	public void openSystemAssistant() {
		XfLog.i(TAG, "open system assistant");
		// The side needs to be there to show it: the split opens with its app first if closed.
		if (!host.isSplitOpen()) host.moveOurSide(XfProjHost.SIDE_DEFAULT);
		startOnSide(VOICE_COMMAND, null, null, () -> render(Card.FAILED, "System assistant", null));
	}

	@Override
	public boolean startListening() {
		XfProjReplyComposer.Input in = speech = host.replyInput();
		return (in != null) && in.startVoice(controller::onHeard);
	}

	@Override
	public void cancelListening() {
		XfProjReplyComposer.Input in = speech;
		speech = null;
		if (in != null) in.cancelVoice();
	}

	@Override
	public boolean navigate(@NonNull String destination) {
		String uri = WazeUri.navigate(destination);
		if (uri == null) return false;
		XfLog.i(TAG, "where to: waze");
		boolean there = AssistantChoice.WAZE_PKG.equals(host.sideApp());
		if (!there) host.openSideApp(AssistantChoice.WAZE_PKG, XfProjHost.SIDE_DEFAULT);
		startOnSide(VIEW, uri, AssistantChoice.WAZE_PKG, () -> render(Card.NAV_FAILED, null, null));
		return true;
	}

	@Override
	public void render(@NonNull Card c, @Nullable String assistant, @Nullable String text) {
		XfProjAssistantCard v = card;
		if (v == null) return;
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
		XfLog.i(TAG, "nav redirect: waze on the side");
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
