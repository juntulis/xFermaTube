package me.app.fermatax.auto.carapps.adb;

import static me.aap.utils.async.Completed.completed;
import static me.aap.utils.async.Completed.failed;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.net.Socket;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import me.aap.fermata.R;
import me.aap.fermata.ui.carapps.CarAppsFeature;
import me.aap.fermata.ui.carapps.RootProbe;
import me.aap.utils.async.FutureSupplier;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = me.aap.fermata.FermataApplication.class)
public class AdbPairingTest {
	@Rule public TemporaryFolder folder = new TemporaryFolder();
	private final ExecutorService executor = Executors.newSingleThreadExecutor();
	private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
	private final AtomicInteger recovery = new AtomicInteger();
	private final AtomicInteger serverStarts = new AtomicInteger();
	private final List<String> shell = new ArrayList<>();
	private final List<String> codes = new ArrayList<>();
	private final List<Boolean> pairedWhenGrantRan = new ArrayList<>();
	private final List<String> events = new ArrayList<>();
	private final AtomicInteger windowLookups = new AtomicInteger();
	private final me.aap.utils.async.Promise<Integer> window = new me.aap.utils.async.Promise<>();
	private Context ctx;
	private boolean pairResult = true;
	private boolean serverAnswers = true;
	private boolean wifi = true;
	private Exception grantError;

	@Before public void setUp() throws Exception {
		ctx = RuntimeEnvironment.getApplication();
		ctx.getSharedPreferences("fermata", Context.MODE_PRIVATE).edit().clear().commit();
		CarAppsFeature.setAdbPaired(false);
		File files = folder.newFolder();
		AdbPairing.resetForTesting();
		AdbPairing.adbFactory = c -> new LocalAdb(files, executor, scheduler, (host, socket, key, cert, ms) -> new Transport(), 3000);
		AdbPairing.pairingPort = c -> completed(40369);
		AdbPairing.connectPort = c -> completed(41000);
		AdbPairing.recoveryScheduler = recovery::incrementAndGet;
		AdbPairing.serverStarter = c -> {
			events.add("server");
			serverStarts.incrementAndGet();
		};
		AdbPairing.serverReady = c -> completed(serverAnswers);
		AdbPairing.pairingWindow = c -> {
			windowLookups.incrementAndGet();
			return window;
		};
		AdbPairingSetup.wifiCheck = c -> wifi;
		Settings.Global.putInt(ctx.getContentResolver(), AdbPairingSetup.ADB_WIFI, 0);
		AdbRecoveryJob.usbDebuggingWriter = (c, v) -> events.add("usb=" + v);
		shadowOf((android.app.Application) ctx).grantPermissions("android.permission.WRITE_SECURE_SETTINGS");
		Settings.Global.putInt(ctx.getContentResolver(), "adb_enabled", 0);
		// the setup screen tests here start after the user picked the way without root
		me.aap.fermata.FermataApplication.get().getPreferenceStore().applyIntPref(
				me.aap.fermata.ui.carapps.PhoneAppsGuide.PREF_MODE, me.aap.fermata.ui.carapps.PhoneAppsGuide.Mode.NO_ROOT.ordinal());
	}

	@After public void tearDown() throws Exception {
		AdbRecoveryJob.usbDebuggingWriter = AdbRecoveryJob::putAdbEnabled;
		AdbPairingSetup.wifiCheck = AdbPairingSetup::wifiConnected;
		me.aap.fermata.FermataApplication.get().getPreferenceStore().removePref(me.aap.fermata.ui.carapps.PhoneAppsGuide.PREF_MODE);
		AdbPairing.resetForTesting();
		CarAppsFeature.setAdbPaired(false);
		executor.shutdownNow();
		scheduler.shutdownNow();
		assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS));
	}

	private final class Transport implements LocalAdb.Transport {
		public boolean pair(int port, String code) {
			codes.add(code);
			return pairResult;
		}
		public void run(int port, String destination) throws Exception {
			pairedWhenGrantRan.add(CarAppsFeature.isAdbPaired());
			shell.add(destination);
			events.add("grant");
			if (grantError != null) throw grantError;
		}
		public void close() { }
	}

	private void submit(String code) throws Exception {
		AdbPairing.submit(ctx, code).get(5, TimeUnit.SECONDS);
	}

	private Notification[] notifications() {
		NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
		return shadowOf(nm).getAllNotifications().toArray(new Notification[0]);
	}

	private static boolean hasReplyField(Notification n) {
		return (n.actions != null) && (n.actions.length == 1) && (n.actions[0].getRemoteInputs() != null);
	}

	@Test public void validCodeIsExactlySixDigits() {
		assertTrue(AdbPairing.validCode("123456"));
		assertFalse(AdbPairing.validCode("12345"));
		assertFalse(AdbPairing.validCode("1234567"));
		assertFalse(AdbPairing.validCode("12a456"));
		assertFalse(AdbPairing.validCode(" 12345"));
		assertFalse(AdbPairing.validCode(""));
		assertFalse(AdbPairing.validCode(null));
	}

	@Test public void startPostsOneReplyNotification() {
		AdbPairing.start(ctx);
		Notification[] posted = notifications();
		assertEquals(1, posted.length);
		assertTrue(hasReplyField(posted[0]));
		assertEquals(AdbPairing.State.WAITING, AdbPairing.state());
		AdbPairing.start(ctx);
		assertEquals("Same notification is replaced, never duplicated", 1, notifications().length);
	}

	@Test public void malformedInputShowsErrorAndKeepsReplyFieldWithoutPairing() throws Exception {
		submit("12a456");
		assertEquals(AdbPairing.State.WRONG_CODE, AdbPairing.state());
		assertTrue(codes.isEmpty());
		Notification[] posted = notifications();
		assertEquals(1, posted.length);
		assertTrue("The user can type the code again", hasReplyField(posted[0]));
		assertEquals(ctx.getString(R.string.car_apps_setup_wrong_code), posted[0].extras.getString(Notification.EXTRA_TEXT));
		assertFalse(CarAppsFeature.isAdbPaired());
	}

	@Test public void wrongCodeShowsErrorThenCorrectCodeWorks() throws Exception {
		pairResult = false;
		submit("000000");
		assertEquals(AdbPairing.State.WRONG_CODE, AdbPairing.state());
		assertTrue(hasReplyField(notifications()[0]));
		assertFalse(CarAppsFeature.isAdbPaired());
		assertTrue(shell.isEmpty());
		assertEquals(0, recovery.get());
		pairResult = true;
		submit("111111");
		assertEquals(AdbPairing.State.DONE, AdbPairing.state());
		assertTrue(CarAppsFeature.isAdbPaired());
		assertEquals(2, codes.size());
	}

	@Test public void theJournalTellsThePairingOutcomeButNeverTheCode() throws Exception {
		me.app.fermatax.auto.carapps.PhoneAppsJournal j = me.app.fermatax.auto.carapps.JournalAssert.install();
		try {
			pairResult = false;
			submit("246813");
			submit("12a");
			pairResult = true;
			submit("135792");
			me.app.fermatax.auto.carapps.JournalAssert.has(j, "pairing", "result=wrong_code");
			me.app.fermatax.auto.carapps.JournalAssert.has(j, "pairing", "result=invalid_input");
			me.app.fermatax.auto.carapps.JournalAssert.has(j, "pairing", "result=ok");
			me.app.fermatax.auto.carapps.JournalAssert.has(j, "pm_grant", "result=ok", "granted=true");
			me.app.fermatax.auto.carapps.JournalAssert.has(j, "usb_debugging", "result=written");
			String text = String.join("\n", j.lines());
			assertFalse(text, text.contains("246813") || text.contains("135792") || text.contains("12a"));
		} finally {
			me.app.fermatax.auto.carapps.JournalAssert.uninstall();
		}
	}

	@Test public void aMissingPairingServiceIsATimeoutInTheJournal() throws Exception {
		me.app.fermatax.auto.carapps.PhoneAppsJournal j = me.app.fermatax.auto.carapps.JournalAssert.install();
		try {
			AdbPairing.pairingPort = c -> failed(new TimeoutException());
			submit("123456");
			me.app.fermatax.auto.carapps.JournalAssert.has(j, "pairing", "result=failed", "error=TimeoutException");
		} finally {
			me.app.fermatax.auto.carapps.JournalAssert.uninstall();
		}
	}

	@Test public void missingPairingServiceAllowsRetry() throws Exception {
		AdbPairing.pairingPort = c -> failed(new TimeoutException());
		submit("123456");
		assertEquals(AdbPairing.State.FAILED, AdbPairing.state());
		assertTrue(hasReplyField(notifications()[0]));
		assertTrue(codes.isEmpty());
		assertFalse(CarAppsFeature.isAdbPaired());
	}

	@Test public void pairedGrantsOnceMarksPairedSchedulesRecoveryAndStartsServer() throws Exception {
		submit("123456");
		assertEquals(List.of("shell:pm grant " + ctx.getPackageName() + " android.permission.WRITE_SECURE_SETTINGS"), shell);
		assertTrue(CarAppsFeature.isAdbPaired());
		assertTrue("Persisted for the next process", ctx.getSharedPreferences("fermata", Context.MODE_PRIVATE)
				.getBoolean("CAR_APPS_ADB_PAIRED", false));
		assertEquals(1, recovery.get());
		assertEquals(1, serverStarts.get());
		assertEquals(AdbPairing.State.DONE, AdbPairing.state());
		Notification[] posted = notifications();
		assertEquals(1, posted.length);
		assertFalse("The input is replaced by the result", hasReplyField(posted[0]));
		assertEquals(ctx.getString(R.string.car_apps_setup_done), posted[0].extras.getString(Notification.EXTRA_TEXT));
	}

	@Test public void pairedIsRecordedRightAfterPairingBeforeTheGrant() throws Exception {
		List<Boolean> pairedWhenPortLooked = new ArrayList<>();
		AdbPairing.connectPort = c -> {
			pairedWhenPortLooked.add(CarAppsFeature.isAdbPaired());
			return completed(41000);
		};
		submit("123456");
		assertEquals(List.of(true), pairedWhenPortLooked);
		assertEquals(List.of(true), pairedWhenGrantRan);
	}

	@Test public void throwingRecoveryHookDoesNotStickTheFlow() throws Exception {
		AdbPairing.recoveryScheduler = () -> { throw new IllegalStateException("scheduler down"); };
		submit("123456");
		assertEquals(AdbPairing.State.DONE, AdbPairing.state());
		assertEquals("The server is still started", 1, serverStarts.get());
		assertTrue(CarAppsFeature.isAdbPaired());
		assertFalse(hasReplyField(notifications()[0]));
	}

	@Test public void throwingServerStarterStillEndsDone() throws Exception {
		AdbPairing.serverStarter = c -> { throw new IllegalStateException("no client"); };
		submit("123456");
		assertEquals(AdbPairing.State.DONE, AdbPairing.state());
	}

	@Test public void factoryFailureEndsInFailedNotWorking() throws Exception {
		AdbPairing.adbFactory = c -> { throw new IllegalStateException("no key store"); };
		submit("123456");
		assertEquals(AdbPairing.State.FAILED, AdbPairing.state());
		assertTrue(hasReplyField(notifications()[0]));
	}

	@Test public void inputWhileWorkingIsIgnoredEvenWhenMalformed() throws Exception {
		me.aap.utils.async.Promise<Integer> port = new me.aap.utils.async.Promise<>();
		AdbPairing.pairingPort = c -> port;
		FutureSupplier<Void> first = AdbPairing.submit(ctx, "123456");
		assertEquals(AdbPairing.State.WORKING, AdbPairing.state());
		AdbPairing.submit(ctx, "abc").get(2, TimeUnit.SECONDS);
		assertEquals("A stray reply must not interrupt the running pairing", AdbPairing.State.WORKING, AdbPairing.state());
		port.complete(40369);
		first.get(5, TimeUnit.SECONDS);
		assertEquals(AdbPairing.State.DONE, AdbPairing.state());
	}

	@Test public void replyNotificationIsNotLeftOnForever() {
		AdbPairing.start(ctx);
		assertTrue(notifications()[0].getTimeoutAfter() >= 60000);
	}

	private void reply(CharSequence text) {
		android.content.Intent intent = new android.content.Intent();
		if (text != null) {
			android.os.Bundle results = new android.os.Bundle();
			results.putCharSequence("code", text);
			androidx.core.app.RemoteInput.addResultsToIntent(new androidx.core.app.RemoteInput[]{
					new androidx.core.app.RemoteInput.Builder("code").build()}, intent, results);
		}
		new AdbPairing.Receiver().onReceive(ctx, intent); // direct call: goAsync() is null here
	}

	private void awaitState(AdbPairing.State wanted) throws Exception {
		for (int i = 0; i < 100 && AdbPairing.state() != wanted; i++) Thread.sleep(50);
		assertEquals(wanted, AdbPairing.state());
	}

	@Test public void receiverTrimsTheReplyAndPairsOnce() throws Exception {
		reply(" 123456" + (char) 10);
		awaitState(AdbPairing.State.DONE);
		assertEquals(List.of("123456"), codes);
		assertEquals(1, shell.size());
	}

	@Test public void receiverShowsErrorForEmptyMissingOrInvalidReply() throws Exception {
		for (CharSequence text : new CharSequence[]{"", null, "12a456", "12345"}) {
			AdbPairing.resetForTesting();
			reply(text);
			assertEquals(String.valueOf(text), AdbPairing.State.WRONG_CODE, AdbPairing.state());
			assertTrue(hasReplyField(notifications()[0]));
		}
		assertTrue("Nothing was submitted", codes.isEmpty());
	}

	@Test public void receiverSurvivesASynchronousFailure() throws Exception {
		AdbPairing.adbFactory = c -> { throw new IllegalStateException("boom"); };
		reply("123456");
		assertEquals(AdbPairing.State.FAILED, AdbPairing.state());
	}

	@Test public void pairedTurnsUsbDebuggingOnAfterTheGrantAndBeforeTheServerStart() throws Exception {
		submit("123456");
		assertEquals(List.of("grant", "usb=1", "server"), events);
	}

	@Test public void failedGrantWithThePermissionStillTurnsUsbDebuggingOn() throws Exception {
		grantError = new java.io.IOException("shell failed");
		submit("123456");
		assertEquals(List.of("grant", "usb=1", "server"), events);
	}

	@Test public void withoutThePermissionPairingDoesNotTouchUsbDebugging() throws Exception {
		grantError = new java.io.IOException("shell failed");
		shadowOf((android.app.Application) ctx).denyPermissions("android.permission.WRITE_SECURE_SETTINGS");
		submit("123456");
		assertEquals(List.of("grant", "server"), events);
		assertEquals(AdbPairing.State.DONE, AdbPairing.state());
	}

	@Test public void failedGrantStillCountsAsPaired() throws Exception {
		grantError = new java.io.IOException("shell failed");
		submit("123456");
		assertEquals("The grant is tried once, not retried", 1, shell.size());
		assertTrue(CarAppsFeature.isAdbPaired());
		assertEquals(1, recovery.get());
		assertEquals(1, serverStarts.get());
		assertEquals(AdbPairing.State.DONE, AdbPairing.state());
	}

	@Test public void missingConnectPortStillCountsAsPaired() throws Exception {
		AdbPairing.connectPort = c -> failed(new TimeoutException());
		submit("123456");
		assertTrue(shell.isEmpty());
		assertTrue(CarAppsFeature.isAdbPaired());
		assertEquals(AdbPairing.State.DONE, AdbPairing.state());
	}

	/** F9: nothing is asked on opening; the button asks for notifications, and after a denial opens their page. */
	@Test public void notificationsOffAsksOnlyOnTapThenOpensTheSettingsPage() {
		ctx.getSharedPreferences("xf_settings_links", Context.MODE_PRIVATE).edit().clear().commit();
		NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
		shadowOf(nm).setNotificationsEnabled(false);
		shadowOf((android.app.Application) ctx).denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
		Settings.Global.putInt(ctx.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1);

		AdbSetupActivity activity = Robolectric.buildActivity(AdbSetupActivity.class).setup().get();

		assertNull("No permission prompt on opening", shadowOf(activity).getLastRequestedPermission());
		assertEquals(AdbPairing.State.NOTIFICATIONS_OFF, AdbPairing.state());
		assertEquals(0, notifications().length);
		Button allow = findButton(activity.getWindow().getDecorView(), activity.getString(R.string.xf_link_allow_notif));
		assertNotNull("The system dialog is offered first", allow);
		allow.performClick();
		assertEquals(android.Manifest.permission.POST_NOTIFICATIONS,
				shadowOf(activity).getLastRequestedPermission().requestedPermissions[0]);

		// Denied, and Android shows no rationale: the dialog would not come back, so the page is offered
		activity.onRequestPermissionsResult(1, new String[]{android.Manifest.permission.POST_NOTIFICATIONS},
				new int[]{android.content.pm.PackageManager.PERMISSION_DENIED});
		Button open = findButton(activity.getWindow().getDecorView(), activity.getString(R.string.car_apps_setup_open_notif));
		assertNotNull("Guidance with a way to the notification settings", open);
		open.performClick();
		android.content.Intent started = shadowOf(activity).getNextStartedActivity();
		assertNotNull(started);
		assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, started.getAction());
		assertEquals(ctx.getPackageName(), started.getStringExtra(Settings.EXTRA_APP_PACKAGE));
	}

	@Test public void developerOptionsOffShowsGuideAndAdvancesWhenEnabled() {
		Settings.Global.putInt(ctx.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0);
		org.robolectric.android.controller.ActivityController<AdbSetupActivity> controller =
				Robolectric.buildActivity(AdbSetupActivity.class).setup();
		AdbSetupActivity activity = controller.get();
		View root = activity.getWindow().getDecorView();
		Button about = findButton(root, activity.getString(R.string.car_apps_setup_open_about));
		assertNotNull(about);
		assertNull(findButton(root, activity.getString(R.string.car_apps_setup_open_dev)));
		assertEquals("The code notification is not posted before developer options exist", 0, notifications().length);
		about.performClick();
		assertEquals(android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS,
				shadowOf(activity).getNextStartedActivity().getAction());

		Settings.Global.putInt(ctx.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1);
		controller.pause().resume();

		assertNotNull(findButton(root, activity.getString(R.string.car_apps_setup_open_dev)));
		assertNull(findButton(root, activity.getString(R.string.car_apps_setup_open_about)));
		assertEquals(1, notifications().length);
	}

	/** The reply notification times out and can be swiped away: coming back to the screen posts it again. */
	@Test public void returningToTheSetupPostsTheNotificationAgain() throws Exception {
		Settings.Global.putInt(ctx.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1);
		org.robolectric.android.controller.ActivityController<AdbSetupActivity> controller =
				Robolectric.buildActivity(AdbSetupActivity.class).setup();
		NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
		assertEquals(AdbPairing.State.WAITING, AdbPairing.state());

		Runnable[] reach = {
				() -> { }, // WAITING
				() -> AdbPairing.submit(ctx, "12a"), // WRONG_CODE
				() -> {
					AdbPairing.pairingPort = c -> failed(new java.io.IOException("gone"));
					AdbPairing.submit(ctx, "123456"); // FAILED
				}};
		AdbPairing.State[] reached = {AdbPairing.State.WAITING, AdbPairing.State.WRONG_CODE, AdbPairing.State.FAILED};
		for (int i = 0; i < reach.length; i++) {
			reach[i].run();
			assertEquals(reached[i], AdbPairing.state());
			nm.cancelAll(); // timed out or swiped away
			controller.pause().resume();
			assertEquals(1, notifications().length);
			assertTrue(hasReplyField(notifications()[0]));
		}
		assertFalse(CarAppsFeature.isAdbPaired());
	}

	@Test public void pairedPhoneShowsDone() {
		CarAppsFeature.setAdbPaired(true);
		AdbSetupActivity activity = Robolectric.buildActivity(AdbSetupActivity.class).setup().get();
		assertTrue(textOf(activity.getWindow().getDecorView()).contains(activity.getString(R.string.car_apps_setup_done)));
	}

	// ---- I6: one-tap pairing ----

	@Test public void outcomeFollowsTheGrantFirstThenTheServer() {
		assertEquals(AdbPairing.Outcome.READY, AdbPairing.outcome(true, true));
		assertEquals(AdbPairing.Outcome.NOT_STARTED, AdbPairing.outcome(true, false));
		assertEquals(AdbPairing.Outcome.NO_GRANT, AdbPairing.outcome(false, true));
		assertEquals(AdbPairing.Outcome.NO_GRANT, AdbPairing.outcome(false, false));
		assertEquals(R.string.car_apps_setup_done, AdbPairing.doneText(AdbPairing.Outcome.READY));
		assertEquals(R.string.car_apps_setup_done_no_grant, AdbPairing.doneText(AdbPairing.Outcome.NO_GRANT));
		assertEquals(R.string.car_apps_setup_done_not_started, AdbPairing.doneText(AdbPairing.Outcome.NOT_STARTED));
	}

	/** (a) Android keeps a channel's importance: a new high-importance channel replaces the old low one. */
	@Test public void theCodeChannelIsHighImportanceAndTheOldLowChannelIsGone() {
		NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
		nm.createNotificationChannel(new android.app.NotificationChannel(AdbPairing.OLD_CHANNEL, "old",
				NotificationManager.IMPORTANCE_LOW));
		AdbPairing.start(ctx);
		assertEquals(NotificationManager.IMPORTANCE_HIGH, nm.getNotificationChannel(AdbPairing.CHANNEL).getImportance());
		assertNull(nm.getNotificationChannel(AdbPairing.OLD_CHANNEL));
		assertEquals(AdbPairing.CHANNEL, notifications()[0].getChannelId());
	}

	/** (a) The pairing window appears: the code notification pops up again over it, with the reply field. */
	@Test public void thePairingWindowMakesTheNotificationPopUpAgain() {
		AdbPairing.start(ctx);
		assertTrue("the first post does not alert again on updates",
				(notifications()[0].flags & Notification.FLAG_ONLY_ALERT_ONCE) != 0);
		window.complete(37000);
		Notification n = notifications()[0];
		assertTrue(hasReplyField(n));
		assertEquals(0, n.flags & Notification.FLAG_ONLY_ALERT_ONCE);
		assertEquals(ctx.getString(R.string.car_apps_setup_notif_found), n.extras.getString(Notification.EXTRA_TEXT));
	}

	/** (a) One lookup serves the install fix and Phone Apps; each watcher runs once. */
	@Test public void oneWindowLookupServesEveryWatcherOnce() {
		AtomicInteger a = new AtomicInteger();
		AtomicInteger b = new AtomicInteger();
		java.util.function.Consumer<Context> wa = c -> a.incrementAndGet();
		java.util.function.Consumer<Context> wb = c -> b.incrementAndGet();
		AdbPairing.watchPairingWindow(ctx, wa);
		AdbPairing.watchPairingWindow(ctx, wa);
		AdbPairing.watchPairingWindow(ctx, wb);
		assertEquals(1, windowLookups.get());
		window.complete(37000);
		assertEquals(1, a.get());
		assertEquals(1, b.get());
	}

	@Test public void aWindowThatNeverShowsRunsNoWatcher() {
		AtomicInteger a = new AtomicInteger();
		AdbPairing.watchPairingWindow(ctx, c -> a.incrementAndGet());
		window.completeExceptionally(new TimeoutException());
		assertEquals(0, a.get());
	}

	/** (b) A key the phone accepts (paired for the install fix) sets up car sound without a code. */
	@Test public void anAcceptedKeyIsUsedWithoutACode() throws Exception {
		submit("123456"); // creates and pairs the shared key
		codes.clear();
		shell.clear();
		RootProbe.recordAdbPaired(ctx, false);
		AdbPairing.resetStateForTesting();
		Settings.Global.putInt(ctx.getContentResolver(), AdbPairingSetup.ADB_WIFI, 1);
		((NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE)).cancelAll();

		AdbPairing.start(ctx, true);
		awaitState(AdbPairing.State.DONE);
		assertTrue("no code asked", codes.isEmpty());
		assertEquals(1, shell.size());
		assertTrue(CarAppsFeature.isAdbPaired());
		assertEquals(AdbPairing.Outcome.READY, AdbPairing.outcome());
		assertFalse("no reply field", hasReplyField(notifications()[0]));
	}

	@Test public void aKeyThePhoneRejectsFallsBackToTheCode() throws Exception {
		submit("123456");
		RootProbe.recordAdbPaired(ctx, false);
		AdbPairing.resetStateForTesting();
		Settings.Global.putInt(ctx.getContentResolver(), AdbPairingSetup.ADB_WIFI, 1);
		grantError = new io.github.muntashirakon.adb.AdbPairingRequiredException("revoked");

		AdbPairing.start(ctx, true);
		awaitState(AdbPairing.State.WAITING);
		assertFalse(CarAppsFeature.isAdbPaired());
		assertTrue(hasReplyField(notifications()[0]));

		// Back on the screen: the code is still asked and the rejected key is not tried again
		shell.clear();
		AdbPairing.start(ctx, true);
		assertEquals(AdbPairing.State.WAITING, AdbPairing.state());
		assertTrue(shell.isEmpty());
	}

	@Test public void withWirelessDebuggingOffTheKeyIsNotTriedAndTheCodeIsAsked() throws Exception {
		submit("123456");
		shell.clear();
		RootProbe.recordAdbPaired(ctx, false);
		AdbPairing.resetStateForTesting();
		AdbPairing.start(ctx, true);
		assertEquals(AdbPairing.State.WAITING, AdbPairing.state());
		assertTrue(shell.isEmpty());
	}

	/** (d) Done waits for the server; a server that does not answer is said so. */
	@Test public void aServerThatDoesNotAnswerIsNotDone() throws Exception {
		serverAnswers = false;
		submit("123456");
		assertEquals(AdbPairing.State.DONE, AdbPairing.state());
		assertEquals(AdbPairing.Outcome.NOT_STARTED, AdbPairing.outcome());
		assertEquals(ctx.getString(R.string.car_apps_setup_done_not_started),
				notifications()[0].extras.getString(Notification.EXTRA_TEXT));
	}

	@Test public void theSetupStaysOnStartingUntilTheServerAnswers() throws Exception {
		me.aap.utils.async.Promise<Boolean> ready = new me.aap.utils.async.Promise<>();
		AdbPairing.serverReady = c -> ready;
		FutureSupplier<Void> f = AdbPairing.submit(ctx, "123456");
		awaitState(AdbPairing.State.STARTING);
		assertTrue(AdbPairing.busy());
		ready.complete(true);
		f.get(5, TimeUnit.SECONDS);
		assertEquals(AdbPairing.State.DONE, AdbPairing.state());
		assertEquals(AdbPairing.Outcome.READY, AdbPairing.outcome());
	}

	/** (d) A failed grant: paired, but the user is told to turn on Wireless debugging before Start now. */
	@Test public void aFailedGrantSaysSoOnThePhoneAndOffersDeveloperOptions() throws Exception {
		shadowOf((android.app.Application) ctx).denyPermissions("android.permission.WRITE_SECURE_SETTINGS");
		submit("123456");
		assertEquals(AdbPairing.Outcome.NO_GRANT, AdbPairing.outcome());
		assertEquals(ctx.getString(R.string.car_apps_setup_done_no_grant),
				notifications()[0].extras.getString(Notification.EXTRA_TEXT));
		Settings.Global.putInt(ctx.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1);
		AdbSetupActivity a = Robolectric.buildActivity(AdbSetupActivity.class).setup().get();
		View root = a.getWindow().getDecorView();
		assertTrue(textOf(root).contains(a.getString(R.string.car_apps_setup_done_no_grant)));
		Button dev = findButton(root, a.getString(R.string.car_apps_setup_open_dev));
		assertNotNull(dev);
		dev.performClick();
		assertEquals(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, shadowOf(a).getNextStartedActivity().getAction());
	}

	@Test public void whileStartingTheScreenSaysStartingNotDone() {
		me.aap.utils.async.Promise<Boolean> ready = new me.aap.utils.async.Promise<>();
		AdbPairing.serverReady = c -> ready;
		AdbPairing.submit(ctx, "123456");
		for (int i = 0; i < 100 && AdbPairing.state() != AdbPairing.State.STARTING; i++) {
			try { Thread.sleep(50); } catch (InterruptedException e) { throw new AssertionError(e); }
		}
		Settings.Global.putInt(ctx.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1);
		AdbSetupActivity a = Robolectric.buildActivity(AdbSetupActivity.class).setup().get();
		String text = textOf(a.getWindow().getDecorView());
		assertTrue(text.contains(a.getString(R.string.car_apps_setup_starting)));
		assertFalse(text.contains(a.getString(R.string.car_apps_setup_done)));
		ready.complete(true);
	}

	/** (c) Off Wi-Fi: Wi-Fi first, with the Wi-Fi panel; no code notification yet. */
	@Test public void offWifiTheSetupAsksForWifiFirst() {
		wifi = false;
		Settings.Global.putInt(ctx.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1);
		org.robolectric.android.controller.ActivityController<AdbSetupActivity> c =
				Robolectric.buildActivity(AdbSetupActivity.class).setup();
		AdbSetupActivity a = c.get();
		View root = a.getWindow().getDecorView();
		assertTrue(textOf(root).contains(a.getString(R.string.car_apps_setup_wifi_first)));
		assertEquals(0, notifications().length);
		assertEquals(AdbPairing.State.IDLE, AdbPairing.state());
		Button open = findButton(root, a.getString(R.string.car_apps_setup_open_wifi));
		assertNotNull(open);
		android.content.pm.ResolveInfo panel = new android.content.pm.ResolveInfo();
		panel.activityInfo = new android.content.pm.ActivityInfo();
		panel.activityInfo.packageName = "com.android.settings";
		panel.activityInfo.name = "WifiPanel";
		shadowOf(a.getPackageManager()).addResolveInfoForIntent(
				new android.content.Intent(Settings.Panel.ACTION_WIFI), panel);
		open.performClick();
		assertEquals(Settings.Panel.ACTION_WIFI, shadowOf(a).getNextStartedActivity().getAction());

		wifi = true;
		c.pause().resume();
		assertNotNull(findButton(root, a.getString(R.string.car_apps_setup_open_dev)));
		assertEquals(1, notifications().length);
	}

	@Test public void wifiLinksGoFromThePanelToTheSettingsPage() {
		List<android.content.Intent> q = AdbPairingSetup.wifiIntents(29);
		assertEquals(Settings.Panel.ACTION_WIFI, q.get(0).getAction());
		assertEquals(Settings.ACTION_WIFI_SETTINGS, q.get(1).getAction());
		assertEquals(Settings.ACTION_WIFI_SETTINGS, AdbPairingSetup.wifiIntents(28).get(0).getAction());
	}

	/** Android 17 leaves the switch on without Wi-Fi ("Unavailable"): the setup ticked it and the pairing failed. */
	@Test public void wirelessDebuggingOnWithoutWifiAsksForWifi() {
		wifi = false;
		Settings.Global.putInt(ctx.getContentResolver(), AdbPairingSetup.ADB_WIFI, 1);
		assertFalse(AdbPairingSetup.onWifi(ctx));
		AdbSetupActivity a = openSetupWaiting();
		View root = a.getWindow().getDecorView();
		assertNotNull(findButton(root, a.getString(R.string.car_apps_setup_open_wifi)));
		assertEquals(0, notifications().length);

		wifi = true;
		assertTrue(AdbPairingSetup.onWifi(ctx));
	}

	/** (e) The root question only when root is seen; otherwise behind Advanced. */
	@Test public void simpleChoiceOnlyWithoutRootOnAnAndroidThatRunsWithoutRoot() {
		assertTrue(AdbPairingSetup.simpleChoice(me.aap.fermata.ui.carapps.RootState.ABSENT, 33));
		assertFalse(AdbPairingSetup.simpleChoice(me.aap.fermata.ui.carapps.RootState.AVAILABLE, 33));
		assertFalse(AdbPairingSetup.simpleChoice(me.aap.fermata.ui.carapps.RootState.GRANTED, 33));
		assertFalse("Android 11-12 runs only with root", AdbPairingSetup.simpleChoice(me.aap.fermata.ui.carapps.RootState.ABSENT, 31));
		assertFalse(AdbPairingSetup.simpleChoice(null, 33));
	}

	// ---- The code field in the setup screen, Wireless debugging beside it, submitCode for the screen reader ----

	private AdbSetupActivity openSetupWaiting() {
		Settings.Global.putInt(ctx.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1);
		return Robolectric.buildActivity(AdbSetupActivity.class).setup().get();
	}

	private static void idleMain() {
		shadowOf(android.os.Looper.getMainLooper()).idle();
	}

	@Test public void sixDigitsTypedInTheSetupPairOnce() throws Exception {
		AdbSetupActivity a = openSetupWaiting();
		View root = a.getWindow().getDecorView();
		assertEquals(AdbPairing.State.WAITING, AdbPairing.state());
		EditText field = findField(root);
		assertNotNull(field);
		assertTrue("the field is on the code step", shown(field));
		Button pair = findButton(root, a.getString(R.string.car_apps_setup_pair));
		assertNotNull(pair);
		assertFalse("Pair waits for all 6 digits", pair.isEnabled());
		assertTrue("the notification stays as the fallback", hasReplyField(notifications()[0]));

		field.setText("12345");
		assertTrue(codes.isEmpty());
		assertFalse(pair.isEnabled());
		field.setText("123456"); // the 6th digit submits by itself
		awaitState(AdbPairing.State.DONE);
		idleMain();
		assertEquals("paired once, not again by the field and the button", List.of("123456"), codes);
		assertTrue(CarAppsFeature.isAdbPaired());
		assertFalse("the code step is over", shown(field));
		assertTrue(textOf(root).contains(a.getString(R.string.car_apps_setup_done)));
	}

	@Test public void aWrongCodeTypedInTheSetupSaysSoAndEmptiesTheFieldForTheNextOne() throws Exception {
		AdbSetupActivity a = openSetupWaiting();
		View root = a.getWindow().getDecorView();
		EditText field = findField(root);
		pairResult = false;
		field.setText("000000");
		awaitState(AdbPairing.State.WRONG_CODE);
		idleMain();
		assertTrue(textOf(root).contains(a.getString(R.string.car_apps_setup_wrong_code)));
		assertEquals("", field.getText().toString());
		assertTrue(field.isEnabled());
		assertFalse(CarAppsFeature.isAdbPaired());

		pairResult = true;
		field.setText("111111");
		awaitState(AdbPairing.State.DONE);
		assertEquals(List.of("000000", "111111"), codes);
	}

	@Test public void whilePairingTheFieldAndPairAreOffAndTheScreenSaysPairing() {
		me.aap.utils.async.Promise<Integer> port = new me.aap.utils.async.Promise<>();
		AdbPairing.pairingPort = c -> port;
		AdbSetupActivity a = openSetupWaiting();
		View root = a.getWindow().getDecorView();
		EditText field = findField(root);
		field.setText("123456");
		assertEquals(AdbPairing.State.WORKING, AdbPairing.state());
		assertFalse(field.isEnabled());
		assertFalse(findButtonAnyState(root, a.getString(R.string.car_apps_setup_pair)).isEnabled());
		assertTrue(textOf(root).contains(a.getString(R.string.car_apps_setup_working)));
		assertNull("nothing to press twice", findButton(root, a.getString(R.string.car_apps_setup_open_dev)));
		port.completeExceptionally(new TimeoutException());
	}

	/** The pairing window was gone: the same code can be sent again with Pair. */
	@Test public void afterAFailureThePairButtonSendsTheCodeAgain() throws Exception {
		AdbPairing.pairingPort = c -> failed(new TimeoutException());
		AdbSetupActivity a = openSetupWaiting();
		View root = a.getWindow().getDecorView();
		findField(root).setText("123456");
		awaitState(AdbPairing.State.FAILED);
		idleMain();
		assertTrue(textOf(root).contains(a.getString(R.string.car_apps_setup_failed)));
		Button pair = findButton(root, a.getString(R.string.car_apps_setup_pair));
		assertTrue(pair.isEnabled());
		AdbPairing.pairingPort = c -> completed(40369);
		pair.performClick();
		awaitState(AdbPairing.State.DONE);
		assertEquals(List.of("123456"), codes);
	}

	@Test public void withNotificationsOffTheCodeIsStillTypedInTheSetup() throws Exception {
		NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
		shadowOf(nm).setNotificationsEnabled(false);
		AdbSetupActivity a = openSetupWaiting();
		View root = a.getWindow().getDecorView();
		assertEquals(AdbPairing.State.NOTIFICATIONS_OFF, AdbPairing.state());
		assertTrue(textOf(root).contains(a.getString(R.string.car_apps_setup_notif_off)));
		assertNotNull("the way to Wireless debugging is still offered", findButton(root, a.getString(R.string.car_apps_setup_open_dev)));
		findField(root).setText("123456");
		awaitState(AdbPairing.State.DONE);
		assertEquals(List.of("123456"), codes);
	}

	@Test public void theCodeStepTellsToAlwaysAllowThisNetwork() {
		AdbSetupActivity a = openSetupWaiting();
		String text = textOf(a.getWindow().getDecorView());
		assertTrue(text.contains(a.getString(R.string.car_apps_setup_allow_network)));
		assertTrue(a.getString(R.string.car_apps_step_wireless_debugging).contains("Always allow on this network"));
		assertTrue(a.getString(R.string.car_apps_setup_allow_network).contains("Always allow on this network"));
	}

	@Test public void besideOnlyInSplitScreenOrOnALargeScreen() {
		assertFalse(AdbPairingSetup.beside(false, 411));
		assertTrue("already split", AdbPairingSetup.beside(true, 411));
		assertTrue("a Fold's inner screen or a tablet", AdbPairingSetup.beside(false, 600));
		assertFalse(AdbPairingSetup.beside(false, 599));
	}

	@Test @Config(qualifiers = "sw673dp")
	public void onALargeScreenWirelessDebuggingOpensNextToTheSetup() {
		AdbSetupActivity a = openSetupWaiting();
		View root = a.getWindow().getDecorView();
		assertTrue(textOf(root).contains(a.getString(R.string.car_apps_setup_code_hint_beside)));
		findButton(root, a.getString(R.string.car_apps_setup_open_dev)).performClick();
		android.content.Intent i = shadowOf(a).getNextStartedActivity();
		assertEquals(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, i.getAction());
		assertTrue((i.getFlags() & android.content.Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT) != 0);
		assertTrue((i.getFlags() & android.content.Intent.FLAG_ACTIVITY_NEW_TASK) != 0);
		assertEquals("toggle_adb_wireless", i.getStringExtra(":settings:fragment_args_key"));
	}

	@Test public void onAPhoneScreenWirelessDebuggingOpensOnTopAsBefore() {
		AdbSetupActivity a = openSetupWaiting();
		View root = a.getWindow().getDecorView();
		assertTrue(textOf(root).contains(a.getString(R.string.car_apps_setup_code_hint)));
		findButton(root, a.getString(R.string.car_apps_setup_open_dev)).performClick();
		android.content.Intent i = shadowOf(a).getNextStartedActivity();
		assertEquals(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, i.getAction());
		assertEquals(0, i.getFlags() & android.content.Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT);
	}

	@Test public void submitCodeOnlyWhileACodeIsAskedAndShowsItInTheSetup() throws Exception {
		assertFalse("no setup in progress", AdbPairing.submitCode(ctx, "123456"));
		assertFalse(AdbPairing.submitCode(null, "123456"));
		assertTrue(codes.isEmpty());
		me.aap.utils.async.Promise<Integer> port = new me.aap.utils.async.Promise<>();
		AdbPairing.pairingPort = c -> port;
		AdbSetupActivity a = openSetupWaiting();
		assertFalse("not 6 digits", AdbPairing.submitCode(ctx, "12a456"));
		assertEquals(AdbPairing.State.WAITING, AdbPairing.state());

		assertTrue(AdbPairing.submitCode(ctx, "123456"));
		assertEquals(AdbPairing.State.WORKING, AdbPairing.state());
		idleMain();
		assertEquals("the screen shows the code it pairs with", "123456", findField(a.getWindow().getDecorView()).getText().toString());
		assertFalse("a pairing runs", AdbPairing.submitCode(ctx, "654321"));
		port.complete(40369);
		awaitState(AdbPairing.State.DONE);
		assertEquals("filling the field did not pair a second time", List.of("123456"), codes);
		assertFalse("done", AdbPairing.submitCode(ctx, "111111"));
	}

	@Test public void aCodeReadAgainIsNotPairedTwiceButANewOneIs() throws Exception {
		AdbPairing.start(ctx);
		pairResult = false;
		assertTrue(AdbPairing.submitCode(ctx, "000000"));
		awaitState(AdbPairing.State.WRONG_CODE);
		assertFalse(AdbPairing.submitCode(ctx, "000000"));
		pairResult = true;
		assertTrue(AdbPairing.submitCode(ctx, "111111"));
		awaitState(AdbPairing.State.DONE);
		assertEquals(List.of("000000", "111111"), codes);
	}

	@Test public void submitCodeWorksFromAnyThreadAndNeverJournalsTheCode() throws Exception {
		me.app.fermatax.auto.carapps.PhoneAppsJournal j = me.app.fermatax.auto.carapps.JournalAssert.install();
		try {
			AdbPairing.start(ctx);
			java.util.concurrent.FutureTask<Boolean> task = new java.util.concurrent.FutureTask<>(
					() -> AdbPairing.submitCode(ctx, "975310"));
			new Thread(task).start();
			assertTrue(task.get(5, TimeUnit.SECONDS));
			awaitState(AdbPairing.State.DONE);
			assertEquals(List.of("975310"), codes);
			assertFalse(String.join("\n", j.lines()).contains("975310"));
		} finally {
			me.app.fermatax.auto.carapps.JournalAssert.uninstall();
		}
	}

	private static EditText findField(View v) {
		if (v instanceof EditText e) return e;
		if (v instanceof ViewGroup g) {
			for (int i = 0; i < g.getChildCount(); i++) {
				EditText e = findField(g.getChildAt(i));
				if (e != null) return e;
			}
		}
		return null;
	}

	private static boolean shown(View v) {
		for (; v != null; v = (v.getParent() instanceof View p) ? p : null) {
			if (v.getVisibility() != View.VISIBLE) return false;
		}
		return true;
	}

	private static Button findButtonAnyState(View v, String text) {
		if ((v instanceof Button b) && text.contentEquals(b.getText())) return b;
		if (v instanceof ViewGroup g) {
			for (int i = 0; i < g.getChildCount(); i++) {
				Button b = findButtonAnyState(g.getChildAt(i), text);
				if (b != null) return b;
			}
		}
		return null;
	}

	private static Button findButton(View v, String text) {
		if ((v instanceof Button b) && text.contentEquals(b.getText()) && (b.getVisibility() == View.VISIBLE)) return b;
		if (v instanceof ViewGroup g) {
			for (int i = 0; i < g.getChildCount(); i++) {
				Button b = findButton(g.getChildAt(i), text);
				if (b != null) return b;
			}
		}
		return null;
	}

	private static String textOf(View v) {
		if (v.getVisibility() != View.VISIBLE) return "";
		StringBuilder sb = new StringBuilder();
		if (v instanceof TextView t) sb.append(t.getText()).append('\n');
		if (v instanceof ViewGroup g) {
			for (int i = 0; i < g.getChildCount(); i++) sb.append(textOf(g.getChildAt(i)));
		}
		return sb.toString();
	}

	/** Settings' Start now row repeats how the setup ended only when it did not end well. */
	@Test
	public void outcomeNoticeOnlyAfterASetupThatDidNotEndWell() {
		assertEquals(0, AdbPairing.outcomeNotice(AdbPairing.State.DONE, AdbPairing.Outcome.READY));
		assertEquals(R.string.car_apps_setup_done_no_grant,
				AdbPairing.outcomeNotice(AdbPairing.State.DONE, AdbPairing.Outcome.NO_GRANT));
		assertEquals(R.string.car_apps_setup_done_not_started,
				AdbPairing.outcomeNotice(AdbPairing.State.DONE, AdbPairing.Outcome.NOT_STARTED));
		for (AdbPairing.State s : AdbPairing.State.values()) {
			if (s != AdbPairing.State.DONE) {
				assertEquals(s.name(), 0, AdbPairing.outcomeNotice(s, AdbPairing.Outcome.NO_GRANT));
			}
		}
	}
}
