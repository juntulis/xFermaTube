package me.app.fermatax.auto.carapps.adb;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import androidx.annotation.Nullable;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.LongSupplier;

import io.github.muntashirakon.adb.AdbPairingRequiredException;
import me.aap.fermata.xf.XfLog;
import me.aap.utils.async.FutureSupplier;
import me.aap.utils.log.Log;
import me.app.fermatax.auto.carapps.CarDisplayClient;
import me.app.fermatax.auto.carapps.PhoneAppsJournal;
import me.app.fermatax.auto.carapps.adb.AdbKeepAlivePolicy.Decision;

/**
 * Keeps the app's ADB key authorized. Android revokes a key when no connection was made with it for
 * adb_allowed_connection_time (7 days unless the user changed it); each successful connection with the key restarts that
 * timer. A helper that runs for a week without a reboot makes no connection, so after the next reboot the key would be
 * gone and the PIN needed again. About once a day, on Wi-Fi, this job makes one short loopback connection with the key
 * (an "echo", then close), unless any connection succeeded in the last 24 h (LocalAdb records each one here).
 * <p>
 * Wireless debugging is handled as AdbRecoveryJob/CarDisplayClient do: switched on only when the app may (the
 * WRITE_SECURE_SETTINGS granted by the pairing), the user's value saved first, and given back as soon as the connection
 * ends, whatever its result. adb_allowed_connection_time is only read, never written: that would weaken the phone.
 */
public class AdbKeepAliveJob extends JobService {
	public static final int JOB_ID = 0x4ada;
	/** Wall clock of the last ADB connection that the phone accepted with our key. */
	public static final String PREF_LAST_OK = "CAR_APPS_ADB_LAST_CONNECTION";
	/** Half a day: with the 24 h skip a connection is made every 24 to 36 h, and a failure is tried again 12 h later. */
	static final long PERIOD_MS = AdbKeepAlivePolicy.DAY_MS / 2;
	static final long FLEX_MS = 4L * 60 * 60 * 1000;
	/** As ServerStarter: wireless debugging just switched on may need several seconds to announce its port. */
	static final long PORT_TIMEOUT_MS = 12_000;
	static final String COMMAND = "echo ok";
	private static final String TAG = "AdbKeepAlive";
	private static final String ALLOWED_TIME = "adb_allowed_connection_time";

	// replaced by the tests: there is no NSD and no loopback adbd on the host
	static volatile BiFunction<Context, Long, FutureSupplier<Integer>> portFinder = AdbConnectPort::find;
	static volatile Function<Context, LocalAdb> adbFactory = LocalAdb::new;
	static volatile LongSupplier clock = System::currentTimeMillis;

	/** Written by onStartJob, read by onStopJob. */
	private volatile Run run;

	@Override
	public boolean onStartJob(JobParameters params) {
		Run r = start(getApplicationContext(), () -> jobFinished(params, false));
		run = r;
		return r != null;
	}

	/** Wi-Fi went away mid-run: the next period tries again, the 7 days leave room for many. */
	@Override
	public boolean onStopJob(JobParameters params) {
		Run r = run;
		if (r != null) r.cancel();
		return false;
	}

	/** Paired, ADB channel (no usable root), Phone Apps on; one periodic job, kept over reboots. */
	public static void schedule(Context ctx) {
		if (!AdbRecoveryJob.eligible()) return;
		try {
			JobScheduler js = ctx.getSystemService(JobScheduler.class);
			if ((js == null) || (js.getPendingJob(JOB_ID) != null)) return;
			// Wi-Fi only, metered or not: wireless debugging needs it and the connection never leaves the phone
			NetworkRequest wifi = new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build();
			int result = js.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(ctx, AdbKeepAliveJob.class))
					.setRequiredNetwork(wifi).setPeriodic(PERIOD_MS, FLEX_MS).setPersisted(true).build());
			if (result != JobScheduler.RESULT_SUCCESS) {
				// refused without an exception (too many jobs, or the app is restricted); the next connection asks again
				Log.e("Cannot schedule the ADB keep-alive: ", result);
				PhoneAppsJournal.record("adb_keep_alive", Map.of("state", "schedule_failed", "error", "result_" + result));
				return;
			}
			PhoneAppsJournal.record("adb_keep_alive", Map.of("state", "scheduled"));
		} catch (Throwable t) {
			Log.e(t, "Cannot schedule the ADB keep-alive");
			PhoneAppsJournal.record("adb_keep_alive", Map.of("state", "schedule_failed", "error", t.getClass().getSimpleName()));
		}
	}

	public static boolean isScheduled(Context ctx) {
		try {
			JobScheduler js = ctx.getSystemService(JobScheduler.class);
			return (js != null) && (js.getPendingJob(JOB_ID) != null);
		} catch (Throwable t) {
			return false;
		}
	}

	public static void cancel(Context ctx) {
		try {
			JobScheduler js = ctx.getSystemService(JobScheduler.class);
			if (js != null) js.cancel(JOB_ID);
		} catch (Throwable t) {
			Log.e(t, "Cannot cancel the ADB keep-alive");
		}
	}

	/**
	 * Called by LocalAdb whenever the phone accepted a connection with our key (helper start, pairing grant, install fix,
	 * this job): that restarted Android's timer. Also makes sure the keep-alive is queued. Never throws.
	 */
	public static void recordConnection(Context ctx) {
		try {
			Context app = ctx.getApplicationContext();
			prefs(app).edit().putLong(PREF_LAST_OK, clock.getAsLong()).apply();
			schedule(app);
		} catch (Throwable t) {
			Log.e(t, "Cannot record the ADB connection");
		}
	}

	public static long lastConnection(Context ctx) {
		return prefs(ctx).getLong(PREF_LAST_OK, 0);
	}

	/** Null when there is nothing to do; else finish runs exactly once, posted to the main thread. */
	@Nullable
	public static Run start(Context ctx, Runnable finish) {
		Context app = ctx.getApplicationContext();
		long now = clock.getAsLong();
		boolean eligible = AdbRecoveryJob.eligible();
		Decision d = AdbKeepAlivePolicy.decide(eligible, now, lastConnection(app), starting(),
				eligible && AdbRecoveryJob.hasWifi(app), eligible && AdbRecoveryJob.adbWifiOn(app),
				AdbRecoveryJob.canWriteSecure(app));
		switch (d) {
			case NOT_ELIGIBLE:
				// unpaired, root, or Phone Apps off: the key is not ours to keep any more; a new pairing queues it again
				log("skipped (not paired)", "skipped", "not_eligible");
				cancel(app);
				return null;
			case RECENT:
				log("skipped (recent)", "skipped", "recent");
				return null;
			case BUSY:
				// the start connects with the same key and records it
				log("skipped (helper starting)", "skipped", "starting");
				return null;
			case WAIT_WIFI:
				failed(app, now, "no_wifi");
				return null;
			case ADB_WIFI_OFF:
				failed(app, now, "wireless_debugging_off");
				return null;
			default:
				return new Run(app, d == Decision.ENABLE_AND_CONNECT, finish);
		}
	}

	/** From the first write of the setting to the end of its command, a start owns the marker and gives it back. */
	private static boolean starting() {
		CarDisplayClient.State s = CarDisplayClient.get().state();
		return (s == CarDisplayClient.State.STARTING) || (s == CarDisplayClient.State.RETRYING);
	}

	/**
	 * A start owns the marker while it starts or retries and while its ADB command is still in flight (it may be READY
	 * before the command returns); each of its ends calls restoreAdbWifi after that. Lock free: asked under the setting lock.
	 */
	static volatile BooleanSupplier startOwnsSetting =
			() -> starting() || CarDisplayClient.get().adbCommandInFlight();

	/** One connection: find the port, run the echo, close; then the setting goes back. */
	public static final class Run {
		private final Context app;
		private final Runnable finish;
		private final Handler handler = new Handler(Looper.getMainLooper());
		private final AtomicBoolean done = new AtomicBoolean();
		private final boolean switchedOn;
		private volatile LocalAdb adb;

		private Run(Context app, boolean enable, Runnable finish) {
			this.app = app;
			this.finish = finish;
			// from here to end() the setting is also this run's: no restore elsewhere switches it off meanwhile
			AdbRecoveryJob.keepAliveBegins();
			boolean on;
			try {
				on = enable && AdbRecoveryJob.enableAdbWifi(app);
			} catch (RuntimeException e) { // end() must still run, it ends the keep-alive's hold on the setting
				switchedOn = false;
				end(reason(e));
				return;
			}
			switchedOn = on;
			try {
				if (enable && !switchedOn && !AdbRecoveryJob.adbWifiOn(app)) {
					end("enable_failed");
					return;
				}
			} catch (RuntimeException e) {
				end(reason(e));
				return;
			}
			FutureSupplier<Integer> port;
			try {
				port = portFinder.apply(app, PORT_TIMEOUT_MS);
			} catch (Throwable t) {
				end(reason(t));
				return;
			}
			port.onCompletion((p, err) -> {
				if (err != null) {
					end((err instanceof TimeoutException) ? "no_port" : reason(err));
					return;
				}
				if (done.get()) return;
				try {
					LocalAdb a = adbFactory.apply(app);
					adb = a;
					if (done.get()) a.close(); // cancelled in between: the run below fails at once
					a.runAndClose(p, COMMAND).onCompletion((r, runErr) -> {
						a.close();
						end((runErr == null) ? null : reason(runErr));
					});
				} catch (Throwable t) {
					end(reason(t));
				}
			});
		}

		/** The job was stopped (Wi-Fi lost, or the system's time limit). */
		public void cancel() {
			LocalAdb a = adb;
			if (a != null) a.close();
			end("stopped");
		}

		/** Null: ok. Exactly once. */
		private void end(@Nullable String failure) {
			if (!done.compareAndSet(false, true)) return;
			try {
				// on a network that does not trust wireless debugging Android switched it off again and asked the user:
				// remember the network, so neither this job nor a start asks again on it
				if (switchedOn && (failure != null) && AdbRecoveryJob.refusedOnThisWifi(app)) failure = "wifi_refused";
			} catch (RuntimeException e) {
				Log.e(e, "Cannot check the Wi-Fi after the ADB keep-alive");
			} finally {
				// always released, else every later restore would wait for this run: a start that still owns the marker
				// gives it back at its own end; else this run does, also when a start ended while it was connecting
				AdbRecoveryJob.keepAliveEnds(app, startOwnsSetting);
			}
			try {
				long now = clock.getAsLong();
				if (failure == null) {
					prefs(app).edit().putLong(PREF_LAST_OK, now).apply();
					log("ok", "ok", null);
				} else {
					failed(app, now, failure);
				}
			} finally {
				handler.post(finish);
			}
		}
	}

	/** The error's kind only: messages can hold addresses and ports. */
	static String reason(Throwable err) {
		Throwable e = err;
		for (int depth = 0; (e != null) && (depth < 8); depth++, e = e.getCause()) {
			if (e instanceof AdbPairingRequiredException) return "pairing_required";
			if (e instanceof java.net.ConnectException) return "refused";
			if (e instanceof TimeoutException) return "timeout";
		}
		return (err == null) ? "unknown" : err.getClass().getSimpleName();
	}

	private static void failed(Context app, long now, String reason) {
		log("failed " + reason, "failed", reason);
		long allowed = allowedMs(app);
		long left = AdbKeepAlivePolicy.remainingMs(now, lastConnection(app), allowed);
		if (!AdbKeepAlivePolicy.warn(left)) return;
		XfLog.w(TAG, (left == 0)
				? "adb keep-alive: no connection for " + AdbKeepAlivePolicy.days(allowed)
				+ " days, Android may have revoked the key (new pairing needed)"
				: "adb keep-alive: under " + (AdbKeepAlivePolicy.days(left) + 1)
				+ " day(s) left before Android may revoke the key");
		PhoneAppsJournal.record("adb_keep_alive", Map.of("state", "expiring", "days_left", AdbKeepAlivePolicy.days(left)));
	}

	/** Read only, never written. 0 means the user disabled the timeout; unreadable counts as Android's default. */
	static long allowedMs(Context ctx) {
		try {
			return Settings.Global.getLong(ctx.getContentResolver(), ALLOWED_TIME, AdbKeepAlivePolicy.DEFAULT_ALLOWED_MS);
		} catch (Throwable t) {
			return AdbKeepAlivePolicy.DEFAULT_ALLOWED_MS;
		}
	}

	private static void log(String line, String result, @Nullable String reason) {
		XfLog.i(TAG, "adb keep-alive: " + line);
		PhoneAppsJournal.record("adb_keep_alive", (reason == null) ? Map.of("result", result)
				: Map.of("result", result, "reason", reason.toLowerCase(Locale.ROOT)));
	}

	private static SharedPreferences prefs(Context ctx) {
		return ctx.getSharedPreferences("fermata", Context.MODE_PRIVATE);
	}
}
