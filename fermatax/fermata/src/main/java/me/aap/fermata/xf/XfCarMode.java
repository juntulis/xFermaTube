package me.aap.fermata.xf;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

import me.aap.fermata.BuildConfig;
import me.aap.fermata.R;
import me.aap.fermata.ui.activity.MainActivityDelegate;

/**
 * Settings > Car connection: Android Auto (the usual way) or xFermaTube's own Projection (the
 * projection module, Auto build only). Projection mode turns on the USB accessory entry and, when the
 * driver chose wireless, the wireless (Bluetooth) trigger; Android Auto mode turns both off. Google's
 * Android Auto app would take the car first, so it is turned off for Projection and back on for Android
 * Auto: Android only lets the user do that, on its App info screen, which is opened for them.
 */
public final class XfCarMode {
	private static final String PROJECTION = "me.aap.fermata.projection.";
	private static final String SERVICE = PROJECTION + "ProjectionService";
	private static final String USB_ACTIVITY = PROJECTION + "UsbAccessoryActivity";
	public static final String ANDROID_AUTO = "com.google.android.projection.gearhead";
	private static final String PREFS = "xf_car_mode";
	private static final String WIRELESS = "wireless";

	private XfCarMode() {
	}

	/** This build has the Projection mode. */
	public static boolean available(Context ctx) {
		if (!BuildConfig.AUTO) return false;
		try {
			ctx.getPackageManager().getActivityInfo(new ComponentName(ctx, USB_ACTIVITY),
					PackageManager.MATCH_DISABLED_COMPONENTS);
			return true;
		} catch (PackageManager.NameNotFoundException e) {
			return false;
		}
	}

	public static boolean isProjection(Context ctx) {
		return ctx.getPackageManager().getComponentEnabledSetting(new ComponentName(ctx, USB_ACTIVITY)) ==
				PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
	}

	/** Null when Android Auto is not installed. */
	public static Boolean isAndroidAutoOn(Context ctx) {
		try {
			ApplicationInfo i = ctx.getPackageManager().getApplicationInfo(ANDROID_AUTO, 0);
			return i.enabled;
		} catch (PackageManager.NameNotFoundException e) {
			return null;
		}
	}

	/**
	 * Wireless Projection is offered on Android 13+ only: before, Wi-Fi network requests need the precise location,
	 * which this app does not declare (the projection module's WirelessPermissions asks for it there).
	 */
	public static boolean wirelessSupported() {
		return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU;
	}

	/**
	 * Projection over the car's Wi-Fi (started by the car's Bluetooth) as well as by cable. Until the driver chose:
	 * wireless while in Projection, as older versions always turned the wireless trigger on with Projection.
	 */
	public static boolean isWireless(Context ctx) {
		// No choice between cable and wireless any more (owner, 2026-12-19): Projection is both. Without
		// the Bluetooth and Nearby devices permissions only the cable works, and nothing is lost.
		if (!wirelessSupported()) return false;
		return available(ctx) && isProjection(ctx);
	}

	/** The wireless permissions not granted yet (Bluetooth, Nearby devices, local network); empty when all are. */
	public static List<String> missingWirelessPermissions(Context ctx) {
		List<String> missing = new ArrayList<>();
		for (String p : wirelessPermissions(ctx)) {
			if (ctx.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
		}
		return missing;
	}

	/**
	 * Switches the mode; [done] runs after (main thread), e.g. to refresh the settings. The Bluetooth and Nearby
	 * devices permissions are asked only for wireless: a cable works without them.
	 */
	public static void set(MainActivityDelegate a, boolean projection, boolean wirelessChoice, Runnable done) {
		Context ctx = a.getContext();
		boolean wireless = wirelessChoice && wirelessSupported();
		if (!projection) {
			apply(ctx, false, false);
			if (Boolean.FALSE.equals(isAndroidAutoOn(ctx))) {
				Toast.makeText(ctx, R.string.xf_car_mode_turn_aa_on, Toast.LENGTH_LONG).show();
				openAndroidAuto(ctx);
			}
			done.run();
			return;
		}
		prefs(ctx).edit().putBoolean(WIRELESS, wireless).apply();
		Runnable on = () -> {
			apply(ctx, true, wireless);
			if (Boolean.TRUE.equals(isAndroidAutoOn(ctx))) {
				Toast.makeText(ctx, R.string.xf_car_mode_turn_aa_off, Toast.LENGTH_LONG).show();
				openAndroidAuto(ctx);
			}
			done.run();
		};
		// Only the system dialog here: once Android no longer shows it, App info would be covered at once by
		// Android Auto's page; the red setup row (and Settings) open it later instead
		List<String> ask = wireless ? askable(ctx) : new ArrayList<>();
		if (ask.isEmpty()) {
			on.run();
			return;
		}
		request(a, ask, on);
	}

	/**
	 * "How do you connect?": Android Auto, Projection by cable, or Projection wireless (the only choice that asks
	 * for Bluetooth and Nearby devices). Without {@code withAndroidAuto} only the two Projection ways are offered.
	 * [done] runs after a change (main thread).
	 */
	public static void choose(MainActivityDelegate a, boolean withAndroidAuto, Runnable done) {
		Context ctx = a.getContext();
		boolean projection = available(ctx) && isProjection(ctx);
		int current = projection ? 1 : 0;
		int first = withAndroidAuto ? 0 : 1;
		int[] labels = {R.string.xf_car_mode_choice_aa, R.string.xf_car_mode_choice_cable};
		CharSequence[] items = new CharSequence[labels.length - first];
		for (int i = first; i < labels.length; i++) items[i - first] = ctx.getString(labels[i]);
		try {
			a.createDialogBuilder()
					.setTitle(R.string.xf_setup_mode_title)
					.setSingleChoiceItems(items, current - first, (d, which) -> {
						d.dismiss();
						int pick = which + first;
						if (pick == 0) set(a, false, false, done);
						else set(a, true, true, done);
					})
					.setNegativeButton(R.string.xf_setup_cancel, null)
					.show();
		} catch (RuntimeException ex) {
			XfLog.add("car", "mode: can't show the choice: " + ex);
		}
	}

	/**
	 * Asks for the wireless permissions still missing (none: [done] at once); once Android no longer shows its
	 * dialog, App info opens with the path to tap. [done] runs after either way.
	 */
	public static void askWirelessPermissions(MainActivityDelegate a, Runnable done) {
		Context ctx = a.getContext();
		List<String> missing = missingWirelessPermissions(ctx);
		if (missing.isEmpty()) {
			done.run();
			return;
		}
		List<String> ask = askable(ctx);
		if (ask.isEmpty()) {
			XfSettingsLinks.openAppDetails(ctx, R.string.xf_setup_hint_wireless);
			done.run();
			return;
		}
		request(a, ask, () -> {
			// Allowed now: the car's Bluetooth may start the wireless connection from here on.
			if (isProjection(ctx)) apply(ctx, true, isWireless(ctx));
			done.run();
		});
	}

	/** The missing wireless permissions Android still shows its dialog for. */
	private static List<String> askable(Context ctx) {
		List<String> ask = new ArrayList<>();
		for (String p : missingWirelessPermissions(ctx)) if (XfSettingsLinks.canAsk(ctx, p)) ask.add(p);
		return ask;
	}

	private static void request(MainActivityDelegate a, List<String> ask, Runnable done) {
		for (String p : ask) XfSettingsLinks.markAsked(a.getContext(), p);
		a.getAppActivity().checkPermissions(ask.toArray(new String[0])).onCompletion((r, err) ->
				a.getHandler().post(done));
	}

	public static void openAndroidAuto(Context ctx) {
		try {
			ctx.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
					.setData(Uri.parse("package:" + ANDROID_AUTO)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
		} catch (Exception e) {
			XfLog.add("car", "mode: can't open Android Auto's App info: " + e);
		}
	}

	/**
	 * The phone app was opened: when the car is here (its Bluetooth is connected, or the app was closed in the middle
	 * of a drive) and nothing is shown on it, connects. Until then only turning Bluetooth off and on did.
	 */
	public static void returnToCar(Context ctx) {
		if (available(ctx) && isProjection(ctx)) service("returnToCar", ctx);
	}

	/**
	 * Shows the touch calibration on the car screen (touches land beside the finger: the car reports
	 * them in its own scale). False when no car is connected in Projection mode.
	 */
	public static boolean calibrateTouch(Context ctx) {
		return Boolean.TRUE.equals(service("calibrateTouch", ctx));
	}

	/** The connected (or last) car has a saved touch calibration. */
	public static boolean hasTouchCalibration(Context ctx) {
		return Boolean.TRUE.equals(service("hasTouchCalibration", ctx));
	}

	public static void clearTouchCalibration(Context ctx) {
		service("clearTouchCalibration", ctx);
		XfLog.add("car", "touch calibration cleared");
	}

	// The projection module is in the Auto build only: its service is called by name.
	private static Object service(String method, Context ctx) {
		try {
			return Class.forName(SERVICE).getMethod(method, Context.class).invoke(null, ctx.getApplicationContext());
		} catch (Throwable e) {
			XfLog.add("car", method + " failed: " + e);
			return null;
		}
	}

	private static void apply(Context ctx, boolean on, boolean wireless) {
		command(ctx, "USB_MODE", on);
		// By cable only: the car's Bluetooth no longer starts a wireless connection
		command(ctx, "WIRELESS_MODE", on && wireless);
		XfLog.add("car", "connection: " + (on ? "xFermaTube Projection, " + (wireless ? "wireless" : "cable") :
				"Android Auto"));
	}

	private static SharedPreferences prefs(Context ctx) {
		return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
	}

	private static void command(Context ctx, String action, boolean on) {
		try {
			ctx.startForegroundService(new Intent().setClassName(ctx, SERVICE)
					.setAction(PROJECTION + action).putExtra("on", on));
		} catch (Exception e) {
			XfLog.add("car", "mode: " + action + " failed: " + e);
		}
	}

	private static List<String> wirelessPermissions(Context ctx) {
		List<String> p = new ArrayList<>();
		if (Build.VERSION.SDK_INT >= 31) {
			p.add(Manifest.permission.BLUETOOTH_CONNECT);
			p.add(Manifest.permission.BLUETOOTH_SCAN);
		}
		if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.NEARBY_WIFI_DEVICES);
		// Android 17: without it the traffic to the car's network is dropped. Only where the platform defines it
		// (as the projection module's WirelessPermissions): an unknown permission could never be granted.
		String local = "android.permission.ACCESS_LOCAL_NETWORK";
		if ((Build.VERSION.SDK_INT >= 37) && defined(ctx, local)) p.add(local);
		return p;
	}

	private static boolean defined(Context ctx, String permission) {
		try {
			ctx.getPackageManager().getPermissionInfo(permission, 0);
			return true;
		} catch (PackageManager.NameNotFoundException e) {
			return false;
		}
	}
}
