package me.app.fermatax.auto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.ParcelUuid;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;

import me.aap.fermata.projection.ProjectionService;
import me.aap.fermata.projection.transport.wireless.WirelessConnector;
import me.aap.fermata.projection.transport.wireless.WirelessPermissionException;
import me.aap.fermata.projection.transport.wireless.WirelessReceiver;
import me.aap.fermata.projection.transport.wireless.WirelessReturn;

/** The app goes back to the car by itself after an update, a phone restart and on being opened (2026-12-22). */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = me.aap.fermata.FermataApplication.class)
public class WirelessReturnTest {
	private static final String CAR = "00:11:22:33:44:55";
	private static final String OTHER_CAR = "00:11:22:33:44:66";
	private Application ctx;
	private BluetoothAdapter adapter;

	@Before public void setUp() throws Exception {
		ctx = RuntimeEnvironment.getApplication();
		shadowOf(ctx).grantPermissions("android.permission.BLUETOOTH_CONNECT", "android.permission.NEARBY_WIFI_DEVICES");
		adapter = ctx.getSystemService(BluetoothManager.class).getAdapter();
		shadowOf(adapter).setEnabled(true);
		WirelessReceiver.Companion.setEnabled(ctx, true);
		WirelessReturn.INSTANCE.sessionOver(ctx);
		reset("lastTry");
		reset("saidBye");
		shadowOf(ctx).clearStartedServices();
	}

	private static void reset(String field) throws Exception {
		Field f = WirelessReturn.class.getDeclaredField(field);
		f.setAccessible(true);
		f.setLong(null, 0L);
	}

	private BluetoothDevice car(String address, boolean connected) {
		return device(address, connected, WirelessConnector.Companion.getAA_UUID().toString());
	}

	private BluetoothDevice device(String address, boolean connected, String uuid) {
		BluetoothDevice d = adapter.getRemoteDevice(address);
		shadowOf(d).setUuids(new ParcelUuid[]{ParcelUuid.fromString(uuid)});
		shadowOf(d).setConnected(connected);
		return d;
	}

	private void paired(BluetoothDevice... devices) {
		shadowOf(adapter).setBondedDevices(new LinkedHashSet<>(Arrays.asList(devices)));
	}

	private Intent received(String action) {
		new WirelessReceiver().onReceive(ctx, new Intent(action));
		return shadowOf(ctx).getNextStartedService();
	}

	private static void assertCalls(String address, Intent started) {
		assertNotNull("nothing started", started);
		assertEquals(ProjectionService.ACTION_WIRELESS, started.getAction());
		assertEquals(address, started.getStringExtra(ProjectionService.EXTRA_ADDRESS));
		assertTrue(started.getBooleanExtra(ProjectionService.EXTRA_RETURNING, false));
	}

	@Test public void anUpdateDuringADriveCallsTheCarEvenWhenItDroppedItsBluetooth() {
		paired(car(OTHER_CAR, false), car(CAR, false));
		WirelessReturn.INSTANCE.sessionWith(ctx, CAR);
		assertCalls(CAR, received(Intent.ACTION_MY_PACKAGE_REPLACED));
		assertNull("one try, not for ever", received(Intent.ACTION_MY_PACKAGE_REPLACED));
	}

	@Test public void withoutADriveOnlyAConnectedCarIsCalled() {
		paired(car(CAR, false));
		assertNull(received(Intent.ACTION_MY_PACKAGE_REPLACED));
		paired(car(OTHER_CAR, false), car(CAR, true));
		assertCalls(CAR, received(Intent.ACTION_MY_PACKAGE_REPLACED));
	}

	@Test public void aConnectedCarComesBeforeTheOneOfTheInterruptedDrive() {
		paired(car(CAR, false), car(OTHER_CAR, true));
		WirelessReturn.INSTANCE.sessionWith(ctx, CAR);
		assertCalls(OTHER_CAR, received(Intent.ACTION_MY_PACKAGE_REPLACED));
	}

	@Test public void headphonesAndUnpairedCarsAreLeftAlone() {
		paired(device(OTHER_CAR, true, "0000110b-0000-1000-8000-00805f9b34fb"));
		WirelessReturn.INSTANCE.sessionWith(ctx, CAR);
		assertNull(received(Intent.ACTION_MY_PACKAGE_REPLACED));
	}

	@Test public void aSessionThatEndedIsNotGoneBackTo() {
		paired(car(CAR, false));
		WirelessReturn.INSTANCE.sessionWith(ctx, CAR);
		assertEquals(CAR, WirelessReturn.INSTANCE.interrupted(ctx));
		WirelessReturn.INSTANCE.sessionOver(ctx);
		assertNull(WirelessReturn.INSTANCE.interrupted(ctx));
		assertNull(received(Intent.ACTION_MY_PACKAGE_REPLACED));
	}

	@Test public void aDriveBeforeThePhoneRestartedIsOver() {
		paired(car(CAR, false));
		WirelessReturn.INSTANCE.sessionWith(ctx, CAR);
		ctx.getSharedPreferences("xf_wireless_session", Context.MODE_PRIVATE).edit().putLong("since", Long.MIN_VALUE).commit();
		assertNull(received(Intent.ACTION_BOOT_COMPLETED));
		paired(car(CAR, true));
		assertCalls(CAR, received(Intent.ACTION_BOOT_COMPLETED));
	}

	@Test public void nothingWithoutWirelessProjectionPermissionsOrBluetooth() {
		paired(car(CAR, true));
		shadowOf(adapter).setEnabled(false);
		assertNull(received(Intent.ACTION_MY_PACKAGE_REPLACED));
		shadowOf(adapter).setEnabled(true);
		shadowOf(ctx).denyPermissions("android.permission.BLUETOOTH_CONNECT");
		assertNull(received(Intent.ACTION_MY_PACKAGE_REPLACED));
		shadowOf(ctx).grantPermissions("android.permission.BLUETOOTH_CONNECT");
		WirelessReceiver.Companion.setEnabled(ctx, false);
		assertFalse(ProjectionService.returnToCar(ctx));
		WirelessReceiver.Companion.setEnabled(ctx, true);
		assertTrue(ProjectionService.returnToCar(ctx));
	}

	@Test public void openingTheAppCallsTheCarOnceAMinute() {
		paired(car(CAR, true));
		assertTrue(ProjectionService.returnToCar(ctx));
		assertCalls(CAR, shadowOf(ctx).getNextStartedService());
		assertFalse(ProjectionService.returnToCar(ctx));
	}

	@Test public void openingTheAppDoesNotBringBackACarThatSaidGoodbye() throws Exception {
		paired(car(CAR, true));
		WirelessReturn.INSTANCE.carSaidBye();
		assertFalse(ProjectionService.returnToCar(ctx));
		reset("saidBye");
		assertTrue(ProjectionService.returnToCar(ctx));
	}

	@Test public void aReturnIsTriedAgainAfterAnyFailureButNotForEver() {
		WirelessConnector back = new WirelessConnector(ctx, true);
		assertEquals(Long.valueOf(10_000), back.retryDelayMs(new IOException("unreachable")));
		assertEquals(Long.valueOf(20_000), back.retryDelayMs(new IOException("unreachable")));
		assertNull(back.retryDelayMs(new IOException("unreachable")));
		assertNull(new WirelessConnector(ctx, true).retryDelayMs(new WirelessPermissionException(Collections.singletonList("p"))));
		assertNull("a plain start gives up as before", new WirelessConnector(ctx, false).retryDelayMs(new IOException("unreachable")));
	}

	@Test public void aRefusedStartKeepsTheDriveForTheNextTry() {
		paired(car(CAR, false));
		WirelessReturn.INSTANCE.sessionWith(ctx, CAR);
		Context refusing = new android.content.ContextWrapper(ctx) {
			@Override public android.content.ComponentName startForegroundService(Intent service) {
				throw new IllegalStateException("not allowed from the background");
			}
		};
		assertFalse(WirelessReturn.INSTANCE.connect(refusing, "test", false));
		assertEquals(CAR, WirelessReturn.INSTANCE.interrupted(ctx));
		assertTrue(WirelessReturn.INSTANCE.connect(ctx, "test", false));
		assertNull(WirelessReturn.INSTANCE.interrupted(ctx));
	}

	/** The wait between two tries, ended by the car's Bluetooth coming back, or by the end of the series. */
	@Test(timeout = 20_000) public void theWaitForTheNextTryCanBeEnded() throws Exception {
		WirelessConnector c = new WirelessConnector(ctx, true);
		assertFalse("nothing waits yet", c.tryNow());
		Thread t = new Thread(() -> c.pause(600_000));
		t.start();
		while (!c.tryNow()) Thread.sleep(5);
		t.join();
		t = new Thread(() -> c.pause(600_000));
		t.start();
		while (t.getState() != Thread.State.TIMED_WAITING) Thread.sleep(5);
		c.standDown();
		t.join();
		c.pause(600_000); // over: no more waiting
		assertNull(c.retryDelayMs(new IOException("unreachable")));
	}

	/** The receiver is off in the manifest and turned on with Projection, so it is looked up with the disabled ones. */
	@Test public void theManifestSendsUpdatesAndRestartsToTheReceiver() {
		for (String action : new String[]{Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_BOOT_COMPLETED,
				BluetoothDevice.ACTION_ACL_CONNECTED}) {
			assertTrue(action, ctx.getPackageManager().queryBroadcastReceivers(new Intent(action).setPackage(ctx.getPackageName()),
					PackageManager.MATCH_DISABLED_COMPONENTS).stream()
					.anyMatch(r -> WirelessReceiver.class.getName().equals(r.activityInfo.name)));
		}
	}
}
