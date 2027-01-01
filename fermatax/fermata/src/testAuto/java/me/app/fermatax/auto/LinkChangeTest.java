package me.app.fermatax.auto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.SurfaceTexture;
import android.media.AudioManager;
import android.os.BatteryManager;
import android.os.Looper;
import android.os.ParcelUuid;
import android.view.Display;
import android.view.Surface;
import android.view.View;

import androidx.annotation.NonNull;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAudioManager;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;

import me.aap.fermata.projection.CarLinkState;
import me.aap.fermata.projection.ProjectionInfo;
import me.aap.fermata.projection.ProjectionLayout;
import me.aap.fermata.projection.ProjectionService;
import me.aap.fermata.projection.ProjectionUi;
import me.aap.fermata.projection.transport.wireless.WirelessConnector;
import me.aap.fermata.projection.transport.wireless.WirelessReceiver;
import me.aap.fermata.projection.video.ProjectionDisplay;
import net.prototux.aare.aap.Transport;

/** Wi-Fi to the cable and back: the car screen, what plays and the car to go back to (the owner, 2026-12-22). */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = me.aap.fermata.FermataApplication.class)
public class LinkChangeTest {
	private static final String CAR = "00:11:22:33:44:55";
	private Application ctx;

	@Before public void setUp() {
		ctx = RuntimeEnvironment.getApplication();
	}

	private static Object get(Object o, String field) throws Exception {
		Field f = o.getClass().getDeclaredField(field);
		f.setAccessible(true);
		return f.get(o);
	}

	private static void set(Object o, String field, Object value) throws Exception {
		Field f = o.getClass().getDeclaredField(field);
		f.setAccessible(true);
		f.set(o, value);
	}

	private static ProjectionInfo info() {
		return new ProjectionInfo("car", 1280, 720, 60, 160, new ProjectionLayout(1280, 720, 0, 0, 0, 0, 0, 0, 0, 0), 1);
	}

	// ------------------------------------------------------------ the car screen

	private static final class Ui implements ProjectionUi {
		final List<String> calls = new ArrayList<>();

		@Override public void start(@NonNull Context context, @NonNull Display display, @NonNull ProjectionInfo info,
				@NonNull Runnable onExit) {
			calls.add("start");
		}

		@Override public void stop() {
			calls.add("stop");
		}

		@Override public void onLinkLost() {
			calls.add("lost");
		}

		@Override public void onLinkBack(@NonNull ProjectionInfo info) {
			calls.add("back");
		}

		@Override public View decorView() {
			return null;
		}
	}

	private ProjectionDisplay screen(Ui ui) {
		ProjectionDisplay d = new ProjectionDisplay(ctx, 1280, 720, 160, new Surface(new SurfaceTexture(0)), ui, 60, View::new);
		d.show((u, display, onExit) -> {
			u.start(ctx, display, info(), onExit);
			return kotlin.Unit.INSTANCE;
		});
		return d;
	}

	@Test public void theScreenWaitsForTheNextLinkAndGoesOn() {
		Ui ui = new Ui();
		ProjectionDisplay d = screen(ui);
		assertTrue(d.park());
		d.goOn(new Surface(new SurfaceTexture(1)));
		d.linkBack(info());
		assertTrue(d.getHasUi());
		assertEquals(List.of("start", "lost", "back"), ui.calls);
		d.releaseNow();
		d.release(); // (a session that still had it)
		shadowOf(Looper.getMainLooper()).idle();
		assertEquals(List.of("start", "lost", "back", "stop"), ui.calls);
		assertFalse(d.getHasUi());
		assertFalse("nothing left to keep", d.park());
	}

	// ------------------------------------------------------------ the service

	/** A link that says nothing until it breaks. */
	private static final class Link implements Transport {
		final CountDownLatch over = new CountDownLatch(1);

		@NonNull @Override public String getName() {
			return "test";
		}

		@NonNull @Override public InputStream getInput() {
			return new InputStream() {
				@Override public int read() throws IOException {
					try {
						over.await();
					} catch (InterruptedException ignore) {
					}
					throw new IOException("the link broke");
				}
			};
		}

		@NonNull @Override public OutputStream getOutput() {
			return OutputStream.nullOutputStream();
		}

		@Override public void close() {
			over.countDown();
		}
	}

	private ServiceController<ProjectionService> controller;
	private ProjectionService service;

	@After public void tearDown() {
		if (controller != null) controller.destroy();
		shadowOf(Looper.getMainLooper()).idle();
	}

	private void createService() {
		shadowOf(ctx).grantPermissions("android.permission.BLUETOOTH_CONNECT", "android.permission.NEARBY_WIFI_DEVICES");
		BluetoothAdapter adapter = ctx.getSystemService(BluetoothManager.class).getAdapter();
		shadowOf(adapter).setEnabled(true);
		WirelessReceiver.Companion.setEnabled(ctx, true);
		BluetoothDevice car = adapter.getRemoteDevice(CAR);
		shadowOf(car).setUuids(new ParcelUuid[]{ParcelUuid.fromString(WirelessConnector.Companion.getAA_UUID().toString())});
		shadowOf(adapter).setBondedDevices(Collections.singleton(car));
		controller = Robolectric.buildService(ProjectionService.class).create();
		service = controller.get();
	}

	/** A session as after the car's answer; with a screen when ui is given. */
	private Link connect(String car, Ui ui) throws Exception {
		Link link = new Link();
		Method m = ProjectionService.class.getDeclaredMethod("startSession", Transport.class, String.class, boolean.class);
		m.setAccessible(true);
		m.invoke(service, link, car, false);
		Object session = get(service, "session");
		if (ui != null) {
			set(session, "display", screen(ui));
			set(session, "touchLayout", info().getLayout());
		}
		return link;
	}

	private static void until(String what, Callable<Boolean> done) throws Exception {
		long end = System.nanoTime() + 20_000_000_000L;
		while (!done.call()) {
			assertTrue(what, System.nanoTime() < end);
			shadowOf(Looper.getMainLooper()).idle();
			Thread.sleep(5);
		}
	}

	@Test public void theCableTakesOverAndWifiComesBackWhenItIsPulled() throws Exception {
		createService();
		Ui ui = new Ui();
		Link wifi = connect(CAR, ui);
		Object wifiSession = get(service, "session");
		Link cable = connect(null, null);
		until("Wi-Fi stays", () -> wifi.over.getCount() == 0);
		assertNotSame(wifiSession, get(service, "session"));
		assertNotNull("the screen waits for the cable's video", get(service, "kept"));
		assertEquals(CAR, get(service, "cableReplaced"));
		assertEquals("usb", CarLinkState.transport());
		assertEquals(List.of("start", "lost"), ui.calls);

		cable.close(); // pulled
		until("the cable's session stays", () -> get(service, "session") == null);
		assertNotNull("Wi-Fi is not called", get(service, "wireless"));
		assertEquals(CAR, get(service, "wirelessAddress"));
		assertNotNull(get(service, "kept"));
		assertEquals("to the app the car is still there", "usb", CarLinkState.transport());

		connect(CAR, null);
		assertNull(get(service, "wireless"));
		assertNotNull(get(service, "kept"));
		assertEquals("wifi", CarLinkState.transport());
		assertEquals(List.of("start", "lost"), ui.calls);
	}

	private void power(int plugged) {
		ctx.sendStickyBroadcast(new Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_PLUGGED, plugged));
	}

	/** The phone's USB restarted under the car's session: the car took it again 2-3 s later (Taycan, 2026-12-22). */
	@Test public void aCableSessionThatBreaksWithTheCableInIsWaitedFor() throws Exception {
		createService();
		Ui ui = new Ui();
		connect(CAR, ui);
		power(BatteryManager.BATTERY_PLUGGED_USB);
		Link cable = connect(null, null);
		cable.close();
		until("the cable's session stays", () -> get(service, "session") == null);
		assertNull("not Wi-Fi beside the cable", get(service, "wireless"));
		assertNotNull(get(service, "kept"));
		assertEquals("usb", CarLinkState.transport());
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3));
		assertNull(get(service, "wireless"));

		cable = connect(null, null); // the car again
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(8));
		assertNotNull("its session goes on", get(service, "session"));
		assertNull(get(service, "wireless"));
		assertEquals(CAR, get(service, "cableReplaced"));

		cable.close(); // and once more, but now it does not come
		until("the cable's session stays", () -> get(service, "session") == null);
		assertNull(get(service, "wireless"));
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(8));
		assertNotNull("Wi-Fi is not called", get(service, "wireless"));
		assertEquals(CAR, get(service, "wirelessAddress"));
		assertEquals(List.of("start", "lost"), ui.calls);
	}

	@Test public void theCablePulledAMomentAfterItBrokeGoesToWifiAtOnce() throws Exception {
		createService();
		connect(CAR, new Ui());
		power(BatteryManager.BATTERY_PLUGGED_USB);
		connect(null, null).close();
		until("the cable's session stays", () -> get(service, "session") == null);
		assertNull(get(service, "wireless"));
		power(0);
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400));
		assertNotNull("Wi-Fi is not called", get(service, "wireless"));
	}

	@Test public void aStopRightAfterTheChangeDoesNotPlayOnThePhone() throws Exception {
		createService();
		connect(CAR, null);
		Object session = get(service, "session");
		List<String> told = new ArrayList<>();
		set(session, "linkBack", (Runnable) () -> told.add("back"));
		Method tell = session.getClass().getDeclaredMethod("tellLinkBack", long.class);
		tell.setAccessible(true);
		tell.invoke(session, 300L);
		Method stop = ProjectionService.class.getDeclaredMethod("stopEverything");
		stop.setAccessible(true);
		stop.invoke(service);
		tell.invoke(session, 300L); // the car's sound, on its way when the stop came
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
		assertEquals(List.of(), told);
	}

	@Test public void noCarComesBackAndTheScreenCloses() throws Exception {
		createService();
		shadowOf(ctx.getSystemService(BluetoothManager.class).getAdapter().getRemoteDevice(CAR)).setConnected(true);
		Ui ui = new Ui();
		Link cable = connect(null, ui);
		cable.close();
		until("the cable's session stays", () -> get(service, "session") == null);
		assertNotNull("a cable pulled without Wi-Fi before it: the car's Wi-Fi is tried too", get(service, "wireless"));
		assertEquals(List.of("start", "lost"), ui.calls);
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(121));
		assertEquals(List.of("start", "lost", "stop"), ui.calls);
		assertNull(CarLinkState.transport());
	}

	@Test public void aCableWithoutWifiBeforeItOrACarHereEndsAsBefore() throws Exception {
		createService();
		Ui ui = new Ui();
		connect(null, ui).close();
		until("the cable's session stays", () -> get(service, "session") == null);
		assertNull(get(service, "wireless"));
		shadowOf(Looper.getMainLooper()).idle();
		assertNull(CarLinkState.transport());
		assertTrue(shadowOf(service).isStoppedBySelf());
	}

	@Test public void theCarEndsWifiForACableThatComesAMomentLater() throws Exception {
		createService();
		ctx.sendStickyBroadcast(new Intent(Intent.ACTION_BATTERY_CHANGED)
				.putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_USB));
		Ui ui = new Ui();
		Link wifi = connect(CAR, ui);
		wifi.close();
		until("the Wi-Fi session stays", () -> get(service, "session") == null);
		assertNotNull(get(service, "farewell"));
		assertNull("not Wi-Fi again beside the cable", get(service, "wireless"));
		connect(null, null);
		assertNull(get(service, "farewell"));
		assertNotNull(get(service, "kept"));
		assertEquals(CAR, get(service, "cableReplaced"));
		assertEquals(List.of("start", "lost"), ui.calls);
	}

	@Test public void aCableThatOnlyChargesEndsTheProjectionAsBefore() throws Exception {
		createService();
		ctx.sendStickyBroadcast(new Intent(Intent.ACTION_BATTERY_CHANGED)
				.putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_AC));
		Ui ui = new Ui();
		connect(CAR, ui).close();
		until("the Wi-Fi session stays", () -> get(service, "session") == null);
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11));
		assertEquals(List.of("start", "lost", "stop"), ui.calls);
		assertNull(CarLinkState.transport());
		assertTrue(shadowOf(service).isStoppedBySelf());
	}

	// ------------------------------------------------------------ what plays

	private XfProjectionUi carUi() throws Exception {
		XfProjectionUi ui = new XfProjectionUi();
		MainCarActivity a = new MainCarActivity();
		a.setContext(ctx);
		set(ui, "activity", a);
		return ui;
	}

	private ShadowAudioManager audio() {
		return shadowOf(ctx.getSystemService(AudioManager.class));
	}

	@Test public void thePhonesSoundIsHeldUntilTheCarHearsItAgain() throws Exception {
		XfProjectionUi ui = carUi();
		ui.onLinkBack(info());
		assertNull("no link was lost", audio().getLastAudioFocusRequest());
		ui.onLinkLost();
		ShadowAudioManager.AudioFocusRequest held = audio().getLastAudioFocusRequest();
		assertEquals("other players pause and go on by themselves", AudioManager.AUDIOFOCUS_GAIN_TRANSIENT, held.durationHint);
		ui.onLinkLost();
		assertSame("once", held.audioFocusRequest, audio().getLastAudioFocusRequest().audioFocusRequest);
		assertNull(audio().getLastAbandonedAudioFocusRequest());
		ui.onLinkBack(info());
		assertSame(held.audioFocusRequest, audio().getLastAbandonedAudioFocusRequest());
	}

	@Test public void whatShouldPlayInTheGapWaitsForTheCarAndForACall() throws Exception {
		XfProjectionUi ui = carUi();
		ui.resumePlay();
		assertEquals("with a car it plays at once", false, get(ui, "playOursAgain"));
		ui.onLinkLost();
		ui.resumePlay(); // a conversation with Gemini that ended with the link
		assertEquals(true, get(ui, "playOursAgain"));
		ctx.getSystemService(AudioManager.class).setMode(AudioManager.MODE_IN_CALL);
		ui.onLinkBack(info());
		assertEquals("a call goes on", true, get(ui, "playOursAgain"));
		ctx.getSystemService(AudioManager.class).setMode(AudioManager.MODE_NORMAL);
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4));
		assertEquals(false, get(ui, "playOursAgain"));
	}

	@Test public void whatWasStartedOnThePhoneMeanwhileGoesOn() throws Exception {
		XfProjectionUi ui = carUi();
		ui.onLinkLost();
		ui.resumePlay();
		audio().getLastAudioFocusRequest().listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS);
		assertEquals(false, get(ui, "playOursAgain"));
	}

	@Test public void withoutACarWhatPausedStaysPaused() throws Exception {
		XfProjectionUi ui = carUi();
		ui.onLinkLost();
		ui.stop();
		assertEquals("the others lose the sound for good", AudioManager.AUDIOFOCUS_GAIN, audio().getLastAudioFocusRequest().durationHint);
		assertSame(audio().getLastAudioFocusRequest().audioFocusRequest, audio().getLastAbandonedAudioFocusRequest());
	}
}
