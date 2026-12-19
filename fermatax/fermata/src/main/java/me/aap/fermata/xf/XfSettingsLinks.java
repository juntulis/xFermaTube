package me.aap.fermata.xf;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import java.util.ArrayList;
import java.util.List;

import me.aap.fermata.R;
import me.aap.fermata.ui.control.PhoneReadiness;
import me.aap.fermata.ui.glass.nav.AutomotiveNavNotificationService;

/**
 * Deep links to the exact system settings page a setup step needs, so a settings trip lands on the right switch.
 * <p>
 * Every {@code open*} method tries the most precise page first, then wider ones (each checked with
 * {@code resolveActivity}, and a failed start falls through). When nothing can be opened it shows a short toast with the path
 * to walk by hand instead of failing silently, and returns false. Call them on the main thread.
 * <p>
 * Runtime permissions: {@link #canAsk} tells whether Android will still show its own dialog; once the user chose
 * "Don't ask again", requesting does nothing and the matching settings page has to be opened instead
 * ({@link #allowNotifications}, {@link #openLocationPage}).
 */
public final class XfSettingsLinks {
	/** Settings scrolls to and highlights the preference with this key; pages that do not know it ignore it. */
	static final String EXTRA_HIGHLIGHT = ":settings:fragment_args_key";
	static final String EXTRA_HIGHLIGHT_ARGS = ":settings:show_fragment_args";
	static final String KEY_WIRELESS_DEBUGGING = "toggle_adb_wireless";
	static final String KEY_BUILD_NUMBER = "build_number";
	private static final String PREFS = "xf_settings_links";
	private static final String ASKED = "asked:";
	private static final String LISTENER_OPENED = "listener_opened";
	private static final String TAG = "Links";

	private XfSettingsLinks() {
	}

	// ---- Notification listener (calls on the car screen) ----

	/**
	 * Notification access for this app: on Android 11+ the app's own switch page, else the list of apps, else
	 * App info. Remembers the visit, so a return with access still off can point at Restricted settings
	 * ({@link #restrictedSettingsHintDue}).
	 */
	public static boolean openNotificationAccess(Context ctx) {
		List<Intent> intents = notificationAccessIntents(ctx.getPackageName(), Build.VERSION.SDK_INT);
		int opened = startIndex(ctx, intents, R.string.xf_link_path_listener);
		// Only a listener page (not the App info fallback) can show the greyed-out "Restricted setting" switch
		if ((opened >= 0) && (opened < intents.size() - 1)) prefs(ctx).edit().putBoolean(LISTENER_OPENED, true).apply();
		return opened >= 0;
	}

	/**
	 * True on Android 13+ when the notification access page was opened from here and access is still off: a
	 * sideloaded app may be blocked there ("Restricted setting") until App info → ⋮ → Allow restricted settings.
	 * Call it also when access is on: that forgets the visit, so a later switch-off starts without the hint.
	 */
	public static boolean restrictedSettingsHintDue(Context ctx) {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false;
		SharedPreferences p = prefs(ctx);
		if (!p.getBoolean(LISTENER_OPENED, false)) return false;
		if (PhoneReadiness.hasNotificationListenerCheck(ctx)) {
			p.edit().remove(LISTENER_OPENED).apply();
			return false;
		}
		return true;
	}

	/**
	 * App info with the hint "⋮ → Allow restricted settings". Forgets the listener visit, so the next tap goes
	 * back to the notification access page.
	 */
	public static boolean openRestrictedSettings(Context ctx) {
		prefs(ctx).edit().remove(LISTENER_OPENED).apply();
		return openAppDetails(ctx, R.string.xf_link_hint_restricted);
	}

	// ---- Posting notifications (pairing code) ----

	/**
	 * Lets the app post notifications: on Android 13+ asks with the system dialog while Android still shows it
	 * (the answer arrives in {@code activity.onRequestPermissionsResult} with {@code requestCode}); after a
	 * denial, or when notifications were switched off by hand, opens the app's notification settings.
	 *
	 * @return true if the system dialog was requested, false if a settings page was opened (or could not be)
	 */
	public static boolean allowNotifications(Activity activity, int requestCode) {
		if ((Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) &&
				canAsk(activity, Manifest.permission.POST_NOTIFICATIONS)) {
			markAsked(activity, Manifest.permission.POST_NOTIFICATIONS);
			activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, requestCode);
			return true;
		}
		openAppNotificationSettings(activity);
		return false;
	}

	/** The app's notification settings page (the master switch), else App info. */
	public static boolean openAppNotificationSettings(Context ctx) {
		return start(ctx, appNotificationIntents(ctx.getPackageName()), R.string.xf_link_path_notif);
	}

	// ---- Developer options ----

	/** Developer options scrolled to Wireless debugging, else Developer options, else the Settings start page. */
	public static boolean openWirelessDebugging(Context ctx) {
		return start(ctx, developerOptionsIntents(), R.string.xf_link_path_dev);
	}

	/** About phone with Build number highlighted (tapped 7 times it turns on Developer options). */
	public static boolean openBuildNumber(Context ctx) {
		return start(ctx, buildNumberIntents(), R.string.xf_link_path_build);
	}

	// ---- Location (weather on the car screen) ----

	/**
	 * App info with the hint "Permissions → Location → Allow all the time": the way to location access once
	 * Android no longer shows its dialog.
	 */
	public static boolean openLocationPage(Context ctx) {
		return openAppDetails(ctx, R.string.xf_link_hint_location);
	}

	// ---- Install fix ----

	/** "Install unknown apps" switch for this app, else App info. */
	public static boolean openInstallUnknownApps(Context ctx) {
		return start(ctx, installUnknownAppsIntents(ctx.getPackageName()), R.string.xf_link_path_unknown);
	}

	// ---- App info ----

	/**
	 * App info of this app. A non-zero {@code hint} (what to tap there) is shown as a toast on top of the page.
	 */
	public static boolean openAppDetails(Context ctx, @StringRes int hint) {
		List<Intent> intents = new ArrayList<>();
		intents.add(appDetailsIntent(ctx.getPackageName()));
		intents.add(new Intent(Settings.ACTION_SETTINGS));
		boolean ok = start(ctx, intents, R.string.xf_link_path_app);
		if (ok && (hint != 0)) toast(ctx, ctx.getString(R.string.xf_link_then, ctx.getString(hint)));
		return ok;
	}

	// ---- Runtime permissions ----

	/**
	 * True while requesting {@code permission} still shows the system dialog: it was never asked from here, or
	 * Android says a rationale may be shown (one denial). False once it is granted or "Don't ask again" applies.
	 */
	public static boolean canAsk(Context ctx, String permission) {
		if (ctx.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) return false;
		if (!prefs(ctx).getBoolean(ASKED + permission, false)) return true;
		return (ctx instanceof Activity) && ((Activity) ctx).shouldShowRequestPermissionRationale(permission);
	}

	/** Records that the system dialog for {@code permission} was requested (see {@link #canAsk}). */
	public static void markAsked(Context ctx, String permission) {
		prefs(ctx).edit().putBoolean(ASKED + permission, true).apply();
	}

	// ---- Intent lists (most precise first; package-private for tests) ----

	static List<Intent> notificationAccessIntents(String pkg, int sdk) {
		List<Intent> l = new ArrayList<>();
		if (sdk >= Build.VERSION_CODES.R) {
			ComponentName c = new ComponentName(pkg, AutomotiveNavNotificationService.class.getName());
			l.add(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
					.putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, c.flattenToString()));
		}
		l.add(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
		l.add(appDetailsIntent(pkg));
		return l;
	}

	static List<Intent> appNotificationIntents(String pkg) {
		List<Intent> l = new ArrayList<>();
		l.add(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg));
		l.add(appDetailsIntent(pkg));
		return l;
	}

	static List<Intent> developerOptionsIntents() {
		List<Intent> l = new ArrayList<>();
		l.add(highlight(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), KEY_WIRELESS_DEBUGGING));
		l.add(new Intent(Settings.ACTION_SETTINGS));
		return l;
	}

	static List<Intent> buildNumberIntents() {
		List<Intent> l = new ArrayList<>();
		l.add(highlight(new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS), KEY_BUILD_NUMBER));
		l.add(new Intent(Settings.ACTION_SETTINGS));
		return l;
	}

	static List<Intent> installUnknownAppsIntents(String pkg) {
		List<Intent> l = new ArrayList<>();
		l.add(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + pkg)));
		l.add(appDetailsIntent(pkg));
		return l;
	}

	static Intent appDetailsIntent(String pkg) {
		return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg));
	}

	/** Both forms: older Settings read the key from the extra, newer ones from the fragment arguments. */
	static Intent highlight(Intent i, String key) {
		Bundle args = new Bundle();
		args.putString(EXTRA_HIGHLIGHT, key);
		return i.putExtra(EXTRA_HIGHLIGHT, key).putExtra(EXTRA_HIGHLIGHT_ARGS, args);
	}

	// ---- Starting ----

	private static boolean start(Context ctx, List<Intent> intents, @StringRes int path) {
		return startIndex(ctx, intents, path) >= 0;
	}

	/**
	 * Starts the intents in order, most precise first, and returns the index of the one that opened, or -1 after
	 * the breadcrumb toast. Each is checked with resolveActivity; one that does not resolve is still tried (a
	 * package-visibility false negative must not skip the precise page), and a failed start falls through.
	 */
	private static int startIndex(Context ctx, List<Intent> intents, @StringRes int path) {
		PackageManager pm = ctx.getPackageManager();
		for (int n = 0; n < intents.size(); n++) {
			Intent i = intents.get(n);
			boolean resolves = i.resolveActivity(pm) != null;
			if (tryStart(ctx, i)) return n;
			if (resolves) XfLog.w(TAG, "settings page resolved but did not start: " + i.getAction());
		}
		XfLog.w(TAG, "no settings page for " + intents.get(0).getAction());
		toast(ctx, ctx.getString(R.string.xf_link_failed, ctx.getString(path, appLabel(ctx))));
		return -1;
	}

	private static boolean tryStart(Context ctx, Intent i) {
		Intent copy = new Intent(i);
		if (!(ctx instanceof Activity)) copy.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
		try {
			ctx.startActivity(copy); // throws ActivityNotFoundException when nothing handles it
			return true;
		} catch (RuntimeException ex) { // ActivityNotFoundException, SecurityException
			return false;
		}
	}

	private static String appLabel(Context ctx) {
		try {
			return String.valueOf(ctx.getApplicationInfo().loadLabel(ctx.getPackageManager()));
		} catch (RuntimeException ex) {
			return "xFermaTube";
		}
	}

	private static void toast(Context ctx, String text) {
		Toast.makeText(ctx, text, Toast.LENGTH_LONG).show();
	}

	private static SharedPreferences prefs(Context ctx) {
		return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
	}

	/** For tests: forgets the asked permissions and the listener visit. */
	static void reset(Context ctx) {
		prefs(ctx).edit().clear().commit();
	}

	@Nullable
	static String highlightKey(Intent i) {
		return i.getStringExtra(EXTRA_HIGHLIGHT);
	}
}
