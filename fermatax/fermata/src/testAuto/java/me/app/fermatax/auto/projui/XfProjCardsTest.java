package me.app.fermatax.auto.projui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserHandle;
import android.service.notification.StatusBarNotification;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import me.aap.fermata.xf.XfCallState;
import me.aap.fermata.xf.XfNotifState.Message;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class XfProjCardsTest {
	private final List<String> opened = new ArrayList<>();
	private XfProjNotifBanner banner;
	private XfProjCallCard callCard;
	private FrameLayout root;
	private Activity activity;

	@Before
	public void setUp() {
		XfProjHost host = (XfProjHost) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[]{XfProjHost.class}, (proxy, method, args) -> {
					if ("openMessage".equals(method.getName())) opened.add((String) args[0]);
					Class<?> r = method.getReturnType();
					if (r == boolean.class) return false;
					if (r == int.class) return 0;
					if (r == long.class) return 0L;
					if (r == float.class) return 0f;
					return null;
				});
		activity = Robolectric.buildActivity(Activity.class).setup().get();
		banner = new XfProjNotifBanner(activity, host);
		callCard = new XfProjCallCard(activity, host);
		root = new FrameLayout(activity);
		root.addView(banner, new FrameLayout.LayoutParams(452, FrameLayout.LayoutParams.WRAP_CONTENT));
		root.addView(callCard, new FrameLayout.LayoutParams(560, FrameLayout.LayoutParams.WRAP_CONTENT));
		activity.setContentView(root);
		idle(0);
	}

	private static void idle(long ms) {
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms));
	}

	private static Message message(String key) {
		Notification n = new Notification();
		StatusBarNotification sbn = new StatusBarNotification("com.example.chat", "com.example.chat", key.hashCode(),
				key, 0, 0, 0, n, UserHandle.getUserHandleForUid(0), 1000L);
		return ReflectionHelpers.callConstructor(Message.class,
				ClassParameter.from(StatusBarNotification.class, sbn),
				ClassParameter.from(String.class, "Sender"),
				ClassParameter.from(String.class, "Hello"),
				ClassParameter.from(Notification.Action.class, null));
	}

	private View card(int i) {
		return banner.getChildAt(i);
	}

	private View progress(View card) {
		return ((android.view.ViewGroup) card).getChildAt(1);
	}

	@Test
	public void countdownMovesInTenStepsThenTheCardLeaves() {
		banner.onMessage(message("a"));
		idle(300);
		assertEquals(1, banner.getChildCount());
		View card = card(0);
		assertEquals(1f, progress(card).getScaleX(), 0f);
		assertEquals(1f, card.getAlpha(), 0.001f);
		idle(400); // 700 ms in: one step down
		assertEquals(.9f, progress(card).getScaleX(), 0.0001f);
		idle(550); // 1250 ms: two steps
		assertEquals(.8f, progress(card).getScaleX(), 0.0001f);
		idle(4850); // past 6 s: the exit (180 ms) has run
		idle(300);
		assertEquals(0, banner.getChildCount());
		assertEquals(View.GONE, banner.getVisibility());
	}

	@Test
	public void atMostThreeCards() {
		for (String k : new String[]{"a", "b", "c", "d"}) {
			banner.onMessage(message(k));
			idle(50);
		}
		idle(400);
		assertEquals(3, banner.getChildCount());
	}

	@Test
	public void tapSendsTheCardToTheSideThenOpensIt() {
		banner.onMessage(message("a"));
		idle(300);
		card(0).performClick();
		assertTrue(opened.isEmpty());
		idle(250);
		assertEquals(1, opened.size());
		assertEquals(0, banner.getChildCount());
	}

	private void swipe(View card, float dx, long ms) {
		long t0 = SystemClock.uptimeMillis();
		card.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, 100, 50, 0));
		int steps = 10;
		for (int i = 1; i <= steps; i++) {
			card.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + ms * i / steps, MotionEvent.ACTION_MOVE,
					100 + dx * i / steps, 50, 0));
		}
		card.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + ms, MotionEvent.ACTION_UP, 100 + dx, 50, 0));
	}

	@Test
	public void shortSlowSwipeSpringsBackAndKeepsCounting() {
		banner.onMessage(message("a"));
		idle(300);
		View card = card(0);
		swipe(card, 20, 1000);
		idle(600);
		assertEquals(1, banner.getChildCount());
		assertEquals(0f, card.getTranslationX(), 1f);
		assertEquals(1f, card.getAlpha(), 0.01f);
		idle(6000);
		idle(300);
		assertEquals(0, banner.getChildCount());
	}

	@Test
	public void longSwipeFliesOut() {
		banner.onMessage(message("a"));
		idle(300);
		View card = card(0);
		assertTrue(card.getWidth() > 0);
		swipe(card, card.getWidth() * .5f, 1000);
		idle(300);
		assertEquals(0, banner.getChildCount());
		assertTrue(opened.isEmpty());
	}

	@Test
	public void initials() {
		assertEquals("AB", XfProjCallCard.initials("ann  bell carter"));
		assertEquals("", XfProjCallCard.initials("+370 600 00000"));
		assertEquals("", XfProjCallCard.initials(""));
		assertEquals("Ž", XfProjCallCard.initials("žydrūnas"));
	}

	@After
	public void tearDown() {
		XfCallState.get().clear();
		idle(0);
	}

	@Test
	public void aFourthCardDropsTheOldestAtOnce() {
		for (String k : new String[]{"a", "b", "c", "d"}) banner.onMessage(message(k));
		assertEquals(3, banner.getChildCount());
	}

	@Test
	public void removingATappedMessageCancelsItsOpening() {
		Message m = message("a");
		banner.onMessage(m);
		idle(300);
		card(0).performClick();
		banner.onMessageRemoved(m.key);
		idle(300);
		assertTrue(opened.isEmpty());
		assertEquals(0, banner.getChildCount());
	}

	@Test
	public void aCardLeavingMidGestureIgnoresTheRestOfIt() {
		Message m = message("a");
		banner.onMessage(m);
		idle(300);
		View card = card(0);
		long t0 = SystemClock.uptimeMillis();
		card.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, 100, 50, 0));
		banner.onMessageRemoved(m.key);
		card.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 50, MotionEvent.ACTION_MOVE, 160, 50, 0));
		assertEquals(0f, card.getTranslationX(), 0f);
		card.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 100, MotionEvent.ACTION_UP, 160, 50, 0));
		idle(300);
		assertEquals(0, banner.getChildCount());
		assertTrue(opened.isEmpty());
	}

	private PendingIntent intent(String action) {
		return PendingIntent.getBroadcast(activity, action.hashCode(), new Intent(action), PendingIntent.FLAG_IMMUTABLE);
	}

	/** A ringing call (Decline / Answer actions). */
	private Notification ringing(String id) {
		Notification n = new Notification();
		n.actions = new Notification.Action[]{
				new Notification.Action.Builder(null, "Decline", intent("decline" + id)).build(),
				new Notification.Action.Builder(null, "Answer", intent("answer" + id)).build()};
		return n;
	}

	/** A call (or an update of it) from the same dialer app, by notification key. */
	private void ring(String id) {
		XfCallState.get().set(id, "com.example.dialer", ringing(id));
		idle(300);
	}

	private void swipeAwayCall() {
		assertTrue(callCard.getWidth() > 0);
		swipe(callCard, callCard.getWidth() * .6f, 1000);
		idle(300);
	}

	@Test
	public void aSwipedCallStaysHiddenButASecondCallFromTheSameAppShows() {
		ring("k1");
		assertEquals(View.VISIBLE, callCard.getVisibility());
		swipeAwayCall();
		assertEquals(View.GONE, callCard.getVisibility());
		ring("k1");
		assertEquals(View.GONE, callCard.getVisibility());
		XfCallState.get().remove("k1");
		XfCallState.get().set("k2", "com.example.dialer", ringing("k2"));
		idle(300);
		assertEquals(View.VISIBLE, callCard.getVisibility());
	}

	@Test
	public void aSwipedCallStaysHiddenAfterReattach() {
		ring("k1");
		swipeAwayCall();
		root.removeView(callCard);
		root.addView(callCard, new FrameLayout.LayoutParams(560, FrameLayout.LayoutParams.WRAP_CONTENT));
		idle(300);
		assertEquals(View.GONE, callCard.getVisibility());
	}

	@Test
	public void aDoubleTapSendsTheCallActionOnce() {
		ring("k1");
		View answer = callCard.getChildAt(2);
		int before = shadowOf(activity.getApplication()).getBroadcastIntents().size();
		answer.performClick();
		answer.performClick();
		idle(0);
		assertEquals(before + 1, shadowOf(activity.getApplication()).getBroadcastIntents().size());
	}
}
