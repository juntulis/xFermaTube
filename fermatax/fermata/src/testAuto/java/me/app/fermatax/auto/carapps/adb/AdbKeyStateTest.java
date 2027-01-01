package me.app.fermatax.auto.carapps.adb;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import me.aap.fermata.R;
import me.app.fermatax.auto.carapps.JournalAssert;
import me.app.fermatax.auto.carapps.PhoneAppsJournal;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = me.aap.fermata.FermataApplication.class)
public class AdbKeyStateTest {
	private static final long NOW = 1_800_000_000_000L;
	private static final long DAY = AdbKeepAlivePolicy.DAY_MS;
	private Context ctx;
	private SharedPreferences prefs;
	private PhoneAppsJournal journal;

	@Before public void setUp() {
		ctx = RuntimeEnvironment.getApplication();
		prefs = ctx.getSharedPreferences("fermata", Context.MODE_PRIVATE);
		prefs.edit().clear().commit();
		shadowOf((Application) ctx).grantPermissions("android.permission.POST_NOTIFICATIONS");
		notifications().cancelAll();
		AdbKeepAliveJob.clock = () -> NOW;
		journal = JournalAssert.install();
	}

	@After public void tearDown() {
		JournalAssert.uninstall();
		AdbKeepAliveJob.clock = System::currentTimeMillis;
	}

	private NotificationManager notifications() {
		return ctx.getSystemService(NotificationManager.class);
	}

	/** The title of the one notice on the phone, null when there is none. */
	private String notice() {
		Notification n = shadowOf(notifications()).getNotification(AdbRecoveryNotice.NOTIFICATION_ID);
		return (n == null) ? null : String.valueOf(n.extras.getCharSequence(Notification.EXTRA_TITLE));
	}

	private String allowedTime() {
		return Settings.Global.getString(ctx.getContentResolver(), AdbKeyState.ALLOWED_TIME);
	}

	private void allowedTime(String value) {
		Settings.Global.putString(ctx.getContentResolver(), AdbKeyState.ALLOWED_TIME, value);
	}

	@Test public void theWeekStartsAtThePairing() {
		assertEquals("paired by an older version: not known", 0, AdbKeyState.endsAt(ctx));

		AdbKeyState.paired(ctx);

		assertEquals(NOW, AdbKeyState.pairedAt(ctx));
		assertEquals("Android's default", NOW + 7 * DAY, AdbKeyState.endsAt(ctx));
		AdbKeepAliveJob.recordConnection(ctx);
		assertEquals("a wireless connection extends nothing", NOW + 7 * DAY, AdbKeyState.endsAt(ctx));
		allowedTime("0");
		assertEquals("never", 0, AdbKeyState.endsAt(ctx));
	}

	@Test public void aRefusedKeyIsSaidOnThePhoneOnce() {
		AdbKeyState.refused(ctx, false);

		assertTrue(AdbKeyState.isRefused(ctx));
		assertEquals(ctx.getString(R.string.xf_phone_apps_pair_notif_title), notice());
		JournalAssert.has(journal, "adb_key", "state=refused");

		notifications().cancelAll(); // the user dismissed it
		AdbKeyState.refused(ctx, false);
		assertNull("the same refusal, 12 h later", notice());

		AdbKeyState.refused(ctx, true);
		assertEquals("now the helper is gone", ctx.getString(R.string.xf_phone_apps_pair_notif_title), notice());
	}

	@Test public void aRunningHelperKeepsThePairNoticeANewPairingEndsIt() {
		AdbKeyState.refused(ctx, false);

		AdbRecoveryNotice.helperRuns(ctx);
		assertEquals("it is the helper's last run", ctx.getString(R.string.xf_phone_apps_pair_notif_title), notice());

		AdbKeyState.paired(ctx);
		assertFalse(AdbKeyState.isRefused(ctx));
		assertNull("at once: a helper that runs on reports nothing new", notice());
	}

	@Test public void anAcceptedKeyTakesThePairNoticeBack() {
		AdbKeyState.refused(ctx, false);
		AdbKeyState.accepted(ctx);
		assertNull(notice());

		AdbRecoveryNotice.post(ctx); // could not start, for another reason
		AdbKeyState.accepted(ctx);
		assertEquals("an accepted key alone starts no helper", ctx.getString(R.string.xf_phone_apps_failed_notif_title),
				notice());
	}

	@Test public void anOrdinaryFailureKeepsItsOwnWords() {
		AdbRecoveryNotice.post(ctx);
		assertEquals(ctx.getString(R.string.xf_phone_apps_failed_notif_title), notice());

		AdbRecoveryNotice.helperRuns(ctx);
		assertNull("it runs again", notice());
	}

	@Test public void keepGoesOnAndBackToAndroidsDefault() {
		assertNull(allowedTime());
		assertFalse(AdbKeyState.isKept(ctx));

		assertTrue(AdbKeyState.setKeep(ctx, true));
		assertEquals("0", allowedTime());
		assertTrue(AdbKeyState.isKept(ctx));

		assertTrue(AdbKeyState.setKeep(ctx, false));
		assertNull(allowedTime());
		assertFalse(AdbKeyState.isKept(ctx));
	}

	@Test public void keepGivesTheUsersOwnTimeBack() {
		allowedTime("86400000");

		assertTrue(AdbKeyState.setKeep(ctx, true));
		assertTrue("again changes nothing", AdbKeyState.setKeep(ctx, true));
		assertTrue(AdbKeyState.setKeep(ctx, false));

		assertEquals("86400000", allowedTime());
		assertFalse(prefs.contains(AdbKeyState.PREF_ALLOWED_BEFORE));
	}

	@Test public void offAlsoEndsAZeroFromDeveloperOptions() {
		allowedTime("0");
		assertTrue(AdbKeyState.isKept(ctx));

		assertTrue(AdbKeyState.setKeep(ctx, false));

		assertFalse(AdbKeyState.isKept(ctx));
	}

	/** Only the user's switch writes the setting: no pairing, refusal or connection does. */
	@Test public void nothingElseTouchesTheSetting() {
		AdbKeyState.paired(ctx);
		AdbKeyState.refused(ctx, true);
		AdbKeyState.accepted(ctx);

		assertNull(allowedTime());
	}
}
