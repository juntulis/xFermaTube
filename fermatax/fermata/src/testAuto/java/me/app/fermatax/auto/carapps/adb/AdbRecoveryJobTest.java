package me.app.fermatax.auto.carapps.adb;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.Settings;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import me.aap.fermata.ui.carapps.CarAppsFeature;
import me.aap.fermata.ui.carapps.RootState;
import me.app.fermatax.auto.carapps.AutoCarAppsBackend;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = me.aap.fermata.FermataApplication.class)
public class AdbRecoveryJobTest {
	private static final String ADB_WIFI = "adb_wifi_enabled";
	private static final String ADB_ENABLED = "adb_enabled";
	private Context ctx;
	private Predicate<Context> wifi;
	private SharedPreferences prefs;
	private final List<Integer> usbWrites = new ArrayList<>();

	@Before public void setUp() {
		ctx = RuntimeEnvironment.getApplication();
		prefs = ctx.getSharedPreferences("fermata", Context.MODE_PRIVATE);
		prefs.edit().clear().commit();
		wifi = AdbRecoveryJob.wifiCheck;
		AdbRecoveryJob.wifiCheck = c -> true;
		shadowOf((Application) ctx).grantPermissions("android.permission.WRITE_SECURE_SETTINGS");
		setAdbWifi(0);
		usbWrites.clear();
		AdbRecoveryJob.usbDebuggingWriter = (c, v) -> {
			usbWrites.add(v);
			Settings.Global.putInt(c.getContentResolver(), ADB_ENABLED, v);
		};
		CarAppsFeature.setState(RootState.ABSENT);
		CarAppsFeature.setAdbPaired(true);
		jobs().cancelAll();
	}

	@After public void tearDown() {
		assertFalse("the app never turns USB debugging off", usbWrites.contains(0));
		AdbRecoveryJob.usbDebuggingWriter = AdbRecoveryJob::putAdbEnabled;
		AdbRecoveryJob.wifiCheck = wifi;
		AdbRecoveryJob.adbWifiWriter = AdbRecoveryJob::putAdbWifi;
		CarAppsFeature.setState(RootState.ABSENT);
		CarAppsFeature.setAdbPaired(false);
		CarAppsFeature.setEnabled(new me.aap.utils.pref.BasicPreferenceStore(), true);
		AdbPairing.recoveryScheduler = () -> {
		};
	}

	private JobScheduler jobs() {
		return (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
	}

	/** The recovery job only; the keep-alive (AdbKeepAliveJobTest) is queued by some of the same triggers. */
	private int pendingJobs() {
		return (int) jobs().getAllPendingJobs().stream().filter(j -> j.getId() == AdbRecoveryJob.JOB_ID).count();
	}

	private int adbWifi() {
		return Settings.Global.getInt(ctx.getContentResolver(), ADB_WIFI, 0);
	}

	private void setAdbWifi(int value) {
		Settings.Global.putInt(ctx.getContentResolver(), ADB_WIFI, value);
	}

	private void setUsb(int value) {
		Settings.Global.putInt(ctx.getContentResolver(), ADB_ENABLED, value);
	}

	private int usb() {
		return Settings.Global.getInt(ctx.getContentResolver(), ADB_ENABLED, -1);
	}

	private boolean markerPresent() {
		return prefs.contains(AdbRecoveryJob.PREF_RESTORE);
	}

	/** Boot and update delivery, the job and every settings write reach the always-on journal with their values. */
	@Test public void theJournalFollowsTheReceiverTheJobAndTheSettings() {
		me.app.fermatax.auto.carapps.PhoneAppsJournal j = me.app.fermatax.auto.carapps.JournalAssert.install();
		try {
			new AdbRecoveryReceiver().onReceive(ctx, new Intent(Intent.ACTION_BOOT_COMPLETED));
			me.app.fermatax.auto.carapps.JournalAssert.has(j, "receiver", "type=boot");
			me.app.fermatax.auto.carapps.JournalAssert.has(j, "recovery_job", "state=scheduled");
			new AdbRecoveryReceiver().onReceive(ctx, new Intent(Intent.ACTION_MY_PACKAGE_REPLACED));
			me.app.fermatax.auto.carapps.JournalAssert.has(j, "receiver", "type=update");
			me.app.fermatax.auto.carapps.JournalAssert.has(j, "recovery_job", "state=pending");

			assertTrue(AdbRecoveryJob.enableAdbWifi(ctx));
			me.app.fermatax.auto.carapps.JournalAssert.has(j, "adb_wifi", "state=enable", "from=0", "to=1", "result=written");
			AdbRecoveryJob.restoreAdbWifi(ctx);
			me.app.fermatax.auto.carapps.JournalAssert.has(j, "adb_wifi", "state=restore", "from=1", "to=0", "result=written");

			Settings.Global.putInt(ctx.getContentResolver(), ADB_ENABLED, 0);
			AdbRecoveryJob.ensureUsbDebugging(ctx);
			me.app.fermatax.auto.carapps.JournalAssert.has(j, "usb_debugging", "result=written");

			CarAppsFeature.setAdbPaired(false);
			assertNull(AdbRecoveryJob.start(ctx, retry -> { }));
			me.app.fermatax.auto.carapps.JournalAssert.has(j, "recovery_job", "state=skipped", "reason=not_eligible");
		} finally {
			me.app.fermatax.auto.carapps.JournalAssert.uninstall();
		}
	}

	@Test public void usbDebuggingIsTurnedOnWhenItIsOff() {
		setUsb(0);

		AdbRecoveryJob.ensureUsbDebugging(ctx);

		assertEquals(List.of(1), usbWrites);
		assertEquals(1, usb());
		assertFalse("no marker: it is never given back", markerPresent());
	}

	@Test public void usbDebuggingIsTurnedOnWhenUnreadable() {
		assertEquals("absent, as Android 17 hides it from apps", -1, usb());

		AdbRecoveryJob.ensureUsbDebugging(ctx);

		assertEquals(List.of(1), usbWrites);
	}

	@Test public void usbDebuggingAlreadyOnIsNotWritten() {
		setUsb(1);

		AdbRecoveryJob.ensureUsbDebugging(ctx);

		assertTrue(usbWrites.isEmpty());
		assertEquals(1, usb());
	}

	@Test public void usbDebuggingIsNotWrittenWithoutThePermission() {
		shadowOf((Application) ctx).denyPermissions("android.permission.WRITE_SECURE_SETTINGS");

		AdbRecoveryJob.ensureUsbDebugging(ctx);

		assertTrue(usbWrites.isEmpty());
		assertEquals(-1, usb());
	}

	@Test public void aRefusedUsbDebuggingWriteIsSwallowed() {
		AdbRecoveryJob.usbDebuggingWriter = (c, v) -> {
			throw new SecurityException("not granted");
		};

		AdbRecoveryJob.ensureUsbDebugging(ctx);

		assertEquals(-1, usb());
	}

	@Test public void theAppNeverWritesUsbDebuggingOffAcrossEnableAndRestore() {
		AdbRecoveryJob.ensureUsbDebugging(ctx);
		AdbRecoveryJob.enableAdbWifi(ctx);
		AdbRecoveryJob.restoreAdbWifi(ctx);
		setUsb(0);
		AdbRecoveryJob.ensureUsbDebugging(ctx);

		assertEquals(List.of(1, 1), usbWrites); // tearDown asserts no 0 anywhere
	}

	@Test public void markerIsWrittenBeforeTheSettingIsEnabled() {
		List<String> writes = new ArrayList<>();
		AdbRecoveryJob.adbWifiWriter = (c, v) -> {
			writes.add(v + ":marker=" + markerPresent());
			return AdbRecoveryJob.putAdbWifi(c, v);
		};

		AdbRecoveryJob.enableAdbWifi(ctx);

		assertEquals(List.of("1:marker=true"), writes);
		assertEquals(1, adbWifi());
		assertTrue(markerPresent());
	}

	@Test public void restoreGivesTheValueBackThenClearsTheMarker() {
		AdbRecoveryJob.enableAdbWifi(ctx);
		List<String> writes = new ArrayList<>();
		AdbRecoveryJob.adbWifiWriter = (c, v) -> {
			writes.add(v + ":marker=" + markerPresent());
			return AdbRecoveryJob.putAdbWifi(c, v);
		};

		AdbRecoveryJob.restoreAdbWifi(ctx);

		assertEquals(List.of("0:marker=true"), writes); // the marker outlives the write: a kill in between repairs again
		assertEquals(0, adbWifi());
		assertFalse(markerPresent());
	}

	@Test public void aValueTheUserSetIsLeftAlone() {
		setAdbWifi(1);
		AdbRecoveryJob.adbWifiWriter = (c, v) -> {
			throw new AssertionError("must not write");
		};

		AdbRecoveryJob.enableAdbWifi(ctx);
		AdbRecoveryJob.restoreAdbWifi(ctx);

		assertEquals(1, adbWifi());
		assertFalse(markerPresent());
	}

	@Test public void nothingIsEnabledWithoutWifiOrThePermission() {
		AdbRecoveryJob.adbWifiWriter = (c, v) -> {
			throw new AssertionError("must not write");
		};
		AdbRecoveryJob.wifiCheck = c -> false;
		AdbRecoveryJob.enableAdbWifi(ctx);
		AdbRecoveryJob.wifiCheck = c -> true;
		shadowOf((Application) ctx).denyPermissions("android.permission.WRITE_SECURE_SETTINGS");
		AdbRecoveryJob.enableAdbWifi(ctx);
		assertEquals(0, adbWifi());
		assertFalse(markerPresent());
	}

	@Test public void aSecondEnableKeepsTheFirstPreviousValue() {
		AdbRecoveryJob.enableAdbWifi(ctx);
		AdbRecoveryJob.enableAdbWifi(ctx);

		AdbRecoveryJob.restoreAdbWifi(ctx);

		assertEquals(0, adbWifi()); // the second call must not take our own 1 for the user's value
	}

	@Test public void aRetryTurnsItOnAgainWithoutTouchingTheSavedValue() {
		AdbRecoveryJob.enableAdbWifi(ctx);
		setAdbWifi(0); // switched off meanwhile: a network change, or the user
		List<String> writes = new ArrayList<>();
		AdbRecoveryJob.adbWifiWriter = (c, v) -> {
			writes.add(v + ":marker=" + prefs.getInt(AdbRecoveryJob.PREF_RESTORE, -1));
			return AdbRecoveryJob.putAdbWifi(c, v);
		};

		AdbRecoveryJob.enableAdbWifi(ctx);

		assertEquals(List.of("1:marker=0"), writes);
		assertEquals(1, adbWifi());
		AdbRecoveryJob.restoreAdbWifi(ctx);
		assertEquals(0, adbWifi());
		assertFalse(markerPresent());
	}

	@Test public void aRetryWithoutWifiOrPermissionDoesNotTurnItOnAgain() {
		AdbRecoveryJob.enableAdbWifi(ctx);
		setAdbWifi(0);
		AdbRecoveryJob.wifiCheck = c -> false;
		AdbRecoveryJob.adbWifiWriter = (c, v) -> {
			throw new AssertionError("must not write");
		};

		AdbRecoveryJob.enableAdbWifi(ctx);

		assertTrue(markerPresent());
	}

	@Test public void restoreKeepsTheMarkerWhenTheWriteIsRefused() {
		AdbRecoveryJob.enableAdbWifi(ctx);
		AdbRecoveryJob.adbWifiWriter = (c, v) -> {
			throw new SecurityException("revoked");
		};

		AdbRecoveryJob.restoreAdbWifi(ctx);

		assertTrue(markerPresent());
		assertEquals(1, adbWifi());
	}

	@Test public void restoreKeepsTheMarkerWhenTheSettingIsNotStored() {
		AdbRecoveryJob.enableAdbWifi(ctx);
		me.app.fermatax.auto.carapps.PhoneAppsJournal j = me.app.fermatax.auto.carapps.JournalAssert.install();
		try {
			AdbRecoveryJob.adbWifiWriter = (c, v) -> false; // Settings.Global.putInt returned false

			AdbRecoveryJob.restoreAdbWifi(ctx);

			assertTrue("tried again later", markerPresent());
			assertEquals(1, adbWifi());
			me.app.fermatax.auto.carapps.JournalAssert.has(j, "adb_wifi", "state=restore", "result=failed",
					"reason=not_written");
		} finally {
			me.app.fermatax.auto.carapps.JournalAssert.uninstall();
		}
	}

	@Test public void enableThatIsNotStoredDropsTheMarker() {
		AdbRecoveryJob.adbWifiWriter = (c, v) -> false;

		assertFalse(AdbRecoveryJob.enableAdbWifi(ctx));

		assertFalse(markerPresent());
		assertEquals(0, adbWifi());
	}

	/** Without the user's value on disk a kill could never give it back: the setting is not switched on then. */
	@Test public void enableDoesNotSwitchOnWhenTheMarkerIsNotSaved() {
		AdbRecoveryJob.adbWifiWriter = (c, v) -> {
			throw new AssertionError("must not write");
		};

		assertFalse(AdbRecoveryJob.enableAdbWifi(failingCommits()));

		assertEquals(0, adbWifi());
		assertFalse(markerPresent());
	}

	private void afterReRegisterGap() {
		shadowOf(android.os.Looper.getMainLooper()).idleFor(
				java.time.Duration.ofMillis(AdbRecoveryJob.REREGISTER_GAP_MS + 100));
	}

	/** The start ended inside the gap: its restore wins, the delayed "on again" of the old re-registration does nothing. */
	@Test public void theDelayedOnAgainBelongsToItsOwnReRegistration() {
		assertTrue(AdbRecoveryJob.enableAdbWifi(ctx)); // the user's 0 in the marker
		AdbRecoveryJob.reRegisterAdbWifi(ctx);
		assertEquals(0, adbWifi());

		AdbRecoveryJob.restoreAdbWifi(ctx);
		assertFalse(markerPresent());
		// a new owner has saved the user's 0 but not switched anything yet
		prefs.edit().putInt(AdbRecoveryJob.PREF_RESTORE, 0).commit();
		afterReRegisterGap();

		assertEquals("not switched on by the old re-registration", 0, adbWifi());
	}

	@Test public void theDelayedOnAgainRunsForItsOwnReRegistration() {
		assertTrue(AdbRecoveryJob.enableAdbWifi(ctx));
		AdbRecoveryJob.reRegisterAdbWifi(ctx);
		afterReRegisterGap();

		assertEquals(1, adbWifi());
		AdbRecoveryJob.restoreAdbWifi(ctx);
		assertEquals(0, adbWifi());
		assertFalse(markerPresent());
	}

	@Test public void reRegisterSwitchesNothingWhenTheMarkerIsNotSaved() {
		setAdbWifi(1); // the user's own 1: the marker would be written by the re-registration
		AdbRecoveryJob.adbWifiWriter = (c, v) -> {
			throw new AssertionError("must not write");
		};

		AdbRecoveryJob.reRegisterAdbWifi(failingCommits());
		afterReRegisterGap();

		assertEquals(1, adbWifi());
		assertFalse(markerPresent());
		assertFalse(prefs.contains(AdbRecoveryJob.PREF_REREGISTERED));
	}

	@Test public void reRegisterOffNotStoredLeavesNoMarkerAndNoOnAgain() {
		setAdbWifi(1);
		List<Integer> writes = new ArrayList<>();
		AdbRecoveryJob.adbWifiWriter = (c, v) -> {
			writes.add(v);
			return false;
		};

		AdbRecoveryJob.reRegisterAdbWifi(ctx);
		afterReRegisterGap();

		assertEquals("only the off, not stored", List.of(0), writes);
		assertEquals(1, adbWifi());
		assertFalse("the user's 1 is still there, nothing to give back", markerPresent());
	}

	@Test public void reRegisterOnAgainNotStoredKeepsTheMarker() {
		assertTrue(AdbRecoveryJob.enableAdbWifi(ctx));
		AdbRecoveryJob.reRegisterAdbWifi(ctx);
		AdbRecoveryJob.adbWifiWriter = (c, v) -> false;
		afterReRegisterGap();

		assertEquals(0, prefs.getInt(AdbRecoveryJob.PREF_RESTORE, -1));
	}

	/** The marker removal is checked: the restore is done, a failed commit is tried again and then logged. */
	@Test public void aMarkerThatCannotBeRemovedIsLogged() {
		assertTrue(AdbRecoveryJob.enableAdbWifi(ctx));
		me.app.fermatax.auto.carapps.PhoneAppsJournal j = me.app.fermatax.auto.carapps.JournalAssert.install();
		try {
			AdbRecoveryJob.restoreAdbWifi(failingCommits());

			assertEquals(0, adbWifi());
			me.app.fermatax.auto.carapps.JournalAssert.has(j, "adb_wifi", "state=marker_clear", "result=failed");
		} finally {
			me.app.fermatax.auto.carapps.JournalAssert.uninstall();
		}
	}

	@Test public void aRefusedRecoveryScheduleIsLoggedAsAFailure() {
		shadowOf(jobs()).failOnJob(AdbRecoveryJob.JOB_ID);
		me.app.fermatax.auto.carapps.PhoneAppsJournal j = me.app.fermatax.auto.carapps.JournalAssert.install();
		try {
			AdbRecoveryJob.schedule(ctx);

			assertEquals(0, pendingJobs());
			me.app.fermatax.auto.carapps.JournalAssert.has(j, "recovery_job", "state=schedule_failed",
					"error=result_" + JobScheduler.RESULT_FAILURE);
			for (String line : j.lines()) assertFalse(line, line.contains("state=scheduled"));
		} finally {
			me.app.fermatax.auto.carapps.JournalAssert.uninstall();
		}
	}

	/** The real preferences, but every commit reports a failed disk write (as Android: the change stays in memory). */
	private Context failingCommits() {
		SharedPreferences real = prefs;
		SharedPreferences failing = (SharedPreferences) java.lang.reflect.Proxy.newProxyInstance(
				getClass().getClassLoader(), new Class<?>[]{SharedPreferences.class}, (p, m, args) -> {
					if (!m.getName().equals("edit")) return m.invoke(real, args);
					SharedPreferences.Editor editor = real.edit();
					return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
							new Class<?>[]{SharedPreferences.Editor.class}, new java.lang.reflect.InvocationHandler() {
								@Override public Object invoke(Object proxy, java.lang.reflect.Method em, Object[] eargs)
										throws Throwable {
									if (em.getName().equals("commit")) {
										editor.commit();
										return false;
									}
									Object r = em.invoke(editor, eargs);
									return (r == editor) ? proxy : r;
								}
							});
				});
		return new android.content.ContextWrapper(ctx) {
			@Override public SharedPreferences getSharedPreferences(String name, int mode) {
				return failing;
			}
		};
	}

	@Test public void startupRepairsASettingLeftOnByAKilledRun() {
		prefs.edit().putInt(AdbRecoveryJob.PREF_RESTORE, 0).commit();
		setAdbWifi(1);

		AutoCarAppsBackend.install(ctx);

		assertEquals(0, adbWifi());
		assertFalse(markerPresent());
	}

	@Test public void startupWiresTheHookThatPairingCalls() {
		AutoCarAppsBackend.install(ctx);
		assertEquals(0, pendingJobs());

		AdbPairing.recoveryScheduler.run();

		assertEquals(1, pendingJobs());
	}

	@Test public void scheduleBuildsOneJobOnAnyWifiMeteredOrNot() {
		AdbRecoveryJob.schedule(ctx);
		AdbRecoveryJob.schedule(ctx);

		assertEquals(1, pendingJobs());
		JobInfo job = jobs().getAllPendingJobs().get(0);
		assertEquals(AdbRecoveryJob.JOB_ID, job.getId());
		android.net.NetworkRequest network = job.getRequiredNetwork();
		assertNotNull("the constraint must be the same Wi-Fi the job checks", network);
		assertTrue(network.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI));
		assertFalse("the command is loopback only: a home Wi-Fi flagged metered must recover too",
				network.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
		assertFalse(job.isPeriodic());
		assertEquals(AdbRecoveryJob.class.getName(), job.getService().getClassName());
	}

	@Test public void scheduleNeedsAPairingAndNoUsableRoot() {
		CarAppsFeature.setAdbPaired(false);
		AdbRecoveryJob.schedule(ctx);
		assertEquals(0, pendingJobs());

		CarAppsFeature.setAdbPaired(true);
		CarAppsFeature.setState(RootState.GRANTED);
		AdbRecoveryJob.schedule(ctx);
		assertEquals("root phones never schedule", 0, pendingJobs());

		CarAppsFeature.setState(RootState.AVAILABLE);
		AdbRecoveryJob.schedule(ctx);
		assertEquals(1, pendingJobs());
	}

	/** I3 (b, c): a process restart queues the job once (paired, not running, none queued), and it is visible. */
	@Test public void appStartQueuesTheJobOnceWhenPairedAndNotRunning() {
		me.app.fermatax.auto.carapps.CarDisplayClient.get().resetForTesting(); // IDLE, as in a new process
		AutoCarAppsBackend.install(ctx);
		assertFalse(AdbRecoveryJob.isPending(ctx));
		assertFalse(CarAppsFeature.backend().recoveryPending(ctx));

		CarAppsFeature.onAppStart(ctx);
		assertEquals(1, pendingJobs());
		assertTrue(AdbRecoveryJob.isPending(ctx));
		assertTrue(CarAppsFeature.backend().recoveryPending(ctx));

		CarAppsFeature.onAppStart(ctx);
		assertEquals("one job, not one per start", 1, pendingJobs());

		jobs().cancelAll();
		assertFalse(AdbRecoveryJob.isPending(ctx));
		CarAppsFeature.setAdbPaired(false);
		CarAppsFeature.onAppStart(ctx);
		assertEquals("not paired: nothing to start", 0, pendingJobs());

		CarAppsFeature.setAdbPaired(true);
		CarAppsFeature.setState(RootState.GRANTED);
		CarAppsFeature.onAppStart(ctx);
		assertEquals("root phones start it through su", 0, pendingJobs());

		CarAppsFeature.setState(RootState.ABSENT);
		CarAppsFeature.setEnabled(new me.aap.utils.pref.BasicPreferenceStore(), false);
		CarAppsFeature.onAppStart(ctx);
		assertEquals("turned off", 0, pendingJobs());
	}

	private void broadcast(String action) {
		new AdbRecoveryReceiver().onReceive(ctx, new Intent(action));
	}

	@Test public void bootAndUpdateScheduleWhenPaired() {
		broadcast(Intent.ACTION_BOOT_COMPLETED);
		assertEquals(1, pendingJobs());

		jobs().cancelAll();
		broadcast(Intent.ACTION_MY_PACKAGE_REPLACED);
		assertEquals(1, pendingJobs());
	}

	@Test public void bootAndUpdateDoNothingWhenNotPaired() {
		CarAppsFeature.setAdbPaired(false);
		broadcast(Intent.ACTION_BOOT_COMPLETED);
		broadcast(Intent.ACTION_MY_PACKAGE_REPLACED);
		assertEquals(0, pendingJobs());
	}

	@Test public void bootDoesNothingOnRootPhones() {
		CarAppsFeature.setState(RootState.GRANTED);
		broadcast(Intent.ACTION_BOOT_COMPLETED);
		assertEquals(0, pendingJobs());
	}

	@Test public void otherBroadcastsAreIgnored() {
		broadcast(Intent.ACTION_USER_PRESENT);
		new AdbRecoveryReceiver().onReceive(ctx, new Intent());
		new AdbRecoveryReceiver().onReceive(ctx, null);
		assertEquals(0, pendingJobs());
	}

	/** Phone Apps turned off: the queued job is cancelled, and neither a broadcast nor a queued run starts anything. */
	@Test public void turnedOffTheJobIsCancelledAndNothingSchedulesOrRunsIt() {
		AdbRecoveryJob.schedule(ctx);
		assertEquals(1, pendingJobs());

		CarAppsFeature.setEnabled(new me.aap.utils.pref.BasicPreferenceStore(), false);
		assertEquals("cancelled", 0, pendingJobs());
		AdbRecoveryJob.schedule(ctx);
		broadcast(Intent.ACTION_BOOT_COMPLETED);
		broadcast(Intent.ACTION_MY_PACKAGE_REPLACED);
		assertEquals(0, pendingJobs());
		assertNull("a run already queued does nothing", AdbRecoveryJob.start(ctx, retry -> fail("no run")));
		assertTrue("the pairing is kept", CarAppsFeature.isAdbPaired());

		CarAppsFeature.setEnabled(new me.aap.utils.pref.BasicPreferenceStore(), true);
		broadcast(Intent.ACTION_BOOT_COMPLETED);
		assertEquals("on again, the same pairing recovers", 1, pendingJobs());
	}
}
