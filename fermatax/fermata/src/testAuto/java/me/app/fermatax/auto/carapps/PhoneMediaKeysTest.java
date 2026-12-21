package me.app.fermatax.auto.carapps;

import static android.view.KeyEvent.ACTION_DOWN;
import static android.view.KeyEvent.ACTION_UP;
import static android.view.KeyEvent.KEYCODE_MEDIA_NEXT;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import android.content.ComponentName;
import android.content.Context;
import android.media.AudioManager;
import android.media.session.MediaSessionManager;
import android.view.KeyEvent;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = android.app.Application.class)
public class PhoneMediaKeysTest {
	private final List<String> sent = new ArrayList<>();
	private int app, server;

	private final PhoneMediaKeys keys = new PhoneMediaKeys(e -> {
		sent.add("app" + e.getAction());
		return app;
	}, e -> {
		sent.add("server" + e.getAction());
		return server;
	}, e -> sent.add("android" + e.getAction()));

	private static KeyEvent key(int action, int repeat) {
		return new KeyEvent(1, 1, action, KEYCODE_MEDIA_NEXT, repeat);
	}

	@Test
	public void theAppItselfFirst() {
		app = MediaKeyTarget.SENT;
		assertEquals("the one playing", keys.send(key(ACTION_DOWN, 0)));
		assertNull(keys.send(key(ACTION_DOWN, 1)));
		assertNull(keys.send(key(ACTION_UP, 0)));
		assertEquals(List.of("app0", "app0", "app1"), sent);
	}

	@Test
	public void withoutNotificationAccessTheServer() {
		app = MediaKeyTarget.NOT_LISTED;
		server = MediaKeyTarget.SENT;
		assertEquals("the one playing, through the helper; the app: the players are not listed", keys.send(key(ACTION_DOWN, 0)));
		assertNull(keys.send(key(ACTION_UP, 0)));
		assertEquals(List.of("app0", "server0", "server1"), sent);
	}

	@Test
	public void androidOnlyWhenNeitherCan() {
		app = MediaKeyTarget.NOT_LISTED;
		server = MediaKeyTarget.NO_SERVER;
		assertEquals("Android's pick; the app: the players are not listed, the helper: not running", keys.click(KEYCODE_MEDIA_NEXT));
		assertEquals(List.of("app0", "server0", "android0", "android1"), sent);
	}

	@Test
	public void eachKeyGoesTheWayItsPressWent() {
		app = MediaKeyTarget.SENT;
		keys.send(key(ACTION_DOWN, 0));
		app = MediaKeyTarget.NOT_LISTED;
		server = MediaKeyTarget.SENT;
		keys.send(new KeyEvent(1, 1, ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS, 0));
		keys.send(key(ACTION_UP, 0));
		keys.send(new KeyEvent(1, 1, ACTION_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS, 0));
		keys.send(key(ACTION_UP, 0)); // a second release goes nowhere
		assertEquals(List.of("app0", "app0", "server0", "app1", "server1"), sent);
	}

	@Test
	public void withNoOtherPlayerTheServerIsNotAsked() {
		app = MediaKeyTarget.NO_PLAYER;
		assertEquals("Android's pick; no other app's player", keys.click(KEYCODE_MEDIA_NEXT));
		assertEquals(List.of("app0", "android0", "android1"), sent);
	}

	/** The app asks as its own notification listener: the only component Android accepts from it. */
	@Test
	public void theAppListsPlayersAsItsNotificationListener() {
		Context c = RuntimeEnvironment.getApplication();
		assertEquals(0, MediaKeyTarget.playersOf(c).size());
		ComponentName listener = new ComponentName(c, me.aap.fermata.ui.glass.nav.AutomotiveNavNotificationService.class);
		assertEquals(0, c.getSystemService(MediaSessionManager.class).getActiveSessions(listener).size());
		assertEquals("Android's pick; no other app's player",
				new PhoneMediaKeys(c, c.getSystemService(AudioManager.class)).click(KEYCODE_MEDIA_NEXT));
	}
}
