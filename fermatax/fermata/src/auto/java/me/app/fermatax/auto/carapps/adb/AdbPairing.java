package me.app.fermatax.auto.carapps.adb;

import android.annotation.SuppressLint;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.app.RemoteInput;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;

import io.github.muntashirakon.adb.AdbPairingRequiredException;
import io.github.muntashirakon.adb.android.AdbMdns;
import me.aap.fermata.R;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.fermata.ui.carapps.CarAppsFeature;
import me.aap.fermata.ui.carapps.RootProbe;
import me.aap.utils.async.FutureSupplier;
import me.aap.utils.app.App;
import me.aap.utils.async.Promise;
import me.aap.utils.log.Log;
import me.app.fermatax.auto.carapps.CarDisplayClient;
import me.app.fermatax.auto.carapps.PhoneAppsJournal;


import static me.aap.utils.async.Completed.completed;
import static me.aap.utils.async.Completed.completedVoid;
import static me.aap.utils.async.Completed.failed;

/**
 * The one pairing of the app with the phone's own wireless debugging, for Phone Apps (car sound and Waze) and the
 * install fix (XfInstallFixer): one key store (LocalAdb, files/adb), one pairing step, one watch for the system
 * pairing window. A key that is already authorized (paired for the install fix) is used without asking for a code.
 * <p>
 * The 6-digit code is typed into the field of the setup screen (AdbSetupActivity, with Wireless debugging opened next
 * to it on a large screen), or into a notification reply field, so the system "Pair with code" dialog can stay open
 * without split screen. The channel is high importance and the notification pops up again when the pairing window
 * appears, so the reply field drops down over that window. A code read elsewhere (the accessibility reader) comes in
 * through submitCode(). No permission is requested: with notifications off the user is only told how to turn them
 * on. The code, the key, ports and addresses are never logged or stored.
 * <p>
 * "Done" waits until the car display server answers (or a timeout), so it says whether the setup really works.
 */
public final class AdbPairing {
	/**
	 * CHECKING: an existing key is tried before asking for a code. STARTING: paired, waiting for the server to answer.
	 */
	public enum State {IDLE, NOTIFICATIONS_OFF, CHECKING, WAITING, WORKING, STARTING, WRONG_CODE, FAILED, DONE}

	/** How a finished setup ended; the pairing itself holds in every case. */
	public enum Outcome {
		/** The server answered and the phone allows the automatic start. */
		READY,
		/** The grant failed: the app cannot turn on Wireless debugging by itself after a restart. */
		NO_GRANT,
		/** Granted, but the server did not answer in time. */
		NOT_STARTED
	}

	/** High importance: the reply field must drop down over the system pairing window. */
	static final String CHANNEL = "adb_pairing_code";
	/** The first, low-importance channel. Android keeps a channel's importance, so it is replaced, not changed. */
	static final String OLD_CHANNEL = "adb_pairing";
	private static final int NOTIFICATION_ID = 0x4ad8;
	private static final String KEY_CODE = "code";
	private static final long PAIRING_PORT_TIMEOUT_MS = 8000;
	private static final long CONNECT_PORT_TIMEOUT_MS = 5000;
	/** A receiver may hold the broadcast for about 10 s; the pairing itself continues after it is released. */
	private static final long RECEIVER_HOLD_MS = 9000;
	/** An abandoned setup must not leave an ongoing notification behind. */
	static final long REPLY_TIMEOUT_MS = 10 * 60 * 1000L;
	/** Covers a server start over ADB with its retries; longer means "not started" and the user is told so. */
	static final long SERVER_READY_TIMEOUT_MS = 30000;

	// Test seams; the defaults are the real implementations.
	static Function<Context, LocalAdb> adbFactory = LocalAdb::new;
	static Function<Context, FutureSupplier<Integer>> pairingPort =
			c -> AdbConnectPort.find(c, AdbMdns.SERVICE_TYPE_TLS_PAIRING, PAIRING_PORT_TIMEOUT_MS);
	static Function<Context, FutureSupplier<Integer>> connectPort = c -> AdbConnectPort.find(c, CONNECT_PORT_TIMEOUT_MS);
	/** Completes when the system pairing window announces its service (or fails after REPLY_TIMEOUT_MS). */
	static Function<Context, FutureSupplier<Integer>> pairingWindow =
			c -> AdbConnectPort.find(c, AdbMdns.SERVICE_TYPE_TLS_PAIRING, REPLY_TIMEOUT_MS);
	static Consumer<Context> serverStarter = c -> CarDisplayClient.get().ensureRunning(c, "pairing");
	/** True once the server answers, false when it failed or did not answer in time. */
	static Function<Context, FutureSupplier<Boolean>> serverReady = AdbPairing::waitServerReady;
	/** Task 5 sets this to schedule the recovery job; nothing to do until then. */
	public static volatile Runnable recoveryScheduler = () -> {
	};

	private static final List<Runnable> listeners = new CopyOnWriteArrayList<>();
	/** Shown a code that came from elsewhere (the setup screen fills its field); called on the submitting thread. */
	private static final List<Consumer<String>> codeListeners = new CopyOnWriteArrayList<>();
	/**
	 * The hash of the last code submitCode() passed on in this attempt, so a reader that sees the same code again does
	 * not pair with it over and over (6-digit strings never share a hash). Guarded by AdbPairing.class.
	 */
	private static int lastAutoCode;
	private static boolean autoCodeSeen;
	private static volatile State state = State.IDLE;
	private static volatile Outcome outcome = Outcome.READY;
	/** Who waits for the system pairing window; guarded by AdbPairing.class. */
	private static final List<Consumer<Context>> windowWatchers = new ArrayList<>();
	private static boolean windowWatch;
	/** Re-posts the Phone Apps code notification as a pop-up when the pairing window appears. */
	private static final Consumer<Context> POP_UP_ON_WINDOW = ctx -> {
		// Under the lock submit() takes to start pairing: a late window never posts the code field over the work
		synchronized (AdbPairing.class) {
			State s = state;
			if (codeAsked(s)) post(ctx, (s == State.WAITING) ? R.string.car_apps_setup_notif_found : codeText(s), true, true);
		}
	};

	/** The code notification is out: waiting for the code, or for another try after a wrong one. */
	private static boolean codeAsked(State s) {
		return (s == State.WAITING) || (s == State.WRONG_CODE) || (s == State.FAILED);
	}

	private AdbPairing() {
	}

	public static boolean validCode(@Nullable String code) {
		return (code != null) && code.matches("[0-9]{6}");
	}

	public static State state() {
		return state;
	}

	/** How the last setup ended; meaningful while state() is DONE. */
	public static Outcome outcome() {
		return outcome;
	}

	/** The text that tells how the setup ended. */
	public static int doneText(Outcome o) {
		return switch (o) {
			case READY -> R.string.car_apps_setup_done;
			case NO_GRANT -> R.string.car_apps_setup_done_no_grant;
			case NOT_STARTED -> R.string.car_apps_setup_done_not_started;
		};
	}

	/**
	 * What the Start now row in Settings adds after a setup that did not end well (the guide may be closed by then):
	 * the same text as the guide's last page, 0 after a good setup or while none has finished in this run.
	 */
	public static int outcomeNotice(State s, Outcome o) {
		return ((s == State.DONE) && (o != Outcome.READY)) ? doneText(o) : 0;
	}

	/** The grant decides whether the app can start by itself later; the server answer whether it runs now. */
	static Outcome outcome(boolean granted, boolean ready) {
		if (!granted) return Outcome.NO_GRANT;
		return ready ? Outcome.READY : Outcome.NOT_STARTED;
	}

	/** Pairing, trying a key or starting the server: a new start or a stray reply must not disturb it. */
	public static boolean busy() {
		State s = state;
		return (s == State.CHECKING) || (s == State.WORKING) || (s == State.STARTING);
	}

	public static void addListener(Runnable listener) {
		listeners.add(listener);
	}

	public static void removeListener(Runnable listener) {
		listeners.remove(listener);
	}

	/** Posts the notification the user types the code into, or reports that notifications are off. */
	public static void start(Context ctx) {
		start(ctx, false);
	}

	/**
	 * Like start(Context), but with tryKey and Wireless debugging on, a key already on this phone (the install fix
	 * paired it, or an earlier setup) is tried first: when the phone still accepts it, no code is asked.
	 * Never asks for a permission.
	 */
	public static void start(Context c, boolean tryKey) {
		Context ctx = c.getApplicationContext();
		boolean codeAsked;
		synchronized (AdbPairing.class) {
			if (busy()) return;
			codeAsked = codeAsked(state);
		}
		// The key is tried once per attempt: once the code is asked, coming back to the screen must not retry it
		// (a reply typed meanwhile would be dropped as stray while CHECKING)
		if (tryKey && !codeAsked && AdbPairingSetup.wirelessDebuggingOn(ctx) && hasKey(ctx)) {
			tryKey(ctx);
			return;
		}
		askCode(ctx);
	}

	private static void askCode(Context ctx) {
		synchronized (AdbPairing.class) {
			autoCodeSeen = false; // a new attempt: a code seen before may be typed again
		}
		if (!notificationsOn(ctx)) {
			setState(State.NOTIFICATIONS_OFF);
			return;
		}
		setState(State.WAITING);
		post(ctx, R.string.car_apps_setup_notif_prompt, true, false);
		watchPairingWindow(ctx, POP_UP_ON_WINDOW);
	}

	/** A key in the shared store; it may or may not still be authorized by the phone. */
	static boolean hasKey(Context ctx) {
		LocalAdb adb = null;
		try {
			adb = adbFactory.apply(ctx);
			return adb.hasKey();
		} catch (Throwable t) {
			Log.e(t, "Cannot read the ADB key store");
			return false;
		} finally {
			if (adb != null) adb.close();
		}
	}

	/** The grant doubles as the test: it runs only if the phone accepts the key. Otherwise the code is asked. */
	private static void tryKey(Context ctx) {
		synchronized (AdbPairing.class) {
			if (busy()) return;
			state = State.CHECKING;
		}
		notifyListeners();
		LocalAdb adb;
		try {
			adb = adbFactory.apply(ctx);
		} catch (Throwable t) {
			Log.e(t, "Cannot prepare ADB");
			askCode(ctx); // straight from CHECKING: no IDLE in between for a second start to slip into
			return;
		}
		grant(ctx, adb).onCompletion((err, e) -> {
			Throwable error = (e != null) ? e : err;
			if (error != null) {
				// Not authorized, no connect service or no connection: only a command that ran proves the key
				PhoneAppsJournal.record("pairing", Map.of("result", isPairingRequired(error) ? "key_not_accepted" : "key_unchecked",
						"error", error.getClass().getSimpleName()));
				askCode(ctx); // straight from CHECKING: no IDLE in between for a second start to slip into
				return;
			}
			PhoneAppsJournal.record("pairing", Map.of("result", "key_reused"));
			paired(ctx);
			finish(ctx, null, new Promise<>());
		});
	}

	/**
	 * The shared pairing step: finds the pairing service of the open system window and pairs the key store with the
	 * code. The caller closes adb. Used by the Phone Apps setup and the install fix.
	 */
	public static FutureSupplier<Void> pair(Context ctx, LocalAdb adb, String code) {
		return port(pairingPort, ctx.getApplicationContext()).then(port -> adb.pair(port, code));
	}

	/** The shared key store (files/adb): a key paired for one use is valid for the other. */
	public static LocalAdb newAdb(Context ctx) {
		return adbFactory.apply(ctx.getApplicationContext());
	}

	/** The connect service of Wireless debugging. */
	public static FutureSupplier<Integer> connectPort(Context ctx) {
		return port(connectPort, ctx.getApplicationContext());
	}

	/** Pairs with what the user typed and finishes the setup; the result is in state() and the notification. */
	static FutureSupplier<Void> submit(Context ctx, @Nullable String input) {
		Context app = ctx.getApplicationContext();
		synchronized (AdbPairing.class) {
			if (busy()) return completedVoid(); // a stray reply must not disturb the running pairing
		}
		if (!validCode(input)) {
			PhoneAppsJournal.record("pairing", Map.of("result", "invalid_input")); // never the input itself
			setState(State.WRONG_CODE);
			post(app, R.string.car_apps_setup_wrong_code, true, true);
			return completedVoid();
		}
		synchronized (AdbPairing.class) {
			if (busy()) return completedVoid();
			state = State.WORKING;
		}
		notifyListeners();
		post(app, R.string.car_apps_setup_working, false, false);
		Promise<Void> done = new Promise<>();
		LocalAdb adb;
		try {
			adb = adbFactory.apply(app);
		} catch (Throwable t) {
			Log.e(t, "Cannot prepare the ADB pairing");
			fail(app, State.FAILED);
			return completedVoid();
		}
		pair(app, adb, input).onCompletion((r, err) -> {
			if (err != null) {
				adb.close();
				boolean wrong = isPairingRequired(err);
				PhoneAppsJournal.record("pairing", wrong ? Map.of("result", "wrong_code")
						: Map.of("result", "failed", "error", err.getClass().getSimpleName()));
				fail(app, wrong ? State.WRONG_CODE : State.FAILED);
				done.complete(null);
				return;
			}
			PhoneAppsJournal.record("pairing", Map.of("result", "ok"));
			// Paired from here on, whatever the grant or the server start do
			paired(app);
			grant(app, adb).onCompletion((grantErr, e) -> finish(app, (e != null) ? e : grantErr, done));
		});
		return done;
	}

	/**
	 * The entry point for a code found elsewhere (the accessibility reader of the system pairing window): pairs with
	 * it like a code typed into the notification or the setup screen, and shows it in the setup screen's field when
	 * that screen is open. Safe on any thread; returns at once (the pairing runs in the background, its result is in
	 * state() and the notification).
	 * <p>
	 * Does nothing and returns false when no code is asked (no setup in progress, pairing or starting already, done),
	 * when the code is not exactly 6 digits, or when the same code was already passed on in this attempt.
	 * The code is never logged or stored.
	 *
	 * @return true if the code was passed on to the pairing
	 */
	public static boolean submitCode(@Nullable Context ctx, @Nullable String code) {
		if ((ctx == null) || !validCode(code)) return false;
		synchronized (AdbPairing.class) {
			if (!acceptsCode(state)) return false;
			int hash = code.hashCode();
			if (autoCodeSeen && (hash == lastAutoCode)) return false;
			autoCodeSeen = true;
			lastAutoCode = hash;
		}
		for (Consumer<String> l : codeListeners) {
			try {
				l.accept(code);
			} catch (RuntimeException ex) {
				Log.e(ex, "Pairing code listener failed");
			}
		}
		try {
			submit(ctx, code);
		} catch (Throwable t) {
			Log.e(t, "Pairing with a code read on the screen failed");
		}
		return true;
	}

	/** A code is asked: waiting for it, after a wrong one or a failure, or with notifications off (the screen asks). */
	static boolean acceptsCode(State s) {
		return codeAsked(s) || (s == State.NOTIFICATIONS_OFF);
	}

	static void addCodeListener(Consumer<String> listener) {
		codeListeners.add(listener);
	}

	static void removeCodeListener(Consumer<String> listener) {
		codeListeners.remove(listener);
	}

	private static void paired(Context ctx) {
		try {
			RootProbe.recordAdbPaired(ctx, true);
			AdbKeyState.paired(ctx);
		} catch (Throwable t) {
			Log.e(t, "Cannot record the ADB pairing");
		}
	}

	private static void fail(Context ctx, State s) {
		setState(s);
		post(ctx, codeText(s), true, true);
		// The next pairing window (the user may open a new one for a new code) pops the notification up again
		watchPairingWindow(ctx, POP_UP_ON_WINDOW);
	}

	private static int codeText(State s) {
		return (s == State.WRONG_CODE) ? R.string.car_apps_setup_wrong_code
				: (s == State.FAILED) ? R.string.car_apps_setup_failed : R.string.car_apps_setup_notif_prompt;
	}

	/**
	 * Lets the app switch wireless debugging on by itself later. Completes with the error (null when it ran) and
	 * closes adb; never fails itself.
	 */
	private static FutureSupplier<Throwable> grant(Context ctx, LocalAdb adb) {
		Promise<Throwable> result = new Promise<>();
		port(connectPort, ctx)
				.then(port -> adb.runAndClose(port, grantCommand(ctx.getPackageName())))
				.onCompletion((r, err) -> {
					adb.close();
					result.complete(err);
				});
		return result;
	}

	/** After the pairing: USB debugging, the recovery job, the server start, then "Done" once the server answers. */
	private static void finish(Context ctx, @Nullable Throwable grantError, Promise<Void> done) {
		boolean granted = ctx.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
				== android.content.pm.PackageManager.PERMISSION_GRANTED;
		PhoneAppsJournal.record("pm_grant", (grantError == null) ? Map.of("result", "ok", "granted", granted)
				: Map.of("result", "failed", "error", grantError.getClass().getSimpleName(), "granted", granted));
		AdbRecoveryJob.ensureUsbDebugging(ctx); // with the permission, grant or not: the server must outlive wireless debugging
		try {
			recoveryScheduler.run();
		} catch (Throwable t) {
			Log.e(t, "Cannot schedule the ADB recovery");
		}
		setState(State.STARTING);
		post(ctx, R.string.car_apps_setup_starting, false, false);
		FutureSupplier<Boolean> ready;
		try {
			serverStarter.accept(ctx);
			ready = serverReady.apply(ctx);
		} catch (Throwable t) {
			Log.e(t, "Cannot start the car display server after pairing");
			ready = completed(false);
		}
		ready.onCompletion((ok, err) -> {
			Outcome o = outcome(granted, (err == null) && Boolean.TRUE.equals(ok));
			PhoneAppsJournal.record("pairing_done", Map.of("outcome", o.name().toLowerCase(java.util.Locale.ROOT)));
			outcome = o;
			setState(State.DONE);
			post(ctx, doneText(o), false, false);
			done.complete(null);
		});
	}

	/** True once CarDisplayClient is READY, false on FAILED or after SERVER_READY_TIMEOUT_MS. Turned off: nothing to wait for. */
	static FutureSupplier<Boolean> waitServerReady(Context ctx) {
		if (!CarAppsFeature.isEnabled()) return completed(true);
		CarDisplayClient client = CarDisplayClient.get();
		Promise<Boolean> result = new Promise<>();
		Consumer<CarDisplayClient.State> listener = s -> {
			if (s == CarDisplayClient.State.READY) result.complete(true);
			else if (s == CarDisplayClient.State.FAILED) result.complete(false);
		};
		client.addStateListener(listener);
		listener.accept(client.state());
		App.get().getScheduler().schedule(() -> result.complete(false), SERVER_READY_TIMEOUT_MS, TimeUnit.MILLISECONDS);
		result.onCompletion((r, err) -> client.removeStateListener(listener));
		return result;
	}

	/** What lets the app switch wireless debugging on by itself; also retried by the server start if this one failed. */
	public static String grantCommand(String pkg) {
		return "pm grant " + pkg + " android.permission.WRITE_SECURE_SETTINGS";
	}

	/**
	 * The system pairing window closes as soon as the user leaves it, so the code has to be typed without coming back
	 * to the app. The window announces a pairing service: when it shows up, each watcher runs once (it re-posts its
	 * notification so that it pops up over the window). One lookup serves all watchers; a watcher already waiting is
	 * not added twice. The lookup gives up after REPLY_TIMEOUT_MS.
	 */
	public static void watchPairingWindow(Context c, Consumer<Context> onWindow) {
		Context ctx = c.getApplicationContext();
		synchronized (AdbPairing.class) {
			if (!windowWatchers.contains(onWindow)) windowWatchers.add(onWindow);
			if (windowWatch) return;
			windowWatch = true;
		}
		port(pairingWindow, ctx).onCompletion((port, err) -> {
			List<Consumer<Context>> run;
			synchronized (AdbPairing.class) {
				windowWatch = false;
				run = new ArrayList<>(windowWatchers);
				windowWatchers.clear();
			}
			if ((err != null) || (port == null)) return;
			for (Consumer<Context> w : run) {
				try {
					w.accept(ctx);
				} catch (Throwable t) {
					Log.e(t, "Pairing window watcher failed");
				}
			}
		});
	}

	private static FutureSupplier<Integer> port(Function<Context, FutureSupplier<Integer>> finder, Context ctx) {
		try {
			return finder.apply(ctx);
		} catch (Throwable t) {
			return failed(t);
		}
	}

	/** The phone does not (or no longer) accept the key, or the code was wrong. */
	public static boolean isPairingRequired(Throwable err) {
		for (int depth = 0; (err != null) && (depth < 8); depth++, err = err.getCause()) {
			if (err instanceof AdbPairingRequiredException) return true;
		}
		return false;
	}

	private static void setState(State s) {
		state = s;
		notifyListeners();
	}

	private static void notifyListeners() {
		for (Runnable l : listeners) {
			try {
				l.run();
			} catch (RuntimeException ex) {
				Log.e(ex, "Pairing listener failed");
			}
		}
	}

	/** Back to IDLE, keeping the test seams. */
	static void resetStateForTesting() {
		state = State.IDLE;
		outcome = Outcome.READY;
		synchronized (AdbPairing.class) {
			autoCodeSeen = false;
		}
	}

	static void resetForTesting() {
		adbFactory = LocalAdb::new;
		pairingPort = c -> AdbConnectPort.find(c, AdbMdns.SERVICE_TYPE_TLS_PAIRING, PAIRING_PORT_TIMEOUT_MS);
		connectPort = c -> AdbConnectPort.find(c, CONNECT_PORT_TIMEOUT_MS);
		pairingWindow = c -> AdbConnectPort.find(c, AdbMdns.SERVICE_TYPE_TLS_PAIRING, REPLY_TIMEOUT_MS);
		serverStarter = c -> CarDisplayClient.get().ensureRunning(c, "pairing");
		serverReady = AdbPairing::waitServerReady;
		recoveryScheduler = () -> {
		};
		listeners.clear();
		codeListeners.clear();
		synchronized (AdbPairing.class) {
			windowWatchers.clear();
			windowWatch = false;
			autoCodeSeen = false;
		}
		state = State.IDLE;
		outcome = Outcome.READY;
	}

	/** Off for the app, or only for this channel: either way the code cannot be typed. */
	static boolean notificationsOn(Context ctx) {
		NotificationManagerCompat nm = NotificationManagerCompat.from(ctx);
		if (!nm.areNotificationsEnabled()) return false;
		NotificationChannel ch = nm.getNotificationChannel(CHANNEL);
		return (ch == null) || (ch.getImportance() != NotificationManager.IMPORTANCE_NONE);
	}

	/**
	 * Replaces the one pairing notification: with a reply field while the user can still type, else a plain result.
	 * popUp alerts again (heads-up over the pairing window); otherwise only a new notification alerts.
	 */
	@SuppressLint("MissingPermission") // notifications are checked in start(); the permission is never requested here
	private static void post(Context ctx, int textRes, boolean replyField, boolean popUp) {
		try {
			NotificationManagerCompat nm = NotificationManagerCompat.from(ctx);
			if (!nm.areNotificationsEnabled()) return;
			ctx = MainActivityDelegate.attachBaseContext(ctx); // texts in the app's language, also from the reply receiver
			nm.deleteNotificationChannel(OLD_CHANNEL);
			nm.createNotificationChannel(new NotificationChannel(CHANNEL, ctx.getString(R.string.car_apps_setup_notif_title),
					NotificationManager.IMPORTANCE_HIGH));
			String text = ctx.getString(textRes);
			NotificationCompat.Builder b = new NotificationCompat.Builder(ctx, CHANNEL)
					.setSmallIcon(R.drawable.notification)
					.setContentTitle(ctx.getString(R.string.car_apps_setup_notif_title))
					.setContentText(text)
					.setStyle(new NotificationCompat.BigTextStyle().bigText(text))
					.setPriority(NotificationCompat.PRIORITY_HIGH)
					.setCategory(NotificationCompat.CATEGORY_STATUS)
					.setOnlyAlertOnce(!popUp)
					.setAutoCancel(!replyField);
			if (replyField) {
				PendingIntent pi = PendingIntent.getBroadcast(ctx, 0, new Intent(ctx, Receiver.class),
						PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE); // the system fills in the reply
				b.setOngoing(true).setTimeoutAfter(REPLY_TIMEOUT_MS).addAction(new NotificationCompat.Action.Builder(R.drawable.notification,
						ctx.getString(R.string.car_apps_setup_notif_hint), pi)
						.addRemoteInput(new RemoteInput.Builder(KEY_CODE).setLabel(ctx.getString(R.string.car_apps_setup_notif_hint)).build())
						.build());
			} else {
				b.setTimeoutAfter(60000);
			}
			nm.notify(NOTIFICATION_ID, b.build());
		} catch (RuntimeException ex) {
			Log.e(ex, "Failed to post the pairing notification");
		}
	}

	/** Receives the reply typed into the notification. Not exported: only our own PendingIntent reaches it. */
	public static final class Receiver extends BroadcastReceiver {
		@Override
		public void onReceive(Context ctx, Intent intent) {
			Bundle reply = RemoteInput.getResultsFromIntent(intent);
			CharSequence text = (reply == null) ? null : reply.getCharSequence(KEY_CODE);
			PendingResult pending = goAsync(); // null when called directly
			AtomicBoolean released = new AtomicBoolean();
			Runnable release = () -> {
				if (released.compareAndSet(false, true) && pending != null) pending.finish();
			};
			try {
				if (pending != null) App.get().getScheduler().schedule(release, RECEIVER_HOLD_MS, TimeUnit.MILLISECONDS);
				submit(ctx, (text == null) ? null : text.toString().trim()).onCompletion((r, err) -> release.run());
			} catch (Throwable t) {
				Log.e(t, "ADB pairing reply failed");
				release.run();
			}
		}
	}
}
