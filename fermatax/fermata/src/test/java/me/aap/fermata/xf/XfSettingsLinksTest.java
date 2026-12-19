package me.aap.fermata.xf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowToast;

import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = Application.class)
public class XfSettingsLinksTest {
	private static final String PKG = "me.example.app";
	private Application ctx;

	@Before
	public void setUp() {
		ctx = RuntimeEnvironment.getApplication();
		XfSettingsLinks.reset(ctx);
		// An intent that no activity handles fails like on a phone, instead of being recorded as started
		shadowOf(ctx).checkActivities(true);
	}

	@After
	public void tearDown() {
		XfSettingsLinks.reset(ctx);
	}

	@Test
	public void notificationAccessOpensTheAppsOwnSwitchOnAndroid11AndNewer() {
		List<Intent> l = XfSettingsLinks.notificationAccessIntents(PKG, Build.VERSION_CODES.R);
		assertEquals(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS, l.get(0).getAction());
		assertEquals(PKG + "/me.aap.fermata.ui.glass.nav.AutomotiveNavNotificationService",
				l.get(0).getStringExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME));
		assertEquals(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS, l.get(1).getAction());
		assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, l.get(2).getAction());
		assertEquals("package:" + PKG, String.valueOf(l.get(2).getData()));
	}

	@Test
	public void notificationAccessBeforeAndroid11StartsWithTheList() {
		List<Intent> l = XfSettingsLinks.notificationAccessIntents(PKG, Build.VERSION_CODES.Q);
		assertEquals(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS, l.get(0).getAction());
	}

	@Test
	public void developerOptionsHighlightWirelessDebugging() {
		Intent i = XfSettingsLinks.developerOptionsIntents().get(0);
		assertEquals(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, i.getAction());
		assertEquals("toggle_adb_wireless", XfSettingsLinks.highlightKey(i));
		Bundle args = i.getBundleExtra(XfSettingsLinks.EXTRA_HIGHLIGHT_ARGS);
		assertNotNull(args);
		assertEquals("toggle_adb_wireless", args.getString(XfSettingsLinks.EXTRA_HIGHLIGHT));
	}

	@Test
	public void aboutPhoneHighlightsBuildNumber() {
		Intent i = XfSettingsLinks.buildNumberIntents().get(0);
		assertEquals(Settings.ACTION_DEVICE_INFO_SETTINGS, i.getAction());
		assertEquals("build_number", XfSettingsLinks.highlightKey(i));
	}

	@Test
	public void notificationSettingsAndInstallSwitchAreForThisApp() {
		Intent n = XfSettingsLinks.appNotificationIntents(PKG).get(0);
		assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, n.getAction());
		assertEquals(PKG, n.getStringExtra(Settings.EXTRA_APP_PACKAGE));
		Intent u = XfSettingsLinks.installUnknownAppsIntents(PKG).get(0);
		assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, u.getAction());
		assertEquals("package:" + PKG, String.valueOf(u.getData()));
	}

	@Test
	public void theFirstPageThatExistsIsOpened() {
		handles(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
		assertTrue(XfSettingsLinks.openNotificationAccess(ctx));
		Intent started = shadowOf(ctx).getNextStartedActivity();
		assertEquals(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS, started.getAction());
		assertTrue("started from the application", (started.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);
	}

	@Test
	public void noPageExplainsThePathInsteadOfFailingSilently() {
		assertFalse(XfSettingsLinks.openWirelessDebugging(ctx));
		assertNull(shadowOf(ctx).getNextStartedActivity());
		String toast = ShadowToast.getTextOfLatestToast();
		assertNotNull(toast);
		assertTrue(toast, toast.contains("Wireless debugging"));
	}

	@Test
	public void appInfoShowsWhatToTapThere() {
		handles(XfSettingsLinks.appDetailsIntent(ctx.getPackageName()));
		assertTrue(XfSettingsLinks.openLocationPage(ctx));
		assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, shadowOf(ctx).getNextStartedActivity().getAction());
		assertTrue(ShadowToast.getTextOfLatestToast().contains("Allow all the time"));
	}

	@Test
	public void restrictedSettingsHintOnlyAfterAVisitWithAccessStillOff() {
		handles(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS));
		handles(XfSettingsLinks.appDetailsIntent(ctx.getPackageName()));
		assertFalse("not before the listener page was opened", XfSettingsLinks.restrictedSettingsHintDue(ctx));
		XfSettingsLinks.openNotificationAccess(ctx);
		assertTrue(XfSettingsLinks.restrictedSettingsHintDue(ctx));
		XfSettingsLinks.openRestrictedSettings(ctx);
		assertFalse("the next tap goes back to the listener page", XfSettingsLinks.restrictedSettingsHintDue(ctx));
	}

	@Test
	public void appInfoFallbackIsNoListenerVisit() {
		handles(XfSettingsLinks.appDetailsIntent(ctx.getPackageName()));
		assertTrue(XfSettingsLinks.openNotificationAccess(ctx));
		assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, shadowOf(ctx).getNextStartedActivity().getAction());
		assertFalse(XfSettingsLinks.restrictedSettingsHintDue(ctx));
	}

	@Test
	@Config(sdk = 32)
	public void noRestrictedSettingsHintBeforeAndroid13() {
		XfSettingsLinks.openNotificationAccess(ctx);
		assertFalse(XfSettingsLinks.restrictedSettingsHintDue(ctx));
	}

	@Test
	public void aPermissionIsAskedUntilAndroidStopsShowingItsDialog() {
		String p = Manifest.permission.ACCESS_BACKGROUND_LOCATION;
		shadowOf(ctx).denyPermissions(p);
		assertTrue("never asked", XfSettingsLinks.canAsk(ctx, p));
		XfSettingsLinks.markAsked(ctx, p);
		assertFalse("asked, and no rationale outside an activity", XfSettingsLinks.canAsk(ctx, p));
		shadowOf(ctx).grantPermissions(p);
		assertFalse("granted", XfSettingsLinks.canAsk(ctx, p));
	}

	private void handles(Intent intent) {
		ResolveInfo ri = new ResolveInfo();
		ri.activityInfo = new ActivityInfo();
		ri.activityInfo.packageName = "com.android.settings";
		ri.activityInfo.name = "com.android.settings.Settings$" + intent.getAction().hashCode();
		shadowOf(ctx.getPackageManager()).addResolveInfoForIntent(intent, ri);
	}
}
