package me.aap.fermata.ui.carapps;

import android.os.Build;

import androidx.annotation.Nullable;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import me.aap.fermata.BuildConfig;
import me.aap.utils.async.FutureSupplier;
import me.aap.utils.function.BooleanSupplier;
import me.aap.utils.pref.PreferenceStore;
import me.aap.utils.pref.PreferenceStore.Pref;
import me.aap.utils.ui.fragment.ActivityFragment;

/**
 * Feature gate and state coordinator for Car Apps on Android Auto.
 */
public final class CarAppsFeature {

	public interface Backend {
		FutureSupplier<Boolean> requestRoot();

		ActivityFragment createFragment();

		default int capabilities() {
			return CarAppsReadinessModel.CAP_INJECT;
		}

		/** True when the last start of the server ended in failure. */
		default boolean serverFailed() {
			return false;
		}

		/** The user turned Phone Apps off or on again (Addons catalog); off, a running server is stopped. */
		default void onEnabledChanged(boolean enabled) {
		}

		/** The plain-text Phone Apps report a tester shares; null where there is none. */
		@Nullable
		default String report(android.content.Context ctx) {
			return null;
		}

		/** Clear diagnostic data: drops the Phone Apps event journal. */
		default void clearDiagnostics() {
		}

		/** Opens a Phone Apps guide on the phone. */
		default void openGuide(android.content.Context ctx, PhoneAppsGuide.Page page) {
		}

		/** xFermaTube: true while a server is connected (the car sound and the split screen can use it). */
		default boolean serverRunning() {
			return false;
		}

		/** xFermaTube: starts the server now (Settings), as a car session would. */
		default void start(android.content.Context ctx) {
		}

		/** xFermaTube: a start is in flight (starting, or between two retries). */
		default boolean serverStarting() {
			return false;
		}

		/** xFermaTube: the reason code of the last failed start while the server is failed, else null. Log only. */
		@Nullable
		default String failureReason() {
			return null;
		}

		/** xFermaTube: a recovery start is queued and runs by itself on the next Wi-Fi. */
		default boolean recoveryPending(android.content.Context ctx) {
			return false;
		}

		/** xFermaTube: the phone refused the app's debugging key; the helper may still run, but cannot be started again. */
		default boolean keyRefused(android.content.Context ctx) {
			return false;
		}

		/** xFermaTube: the app may change how long Android remembers a pairing (granted by the pairing). */
		default boolean canKeepPairing(android.content.Context ctx) {
			return false;
		}

		/** xFermaTube: Android does not forget pairings after a week. */
		default boolean keepsPairing(android.content.Context ctx) {
			return false;
		}

		/** xFermaTube: the user's switch for that, never called by the app itself; true when it is now as asked. */
		default boolean keepPairing(android.content.Context ctx, boolean keep) {
			return false;
		}

		/** xFermaTube: when Android forgets the pairing (wall clock), 0 when never or not known. */
		default long pairingEndsAt(android.content.Context ctx) {
			return 0;
		}

		/**
		 * xFermaTube: how the last pairing in this run ended when it did not end well (the grant failed, or the server
		 * did not start): a string resource for the Start now row, 0 when there is nothing to tell.
		 */
		default int pairingOutcomeText() {
			return 0;
		}

		/** xFermaTube: told on every change of the server's state (any thread). */
		default void addServerListener(Runnable listener) {
		}

		default void removeServerListener(Runnable listener) {
		}

		/** xFermaTube: the app process started (after the backend was installed). */
		default void onAppStart(android.content.Context ctx) {
		}
	}

	/** Phone Apps is an addon the user can turn off; on by default, so existing users are unchanged. */
	public static final Pref<BooleanSupplier> PREF_ENABLED = Pref.b("CAR_APPS_ENABLED", true);

	private static volatile RootState state = RootState.ABSENT;
	private static volatile boolean adbPaired;
	private static final List<Runnable> listeners = new CopyOnWriteArrayList<>();
	private static volatile Backend backend;
	private static volatile boolean fullscreen;
	private static volatile boolean enabled = true;

	private CarAppsFeature() {
	}

	/** Also on Android 11-12 without root seen: root may be hidden, and the setup lets the user pick root. */
	public static boolean visible(boolean autoBuild, int sdk, @Nullable RootState s) {
		return autoBuild && (sdk >= 30) && !isBlockedSdk(sdk) && (s != null);
	}

	/** 12L: as uid 1000, which the server needs below 33, am start exits 255, so no app can open. */
	public static boolean isBlockedSdk(int sdk) {
		return sdk == 32;
	}

	/** Android 11–12 need root: the system blocks local IME on untrusted virtual displays. */
	public static boolean adbSupportedSdk(int sdk) {
		return sdk >= 33;
	}

	public static boolean usable(@Nullable RootState s) {
		return s == RootState.GRANTED;
	}

	/** True when the server can be started: turned on, and by root or the paired ADB channel on a supported Android. */
	public static boolean canRun() {
		return enabled && canRun(state, adbPaired, Build.VERSION.SDK_INT);
	}

	public static boolean isEnabled() {
		return enabled;
	}

	/** Restores the switch at startup, before any receiver or job can start a server. */
	public static void restoreEnabled(PreferenceStore store) {
		enabled = store.getBooleanPref(PREF_ENABLED);
	}

	/** Persists the switch; a change is told to the backend (which stops the server when off) and the listeners. */
	public static void setEnabled(PreferenceStore store, boolean value) {
		store.applyBooleanPref(PREF_ENABLED, value);
		syncEnabled(store);
	}

	/** Applies the stored switch, which the Settings page writes itself; a change is told once, as in setEnabled. */
	public static void syncEnabled(PreferenceStore store) {
		boolean value = store.getBooleanPref(PREF_ENABLED);
		if (enabled == value) return;
		enabled = value;
		Backend b = backend;
		if (b != null) b.onEnabledChanged(value);
		notifyListeners();
	}

	public static boolean canRun(@Nullable RootState root, boolean adbPaired, int sdk) {
		return usable(root) || (adbPaired && adbSupportedSdk(sdk));
	}

	public static boolean isAdbPaired() {
		return adbPaired;
	}

	public static void setAdbPaired(boolean paired) {
		if (adbPaired == paired) {
			return;
		}
		adbPaired = paired;
		notifyListeners();
	}

	/** True while the virtual display owns the screen; the top bar is hidden meanwhile. */
	public static boolean isFullscreen() {
		return fullscreen;
	}

	public static void setFullscreen(boolean value) {
		fullscreen = value;
	}

	/** Shown in the dashboard and navigation: supported here and turned on. */
	public static boolean isVisible() {
		return enabled && isSupported();
	}

	/** Supported here, on or off: the Addons catalog lists it so it can be turned on again. */
	public static boolean isSupported() {
		return visible(BuildConfig.AUTO, Build.VERSION.SDK_INT, state());
	}

	public static RootState state() {
		return state;
	}

	public static void setState(@Nullable RootState newState) {
		if (newState == null) {
			newState = RootState.ABSENT;
		}
		if (state == newState) {
			return;
		}
		state = newState;
		notifyListeners();
	}

	private static void notifyListeners() {
		for (Runnable listener : listeners) {
			listener.run();
		}
	}

	public static void addListener(Runnable listener) {
		if (listener != null) {
			listeners.add(listener);
		}
	}

	public static void removeListener(Runnable listener) {
		if (listener != null) {
			listeners.remove(listener);
		}
	}

	public static void setBackend(@Nullable Backend b) {
		backend = b;
	}

	@Nullable
	public static Backend backend() {
		return backend;
	}

	/** True only when a new pairing would cure the last failed start (PhoneAppsReasonText.needsPairing). */
	public static boolean serverFailed() {
		Backend b = backend;
		return (b != null) && b.serverFailed();
	}

	/** Called once from the Application's onCreate, after the backend is installed; nothing without one. */
	public static void onAppStart(android.content.Context ctx) {
		Backend b = backend;
		if (b != null) b.onAppStart(ctx);
	}

	/** Null without Phone Apps (the Mobile flavor installs no backend). */
	@Nullable
	public static String report(android.content.Context ctx) {
		Backend b = backend;
		return (b == null) ? null : b.report(ctx);
	}

	public static void clearDiagnostics() {
		Backend b = backend;
		if (b != null) b.clearDiagnostics();
	}

	public static int capabilities() {
		Backend b = backend;
		if (b != null) {
			return b.capabilities();
		}
		return CarAppsReadinessModel.CAP_INJECT;
	}
}
