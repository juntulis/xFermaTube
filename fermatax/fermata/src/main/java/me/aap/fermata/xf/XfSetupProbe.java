package me.aap.fermata.xf;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.provider.Settings;

import androidx.core.app.NotificationManagerCompat;

import java.io.File;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import me.aap.fermata.BuildConfig;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.fermata.ui.carapps.CarAppsFeature;
import me.aap.fermata.ui.carapps.PhoneAppsStatus;
import me.aap.fermata.ui.control.PhoneReadiness;
import me.aap.utils.log.Log;

/**
 * Reads the live state behind the car setup checklist ({@link XfSetupWizard}) and keeps its few stored answers: the
 * guided mode's per-row skips, the driver's word for Android Auto's Unknown sources, and what the guided setup last
 * saw (so it opens again only when a required row newly turns red). Main thread; every read is cheap.
 */
public final class XfSetupProbe {
	private static final String PREFS = "xf_setup";
	private static final String SKIPS = "skips";
	private static final String AA_SOURCES = "aa_sources_confirmed";
	private static final String SHOWN = "guided_shown";
	private static final String RED = "red_required";

	private XfSetupProbe() {
	}

	/** The checklist is offered here: the xFermaTube Auto build, on the phone. */
	public static boolean offered(boolean carActivity) {
		return XfConfig.YOUTUBE_ONLY && BuildConfig.AUTO && !carActivity;
	}

	public static XfSetupWizard.Snapshot snapshot(Context ctx) {
		XfSetupWizard.Snapshot s = new XfSetupWizard.Snapshot();
		s.projectionAvailable = XfCarMode.available(ctx);
		s.projection = s.projectionAvailable && XfCarMode.isProjection(ctx);
		s.androidAutoOn = XfCarMode.isAndroidAutoOn(ctx);
		if (s.projection) {
			s.wireless = XfCarMode.isWireless(ctx);
			s.wirelessPermissions = XfCarMode.missingWirelessPermissions(ctx).isEmpty();
		} else {
			s.install = XfInstallFix.verdict(ctx);
			s.installFixAvailable = XfInstallFix.available(ctx);
		}
		s.aaSourcesConfirmed = prefs(ctx).getBoolean(AA_SOURCES, false);

		CarAppsFeature.Backend b = CarAppsFeature.backend();
		if (BuildConfig.AUTO && (b != null) && CarAppsFeature.isSupported() && CarAppsFeature.isEnabled()) {
			s.phoneApps = PhoneAppsStatus.current();
			// LocalAdb keeps the pairing identity here (files/adb/identity): gone, the next start asks for a new pairing
			s.adbKeyPresent = new File(new File(ctx.getFilesDir(), "adb"), "identity").isFile();
			s.developerOptions = global(ctx, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED);
			s.usbDebugging = global(ctx, Settings.Global.ADB_ENABLED);
			s.writeSecureSettings = granted(ctx, Manifest.permission.WRITE_SECURE_SETTINGS);
			try {
				s.helperRunning = b.serverRunning();
				s.helperStarting = !s.helperRunning && b.serverStarting();
				s.helperFailure = b.failureReason();
				s.recoveryPending = b.recoveryPending(ctx);
			} catch (RuntimeException ex) {
				Log.e(ex, "Car setup: helper state unreadable");
			}
		}
		try {
			s.notificationsEnabled = NotificationManagerCompat.from(ctx).areNotificationsEnabled();
		} catch (RuntimeException ex) {
			s.notificationsEnabled = false;
		}
		s.notificationAccess = PhoneReadiness.hasNotificationListenerCheck(ctx);
		// Asked also when on: that forgets an old visit to the listener page
		s.restrictedHint = XfSettingsLinks.restrictedSettingsHintDue(ctx) && !s.notificationAccess;
		s.coarseLocation = granted(ctx, Manifest.permission.ACCESS_COARSE_LOCATION);
		s.weatherLocation = MainActivityDelegate.xfHasWeatherLocation(ctx);
		s.weatherCity = XfWeatherPlace.hasCity(ctx);
		s.microphone = granted(ctx, Manifest.permission.RECORD_AUDIO);
		if (s.projection) {
			try {
				s.certificates = XfCarCert.entries(ctx).size();
			} catch (RuntimeException ex) {
				s.certificates = 0;
			}
		}
		return s;
	}

	public static List<XfSetupWizard.Row> rows(Context ctx) {
		return XfSetupWizard.rows(snapshot(ctx));
	}

	// ---- Skips ----

	/** The stored skips, minus those whose row has turned green since. */
	public static Set<String> skips(Context ctx, List<XfSetupWizard.Row> rows) {
		Set<String> stored = prefs(ctx).getStringSet(SKIPS, Collections.emptySet());
		Set<String> kept = XfSetupWizard.keepSkips(rows, stored);
		if (kept.size() != stored.size()) prefs(ctx).edit().putStringSet(SKIPS, kept).apply();
		return kept;
	}

	public static void skip(Context ctx, String key) {
		Set<String> s = new LinkedHashSet<>(prefs(ctx).getStringSet(SKIPS, Collections.emptySet()));
		s.add(key);
		prefs(ctx).edit().putStringSet(SKIPS, s).apply();
	}

	public static void confirmAaSources(Context ctx) {
		prefs(ctx).edit().putBoolean(AA_SOURCES, true).apply();
	}

	// ---- Opening at start ----

	/**
	 * True when the guided setup should open at this start (first start, or a required row newly red). When not,
	 * rows that turned green are forgotten, so they open it again if they break later.
	 */
	public static boolean dueAtStart(Context ctx) {
		try {
			SharedPreferences p = prefs(ctx);
			Set<String> redNow = XfSetupWizard.redRequired(rows(ctx));
			Set<String> redBefore = p.getStringSet(RED, Collections.emptySet());
			if (XfSetupWizard.dueAtStart(p.getBoolean(SHOWN, false), redNow, redBefore)) return true;
			Set<String> still = XfSetupWizard.stillRed(redNow, redBefore);
			if (!still.equals(redBefore)) p.edit().putStringSet(RED, still).apply();
			return false;
		} catch (RuntimeException ex) {
			Log.e(ex, "Car setup check at start failed");
			return false;
		}
	}

	/** The guided setup was shown with these rows: what is red now does not open it again. */
	public static void markShown(Context ctx, List<XfSetupWizard.Row> rows) {
		prefs(ctx).edit().putBoolean(SHOWN, true).putStringSet(RED, XfSetupWizard.redRequired(rows)).apply();
	}

	// ---- Report ----

	/**
	 * Copy report: the rows as keys, statuses and short tokens, plus the app and Android version. No Wi-Fi name, IP
	 * or MAC address, Bluetooth name, account or certificate subject (the snapshot holds none of them).
	 */
	public static String report(Context ctx) {
		List<XfSetupWizard.Row> rows = rows(ctx);
		StringBuilder b = new StringBuilder(1024);
		b.append("=== xFermaTube car setup check ===\n");
		b.append("app: xFermaTube ").append(XfConfig.RELEASE).append(" (").append(BuildConfig.VERSION_NAME).append(" / ")
				.append(BuildConfig.VERSION_CODE).append(") flavor=").append(BuildConfig.FLAVOR).append('\n');
		b.append("android: ").append(android.os.Build.VERSION.RELEASE).append(" sdk=")
				.append(android.os.Build.VERSION.SDK_INT).append('\n');
		b.append("device: ").append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL).append('\n');
		me.aap.fermata.diagnostics.android.AndroidDiagnosticsRuntime d =
				me.aap.fermata.diagnostics.android.AndroidDiagnosticsRuntime.get();
		b.append("detailed_diagnostics: ").append(((d != null) && d.isDetailedEnabled()) ? "on" : "off").append('\n');
		b.append(XfSetupWizard.report(rows, skips(ctx, rows)));
		return b.toString();
	}

	// ---- Helpers ----

	private static boolean granted(Context ctx, String permission) {
		return ctx.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
	}

	private static int global(Context ctx, String name) {
		try {
			return Settings.Global.getInt(ctx.getContentResolver(), name, -1);
		} catch (RuntimeException ex) {
			return -1;
		}
	}

	private static SharedPreferences prefs(Context ctx) {
		return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
	}

	/** For tests. */
	static void reset(Context ctx) {
		prefs(ctx).edit().clear().commit();
	}
}
