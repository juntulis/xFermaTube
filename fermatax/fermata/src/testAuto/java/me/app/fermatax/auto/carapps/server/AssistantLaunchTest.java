package me.app.fermatax.auto.carapps.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AssistantLaunchTest {
	private static final String OWN = "me.app.fermatax";
	private static final int HIDDEN = 7;

	@Test
	public void windowWhileRunningAndAMinuteAfter() {
		assertTrue(AssistantLaunch.inWindow(true, -1, 0));
		assertTrue(AssistantLaunch.inWindow(false, 1_000, 1_000 + AssistantLaunch.WINDOW_MS - 1));
		assertFalse(AssistantLaunch.inWindow(false, 1_000, 1_000 + AssistantLaunch.WINDOW_MS));
		assertFalse("never ran", AssistantLaunch.inWindow(false, -1, 5_000));
	}

	@Test
	public void phoneScreenOnlyWhileRunningAndJustAfter() {
		assertTrue(AssistantLaunch.phoneInWindow(true, -1, 0));
		assertTrue(AssistantLaunch.phoneInWindow(false, 1_000, 1_000 + AssistantLaunch.PHONE_WINDOW_MS - 1));
		assertFalse(AssistantLaunch.phoneInWindow(false, 1_000, 1_000 + AssistantLaunch.PHONE_WINDOW_MS));
		assertFalse(AssistantLaunch.phoneInWindow(false, -1, 5_000));
	}

	@Test
	public void newTasksOnTheHiddenDisplayOrThePhone() {
		assertTrue(AssistantLaunch.openedSinceStart(HIDDEN, HIDDEN, 42, true, false, 10));
		assertTrue(AssistantLaunch.openedSinceStart(0, HIDDEN, 42, true, false, 10));
		assertTrue("the hidden display just went", AssistantLaunch.openedSinceStart(0, -1, 42, true, false, 10));
		assertFalse("another display (the cover screen, a car display)",
				AssistantLaunch.openedSinceStart(3, HIDDEN, 42, true, false, 10));
		assertFalse("the hidden display is gone: its id is nobody's now",
				AssistantLaunch.openedSinceStart(HIDDEN, -1, 42, true, false, 10));
	}

	@Test
	public void olderTaskOnlyWhenItCameToThePhoneTop() {
		assertTrue("an open app the assistant brought back",
				AssistantLaunch.openedSinceStart(0, HIDDEN, 42, false, true, 10));
		assertFalse("the phone's top since the start", AssistantLaunch.openedSinceStart(0, HIDDEN, 10, false, true, 10));
		assertFalse("not on top", AssistantLaunch.openedSinceStart(0, HIDDEN, 42, false, false, 10));
		assertFalse("older task on the hidden display", AssistantLaunch.openedSinceStart(HIDDEN, HIDDEN, 42, false, true, 10));
	}

	@Test
	public void ordinaryAppsMove() {
		assertEquals("com.spotify.music",
				AssistantLaunch.appToMove("com.spotify.music", "com.spotify.music.MainActivity", "com.spotify.music", false, OWN));
		assertEquals("com.waze", AssistantLaunch.appToMove("com.waze", "com.waze.FreeMapAppActivity", null, false, OWN));
		assertEquals("com.facebook.orca", AssistantLaunch.appToMove("com.facebook.orca", "X", "com.facebook.orca", false, OWN));
	}

	@Test
	public void excludedNeverMove() {
		for (String p : new String[]{"com.google.android.apps.bard", "com.google.android.googlequicksearchbox",
				NavRedirect.MAPS_PACKAGE, "com.android.systemui", "com.google.android.permissioncontroller",
				"com.google.android.dialer", "com.samsung.android.incallui", "com.sec.android.app.launcher",
				"com.google.android.apps.nexuslauncher", "android", OWN, "", null}) {
			assertNull(p, AssistantLaunch.appToMove(p, "A", p, false, OWN));
		}
		assertNull("home", AssistantLaunch.appToMove("com.example.home", "A", "com.example.home", true, OWN));
		assertNull("a call screen", AssistantLaunch.appToMove("com.example.phone", "com.example.phone.InCallActivity",
				"com.example.phone", false, OWN));
	}

	@Test
	public void mixedTasks() {
		assertNull("an app screen inside Gemini's own task",
				AssistantLaunch.appToMove("com.spotify.music", "A", "com.google.android.apps.bard", false, OWN));
		assertNull("a permission dialog over the app: waited out",
				AssistantLaunch.appToMove("com.google.android.permissioncontroller", "G", "com.spotify.music", false, OWN));
	}
}
