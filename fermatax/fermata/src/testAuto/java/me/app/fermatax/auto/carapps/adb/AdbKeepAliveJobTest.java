package me.app.fermatax.auto.carapps.adb;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Looper;
import android.provider.Settings;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.net.Socket;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import io.github.muntashirakon.adb.AdbPairingRequiredException;
import me.aap.fermata.ui.carapps.CarAppsFeature;
import me.aap.fermata.ui.carapps.RootState;
import me.aap.utils.async.Completed;
import me.app.fermatax.auto.carapps.CarDisplayClient;
import me.app.fermatax.auto.carapps.JournalAssert;
import me.app.fermatax.auto.carapps.PhoneAppsJournal;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = me.aap.fermata.FermataApplication.class)
public class AdbKeepAliveJobTest {
	private static final String ADB_WIFI = "adb_wifi_enabled";
	private static final long NOW = 1_800_000_000_000L;
	private static final long DAY = AdbKeepAlivePolicy.DAY_MS;

	@Rule public TemporaryFolder folder = new TemporaryFolder();
	private Context ctx;
	private SharedPreferences prefs;
	private Predicate<Context> wifi;
	private java.util.function.BooleanSupplier startOwns;
	private java.util.function.Function<Context, Object> wifiNetwork;
	private ScheduledExecutorService scheduler;
	private File files;
	private final List<String> commands = new ArrayList<>();
	/** adb_wifi_enabled seen by the transport when it connects. */
	private final List<Integer> adbWifiAtConnect = new ArrayList<>();
	private Exception transportError;
	private final AtomicInteger finished = new AtomicInteger();
	private PhoneAppsJournal journal;

	@Before public void setUp() throws Exception {
		ctx = RuntimeEnvironment.getApplication();
		prefs = ctx.getSharedPreferences("fermata", Context.MODE_PRIVATE);
		prefs.edit().clear().commit();
		wifi = AdbRecoveryJob.wifiCheck;
		startOwns = AdbKeepAliveJob.startOwnsSetting;
		wifiNetwork = AdbRecoveryJob.wifiNetwork;
		AdbRecoveryJob.wifiCheck = c -> true;
		AdbRecoveryJob.refusedWifi = null;
		shadowOf((Application) ctx).grantPermissions("android.permission.WRITE_SECURE_SETTINGS");
		setAdbWifi(0);
		CarAppsFeature.setState(RootState.ABSENT);
		CarAppsFeature.setAdbPaired(true);
		CarDisplayClient.get().resetForTesting();
		jobs().cancelAll();
		scheduler = Executors.newSingleThreadScheduledExecutor();
		files = folder.newFolder();
		AdbKeepAliveJob.clock = () -> NOW;
		AdbKeepAliveJob.portFinder = (c, ms) -> Completed.completed(37001);
		AdbKeepAliveJob.adbFactory = c -> new LocalAdb(files, Runnable::run, scheduler, this::transport, 3000);
		journal = JournalAssert.install();
	}

	@After public void tearDown() {
		assertFalse("every run releases its hold on the setting", AdbRecoveryJob.keepAliveActive());
		AdbKeepAliveJob.startOwnsSetting = startOwns;
		AdbRecoveryJob.wifiNetwork = wifiNetwork;
		JournalAssert.uninstall();
		scheduler.shutdownNow();
		AdbKeepAliveJob.clock = System::currentTimeMillis;
		AdbKeepAliveJob.portFinder = AdbConnectPort::find;
		AdbKeepAliveJob.adbFactory = LocalAdb::new;
		AdbRecoveryJob.wifiCheck = wifi;
		AdbRecoveryJob.refusedWifi = null;
		AdbRecoveryJob.adbWifiWriter = AdbRecoveryJob::putAdbWifi;
		CarAppsFeature.setState(RootState.ABSENT);
		CarAppsFeature.setAdbPaired(false);
		CarAppsFeature.setEnabled(new me.aap.utils.pref.BasicPreferenceStore(), true);
	}

	private LocalAdb.Transport transport(String host, Socket socket, PrivateKey key, Certificate cert, int timeout) {
		return new LocalAdb.Transport() {
			@Override public boolean pair(int port, String code) {
				return true;
			}

			@Override public void run(int port, String destination) throws Exception {
				adbWifiAtConnect.add(adbWifi());
				commands.add(destination);
				if (transportError != null) throw transportError;
			}

			@Override public void close() {
			}
		};
	}

	private JobScheduler jobs() {
		return (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
	}

	private JobInfo keepAliveJob() {
		for (JobInfo j : jobs().getAllPendingJobs()) if (j.getId() == AdbKeepAliveJob.JOB_ID) return j;
		return null;
	}

	private int adbWifi() {
		return Settings.Global.getInt(ctx.getContentResolver(), ADB_WIFI, 0);
	}

	private void setAdbWifi(int value) {
		Settings.Global.putInt(ctx.getContentResolver(), ADB_WIFI, value);
	}

	private void lastOk(long ms) {
		prefs.edit().putLong(AdbKeepAliveJob.PREF_LAST_OK, ms).commit();
	}

	/** Starts a run and lets its posted finish through; true when a run was started. */
	private boolean runJob() {
		AdbKeepAliveJob.Run run = AdbKeepAliveJob.start(ctx, finished::incrementAndGet);
		shadowOf(Looper.getMainLooper()).idle();
		return run != null;
	}

	@Test public void schedulesOnePeriodicPersistedJobOnAnyWifi() {
		AdbKeepAliveJob.schedule(ctx);
		AdbKeepAliveJob.schedule(ctx);

		assertEquals(1, jobs().getAllPendingJobs().size());
		JobInfo job = keepAliveJob();
		assertNotNull(job);
		assertTrue(job.isPeriodic());
		assertEquals(AdbKeepAliveJob.PERIOD_MS, job.getIntervalMillis());
		assertTrue("kept over reboots", job.isPersisted());
		android.net.NetworkRequest network = job.getRequiredNetwork();
		assertNotNull(network);
		assertTrue(network.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI));
		assertFalse("loopback only: a metered home Wi-Fi counts",
				network.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
		assertEquals(AdbKeepAliveJob.class.getName(), job.getService().getClassName());
		JournalAssert.has(journal, "adb_keep_alive", "state=scheduled");
	}

	@Test public void aRefusedScheduleIsLoggedAsAFailure() {
		shadowOf(jobs()).failOnJob(AdbKeepAliveJob.JOB_ID);

		AdbKeepAliveJob.schedule(ctx);

		assertNull(keepAliveJob());
		JournalAssert.has(journal, "adb_keep_alive", "state=schedule_failed",
				"error=result_" + JobScheduler.RESULT_FAILURE);
		for (String line : journal.lines()) assertFalse(line, line.contains("state=scheduled"));
	}

	/** Recovery job, a start's end or the startup repair: none switches it off under a keep-alive still connecting. */
	@Test public void aRestoreElsewhereWaitsForTheKeepAliveConnecting() {
		AdbKeepAliveJob.portFinder = (c, ms) -> new me.aap.utils.async.Promise<>(); // still looking for the port
		AdbKeepAliveJob.Run run = AdbKeepAliveJob.start(ctx, finished::incrementAndGet);
		assertNotNull(run);
		assertEquals(1, adbWifi());
		assertTrue(AdbRecoveryJob.keepAliveActive());

		AdbRecoveryJob.restoreAdbWifi(ctx);

		assertEquals("still on while the keep-alive connects", 1, adbWifi());
		assertEquals("the user's value is kept", 0, prefs.getInt(AdbRecoveryJob.PREF_RESTORE, -1));
		JournalAssert.has(journal, "adb_wifi", "state=restore", "result=deferred", "reason=keep_alive");

		run.cancel();
		shadowOf(Looper.getMainLooper()).idle();

		assertFalse(AdbRecoveryJob.keepAliveActive());
		assertEquals("the keep-alive's end gives it back", 0, adbWifi());
		assertFalse(prefs.contains(AdbRecoveryJob.PREF_RESTORE));
	}

	/**
	 * A start that owned the setting when the keep-alive ended, and ended right then on another thread: its restore must
	 * not be lost between the keep-alive's look at the start and its count going to 0 (the decision is taken under the lock).
	 */
	@Test public void aStartEndingAsTheKeepAliveEndsLeavesNothingOn() throws Exception {
		AdbKeepAliveJob.portFinder = (c, ms) -> new me.aap.utils.async.Promise<>();
		AdbKeepAliveJob.Run run = AdbKeepAliveJob.start(ctx, finished::incrementAndGet);
		assertNotNull(run);
		assertEquals(1, adbWifi());
		Thread[] startEnd = new Thread[1];
		AdbKeepAliveJob.startOwnsSetting = () -> {
			// asked while the start still owns it; the start ends now and gives the setting back from its own thread
			startEnd[0] = new Thread(() -> AdbRecoveryJob.restoreAdbWifi(ctx));
			startEnd[0].start();
			try {
				startEnd[0].join(300);
			} catch (InterruptedException e) {
				throw new AssertionError(e);
			}
			return true;
		};

		run.cancel();
		startEnd[0].join(5000);
		shadowOf(Looper.getMainLooper()).idle();

		assertFalse(startEnd[0].isAlive());
		assertEquals("given back by the start, after the keep-alive let go", 0, adbWifi());
		assertFalse(prefs.contains(AdbRecoveryJob.PREF_RESTORE));
	}

	private void later(long ms) {
		shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms));
	}

	/** Switched on in a cable session it stays on until that is over: off under the session broke it off. */
	@Test public void theCableHoldsTheSettingUntilItIsOver() {
		AdbRecoveryJob.cableBegins(ctx);
		AdbRecoveryJob.cableRuns(ctx);
		assertEquals("not before the session's own start", 0, adbWifi());
		assertEquals(" (wireless debugging off)", AdbRecoveryJob.cableHoldState(ctx));
		assertTrue(AdbRecoveryJob.enableAdbWifi(ctx)); // the start
		assertEquals(" (wireless debugging on)", AdbRecoveryJob.cableHoldState(ctx));
		AdbRecoveryJob.restoreAdbWifi(ctx); // its end
		assertEquals("not under the session", 1, adbWifi());

		AdbRecoveryJob.cableEnds(ctx);
		later(AdbRecoveryJob.CABLE_RELEASE_MS - 100);
		assertEquals("the pulled cable changes the USB mode once more", 1, adbWifi());
		AdbRecoveryJob.cableRuns(ctx); // in again
		later(60_000);
		assertEquals(1, adbWifi());

		AdbRecoveryJob.cableEnds(ctx);
		AdbRecoveryJob.cableEnds(ctx);
		later(60_000);
		assertEquals(0, adbWifi());
		assertFalse(AdbRecoveryJob.keepAliveActive());
		assertFalse(prefs.contains(AdbRecoveryJob.PREF_RESTORE));
		assertEquals("", AdbRecoveryJob.cableHoldState(ctx));
	}

	/** Left on over the change to the cable it would announce a port nobody listens on any more. */
	@Test public void theNextChangeToTheCableStartsWithItOff() {
		AdbRecoveryJob.cableRuns(ctx);
		AdbRecoveryJob.enableAdbWifi(ctx);
		AdbRecoveryJob.restoreAdbWifi(ctx);
		AdbRecoveryJob.cableEnds(ctx);
		later(5_000);
		assertEquals(1, adbWifi());

		AdbRecoveryJob.cableBegins(ctx);
		assertEquals(0, adbWifi());
		assertFalse(prefs.contains(AdbRecoveryJob.PREF_RESTORE));
		assertTrue("the cable's hold is its own", AdbRecoveryJob.keepAliveActive());
		AdbRecoveryJob.enableAdbWifi(ctx);
		later(60_000);
		assertEquals("the end of the last cable is forgotten", 1, adbWifi());
		AdbRecoveryJob.cableOver(ctx);
		assertEquals(0, adbWifi());
	}

	/** The start under way loses its adbd with the change: it must not keep the setting on over it. */
	@Test public void aStartUnderWayDoesNotKeepItOnOverTheChange() {
		AdbRecoveryJob.enableAdbWifi(ctx);
		AdbKeepAliveJob.startOwnsSetting = () -> true;
		AdbRecoveryJob.cableBegins(ctx);
		assertEquals(0, adbWifi());
		assertFalse(prefs.contains(AdbRecoveryJob.PREF_RESTORE));
		AdbKeepAliveJob.startOwnsSetting = () -> false;
		AdbRecoveryJob.cableOver(ctx);
		assertEquals(0, adbWifi());
	}

	/** Paired only while the car already held the phone by the cable: no session start told of it. */
	@Test public void aStartUnderACableNobodyAnnouncedHoldsItToo() throws Exception {
		try {
			carOn("usb");
			assertTrue(AdbRecoveryJob.enableAdbWifi(ctx));
			AdbRecoveryJob.restoreAdbWifi(ctx); // the start's end
			later(120_000);
			assertEquals("not under the session", 1, adbWifi());
			carOn(null);
			later(AdbRecoveryJob.CABLE_RELEASE_MS);
			assertEquals(0, adbWifi());
			assertFalse(AdbRecoveryJob.keepAliveActive());
		} finally {
			carOn(null);
		}
	}

	/** The cable came between the start's question and its write. */
	@Test public void aReRegistrationAsksAboutTheCableOnceMore() {
		AdbRecoveryJob.enableAdbWifi(ctx);
		assertTrue(AdbRecoveryJob.canReRegisterAdbWifi(ctx));
		AdbRecoveryJob.cableRuns(ctx);
		AdbRecoveryJob.reRegisterAdbWifi(ctx);
		assertEquals(1, adbWifi());
		AdbRecoveryJob.cableOver(ctx);
		assertEquals(0, adbWifi());
	}

	@Test public void aWifiSessionGivesItBackAtOnceUnlessAStartNeedsIt() {
		AdbRecoveryJob.cableRuns(ctx);
		AdbRecoveryJob.enableAdbWifi(ctx);
		AdbKeepAliveJob.startOwnsSetting = () -> true;
		AdbRecoveryJob.cableOver(ctx);
		assertEquals("a start runs", 1, adbWifi());
		assertFalse(AdbRecoveryJob.keepAliveActive());
		AdbRecoveryJob.restoreAdbWifi(ctx); // its end
		assertEquals(0, adbWifi());
		AdbRecoveryJob.cableOver(ctx); // no cable: nothing to end
		assertFalse(AdbRecoveryJob.keepAliveActive());
	}

	private static void carOn(String transport) throws Exception {
		java.lang.reflect.Field f = me.aap.fermata.projection.CarLinkState.class.getDeclaredField("transport");
		f.setAccessible(true);
		f.set(null, transport);
	}

	/** Neither the give-back nor a re-registration while the car holds the phone by USB, or is about to. */
	@Test public void nothingSwitchesItOffUnderTheCarsCable() throws Exception {
		try {
			assertEquals("setting_off", AdbRecoveryJob.reRegisterBlocker(ctx));
			carOn("wifi");
			AdbRecoveryJob.cableBegins(ctx);
			assertEquals("on the way", "cable", AdbRecoveryJob.reRegisterBlocker(ctx));
			AdbRecoveryJob.enableAdbWifi(ctx);
			AdbRecoveryJob.cableEnds(ctx);
			carOn("usb"); // the car took it again by itself
			later(120_000);
			assertEquals(1, adbWifi());
			carOn("wifi");
			later(AdbRecoveryJob.CABLE_RELEASE_MS);
			assertEquals(0, adbWifi());
			assertFalse(AdbRecoveryJob.keepAliveActive());
			carOn("usb");
			assertEquals("without a change from Wi-Fi", "cable", AdbRecoveryJob.reRegisterBlocker(ctx));
		} finally {
			carOn(null);
		}
	}

	@Test public void theCableLeavesTheUsersOwnSettingOn() {
		setAdbWifi(1);
		AdbRecoveryJob.cableBegins(ctx);
		assertEquals(1, adbWifi());
		AdbRecoveryJob.cableEnds(ctx);
		later(60_000);
		assertEquals(1, adbWifi());
		AdbRecoveryJob.cableEnds(ctx); // no cable: nothing to end
		assertFalse(AdbRecoveryJob.keepAliveActive());
	}

	@Test public void withoutAPairedHelperTheCableTouchesNothing() {
		CarAppsFeature.setAdbPaired(false);
		AdbRecoveryJob.cableBegins(ctx);
		AdbRecoveryJob.cableRuns(ctx);
		assertEquals(0, adbWifi());
		assertFalse(AdbRecoveryJob.keepAliveActive());
	}

	@Test public void aFailingWifiCheckStillReleasesTheSetting() {
		transportError = new java.net.ConnectException("refused");
		AdbRecoveryJob.wifiNetwork = c -> {
			throw new SecurityException("no network access");
		};

		assertTrue(runJob());

		assertFalse(AdbRecoveryJob.keepAliveActive());
		assertEquals("given back", 0, adbWifi());
		assertFalse(prefs.contains(AdbRecoveryJob.PREF_RESTORE));
		assertEquals(1, finished.get());
		JournalAssert.has(journal, "adb_keep_alive", "result=failed", "reason=refused");
	}

	/** A start left the restore to the keep-alive (it was connecting then): its end gives it back, though it switched nothing. */
	@Test public void theKeepAliveGivesBackWhatAStartLeftToIt() {
		setAdbWifi(1); // switched on by a start, whose marker holds the user's 0
		prefs.edit().putInt(AdbRecoveryJob.PREF_RESTORE, 0).commit();
		lastOk(NOW - 2 * DAY);

		assertTrue(runJob());

		assertEquals(List.of(1), adbWifiAtConnect);
		assertEquals(0, adbWifi());
		assertFalse(prefs.contains(AdbRecoveryJob.PREF_RESTORE));
		assertFalse(AdbRecoveryJob.keepAliveActive());
	}

	@Test public void notScheduledWithoutAPairingOrOnRoot() {
		CarAppsFeature.setAdbPaired(false);
		AdbKeepAliveJob.schedule(ctx);
		assertNull(keepAliveJob());

		CarAppsFeature.setAdbPaired(true);
		CarAppsFeature.setState(RootState.GRANTED);
		AdbKeepAliveJob.schedule(ctx);
		assertNull("root phones need no key", keepAliveJob());
	}

	@Test public void bootAppStartAndAConnectionQueueIt() {
		new AdbRecoveryReceiver().onReceive(ctx, new Intent(Intent.ACTION_BOOT_COMPLETED));
		assertNotNull(keepAliveJob());

		jobs().cancelAll();
		CarDisplayClient.get().resetForTesting();
		AdbRecoveryJob.scheduleAtAppStart(ctx);
		assertNotNull(keepAliveJob());

		jobs().cancelAll();
		AdbKeepAliveJob.recordConnection(ctx);
		assertNotNull(keepAliveJob());
		assertEquals(NOW, AdbKeepAliveJob.lastConnection(ctx));
	}

	@Test public void turningPhoneAppsOffCancelsIt() {
		AdbKeepAliveJob.schedule(ctx);
		assertNotNull(keepAliveJob());

		AdbRecoveryJob.cancel(ctx);

		assertNull(keepAliveJob());
	}

	@Test public void aConnectionInTheLastDaySkipsIt() {
		lastOk(NOW - DAY + 60_000);

		assertFalse(runJob());

		assertTrue(commands.isEmpty());
		assertEquals(0, adbWifi());
		JournalAssert.has(journal, "adb_keep_alive", "result=skipped", "reason=recent");
	}

	@Test public void connectsWhenWirelessDebuggingIsOnAndLeavesIt() {
		setAdbWifi(1);
		lastOk(NOW - 2 * DAY);

		assertTrue(runJob());

		assertEquals(List.of("shell:" + AdbKeepAliveJob.COMMAND), commands);
		assertEquals(1, finished.get());
		assertEquals(NOW, AdbKeepAliveJob.lastConnection(ctx));
		assertEquals(1, adbWifi());
		assertFalse(prefs.contains(AdbRecoveryJob.PREF_RESTORE));
		JournalAssert.has(journal, "adb_keep_alive", "result=ok");
	}

	@Test public void switchesWirelessDebuggingOnForTheConnectionAndBackOff() {
		assertTrue(runJob());

		assertEquals("on while connecting", List.of(1), adbWifiAtConnect);
		assertEquals("the user's off is given back", 0, adbWifi());
		assertFalse(prefs.contains(AdbRecoveryJob.PREF_RESTORE));
		assertEquals(NOW, AdbKeepAliveJob.lastConnection(ctx));
		assertEquals(1, finished.get());
	}

	@Test public void aFailedConnectionStillGivesTheSettingBack() {
		transportError = new AdbPairingRequiredException("ADB pairing is required");
		lastOk(NOW - 3 * DAY);

		assertTrue(runJob());

		assertEquals(0, adbWifi());
		assertFalse(prefs.contains(AdbRecoveryJob.PREF_RESTORE));
		assertEquals("no new record", NOW - 3 * DAY, AdbKeepAliveJob.lastConnection(ctx));
		assertEquals(1, finished.get());
		JournalAssert.has(journal, "adb_keep_alive", "result=failed", "reason=pairing_required");
		assertTrue("said on the phone while the helper may still run", AdbKeyState.isRefused(ctx));
		JournalAssert.has(journal, "adb_key", "state=refused");
		assertTrue("the running helper keeps working: only its next start needs the key", CarAppsFeature.canRun());
	}

	/** Paired while the old connection was still under way: its refusal is about the pairing before. */
	@Test public void aRefusalFromBeforeANewPairingDoesNotCount() {
		transportError = new AdbPairingRequiredException("ADB pairing is required");
		AdbKeepAliveJob.portFinder = (c, ms) -> {
			AdbKeyState.paired(ctx);
			return Completed.completed(37001);
		};

		assertTrue(runJob());

		JournalAssert.has(journal, "adb_keep_alive", "result=failed", "reason=pairing_required");
		assertFalse(AdbKeyState.isRefused(ctx));
	}

	@Test public void anAcceptedConnectionClearsTheRefusal() {
		AdbKeyState.refused(ctx, false);
		assertTrue(AdbKeyState.isRefused(ctx));

		assertTrue(runJob());

		assertFalse(AdbKeyState.isRefused(ctx));
	}

	@Test public void noPortIsAFailureAndTheSettingGoesBack() {
		AdbKeepAliveJob.portFinder = (c, ms) -> Completed.failed(new TimeoutException());

		assertTrue(runJob());

		assertTrue(commands.isEmpty());
		assertEquals(0, adbWifi());
		assertFalse(prefs.contains(AdbRecoveryJob.PREF_RESTORE));
		JournalAssert.has(journal, "adb_keep_alive", "result=failed", "reason=no_port");
	}

	@Test public void aFailureCloseToTheTimeoutSaysHowLittleIsLeft() {
		AdbKeepAliveJob.portFinder = (c, ms) -> Completed.failed(new TimeoutException());
		lastOk(NOW - DAY); // connected yesterday: that extends nothing
		prefs.edit().putLong(AdbKeyState.PREF_PAIRED_AT, NOW - 5 * DAY - 60_000).commit();

		runJob();

		JournalAssert.has(journal, "adb_keep_alive", "state=expiring", "days_left=1");
	}

	@Test public void noWarningWhenTheUserDisabledTheTimeout() {
		Settings.Global.putString(ctx.getContentResolver(), "adb_allowed_connection_time", "0");
		AdbKeepAliveJob.portFinder = (c, ms) -> Completed.failed(new TimeoutException());
		prefs.edit().putLong(AdbKeyState.PREF_PAIRED_AT, NOW - 30 * DAY).commit();

		runJob();

		for (String line : journal.lines()) assertFalse(line, line.contains("expiring"));
		assertEquals("only read, never written", "0",
				Settings.Global.getString(ctx.getContentResolver(), "adb_allowed_connection_time"));
	}

	@Test public void offWithoutThePermissionIsNotTouched() {
		shadowOf((Application) ctx).denyPermissions("android.permission.WRITE_SECURE_SETTINGS");

		assertFalse(runJob());

		assertTrue(commands.isEmpty());
		assertEquals(0, adbWifi());
		JournalAssert.has(journal, "adb_keep_alive", "result=failed", "reason=wireless_debugging_off");
	}

	@Test public void notPairedAnyMoreCancelsItself() {
		AdbKeepAliveJob.schedule(ctx);
		CarAppsFeature.setAdbPaired(false);

		assertFalse(runJob());

		assertNull(keepAliveJob());
		assertTrue(commands.isEmpty());
	}

	@Test public void stoppedMidRunGivesTheSettingBackOnce() {
		AdbKeepAliveJob.portFinder = (c, ms) -> new me.aap.utils.async.Promise<>(); // never found
		AdbKeepAliveJob.Run run = AdbKeepAliveJob.start(ctx, finished::incrementAndGet);
		assertNotNull(run);
		assertEquals(1, adbWifi());

		run.cancel();
		run.cancel();
		shadowOf(Looper.getMainLooper()).idle();

		assertEquals(0, adbWifi());
		assertEquals(1, finished.get());
		JournalAssert.has(journal, "adb_keep_alive", "result=failed", "reason=stopped");
	}

	@Test public void reasonsNameTheKindNeverTheMessage() {
		assertEquals("pairing_required", AdbKeepAliveJob.reason(new RuntimeException(new AdbPairingRequiredException("x"))));
		assertEquals("refused", AdbKeepAliveJob.reason(new java.net.ConnectException("127.0.0.1:37001 ECONNREFUSED")));
		assertEquals("timeout", AdbKeepAliveJob.reason(new TimeoutException()));
		assertEquals("IllegalStateException", AdbKeepAliveJob.reason(new IllegalStateException("10.0.0.2")));
	}

	@Test public void localAdbRecordsAShellConnectionButNotAPairing() throws Exception {
		AtomicInteger accepted = new AtomicInteger();
		try (LocalAdb adb = new LocalAdb(files, Runnable::run, scheduler, this::transport, 3000, accepted::incrementAndGet)) {
			assertNull(adb.pair(37002, "123456").getFailure());
			assertEquals("a pairing is no connection", 0, accepted.get());
			assertNull(adb.runAndClose(37001, "true").getFailure());
			assertEquals(1, accepted.get());
		}
	}

	@Test public void localAdbDoesNotRecordAKeyThePhoneRefused() throws Exception {
		AtomicInteger accepted = new AtomicInteger();
		transportError = new AdbPairingRequiredException("ADB pairing is required");
		try (LocalAdb adb = new LocalAdb(files, Runnable::run, scheduler, this::transport, 3000, accepted::incrementAndGet)) {
			assertNotNull(adb.runAndClose(37001, "true").getFailure());
		}
		assertEquals(0, accepted.get());
	}
}
