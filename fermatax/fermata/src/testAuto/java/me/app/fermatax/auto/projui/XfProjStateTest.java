package me.app.fermatax.auto.projui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Looper;
import android.os.UserHandle;
import android.service.notification.StatusBarNotification;

import org.robolectric.RuntimeEnvironment;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

import me.aap.fermata.xf.XfCallState;
import me.aap.fermata.xf.XfNotifState;
import me.aap.fermata.xf.XfSoundDelay;
import me.aap.fermata.xf.XfSyncPrefs;

/** Unread counts (XfNotifState), missed calls (XfCallState) and the projection delay (XfSyncPrefs). */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class XfProjStateTest {
	private static final String OWN = "me.app.fermatax";
	private final List<String> events = new ArrayList<>();
	private final XfNotifState.Listener notif = new XfNotifState.Listener() {
		@Override
		public void onMessage(XfNotifState.Message m) {
			events.add("message " + m.key);
		}

		@Override
		public void onMessageRemoved(String key) {
			events.add("removed " + key);
		}

		@Override
		public void onCountsChanged() {
			events.add("counts");
		}
	};
	private int missedRuns;
	private final Runnable missed = () -> missedRuns++;
	private Context ctx;

	@Before
	public void setUp() {
		ctx = RuntimeEnvironment.getApplication();
		XfNotifState.get().addListener(notif);
		XfCallState.get().addMissedListener(missed);
		idle();
	}

	@After
	public void tearDown() {
		XfNotifState.get().removeListener(notif);
		XfNotifState.get().clear();
		XfCallState.get().removeMissedListener(missed);
		XfCallState.get().clear();
		XfCallState.get().clearMissed();
		idle();
	}

	private static void idle() {
		shadowOf(Looper.getMainLooper()).idle();
	}

	/** Past the grace in which an answered form of a call that stopped ringing may still show up. */
	private static void afterGrace() {
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(XfCallState.ANSWER_GRACE_MS + 1));
	}

	private static StatusBarNotification sbn(String pkg, String key, Notification n) {
		return new StatusBarNotification(pkg, pkg, key.hashCode(), key, 0, 0, 0, n,
				UserHandle.getUserHandleForUid(0), 1000L);
	}

	private Notification message(String text, long when) {
		Notification n = new Notification.Builder(ctx, "c").setContentTitle("Someone").setContentText(text)
				.setCategory(Notification.CATEGORY_MESSAGE).setWhen(when).build();
		return n;
	}

	private void post(String pkg, String key, String text) {
		XfNotifState.get().posted(sbn(pkg, key, message(text, 100)), OWN);
		idle();
	}

	// ------------------------------------------------------------ unread counts

	@Test
	public void countsFollowPostsAndRemovals() {
		post("com.chat.a", "a1", "hi");
		post("com.chat.a", "a2", "yo");
		post("com.chat.b", "b1", "hey");
		assertEquals(2, XfNotifState.get().unreadCount("com.chat.a"));
		assertEquals(1, XfNotifState.get().unreadCount("com.chat.b"));
		assertEquals(0, XfNotifState.get().unreadCount("com.chat.c"));
		assertEquals(0, XfNotifState.get().unreadCount(null));
		assertEquals(3, XfNotifState.get().unreadTotal());

		XfNotifState.get().removed(sbn("com.chat.a", "a1", message("hi", 100)).getKey());
		idle();
		assertEquals(1, XfNotifState.get().unreadCount("com.chat.a"));
		assertEquals(2, XfNotifState.get().unreadTotal());
	}

	@Test
	public void anUpdateInPlaceIsCountedOnce() {
		post("com.chat.a", "a1", "hi");
		events.clear();
		post("com.chat.a", "a1", "hi again");
		assertEquals(1, XfNotifState.get().unreadTotal());
		assertFalse(events.contains("counts"));
		assertTrue(events.contains("message " + sbn("com.chat.a", "a1", message("", 0)).getKey()));
	}

	@Test
	public void presentNotificationsAreCountedWithoutAMessage() {
		XfNotifState.get().present(sbn("com.chat.a", "old", message("from before", 50)), OWN);
		idle();
		assertEquals(1, XfNotifState.get().unreadTotal());
		assertEquals(List.of("counts"), events);
		// The same message updated in place later doesn't pop up as new either.
		XfNotifState.get().posted(sbn("com.chat.a", "old", message("from before", 50)), OWN);
		idle();
		assertEquals(List.of("counts"), events);
	}

	@Test
	public void ownAndNonMessageNotificationsAreNotCounted() {
		XfNotifState.get().posted(sbn(OWN, "own", message("x", 1)), OWN);
		Notification plain = new Notification.Builder(ctx, "c").setContentTitle("Download").setContentText("done").build();
		XfNotifState.get().posted(sbn("com.other", "p", plain), OWN);
		idle();
		assertEquals(0, XfNotifState.get().unreadTotal());
	}

	@Test
	public void aMessageTurnedIntoSomethingElseIsUncounted() {
		post("com.chat.a", "a1", "hi");
		Notification plain = new Notification.Builder(ctx, "c").setContentTitle("Sync").setContentText("done").build();
		XfNotifState.get().posted(sbn("com.chat.a", "a1", plain), OWN);
		idle();
		assertEquals(0, XfNotifState.get().unreadTotal());
	}

	@Test
	public void clearResetsTheCounts() {
		post("com.chat.a", "a1", "hi");
		events.clear();
		XfNotifState.get().clear();
		idle();
		assertEquals(0, XfNotifState.get().unreadTotal());
		assertEquals(List.of("counts"), events);
	}

	// ------------------------------------------------------------ missed calls

	private PendingIntent intent(String action) {
		return PendingIntent.getBroadcast(ctx, action.hashCode(), new Intent(action), PendingIntent.FLAG_IMMUTABLE);
	}

	private Notification ringing(String id) {
		Notification n = new Notification();
		n.actions = new Notification.Action[]{
				new Notification.Action.Builder(null, "Decline", intent("decline" + id)).build(),
				new Notification.Action.Builder(null, "Answer", intent("answer" + id)).build()};
		return n;
	}

	private Notification ongoing(String id) {
		Notification n = new Notification();
		n.actions = new Notification.Action[]{
				new Notification.Action.Builder(null, "Hang up", intent("hangup" + id)).build()};
		return n;
	}

	@Test
	public void aRingingCallThatGoesAwayIsMissed() {
		XfCallState s = XfCallState.get();
		s.set("k1", "com.example.dialer", ringing("k1"));
		idle();
		assertFalse(s.hasMissedCall());
		s.remove("k1");
		idle();
		assertFalse(s.hasMissedCall());
		afterGrace();
		assertTrue(s.hasMissedCall());
		assertEquals(1, missedRuns);
		s.clearMissed();
		idle();
		assertFalse(s.hasMissedCall());
		assertEquals(2, missedRuns);
	}

	@Test
	public void anAnsweredCallIsNotMissed() {
		XfCallState s = XfCallState.get();
		s.set("k1", "com.example.dialer", ringing("k1"));
		s.set("k1", "com.example.dialer", ongoing("k1"));
		s.remove("k1");
		afterGrace();
		assertFalse(s.hasMissedCall());
		assertEquals(0, missedRuns);
	}

	@Test
	public void anAnsweredCallShownUnderANewKeyIsNotMissed() {
		XfCallState s = XfCallState.get();
		s.set("ring", "com.example.dialer", ringing("ring"));
		idle();
		s.remove("ring");
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500));
		s.set("call", "com.example.dialer", ongoing("call"));
		afterGrace();
		assertFalse(s.hasMissedCall());
		assertEquals(0, missedRuns);
		// Another app's call answered meanwhile doesn't make this one answered.
		s.set("ring2", "com.example.dialer", ringing("ring2"));
		idle();
		s.remove("ring2");
		s.set("voip", "com.example.voip", ongoing("voip"));
		afterGrace();
		assertTrue(s.hasMissedCall());
	}

	@Test
	public void flaggedMissedCallsAreReconciledAfterAReconnect() {
		XfCallState s = XfCallState.get();
		s.missedPosted("m1", 10, false);
		s.missedPosted("m2", 20, false);
		idle();
		assertTrue(s.hasMissedCall());
		// Disconnected; m1 was dismissed on the phone meanwhile, m2 is still there.
		s.clear();
		s.missedPosted("m2", 20, true);
		idle();
		assertTrue(s.hasMissedCall());
		s.missedRemoved("m2");
		idle();
		assertFalse(s.hasMissedCall());
		// Disconnected and nothing replayed: no longer missed, nor later under the same key.
		s.missedPosted("m3", 30, false);
		s.clear();
		s.replayDone();
		idle();
		assertFalse(s.hasMissedCall());
		s.missedPosted("m3", 30, true);
		idle();
		assertFalse(s.hasMissedCall());
		// Seen by the driver while a ring that just ended is still in its grace: not flagged later.
		s.set("k9", "com.example.dialer", ringing("k9"));
		idle();
		s.remove("k9");
		s.clearMissed();
		afterGrace();
		assertFalse(s.hasMissedCall());
	}

	@Test
	public void aDisconnectedListenerDoesNotMakeAMissedCall() {
		XfCallState s = XfCallState.get();
		s.set("k1", "com.example.dialer", ringing("k1"));
		s.clear();
		afterGrace();
		assertFalse(s.hasMissedCall());
		// Nor does a check still pending when it disconnects.
		s.set("k2", "com.example.dialer", ringing("k2"));
		idle();
		s.remove("k2");
		s.clear();
		afterGrace();
		assertFalse(s.hasMissedCall());
	}

	@Test
	public void missedCallNotifications() {
		XfCallState s = XfCallState.get();
		// Already there when the listener connected: not news.
		s.missedPosted("m0", 10, true);
		idle();
		assertFalse(s.hasMissedCall());
		s.missedPosted("m1", 20, false);
		idle();
		assertTrue(s.hasMissedCall());
		// Removed on the phone: no longer missed.
		s.missedRemoved("m1");
		idle();
		assertFalse(s.hasMissedCall());
		// Cleared, then the same notification updated in place (same time): not a new missed call.
		s.missedPosted("m2", 30, false);
		s.clearMissed();
		s.missedPosted("m2", 30, false);
		idle();
		assertFalse(s.hasMissedCall());
		// A second missed call updates it with a new time.
		s.missedPosted("m2", 40, false);
		idle();
		assertTrue(s.hasMissedCall());
	}

	@Test
	public void theDialersMissedNotificationReplacesTheUnansweredCall() {
		XfCallState s = XfCallState.get();
		s.set("k1", "com.example.dialer", ringing("k1"));
		s.remove("k1");
		s.missedPosted("k1", 50, false);
		afterGrace();
		assertTrue(s.hasMissedCall());
		// One missed call, not two: its notification going away clears it.
		s.missedRemoved("k1");
		afterGrace();
		assertFalse(s.hasMissedCall());
	}

	// ------------------------------------------------------------ projection delay

	@Test
	public void projectionDelayIsClampedSavedAndAnnounced() {
		Application app = RuntimeEnvironment.getApplication();
		app.getSharedPreferences(XfSyncPrefs.PREFS, Context.MODE_PRIVATE).edit().clear().commit();
		List<Integer> seen = new ArrayList<>();
		IntConsumer l = seen::add;
		XfSyncPrefs.addProjectionListener(l);
		try {
			assertEquals(0, XfSyncPrefs.projectionDelayMs(app));
			assertFalse(XfSyncPrefs.hasProjectionDelay(app));
			assertEquals(20, XfSyncPrefs.adjustProjectionDelay(app, 20));
			assertTrue(XfSyncPrefs.hasProjectionDelay(app));
			assertEquals(3000, XfSyncPrefs.adjustProjectionDelay(app, 10_000));
			assertEquals(3000, XfSyncPrefs.projectionDelayMs(app));
			assertEquals(3000, app.getSharedPreferences("xf_sync", Context.MODE_PRIVATE).getInt("d_proj", 0));
			assertEquals(0, XfSoundDelay.get(app));
			// Below zero the sound waits, down to XfSoundDelay.MAX_MS.
			assertEquals(-1000, XfSyncPrefs.adjustProjectionDelay(app, Integer.MIN_VALUE));
			assertEquals(1000, XfSoundDelay.get(app));
			assertEquals(-990, XfSyncPrefs.adjustProjectionDelay(app, 10));
			assertEquals(990, XfSoundDelay.get(app));
			// At the limit: no change, no announcement.
			XfSyncPrefs.adjustProjectionDelay(app, -10);
			XfSyncPrefs.adjustProjectionDelay(app, -10);
			idle();
			assertEquals(List.of(20, 3000, -1000, -990, -1000), seen);
			assertEquals(0, app.getSharedPreferences("xf_sync", Context.MODE_PRIVATE).getInt("o_proj", 7));
		} finally {
			XfSyncPrefs.removeProjectionListener(l);
			XfSyncPrefs.adjustProjectionDelay(app, 1000);
			app.getSharedPreferences(XfSyncPrefs.PREFS, Context.MODE_PRIVATE).edit().clear().commit();
		}
	}

	@Test
	public void projectionDelayIsKeptPerCar() {
		Application app = RuntimeEnvironment.getApplication();
		SharedPreferences p = app.getSharedPreferences(XfSyncPrefs.PREFS, Context.MODE_PRIVATE);
		// Saved before cars were told apart.
		p.edit().clear().putInt("d_proj", 360).putInt("o_proj", 5).putInt("k_proj", 88).commit();
		try {
			// A car seen for the first time starts from the values used last...
			XfSyncPrefs.setCar(app, "Porsche 513 (G4x) DELPHI MIB3P");
			assertEquals("d_proj@porsche_513_g4x_delphi_mib3p", XfSyncPrefs.prefName(app, "d_", "proj"));
			assertEquals("d_usb", XfSyncPrefs.prefName(app, "d_", "usb"));
			assertEquals(360, XfSyncPrefs.projectionDelayMs(app));
			assertEquals(88, p.getInt(XfSyncPrefs.prefName(app, "k_", "proj"), 0));
			// ...and keeps its own from then on.
			assertEquals(950, XfSyncPrefs.adjustProjectionDelay(app, 590));
			XfSyncPrefs.setCar(app, "AARE Desktop AARE desktop head unit");
			assertEquals(950, XfSyncPrefs.projectionDelayMs(app));
			assertEquals(-200, XfSyncPrefs.adjustProjectionDelay(app, -1150));
			assertEquals(200, XfSoundDelay.get(app));
			// Back in the first car: its delay, and the sound no longer waits.
			XfSyncPrefs.setCar(app, "Porsche 513 (G4x) DELPHI MIB3P");
			assertEquals(950, XfSyncPrefs.projectionDelayMs(app));
			assertEquals(5, p.getInt(XfSyncPrefs.prefName(app, "o_", "proj"), -1));
			assertEquals(0, XfSoundDelay.get(app));
			XfSyncPrefs.setCar(app, "AARE Desktop AARE desktop head unit");
			assertEquals(-200, XfSyncPrefs.projectionDelayMs(app));
			assertEquals(200, XfSoundDelay.get(app));
			// A car without a name: the last car's values stay.
			XfSyncPrefs.setCar(app, "");
			assertEquals(-200, XfSyncPrefs.projectionDelayMs(app));
			assertEquals(360, p.getInt("d_proj", 0));
			assertEquals("a_b", XfSyncPrefs.carId("  A--b!! "));
		} finally {
			XfSoundDelay.set(app, 0);
			p.edit().clear().commit();
		}
	}
}
