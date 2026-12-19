package me.app.fermatax.auto.carapps.adb;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Toast;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import me.aap.fermata.R;
import me.aap.fermata.ui.carapps.CarAppsFeature;
import me.aap.fermata.ui.carapps.RootState;
import me.aap.fermata.xf.XfSettingsLinks;
import me.aap.utils.log.Log;

/**
 * Small checks and links of the pairing setup (AdbSetupActivity): Wi-Fi first, Wireless debugging on, and whether
 * the setup can skip the root question. Nothing here reads or logs a network name or address.
 */
public final class AdbPairingSetup {
	static final String ADB_WIFI = "adb_wifi_enabled";
	/** The smallest width from which Android itself counts a screen as large (split screen side by side). */
	static final int BESIDE_MIN_WIDTH_DP = 600;
	/** Settings scrolls to and highlights the preference with this key (the same keys as XfSettingsLinks). */
	private static final String EXTRA_HIGHLIGHT = ":settings:fragment_args_key";
	private static final String EXTRA_HIGHLIGHT_ARGS = ":settings:show_fragment_args";
	private static final String KEY_WIRELESS_DEBUGGING = "toggle_adb_wireless";

	/** Test seam: true while the phone is on a Wi-Fi network. */
	static Predicate<Context> wifiCheck = AdbPairingSetup::wifiConnected;

	private AdbPairingSetup() {
	}

	/** Wireless debugging needs Wi-Fi; with it already on the phone is on Wi-Fi anyway. */
	public static boolean onWifi(Context ctx) {
		if (wirelessDebuggingOn(ctx)) return true;
		try {
			return wifiCheck.test(ctx);
		} catch (RuntimeException ex) {
			Log.e(ex, "Cannot read the network state");
			return true; // unknown: do not block the setup
		}
	}

	/** The Wireless debugging switch in Developer options. */
	public static boolean wirelessDebuggingOn(Context ctx) {
		return Settings.Global.getInt(ctx.getContentResolver(), ADB_WIFI, 0) == 1;
	}

	/** Any Wi-Fi network, also one without internet (Wireless debugging works there) and when mobile data is the default. */
	@SuppressWarnings("deprecation") // getAllNetworks: the default network alone misses Wi-Fi without internet
	static boolean wifiConnected(Context ctx) {
		ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
		if (cm == null) return true;
		for (Network n : cm.getAllNetworks()) {
			NetworkCapabilities c = cm.getNetworkCapabilities(n);
			if ((c != null) && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return true;
		}
		return false;
	}

	/** The Wi-Fi panel over the app (Android 10+), else the Wi-Fi settings page, else Settings. */
	static List<Intent> wifiIntents(int sdk) {
		List<Intent> l = new ArrayList<>();
		if (sdk >= Build.VERSION_CODES.Q) l.add(new Intent(Settings.Panel.ACTION_WIFI));
		l.add(new Intent(Settings.ACTION_WIFI_SETTINGS));
		l.add(new Intent(Settings.ACTION_SETTINGS));
		return l;
	}

	/** Opens the first Wi-Fi page that exists; when none can be opened, a toast tells the way. */
	public static boolean openWifi(Context ctx) {
		for (Intent i : wifiIntents(Build.VERSION.SDK_INT)) {
			if (!(ctx instanceof android.app.Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
			if (i.resolveActivity(ctx.getPackageManager()) == null) continue;
			try {
				ctx.startActivity(i);
				return true;
			} catch (ActivityNotFoundException | SecurityException ex) {
				Log.w("Cannot open a Wi-Fi page: ", ex.getClass().getSimpleName());
			}
		}
		Toast.makeText(ctx, R.string.car_apps_setup_wifi_path, Toast.LENGTH_LONG).show();
		return false;
	}

	/**
	 * Settings can be shown next to the setup: already in split screen, or a large screen (a Fold's inner screen, a
	 * tablet). A phone screen would split into two halves too small to use.
	 */
	static boolean beside(boolean multiWindow, int smallestWidthDp) {
		return multiWindow || (smallestWidthDp >= BESIDE_MIN_WIDTH_DP);
	}

	public static boolean beside(Activity a) {
		return beside(a.isInMultiWindowMode(), a.getResources().getConfiguration().smallestScreenWidthDp);
	}

	/**
	 * Developer options scrolled to Wireless debugging, next to the setup where the screen allows it, so the code of
	 * the pairing window can be typed into the setup while the window stays open. Elsewhere, or when the start fails,
	 * it opens on top as XfSettingsLinks opens it (the notification reply field then takes the code). Android may
	 * ignore the adjacent flag; it then opens on top as well.
	 */
	public static boolean openWirelessDebugging(Activity a) {
		if (beside(a)) {
			try {
				a.startActivity(wirelessDebuggingIntent()
						.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT | Intent.FLAG_ACTIVITY_NEW_TASK));
				return true;
			} catch (ActivityNotFoundException | SecurityException ex) {
				Log.w("Cannot open Wireless debugging next to the setup: ", ex.getClass().getSimpleName());
			}
		}
		return XfSettingsLinks.openWirelessDebugging(a);
	}

	/** As XfSettingsLinks.developerOptionsIntents() builds its first page: Settings highlights the switch. */
	static Intent wirelessDebuggingIntent() {
		Bundle args = new Bundle();
		args.putString(EXTRA_HIGHLIGHT, KEY_WIRELESS_DEBUGGING);
		return new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).putExtra(EXTRA_HIGHLIGHT, KEY_WIRELESS_DEBUGGING)
				.putExtra(EXTRA_HIGHLIGHT_ARGS, args);
	}

	/**
	 * No root seen (no su, no root manager) on an Android that can run without root: the setup offers one button,
	 * "Set up on this phone", and keeps With root / Without root behind Advanced (root may be hidden from the app).
	 */
	public static boolean simpleChoice(@Nullable RootState root, int sdk) {
		return (root == RootState.ABSENT) && CarAppsFeature.adbSupportedSdk(sdk);
	}
}
