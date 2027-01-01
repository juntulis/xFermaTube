package me.app.fermatax.auto.carapps.adb;

import android.Manifest;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import androidx.annotation.Nullable;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ObjIntConsumer;

import me.aap.fermata.projection.CarLinkState;
import me.aap.fermata.ui.carapps.CarAppsFeature;
import me.aap.utils.log.Log;
import me.app.fermatax.auto.carapps.CarDisplayClient;
import me.app.fermatax.auto.carapps.PhoneAppsJournal;

import me.app.fermatax.auto.carapps.ServerStarter;

import me.app.fermatax.auto.carapps.adb.AdbRecoveryPolicy.Action;

import static me.app.fermatax.auto.carapps.adb.AdbRecoveryPolicy.next;

/**
 * Starts the server again after a reboot or an app update, on a phone without root: once the phone is on Wi-Fi (metered
 * or not: the command only runs over loopback) it asks CarDisplayClient to start it, which switches wireless debugging
 * on for the command and hands it back.
 * The start itself stays in CarDisplayClient, so a car session and this job can only ever run one command between them.
 * No permission is requested; WRITE_SECURE_SETTINGS was granted by the pairing.
 */
public class AdbRecoveryJob extends JobService {
	public static final int JOB_ID = 0x4ad9;
	/** Holds the user's adb_wifi_enabled while we have changed it; written before the setting, removed after the restore. */
	public static final String PREF_RESTORE = "CAR_APPS_ADB_WIFI_RESTORE";
	public static final String PREF_TRIES = "CAR_APPS_ADB_RECOVERY_TRIES";
	/** Set by the one re-registration of a start, removed with the marker when the start gives the setting back. */
	static final String PREF_REREGISTERED = "CAR_APPS_ADB_WIFI_REREGISTERED";
	private static final String ADB_WIFI = "adb_wifi_enabled";
	private static final String ADB_ENABLED = "adb_enabled";
	private static final int MAX_TRIES = 3;
	/** Four attempts of 12 s port wait plus the 15 s ADB watchdog, and the 7 s of backoff: plus one 10 s re-registration: under 2.5 minutes, a job may run 10. */
	private static final long RUN_TIMEOUT_MS = 150_000;

	public static volatile Function<Context, Object> wifiNetwork = AdbRecoveryJob::currentWifi;
	public static volatile Predicate<Context> wifiCheck = c -> wifiNetwork.apply(c) != null;
	/**
	 * The Wi-Fi network on which Android switched wireless debugging off again right after the app turned it on: one it
	 * does not trust yet, where it shows its own dialog. Not written again there, so no start or retry shows it twice.
	 * shortcut: kept in memory per connection, so a reconnect or a new process may show the dialog once more.
	 */
	public static volatile Object refusedWifi;
	static volatile AdbWifiWriter adbWifiWriter = AdbRecoveryJob::putAdbWifi;
	public static volatile ObjIntConsumer<Context> usbDebuggingWriter = AdbRecoveryJob::putAdbEnabled;

	/** Writes adb_wifi_enabled; false when Android did not store it (Settings.Global.putInt's result). */
	interface AdbWifiWriter {
		boolean write(Context ctx, int value);
	}

	/**
	 * The marker and the setting are shared by the starts (CarDisplayClient), this job and the keep-alive, all in this
	 * process: enable, restore and the keep-alive's begin and end take this lock, so no one gives the setting back while
	 * another still needs it on. Held only for a settings read or write and a preferences commit (as these ran on the
	 * main thread before), never across a wait or a call into CarDisplayClient's monitor.
	 */
	private static final Object SETTING_LOCK = new Object();
	/** Keep-alive connections in progress; while there is one, it (not a restore elsewhere) gives the setting back. */
	private static int keepAliveUsers;
	/** The car's cable (cableBegins, cableRuns) is one of keepAliveUsers now. */
	private static boolean cableHolds;
	/** After the cable: its going changes the USB mode once more, about a second later. */
	static final long CABLE_RELEASE_MS = 15_000;
	private static Handler cableHandler;
	/** Changes with each call about the cable: a delayed release runs only for its own cableEnds. */
	private static int cableTurn;
	/** Changes with each re-registration and each give-back: a delayed "on again" runs only for its own re-registration. */
	private static int reRegistration;

	private Run run;

	@Override
	public boolean onStartJob(JobParameters params) {
		run = start(getApplicationContext(), retry -> jobFinished(params, retry)); // finish is always posted
		return run != null;
	}

	@Override
	public boolean onStopJob(JobParameters params) {
		PhoneAppsJournal.record("recovery_job", Map.of("state", "stopped", "reason", "constraint_lost"));
		if (run != null) run.cancel();
		return true; // the constraint was lost: run again when it is back
	}

	/** Only for a paired phone without usable root, with Phone Apps on; root phones start it through su instead. */
	public static void schedule(Context ctx) {
		if (!eligible()) return;
		try {
			JobScheduler js = ctx.getSystemService(JobScheduler.class);
			if ((js == null) || (js.getPendingJob(JOB_ID) != null)) {
				PhoneAppsJournal.record("recovery_job", Map.of("state", "pending"));
				return;
			}
			// the very network hasWifi() looks for, else a job could run on another network and be spent; a home Wi-Fi
			// flagged metered counts too, since nothing leaves the phone
			NetworkRequest wifi = new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build();
			int result = js.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(ctx, AdbRecoveryJob.class))
					.setRequiredNetwork(wifi).build());
			if (result != JobScheduler.RESULT_SUCCESS) {
				// refused without an exception (too many jobs, or the app is restricted); the next trigger asks again
				Log.e("Cannot schedule the ADB recovery: ", result);
				PhoneAppsJournal.record("recovery_job", Map.of("state", "schedule_failed", "error", "result_" + result));
				return;
			}
			PhoneAppsJournal.record("recovery_job", Map.of("state", "scheduled", "reason", "wifi_network"));
		} catch (Throwable t) {
			Log.e(t, "Cannot schedule the ADB recovery");
			PhoneAppsJournal.record("recovery_job", Map.of("state", "schedule_failed", "error", t.getClass().getSimpleName()));
		}
	}

	/**
	 * At app start: a process restart has no boot or update broadcast, so queue the job here too when the helper is
	 * paired, not running or starting, and no job is queued yet. A server that still runs is taken back by the job's
	 * start (a ping), so the job costs nothing then.
	 */
	public static void scheduleAtAppStart(Context ctx) {
		if (!eligible()) return;
		AdbKeepAliveJob.schedule(ctx); // the daily check that the phone still accepts the key, also while the server runs
		CarDisplayClient.State s = CarDisplayClient.get().state();
		if ((s == CarDisplayClient.State.READY) || (s == CarDisplayClient.State.STARTING)
				|| (s == CarDisplayClient.State.RETRYING) || isPending(ctx)) {
			return;
		}
		PhoneAppsJournal.record("recovery_job", Map.of("state", "queue", "trigger", "app_start"));
		schedule(ctx);
	}

	/** True while the job is queued (waiting for Wi-Fi) or running. */
	public static boolean isPending(Context ctx) {
		try {
			JobScheduler js = ctx.getSystemService(JobScheduler.class);
			return (js != null) && (js.getPendingJob(JOB_ID) != null);
		} catch (Throwable t) {
			Log.e(t, "Cannot read the ADB recovery job");
			return false;
		}
	}

	/** Phone Apps was turned off: a queued job would start the server again, the keep-alive switch debugging on. */
	public static void cancel(Context ctx) {
		try {
			JobScheduler js = ctx.getSystemService(JobScheduler.class);
			if (js != null) js.cancel(JOB_ID);
		} catch (Throwable t) {
			Log.e(t, "Cannot cancel the ADB recovery");
		}
		AdbKeepAliveJob.cancel(ctx);
	}

	public static boolean eligible() {
		return CarAppsFeature.isEnabled() && ServerStarter.choose(CarAppsFeature.state(), CarAppsFeature.isAdbPaired(), Build.VERSION.SDK_INT)
				== ServerStarter.Channel.ADB;
	}

	/** Null when there is nothing for the job to do; else finish gets true (try again later) or false, exactly once. */
	@Nullable
	public static Run start(Context ctx, Consumer<Boolean> finish) {
		Context app = ctx.getApplicationContext();
		CarDisplayClient client = CarDisplayClient.get();
		if (!eligible()) {
			PhoneAppsJournal.record("recovery_job", Map.of("state", "skipped", "reason", "not_eligible"));
			return null;
		}
		Action action = action(app, client);
		if (action == Action.RESTORE_ADB_SETTING) {
			restoreAdbWifi(app);
			action = action(app, client);
		}
		boolean runs = (action == Action.ENABLE_ADB) || (action == Action.CONNECT);
		PhoneAppsJournal.record("recovery_job", runs
				? Map.of("state", "ran", "attempt", prefs(app).getInt(PREF_TRIES, 0) + 1, "result", action.name().toLowerCase(java.util.Locale.ROOT))
				: Map.of("state", "skipped", "reason", action.name().toLowerCase(java.util.Locale.ROOT)));
		return runs ? new Run(app, client, finish) : null;
	}

	private static Action action(Context app, CarDisplayClient client) {
		CarDisplayClient.State state = client.state();
		// from its first command to its end (also between two retries) a start owns the marker and gives the setting back
		boolean starting = (state == CarDisplayClient.State.STARTING) || (state == CarDisplayClient.State.RETRYING);
		// a keep-alive connecting now owns the marker as well: it is no leftover of a killed run
		boolean pending = prefs(app).contains(PREF_RESTORE) && !starting && !keepAliveActive();
		return next(true, state == CarDisplayClient.State.READY, hasWifi(app), adbWifiOn(app), canWriteSecure(app), pending);
	}

	/** Waits for the outcome of the one start in flight; the retries stay the client's. */
	public static final class Run {
		private final Context app;
		private final CarDisplayClient client;
		private final Consumer<Boolean> finish;
		private final SharedPreferences prefs;
		private final Handler handler = new Handler(Looper.getMainLooper());
		private final AtomicBoolean done = new AtomicBoolean();
		private final Consumer<CarDisplayClient.State> listener = this::onState;
		private final Runnable timeout = () -> fail("timeout");

		private Run(Context app, CarDisplayClient client, Consumer<Boolean> finish) {
			this.app = app;
			this.client = client;
			this.finish = finish;
			this.prefs = prefs(app);
			client.addStateListener(listener);
			handler.postDelayed(timeout, RUN_TIMEOUT_MS);
			client.ensureRunning(app, "recovery_job");
		}

		public void cancel() {
			if (done.compareAndSet(false, true)) detach();
		}

		private void detach() {
			client.removeStateListener(listener);
			handler.removeCallbacks(timeout);
		}

		/** Posted: the outcome can be known inside the constructor, before onStartJob has returned true. */
		private void finish(boolean retry) {
			handler.post(() -> finish.accept(retry));
		}

		private void onState(CarDisplayClient.State state) {
			if (state == CarDisplayClient.State.READY) {
				if (!done.compareAndSet(false, true)) return;
				detach();
				prefs.edit().putInt(PREF_TRIES, 0).apply();
				PhoneAppsJournal.record("recovery_job", Map.of("state", "finished", "result", "ready"));
				finish(false);
			} else if (state == CarDisplayClient.State.FAILED) {
				fail("failed");
			}
		}

		/** A revoked authorization has already cleared the pairing (and the client is FAILED): do not try again. */
		private void fail(String why) {
			if (!done.compareAndSet(false, true)) return;
			detach();
			int tries = prefs.getInt(PREF_TRIES, 0) + 1;
			boolean retry = CarAppsFeature.isAdbPaired() && (tries < MAX_TRIES);
			prefs.edit().putInt(PREF_TRIES, retry ? tries : 0).apply();
			PhoneAppsJournal.record("recovery_job", Map.of("state", "finished", "result", why, "attempt", tries, "retry", retry));
			// the job gives up (tries used up, or the pairing is gone): nothing starts it by itself any more, so the
			// phone says so, once. A READY clears it; one that came in just now (a timeout racing the start) skips it.
			if (!retry && (client.state() != CarDisplayClient.State.READY)) AdbRecoveryNotice.post(app);
			finish(retry);
		}
	}

	/**
	 * Called by the start, inside its single-flight guard. Turns wireless debugging on when the user left it off and the
	 * app may. The marker (the user's value) is on disk before the setting changes, so a kill in between is repaired by
	 * the next startup.
	 */
	public static boolean enableAdbWifi(Context ctx) {
		synchronized (SETTING_LOCK) {
			if (!cableHolds && CarLinkState.USB.equals(CarLinkState.transport())) {
				// Phone Apps was turned on or paired only under the cable session: held like any other, until USB is over
				cableRuns(ctx);
				cableEnds(ctx);
			}
			SharedPreferences prefs = prefs(ctx);
			boolean on = adbWifiOn(ctx);
			if (next(true, false, hasWifi(ctx), on, canWriteSecure(ctx), false) != Action.ENABLE_ADB) return false;
			// A marker already there belongs to this start (an earlier try) or to a keep-alive: its value is the user's, so
			// after a network change or a toggle in between only the setting is switched on again.
			boolean owned = prefs.contains(PREF_RESTORE);
			// without the user's value on disk a kill would leave the setting on for good: then it is not switched on
			if (!owned && !prefs.edit().putInt(PREF_RESTORE, on ? 1 : 0).commit()) {
				Log.e("Cannot save the wireless debugging setting, not switching it on");
				recordAdbWifi("enable", on ? 1 : 0, 1, "failed", "marker_not_saved");
				prefs.edit().remove(PREF_RESTORE).commit(); // in memory it may be there: no restore for a value never written
				return false;
			}
			String failure = writeAdbWifi(ctx, 1);
			if (failure == null) {
				recordAdbWifi("enable", on ? 1 : 0, 1, "written");
				return true;
			}
			Log.e("Wireless debugging was not switched on");
			recordAdbWifi("enable", on ? 1 : 0, 1, "failed", failure);
			if (!owned) prefs.edit().remove(PREF_RESTORE).remove(PREF_REREGISTERED).commit();
			return false;
		}
	}

	/** adb_wifi_enabled before and after each write of the app; the user's value is the marker until it is given back. */
	private static void recordAdbWifi(String state, int from, int to, String result) {
		PhoneAppsJournal.record("adb_wifi", Map.of("state", state, "from", from, "to", to, "result", result));
	}

	/** As above, with the kind of failure (never a message). */
	private static void recordAdbWifi(String state, int from, int to, String result, String reason) {
		PhoneAppsJournal.record("adb_wifi", Map.of("state", state, "from", from, "to", to, "result", result,
				"reason", reason));
	}

	/** A keep-alive connection begins; call before it may switch the setting on. */
	static void keepAliveBegins() {
		synchronized (SETTING_LOCK) {
			keepAliveUsers++;
		}
	}

	/**
	 * A keep-alive connection ended (whatever its result). The last one gives the user's value back, also one a start left
	 * to it while it was connecting, unless a start still owns the setting (it gives it back at its own end). That is
	 * asked here, under the lock: a start that ends calls restoreAdbWifi after it stopped owning the setting, so either it
	 * finds no keep-alive any more and restores, or the keep-alive finds the start gone and restores. Never throws; the
	 * count is released first.
	 */
	static void keepAliveEnds(Context ctx, BooleanSupplier startOwnsSetting) {
		synchronized (SETTING_LOCK) {
			if (keepAliveUsers > 0) keepAliveUsers--;
			try {
				if ((keepAliveUsers == 0) && !startOwnsSetting.getAsBoolean()) restoreAdbWifi(ctx);
			} catch (RuntimeException e) {
				Log.e(e, "Cannot give wireless debugging back after the keep-alive");
				PhoneAppsJournal.record("adb_wifi", Map.of("state", "restore", "result", "failed",
						"reason", e.getClass().getSimpleName()));
			}
		}
	}

	/**
	 * The phone changes from Wi-Fi to the car's cable. Each change of the USB mode on the way (another mode, the car's
	 * accessory mode, none) restarts adbd, and with it goes the server, whatever wireless debugging is set to. With that on
	 * from before, no start came through for a whole cable session; switched on during the session, it had the server up
	 * in 7 s (Taycan, 2026-12-22). So the user's value, usually off, comes back now, also when the end of the last cable
	 * still held it or a start is under way (its adbd is about to go); nothing is written until the session runs
	 * (cableRuns), and the start then switches it on anew.
	 */
	public static void cableBegins(Context ctx) {
		if (!eligible()) return;
		synchronized (SETTING_LOCK) {
			cableOver(ctx);
			restoreAdbWifi(ctx);
			cableRuns(ctx);
		}
	}

	/**
	 * The car's cable session runs: until cableEnds or cableOver wireless debugging is only switched on, never off. Off
	 * and on again under a session broke it off twice (Taycan, 2026-12-22, 12 s after its start, as the port was not found).
	 */
	public static void cableRuns(Context ctx) {
		if (!eligible()) return;
		synchronized (SETTING_LOCK) {
			cableTurn++;
			if (cableHolds) return;
			cableHolds = true;
			keepAliveBegins();
		}
	}

	/** As cableEnds, but at once: a Wi-Fi session runs, whose start may have wireless debugging announced anew again. */
	public static void cableOver(Context ctx) {
		synchronized (SETTING_LOCK) {
			if (!cableHolds) return;
			cableTurn++;
			cableHolds = false;
			keepAliveEnds(ctx, AdbKeepAliveJob.startOwnsSetting);
		}
	}

	/** No cable session any more: the user's value comes back a little later. Nothing without a cableBegins or cableRuns. */
	public static void cableEnds(Context ctx) {
		synchronized (SETTING_LOCK) {
			if (!cableHolds) return;
			int own = ++cableTurn;
			if (cableHandler == null) cableHandler = new Handler(Looper.getMainLooper());
			cableHandler.postDelayed(() -> cableRelease(ctx, own), CABLE_RELEASE_MS);
		}
	}

	private static void cableRelease(Context ctx, int own) {
		synchronized (SETTING_LOCK) {
			if (!cableHolds || (own != cableTurn)) return;
			// the car took the cable again by itself: not under its session
			if (CarLinkState.USB.equals(CarLinkState.transport())) {
				cableHandler.postDelayed(() -> cableRelease(ctx, own), CABLE_RELEASE_MS);
				return;
			}
			cableHolds = false;
		}
		keepAliveEnds(ctx, AdbKeepAliveJob.startOwnsSetting);
	}

	/** For the log, after the USB mode changed: whether wireless debugging was on over it (see cableBegins). */
	public static String cableHoldState(Context ctx) {
		synchronized (SETTING_LOCK) {
			return !cableHolds ? "" : adbWifiOn(ctx) ? " (wireless debugging on)" : " (wireless debugging off)";
		}
	}

	/** Null when Android stored the value, else the kind of failure (never a message). */
	@Nullable
	private static String writeAdbWifi(Context ctx, int value) {
		try {
			return adbWifiWriter.write(ctx, value) ? null : "not_written";
		} catch (RuntimeException e) {
			Log.e(e, "Cannot write wireless debugging");
			return e.getClass().getSimpleName();
		}
	}

	/** A keep-alive is connecting: the marker is not a leftover, and the setting stays on until it ends. */
	public static boolean keepAliveActive() {
		synchronized (SETTING_LOCK) {
			return keepAliveUsers > 0;
		}
	}

	/** adbd needs a moment to stop before it is switched on again, else the settings observer sees one change at most. */
	static final long REREGISTER_GAP_MS = 1_500;

	/**
	 * Wireless debugging that is on, whose connect service nobody finds or whose port refuses: Android stops mdnsd while
	 * no one uses it and adbd may have announced itself to the old one, also right after the app switched it on. Once per
	 * start (all its retries), only where the app may write it and Wi-Fi is there, and not during a car's cable session.
	 * Null when allowed, else why not.
	 */
	@Nullable
	public static String reRegisterBlocker(Context ctx) {
		if (cableHasThePhone()) return "cable";
		if (!adbWifiOn(ctx)) return "setting_off";
		if (prefs(ctx).contains(PREF_REREGISTERED)) return "once_per_start";
		if (!canWriteSecure(ctx)) return "no_permission";
		return hasWifi(ctx) ? null : "no_wifi";
	}

	/** adbd is part of the USB mode the car holds the phone by: stopped for a moment, it could take the car's session along. */
	private static boolean cableHasThePhone() {
		synchronized (SETTING_LOCK) {
			return cableHolds || CarLinkState.USB.equals(CarLinkState.transport());
		}
	}

	public static boolean canReRegisterAdbWifi(Context ctx) {
		return reRegisterBlocker(ctx) == null;
	}

	/**
	 * Switches wireless debugging off and, after a short gap, on again so adbd announces itself anew. The marker holds the
	 * user's value before the first write (their 1, or the one this start already saved, left as it is), so the usual
	 * restore (or the repair after a kill) ends on their value. Call only after canReRegisterAdbWifi.
	 */
	public static void reRegisterAdbWifi(Context ctx) {
		SharedPreferences prefs = prefs(ctx);
		int own;
		synchronized (SETTING_LOCK) {
			if (cableHasThePhone()) { // it came since the caller asked
				recordAdbWifi("reregister_off", 1, 0, "failed", "cable");
				return;
			}
			boolean owned = prefs.contains(PREF_RESTORE);
			SharedPreferences.Editor once = prefs.edit().putBoolean(PREF_REREGISTERED, true);
			if (!owned) once.putInt(PREF_RESTORE, 1);
			if (!once.commit()) {
				// without the user's value on disk a kill between off and on would leave it off: nothing is switched
				Log.e("Cannot save the wireless debugging setting, not restarting it");
				recordAdbWifi("reregister_off", 1, 0, "failed", "marker_not_saved");
				if (!owned) prefs.edit().remove(PREF_RESTORE).remove(PREF_REREGISTERED).commit();
				return;
			}
			String failure = writeAdbWifi(ctx, 0);
			if (failure != null) {
				recordAdbWifi("reregister_off", 1, 0, "failed", failure);
				// still on (the write did not happen): a marker of this call only would give back what is there
				if (!owned) prefs.edit().remove(PREF_RESTORE).remove(PREF_REREGISTERED).commit();
				return;
			}
			recordAdbWifi("reregister_off", 1, 0, "written");
			own = ++reRegistration;
		}
		new Handler(Looper.getMainLooper()).postDelayed(() -> {
			synchronized (SETTING_LOCK) {
				// the start ended inside the gap and gave the user's value back (or another re-registration took over):
				// a 1 now would overwrite their value with no marker left to give it back
				if ((own != reRegistration) || !prefs.contains(PREF_RESTORE)) return;
				String failure = writeAdbWifi(ctx, 1);
				// failed: the marker stays and still gives the user's value back
				if (failure == null) recordAdbWifi("reregister_on", 0, 1, "written");
				else recordAdbWifi("reregister_on", 0, 1, "failed", failure);
			}
		}, REREGISTER_GAP_MS);
	}

	/**
	 * The port was still not found after re-registering. If Android turned wireless debugging off on this Wi-Fi it refused
	 * it: remember that (no retry shows its dialog again) and drop the marker, else the restore would ask for it once more.
	 */
	public static void reRegisterFailed(Context ctx) {
		boolean refused = refusedOnThisWifi(ctx);
		PhoneAppsJournal.record("adb_reregister", Map.of("result", "no_port", "reason", refused ? "refused_wifi" : "unknown"));
		if (!refused) return;
		synchronized (SETTING_LOCK) {
			reRegistration++;
			clearMarker(prefs(ctx));
		}
	}

	/** Removes the marker; a failed commit is tried once more, else logged (a stale value on disk could be given back later). */
	private static void clearMarker(SharedPreferences prefs) {
		if (prefs.edit().remove(PREF_RESTORE).remove(PREF_REREGISTERED).commit()) return;
		if (prefs.edit().remove(PREF_RESTORE).remove(PREF_REREGISTERED).commit()) return;
		Log.e("Cannot remove the wireless debugging marker");
		PhoneAppsJournal.record("adb_wifi", Map.of("state", "marker_clear", "result", "failed"));
	}

	/**
	 * For a start that switched wireless debugging on and then failed: still on Wi-Fi with the setting off again means
	 * Android refused it on this network (and showed its own dialog). Remembers that network and returns true.
	 */
	public static boolean refusedOnThisWifi(Context ctx) {
		Object net = wifiNetwork.apply(ctx);
		if ((net == null) || adbWifiOn(ctx)) return false;
		refusedWifi = net;
		return true;
	}

	/**
	 * Turns USB debugging on when it is off (or unreadable) and the app may. It is never turned off again, by design: with
	 * it on, adbd outlives wireless debugging, so the server started over ADB is not killed when that is switched off or the
	 * phone leaves Wi-Fi. Never throws. shortcut: on Android 17 adb_enabled may read as off while adbd runs, so this can
	 * write 1 again; harmless, and reading init.svc.adbd (adbRunning) would need a hidden-API call the app does not make.
	 */
	public static void ensureUsbDebugging(Context ctx) {
		if (!canWriteSecure(ctx)) {
			PhoneAppsJournal.record("usb_debugging", Map.of("result", "no_permission"));
			return;
		}
		try {
			if (Settings.Global.getInt(ctx.getContentResolver(), ADB_ENABLED, -1) == 1) return; // on: nothing to note
			usbDebuggingWriter.accept(ctx, 1);
			PhoneAppsJournal.record("usb_debugging", Map.of("result", "written"));
		} catch (RuntimeException e) {
			Log.e(e, "Cannot switch USB debugging on");
			PhoneAppsJournal.record("usb_debugging", Map.of("result", "failed", "error", e.getClass().getSimpleName()));
		}
	}

	/**
	 * Gives the user's value back and only then removes the marker; with the write refused or not stored the marker
	 * stays. While a keep-alive connects it is left to the keep-alive's end (keepAliveEnds).
	 */
	public static void restoreAdbWifi(Context ctx) {
		synchronized (SETTING_LOCK) {
			SharedPreferences prefs = prefs(ctx);
			if (!prefs.contains(PREF_RESTORE) || !canWriteSecure(ctx)) return;
			int from = adbWifiOn(ctx) ? 1 : 0;
			int to = prefs.getInt(PREF_RESTORE, 0);
			if (keepAliveUsers > 0) {
				recordAdbWifi("restore", from, to, "deferred", "keep_alive");
				return;
			}
			String failure = writeAdbWifi(ctx, to);
			if (failure != null) {
				Log.e("Wireless debugging was not restored");
				recordAdbWifi("restore", from, to, "failed", failure);
				return;
			}
			recordAdbWifi("restore", from, to, "written");
			reRegistration++; // a re-registration's delayed "on again" must not undo this
			clearMarker(prefs);
		}
	}

	/** A network where Android refused wireless debugging counts as none, until the user allows it there. */
	public static boolean hasWifi(Context ctx) {
		if (!wifiCheck.test(ctx)) return false;
		Object refused = refusedWifi;
		return (refused == null) || adbWifiOn(ctx) || !refused.equals(wifiNetwork.apply(ctx));
	}

	private static SharedPreferences prefs(Context ctx) {
		return ctx.getSharedPreferences("fermata", Context.MODE_PRIVATE);
	}

	static boolean canWriteSecure(Context ctx) {
		return ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
	}

	static boolean adbWifiOn(Context ctx) {
		return Settings.Global.getInt(ctx.getContentResolver(), ADB_WIFI, 0) == 1;
	}

	static boolean putAdbWifi(Context ctx, int value) {
		return Settings.Global.putInt(ctx.getContentResolver(), ADB_WIFI, value);
	}

	/** The only writer of adb_enabled, and only ever called with 1. */
	static void putAdbEnabled(Context ctx, int value) {
		Settings.Global.putInt(ctx.getContentResolver(), ADB_ENABLED, value);
	}

	/** Wireless debugging needs a Wi-Fi connection, so only Wi-Fi counts; a VPN on top must not hide it. */
	@SuppressWarnings("deprecation")
	@Nullable
	private static Network currentWifi(Context ctx) {
		ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
		if (cm == null) return null;
		for (Network n : cm.getAllNetworks()) {
			NetworkCapabilities caps = cm.getNetworkCapabilities(n);
			if ((caps != null) && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return n;
		}
		return null;
	}
}
