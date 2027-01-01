package me.app.fermatax.auto.carapps.adb;

import android.annotation.SuppressLint;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

import androidx.annotation.VisibleForTesting;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import java.util.Map;

import me.aap.fermata.R;
import me.aap.fermata.ui.activity.MainActivity;
import me.aap.fermata.ui.carapps.CarAppsFeature;
import me.aap.fermata.xf.XfSetupPage;
import me.aap.utils.log.Log;
import me.app.fermatax.auto.carapps.PhoneAppsJournal;

/**
 * The one phone notification for a recovery that gave up ("Car sound and Waze could not start. Tap to fix.") or a key
 * the phone refuses ("Car sound and Waze: pair once more"). Without it the driver finds out only in the car. Replaced,
 * never stacked; cleared once the helper runs again, the one about the key only by a new pairing.
 */
public final class AdbRecoveryNotice {
	static final String CHANNEL = "car_sound_recovery";
	@VisibleForTesting
	static final int NOTIFICATION_ID = 0x4ada;
	private AdbRecoveryNotice() {
	}

	/** Where the tap leads: Settings → Car sound and Waze (MainActivity reads the XfSetupPage.EXTRA_OPEN target). */
	public static Intent fixIntent(Context ctx) {
		return new Intent(ctx, MainActivity.class).putExtra(XfSetupPage.EXTRA_OPEN, XfSetupPage.OPEN_CAR_SOUND)
				.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
	}

	/** Not while Phone Apps is off (nothing is meant to run then). Never throws. */
	@SuppressLint("MissingPermission") // areNotificationsEnabled covers POST_NOTIFICATIONS
	public static void post(Context ctx) {
		if (!CarAppsFeature.isEnabled()) return;
		boolean pair = AdbKeyState.isRefused(ctx);
		try {
			NotificationManagerCompat nm = NotificationManagerCompat.from(ctx);
			if (!nm.areNotificationsEnabled()) {
				PhoneAppsJournal.record("recovery_notice", Map.of("result", "notifications_off"));
				return;
			}
			nm.createNotificationChannel(new NotificationChannel(CHANNEL, ctx.getString(R.string.xf_phone_apps),
					NotificationManager.IMPORTANCE_DEFAULT));
			PendingIntent pi = PendingIntent.getActivity(ctx, NOTIFICATION_ID, fixIntent(ctx),
					PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
			nm.notify(NOTIFICATION_ID, new NotificationCompat.Builder(ctx, CHANNEL)
					.setSmallIcon(R.drawable.notification)
					.setContentTitle(ctx.getString(pair ? R.string.xf_phone_apps_pair_notif_title
							: R.string.xf_phone_apps_failed_notif_title))
					.setContentText(ctx.getString(pair ? R.string.xf_phone_apps_pair_notif_text
							: R.string.xf_phone_apps_failed_notif_text))
					.setContentIntent(pi)
					.setOnlyAlertOnce(true)
					.setAutoCancel(true)
					.build());
			PhoneAppsJournal.record("recovery_notice", Map.of("result", "posted"));
		} catch (Throwable t) {
			Log.e(t, "Cannot post the recovery notice");
			PhoneAppsJournal.record("recovery_notice", Map.of("result", "failed", "error", t.getClass().getSimpleName()));
		}
	}

	/** The helper runs again: "could not start" is stale, "pair once more" is not (it is the last run). Never throws. */
	public static void helperRuns(Context ctx) {
		if (!AdbKeyState.isRefused(ctx)) cancel(ctx);
	}

	/** Never throws. */
	public static void cancel(Context ctx) {
		try {
			NotificationManagerCompat.from(ctx).cancel(NOTIFICATION_ID);
		} catch (Throwable t) {
			Log.e(t, "Cannot cancel the recovery notice");
		}
	}
}
