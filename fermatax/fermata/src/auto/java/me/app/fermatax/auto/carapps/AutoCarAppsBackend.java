package me.app.fermatax.auto.carapps;

import android.content.Context;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import me.aap.fermata.ui.carapps.CarAppsFeature;
import me.aap.fermata.ui.carapps.CarAppsReadinessModel;
import me.aap.fermata.ui.carapps.PhoneAppsGuide;
import me.aap.fermata.ui.carapps.PhoneAppsReasonText;
import me.app.fermatax.auto.carapps.adb.AdbRecoveryNotice;
import me.app.fermatax.auto.carapps.adb.AdbSetupActivity;
import me.aap.utils.async.FutureSupplier;
import me.aap.utils.ui.fragment.ActivityFragment;
import me.app.fermatax.auto.carapps.adb.AdbPairing;
import me.app.fermatax.auto.carapps.adb.AdbRecoveryJob;

/**
 * Android Auto flavor backend for the Car Apps feature.
 */
public final class AutoCarAppsBackend {
	/** Settings rows listening to the server, by their Runnable (the client takes a Consumer). */
	private static final Map<Runnable, Consumer<CarDisplayClient.State>> serverListeners = new ConcurrentHashMap<>();
	private static volatile Context noticeContext;
	private static final Consumer<CarDisplayClient.State> NOTICE_CLEAR = s -> {
		Context c = noticeContext;
		if ((s == CarDisplayClient.State.READY) && (c != null)) AdbRecoveryNotice.cancel(c);
	};

	private AutoCarAppsBackend() {
	}

	public static void install(Context ctx) {
		PhoneAppsJournal.install(new java.io.File(ctx.getFilesDir(), "carapps_journal.txt"));
		// The projection's log lines (already cleaned of names and addresses) go to the app's log too
		me.aap.fermata.projection.ProjLog.setSink((warn, tag, msg) ->
				me.aap.fermata.xf.XfLog.add(warn ? tag + " (!)" : tag, msg));
		CarAppsFeature.setBackend(new CarAppsFeature.Backend() {
			@Override
			public FutureSupplier<Boolean> requestRoot() {
				return RootGrant.request(ctx);
			}

			@Override
			public ActivityFragment createFragment() {
				return new CarAppsFragment();
			}

			@Override
			public int capabilities() {
				CarDisplayClient client = CarDisplayClient.get();
				if (client != null && client.capabilities() != 0) {
					return client.capabilities();
				}
				return CarDisplayClient.savedCapabilities(ctx, CarAppsReadinessModel.CAP_INJECT);
			}

			@Override
			public boolean serverFailed() {
				// offers a new pairing: only where pairing again is the cure (not for Wi-Fi, a timeout or a stale
				// announcement, which a retry or the next Wi-Fi fixes), and not while driving
				CarDisplayClient client = CarDisplayClient.get();
				return (client.state() == CarDisplayClient.State.FAILED)
						&& PhoneAppsReasonText.needsPairing(client.lastFailure())
						&& !me.app.fermatax.auto.CarService.isActive();
			}

			@Override
			public boolean serverStarting() {
				CarDisplayClient.State s = CarDisplayClient.get().state();
				return (s == CarDisplayClient.State.STARTING) || (s == CarDisplayClient.State.RETRYING);
			}

			@Override
			public String failureReason() {
				CarDisplayClient client = CarDisplayClient.get();
				return (client.state() == CarDisplayClient.State.FAILED) ? client.lastFailure() : null;
			}

			@Override
			public int pairingOutcomeText() {
				return AdbPairing.outcomeNotice(AdbPairing.state(), AdbPairing.outcome());
			}

			@Override
			public boolean recoveryPending(Context c) {
				return AdbRecoveryJob.isPending((c != null) ? c : ctx);
			}

			@Override
			public void addServerListener(Runnable listener) {
				if (listener == null) return;
				Consumer<CarDisplayClient.State> l = s -> listener.run();
				if (serverListeners.putIfAbsent(listener, l) == null) CarDisplayClient.get().addStateListener(l);
			}

			@Override
			public void removeServerListener(Runnable listener) {
				Consumer<CarDisplayClient.State> l = (listener == null) ? null : serverListeners.remove(listener);
				if (l != null) CarDisplayClient.get().removeStateListener(l);
			}

			@Override
			public void onAppStart(Context c) {
				AdbRecoveryJob.scheduleAtAppStart((c != null) ? c : ctx);
			}

			/** Off: the job and the server stop; the pairing and USB debugging stay. On: the usual triggers start it. */
			@Override
			public void onEnabledChanged(boolean enabled) {
				PhoneAppsJournal.record("addon_switch", java.util.Map.of("enabled", enabled));
				if (enabled) return;
				AdbRecoveryJob.cancel(ctx);
				AdbRecoveryNotice.cancel(ctx); // "could not start" means nothing once it is off
				CarDisplayClient.get().stop(ctx);
			}

			@Override
			public String report(Context c) {
				return PhoneAppsReport.build(c);
			}

			@Override
			public void clearDiagnostics() {
				PhoneAppsJournal.clearAll();
			}

			@Override
			public boolean serverRunning() {
				return CarDisplayClient.get().state() == CarDisplayClient.State.READY;
			}

			@Override
			public void start(Context c) {
				CarDisplayClient.get().ensureRunning((c != null) ? c : ctx, "settings");
			}

			@Override
			public void openGuide(Context c, PhoneAppsGuide.Page page) {
				Context from = (c != null) ? c : ctx;
				from.startActivity(AdbSetupActivity.intent(from, page));
			}
		});
		AdbPairing.recoveryScheduler = () -> AdbRecoveryJob.schedule(ctx);
		AdbRecoveryJob.restoreAdbWifi(ctx); // a run killed with wireless debugging on left it on
		// running again, however it was started: the "could not start" notice is stale. One listener, also when
		// installed again.
		noticeContext = ctx.getApplicationContext();
		CarDisplayClient.get().removeStateListener(NOTICE_CLEAR);
		CarDisplayClient.get().addStateListener(NOTICE_CLEAR);
	}
}
