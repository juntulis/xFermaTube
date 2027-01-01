package me.app.fermatax.auto.carapps.adb;

import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;

import androidx.annotation.VisibleForTesting;

import java.util.Map;

import me.aap.fermata.xf.XfLog;
import me.aap.utils.log.Log;
import me.app.fermatax.auto.carapps.PhoneAppsJournal;

/**
 * What the app knows about its ADB key on this phone: when it was paired, whether the phone refused it since, and
 * whether Android lets it expire.
 * <p>
 * Android forgets a key adb_allowed_connection_time (7 days unless changed) after its last recorded connection, and it
 * records one only for a USB connection, "Always allow" and the pairing itself. A wireless debugging connection records
 * nothing (AOSP AdbDebuggingManager: MSG_WIFI_DEVICE_CONNECTED does not touch the key store), so nothing the app does
 * over loopback extends it: the key ends a week after the pairing, however often it was used. The helper that runs by
 * then goes on, but the next phone restart (or whatever else ends it) is final until the phone is paired again: no Waze
 * and no phone sound in the car (Taycan, 2026-12-22, over the cable and over Wi-Fi).
 * <p>
 * The way out is Android's own switch "Disable adb authorization timeout" (the setting at 0). It holds for the computers
 * paired with this phone too, so the app turns it on only when the user does so ({@link #setKeep}).
 */
public final class AdbKeyState {
	/** Wall clock of the last pairing with our key, 0 or absent when it was made by an older version. */
	static final String PREF_PAIRED_AT = "CAR_APPS_ADB_PAIRED_AT";
	/** Wall clock of the first time the phone refused our key; absent while it is accepted. */
	static final String PREF_REFUSED_AT = "CAR_APPS_ADB_KEY_REFUSED_AT";
	/** The user's own adb_allowed_connection_time from before {@link #setKeep}; absent when it was not set. */
	static final String PREF_ALLOWED_BEFORE = "CAR_APPS_ADB_ALLOWED_TIME_BEFORE";
	static final String ALLOWED_TIME = "adb_allowed_connection_time";
	private static final String TAG = "AdbKey";

	private AdbKeyState() {
	}

	/** A new pairing: the key is good again and its week starts now. */
	static void paired(Context ctx) {
		boolean refused = isRefused(ctx);
		prefs(ctx).edit().putLong(PREF_PAIRED_AT, AdbKeepAliveJob.clock.getAsLong()).remove(PREF_REFUSED_AT).apply();
		if (refused) AdbRecoveryNotice.cancel(ctx); // a helper that runs on tells nothing new: "pair once more" would stay
	}

	/** The phone accepted a connection with our key. */
	static void accepted(Context ctx) {
		if (!isRefused(ctx)) return;
		prefs(ctx).edit().remove(PREF_REFUSED_AT).apply();
		AdbRecoveryNotice.cancel(ctx);
	}

	/**
	 * The phone refused our key. Said on the phone at once, while a running helper may still carry the next drive:
	 * otherwise the driver finds out in the car, where pairing is no option. Once per refusal, so a notice the user
	 * dismissed does not come back every 12 h; a start that failed for it says it again (the helper is gone by then).
	 */
	public static void refused(Context ctx, boolean startFailed) {
		try {
			Context app = ctx.getApplicationContext();
			boolean first = !isRefused(app);
			if (first) {
				prefs(app).edit().putLong(PREF_REFUSED_AT, AdbKeepAliveJob.clock.getAsLong()).apply();
				XfLog.w(TAG, "the phone no longer accepts the app's debugging key: pair once more" + age(app));
				PhoneAppsJournal.record("adb_key", Map.of("state", "refused"));
			}
			if (first || startFailed) AdbRecoveryNotice.post(app);
		} catch (Throwable t) {
			Log.e(t, "Cannot record the refused ADB key");
		}
	}

	/** Only a new pairing helps: whatever starts the helper next will be refused too. */
	public static boolean isRefused(Context ctx) {
		return prefs(ctx).contains(PREF_REFUSED_AT);
	}

	/**
	 * Wall clock of the last pairing; 0 when it is not known. A connection that began before it says nothing about the
	 * new pairing: whoever reports a refusal compares this with the value from the connection's start.
	 */
	public static long pairedAt(Context ctx) {
		return prefs(ctx).getLong(PREF_PAIRED_AT, 0);
	}

	/** When Android forgets the key (wall clock); 0 when it never does or the app cannot tell. */
	public static long endsAt(Context ctx) {
		long paired = pairedAt(ctx);
		long allowed = allowedMs(ctx);
		return ((paired <= 0) || (allowed <= 0)) ? 0 : paired + allowed;
	}

	/** 0 means that keys never expire; unreadable counts as Android's default. */
	static long allowedMs(Context ctx) {
		try {
			String v = Settings.Global.getString(ctx.getContentResolver(), ALLOWED_TIME);
			return (v == null) ? AdbKeepAlivePolicy.DEFAULT_ALLOWED_MS : Long.parseLong(v);
		} catch (RuntimeException e) {
			return AdbKeepAlivePolicy.DEFAULT_ALLOWED_MS;
		}
	}

	/** Android does not let paired keys expire (set here or in Developer options). */
	public static boolean isKept(Context ctx) {
		return allowedMs(ctx) <= 0;
	}

	/** The pairing granted the permission that {@link #setKeep} needs. */
	public static boolean canKeep(Context ctx) {
		return AdbRecoveryJob.canWriteSecure(ctx);
	}

	/**
	 * The user's switch, never called by the app itself: on, paired keys (this app's and the computers') no longer
	 * expire; off, the value from before comes back. A key that is already refused stays so: it takes a new pairing.
	 *
	 * @return whether the setting now is as asked
	 */
	public static boolean setKeep(Context ctx, boolean keep) {
		if (isKept(ctx) == keep) return true;
		String result;
		try {
			SharedPreferences p = prefs(ctx);
			if (keep) {
				String before = Settings.Global.getString(ctx.getContentResolver(), ALLOWED_TIME);
				SharedPreferences.Editor e = p.edit();
				if (before == null) e.remove(PREF_ALLOWED_BEFORE);
				else e.putString(PREF_ALLOWED_BEFORE, before);
				// without the user's value on disk it could not be given back
				if (e.commit()) Settings.Global.putString(ctx.getContentResolver(), ALLOWED_TIME, "0");
			} else {
				String before = p.getString(PREF_ALLOWED_BEFORE, null);
				// null: back to Android's default, also for a 0 set in Developer options
				boolean written = Settings.Global.putString(ctx.getContentResolver(), ALLOWED_TIME, before);
				if (written && !isKept(ctx)) p.edit().remove(PREF_ALLOWED_BEFORE).apply();
			}
			result = (isKept(ctx) == keep) ? "written" : "not_written";
		} catch (RuntimeException e) {
			Log.e(e, "Cannot change the ADB authorization timeout");
			result = e.getClass().getSimpleName();
		}
		XfLog.i(TAG, "keep the pairing: " + (keep ? "on" : "off") + ", " + result);
		PhoneAppsJournal.record("adb_key", Map.of("state", keep ? "keep_on" : "keep_off", "result", result));
		return isKept(ctx) == keep;
	}

	@VisibleForTesting
	static String age(Context ctx) {
		long paired = pairedAt(ctx);
		if (paired <= 0) return "";
		return " (paired " + AdbKeepAlivePolicy.days(AdbKeepAliveJob.clock.getAsLong() - paired) + " days ago)";
	}

	private static SharedPreferences prefs(Context ctx) {
		return ctx.getSharedPreferences("fermata", Context.MODE_PRIVATE);
	}
}
