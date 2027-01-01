package me.app.fermatax.auto.carapps;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import androidx.annotation.Nullable;

import java.util.Map;


import me.aap.fermata.ui.carapps.CarAppsFeature;
import me.aap.fermata.ui.carapps.RootState;
import me.aap.utils.async.Completed;
import me.aap.utils.async.FutureSupplier;
import me.aap.utils.async.Promise;
import io.github.muntashirakon.adb.AdbPairingRequiredException;
import me.app.fermatax.auto.carapps.adb.AdbConnectPort;
import me.app.fermatax.auto.carapps.adb.AdbPairing;
import me.app.fermatax.auto.carapps.adb.AdbRecoveryJob;
import me.app.fermatax.auto.carapps.adb.LocalAdb;

/**
 * Picks how the CarDisplayServer is started: through root, or through the app's own paired loopback ADB.
 */
public final class ServerStarter {

	public enum Channel {
		ROOT,
		ADB,
		NONE
	}

	/**
	 * Wireless debugging that was already on announces itself within a second or two, but one the app has just switched
	 * on may need several. The 15 s ADB watchdog starts only after the port is known, so one attempt is bounded by the
	 * sum of the two.
	 */
	static final long PORT_TIMEOUT_MS = 12_000;

	/** After one re-registration of wireless debugging that was already on: the gap to switch it on again plus its announcement. */
	static final long REREGISTER_TIMEOUT_MS = 10_000;

	/** Pause before the second look when the first answer was the port that was just refused. */
	static final long REREGISTER_GAP_AFTER_MS = 2_000;

	/**
	 * Both stages end by themselves, by timers on one thread the whole app shares. Should that one hang, the start ends
	 * this much later by the main thread's clock and is tried again, instead of waiting for good.
	 */
	static final long LATE_MS = 3_000;
	/** LocalAdb's own limit for one command. */
	static final long RUN_TIMEOUT_MS = 15_000;

	interface Runner {
		FutureSupplier<Void> run(Context ctx, int port, String command);
	}

	// replaced by the tests: there is no NSD and no loopback adbd on the host
	static volatile java.util.function.BiFunction<Context, Long, FutureSupplier<Integer>> portFinder = AdbConnectPort::find;
	static volatile Runner runner = (ctx, port, command) -> {
		LocalAdb adb = new LocalAdb(ctx);
		return adb.runAndClose(port, command).onCompletion((r, err) -> adb.close());
	};

	private ServerStarter() {
	}

	public static Channel choose(@Nullable RootState root, boolean adbPaired, int sdk) {
		if (CarAppsFeature.usable(root)) return Channel.ROOT;
		return CarAppsFeature.canRun(root, adbPaired, sdk) ? Channel.ADB : Channel.NONE;
	}

	/**
	 * Pairing runs "pm grant" once; if that failed the app could never switch debugging on. With the permission missing
	 * the grant goes in front of the start command in the same shell session: one connection, one retry per start, and
	 * ";" so that a failed grant (output discarded) cannot stop the start.
	 */
	static String withGrant(Context ctx, String command) {
		if (ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED)
			return command;
		return AdbPairing.grantCommand(ctx.getPackageName()) + " >/dev/null 2>&1; " + command;
	}

	/** The stage, or a TimeoutException when it does not end in time; it is told to stop then, off the main thread. */
	static <T> FutureSupplier<T> bounded(FutureSupplier<T> stage, long ms) {
		if (stage.isDone()) return stage;
		Promise<T> result = new Promise<>();
		Handler main = new Handler(Looper.getMainLooper());
		Runnable late = () -> {
			if (!result.completeExceptionally(new java.util.concurrent.TimeoutException("stage hangs"))) return;
			PhoneAppsJournal.record("adb_stage", Map.of("result", "hangs", "duration_ms", ms));
			Thread stop = new Thread(stage::cancel, "fermatax-adb-stop");
			stop.setDaemon(true);
			stop.start();
		};
		main.postDelayed(late, ms);
		stage.onCompletion((r, err) -> {
			main.removeCallbacks(late);
			result.complete(r, err);
		});
		return result;
	}

	private static FutureSupplier<Integer> lookForPort(Context ctx, long timeoutMs) {
		return bounded(begin(() -> portFinder.apply(ctx, timeoutMs)), timeoutMs + LATE_MS);
	}

	private static FutureSupplier<Void> run(Context ctx, int port, String command) {
		return bounded(begin(() -> runner.run(ctx, port, command)), RUN_TIMEOUT_MS + LATE_MS);
	}

	/** Thrown inside the callback of the stage before, an exception would be swallowed there and the start never end. */
	private static <T> FutureSupplier<T> begin(java.util.function.Supplier<FutureSupplier<T>> stage) {
		try {
			return stage.get();
		} catch (RuntimeException e) {
			return Completed.failed(e);
		}
	}

	/** One short ADB session: find the connect port, run the command, close. Cancelled, it begins nothing more. */
	static FutureSupplier<Void> startViaAdb(Context ctx, String command) {
		String start = withGrant(ctx, command);
		Promise<Void> result = new Promise<>();
		findPort(ctx, result).onCompletion((port, err) -> {
			if (err != null) {
				result.complete(null, err);
				return;
			}
			if (result.isDone()) return;
			long t0 = SystemClock.elapsedRealtime();
			run(ctx, port, start).onCompletion((r, runErr) -> {
				boolean refused = (runErr != null) && isRefused(runErr);
				recordCommand(runErr, refused, t0);
				// A refused loopback connection: the port came from a stale mdns cache while adbd listens elsewhere. The
				// command never ran, so one fresh port and one more run do not start anything twice.
				if ((runErr == null) || !refused || !mayReRegister(ctx, "refused", result)) {
					result.complete(r, runErr);
					return;
				}
				reRegisterAndFind(ctx, port).onCompletion((port2, err2) -> {
					if (err2 != null) {
						result.complete(null, err2);
						return;
					}
					if (result.isDone()) return;
					long t1 = SystemClock.elapsedRealtime();
					run(ctx, port2, start).onCompletion((r2, runErr2) -> {
						recordCommand(runErr2, (runErr2 != null) && isRefused(runErr2), t1);
						result.complete(r2, runErr2);
					});
				});
			});
		});
		return result;
	}

	private static void log(String what) {
		try {
			me.aap.fermata.projection.ProjLog.i("XfCarApps", "helper " + what);
		} catch (Throwable ignore) {
			// No Android log in a unit test
		}
	}

	/** The outcome of one command over the loopback connection: the error's class only, never its message. */
	private static void recordCommand(@Nullable Throwable err, boolean refused, long since) {
		long ms = SystemClock.elapsedRealtime() - since;
		PhoneAppsJournal.record("adb_command", (err == null) ? Map.of("result", "ok", "duration_ms", ms)
				: Map.of("result", refused ? "refused" : "failed", "error", err.getClass().getSimpleName(), "duration_ms", ms));
		if (err != null) log("start: the command failed after " + ms + " ms: " + err.getClass().getSimpleName());
	}

	/** Found or not and how long it took; the port number itself is not recorded. */
	private static void recordPort(@Nullable Throwable err, @Nullable Integer port, int stale, String after, long since) {
		String result = (err != null) ? "not_found" : ((port != null) && (port == stale)) ? "stale" : "found";
		PhoneAppsJournal.record("adb_port", Map.of("result", result, "source", after,
				"duration_ms", SystemClock.elapsedRealtime() - since));
	}

	/** Connection refused (not a pairing, TLS or timeout failure) anywhere in the chain. */
	static boolean isRefused(Throwable err) {
		boolean refused = false;
		for (int depth = 0; (err != null) && (depth < 8); depth++, err = err.getCause()) {
			if (err instanceof AdbPairingRequiredException) return false;
			if ((err instanceof java.net.ConnectException)
					|| ((err.getMessage() != null) && err.getMessage().contains("ECONNREFUSED"))) refused = true;
		}
		return refused;
	}

	/**
	 * A stale mdns record (wireless debugging that was already on) shows as a port that never appears: then, once, wireless
	 * debugging is switched off and on again so adbd announces itself, and the port is awaited again.
	 */
	private static FutureSupplier<Integer> findPort(Context ctx, FutureSupplier<?> start) {
		Promise<Integer> result = new Promise<>();
		long t0 = SystemClock.elapsedRealtime();
		lookForPort(ctx, PORT_TIMEOUT_MS).onCompletion((port, err) -> {
			recordPort(err, port, -1, "first_look", t0);
			if (err == null) {
				result.complete(port);
			} else if (!mayReRegister(ctx, "not_found", start)) {
				result.completeExceptionally(err);
			} else {
				reRegisterAndFind(ctx, -1).onCompletion((port2, err2) -> result.complete(port2, err2));
			}
		});
		return result;
	}

	/** Whether the one re-registration of this start may run now; journaled either way, with the trigger and what blocked it ("skip": a key the diagnostics sanitizer keeps). */
	private static boolean mayReRegister(Context ctx, String reason, FutureSupplier<?> start) {
		// (a start given up for a newer one must not switch wireless debugging off under that one)
		String blocker = start.isDone() ? "given_up" : AdbRecoveryJob.reRegisterBlocker(ctx);
		PhoneAppsJournal.record("adb_reregister", (blocker == null) ? Map.of("reason", reason, "result", "started")
				: Map.of("reason", reason, "result", "skipped", "skip", blocker));
		// the journal is on only with Detailed diagnostics: why a start took so long is in every log sent after a drive
		log("start: wireless debugging's port was " + reason + ((blocker == null) ? ", it is announced anew"
				: ", not announced anew: " + blocker));
		return blocker == null;
	}

	/**
	 * The discovery is running before the first write, so mdnsd is up when adbd announces. A port equal to "stale" (the
	 * one just refused) is the system's cache answering before adbd has announced again: one more look after a pause.
	 */
	private static FutureSupplier<Integer> reRegisterAndFind(Context ctx, int stale) {
		Promise<Integer> result = new Promise<>();
		long t0 = SystemClock.elapsedRealtime();
		FutureSupplier<Integer> again = lookForPort(ctx, REREGISTER_TIMEOUT_MS);
		AdbRecoveryJob.reRegisterAdbWifi(ctx);
		again.onCompletion((port, err) -> {
			recordPort(err, port, stale, "reregister", t0);
			if ((err == null) && (port == stale)) {
				new Handler(Looper.getMainLooper()).postDelayed(() -> lookForPort(ctx, REREGISTER_TIMEOUT_MS - 2_000)
						.onCompletion((port2, err2) -> {
							recordPort(err2, port2, stale, "second_look", t0);
							finish(ctx, result, port2, err2, stale);
						}), REREGISTER_GAP_AFTER_MS);
			} else {
				finish(ctx, result, port, err, stale);
			}
		});
		return result;
	}

	private static void finish(Context ctx, Promise<Integer> result, Integer port, Throwable err, int stale) {
		Throwable failure = (err != null) ? err : (port == stale) ? new java.util.concurrent.TimeoutException("stale port") : null;
		if (failure != null) AdbRecoveryJob.reRegisterFailed(ctx);
		result.complete(failure == null ? port : null, failure);
	}
}
