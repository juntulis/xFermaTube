package me.app.fermatax.auto.projui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Intent;
import android.os.Bundle;
import android.os.Looper;
import android.os.UserHandle;
import android.service.notification.StatusBarNotification;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;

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
import java.util.function.Consumer;

import me.aap.fermata.xf.XfNotifState.Message;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class XfProjReplyComposerTest {
	private static final String RESULT_KEY = "reply_text";
	private Activity activity;
	private FrameLayout root;
	private FakeInput input;

	/** Records keyboard / voice requests; the test plays the recognizer. */
	private static final class FakeInput implements XfProjReplyComposer.Input {
		Consumer<String> voice;
		int voiceStarts, voiceCancels, keyboardShows;
		boolean keyboardShown;

		@Override
		public boolean showKeyboard(@NonNull EditText field, @NonNull ViewGroup parent) {
			keyboardShows++;
			keyboardShown = true;
			return true;
		}

		@Override
		public boolean isKeyboardShown(@NonNull EditText field) {
			return keyboardShown;
		}

		@Override
		public void hideKeyboard(@NonNull EditText field) {
			keyboardShown = false;
		}

		@Override
		public boolean startVoice(@NonNull Consumer<String> done) {
			voiceStarts++;
			voice = done;
			return true;
		}

		@Override
		public void cancelVoice() {
			voiceCancels++;
			voice = null;
		}

		void hear(String text) {
			Consumer<String> v = voice;
			voice = null;
			v.accept(text);
		}
	}

	@Before
	public void setUp() {
		activity = Robolectric.buildActivity(Activity.class).setup().get();
		root = new FrameLayout(activity);
		activity.setContentView(root);
		input = new FakeInput();
		idle(0);
	}

	private static void idle(long ms) {
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms));
	}

	private XfProjReplyComposer composer(List<String> sent, List<Boolean> closed) {
		XfProjReplyComposer c = new XfProjReplyComposer(activity, "k", "Ann", input, text -> {
			sent.add(text);
			return true;
		}, (rc, ok) -> closed.add(ok));
		root.addView(c, new FrameLayout.LayoutParams(-1, -1));
		c.enter();
		idle(0);
		return c;
	}

	@Test
	public void sendIsDisabledWhileTheFieldIsBlank() {
		List<String> sent = new ArrayList<>();
		XfProjReplyComposer c = composer(sent, new ArrayList<>());
		assertFalse(c.send.isEnabled());
		c.send.performClick();
		c.field.setText("   ");
		assertFalse(c.send.isEnabled());
		c.send.performClick();
		assertTrue(sent.isEmpty());
		c.field.setText("Labas");
		assertTrue(c.send.isEnabled());
		c.field.setText("");
		assertFalse(c.send.isEnabled());
		c.field.setText("  \n");
		assertFalse(c.send.isEnabled());
		c.send.performClick();
		assertTrue(sent.isEmpty());
	}

	@Test
	public void voiceOnlyFillsTheFieldAndNothingIsSentUntilSend() {
		List<String> sent = new ArrayList<>();
		List<Boolean> closed = new ArrayList<>();
		XfProjReplyComposer c = composer(sent, closed);
		c.voice.performClick();
		assertEquals(1, input.voiceStarts);
		assertTrue(c.isListening());
		input.hear("Vėluoju dešimt minučių");
		idle(1000);
		assertFalse(c.isListening());
		assertEquals("Vėluoju dešimt minučių", c.field.getText().toString());
		assertTrue(sent.isEmpty());
		assertTrue(closed.isEmpty());
		assertTrue(c.send.isEnabled());
		c.send.performClick();
		assertEquals(List.of("Vėluoju dešimt minučių"), sent);
		assertEquals(List.of(true), closed);
		// A second Send does nothing.
		c.send.performClick();
		assertEquals(1, sent.size());
	}

	@Test
	public void dictatingAgainRedoesTheDictationButKeepsTypedText() {
		XfProjReplyComposer c = composer(new ArrayList<>(), new ArrayList<>());
		c.field.setText("Hi");
		c.voice.performClick();
		input.hear("on my way");
		assertEquals("Hi on my way", c.field.getText().toString());
		c.voice.performClick();
		input.hear("in ten minutes");
		assertEquals("Hi in ten minutes", c.field.getText().toString());
		c.field.append(".");
		c.voice.performClick();
		input.hear("see you");
		assertEquals("Hi in ten minutes. see you", c.field.getText().toString());
	}

	@Test
	public void nothingHeardLeavesTheFieldAndCancelSendsNothing() {
		List<String> sent = new ArrayList<>();
		List<Boolean> closed = new ArrayList<>();
		XfProjReplyComposer c = composer(sent, closed);
		c.field.setText("Draft");
		c.voice.performClick();
		input.hear(null);
		assertEquals("Draft", c.field.getText().toString());
		// Tapping Voice while listening stops it; its late result is ignored.
		c.voice.performClick();
		c.voice.performClick();
		assertEquals(1, input.voiceCancels);
		c.cancel.performClick();
		idle(500);
		assertTrue(sent.isEmpty());
		assertEquals(List.of(false), closed);
		assertNull(c.getParent());
	}

	@Test
	public void backClosesTheKeyboardFirstThenTheComposer() {
		List<Boolean> closed = new ArrayList<>();
		XfProjReplyComposer c = composer(new ArrayList<>(), closed);
		c.keyboard.performClick();
		assertTrue(input.keyboardShown);
		c.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
		c.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
		assertFalse(input.keyboardShown);
		assertTrue(closed.isEmpty());
		c.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
		c.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
		assertEquals(List.of(false), closed);
	}

	// ------------------------------------------------------------ with the message card

	private XfProjNotifBanner banner() {
		XfProjHost host = (XfProjHost) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[]{XfProjHost.class}, (proxy, method, args) -> {
					if ("replyInput".equals(method.getName())) return input;
					Class<?> r = method.getReturnType();
					if (r == boolean.class) return false;
					if (r == int.class) return 0;
					return null;
				});
		XfProjNotifBanner b = new XfProjNotifBanner(activity, host);
		root.addView(b, new FrameLayout.LayoutParams(452, FrameLayout.LayoutParams.WRAP_CONTENT));
		idle(0);
		return b;
	}

	private Message message() {
		PendingIntent pi = PendingIntent.getBroadcast(activity, 1, new Intent("reply"), PendingIntent.FLAG_MUTABLE);
		Notification.Action reply = new Notification.Action.Builder(null, "Reply", pi)
				.addRemoteInput(new RemoteInput.Builder(RESULT_KEY).build()).build();
		StatusBarNotification sbn = new StatusBarNotification("com.example.chat", "com.example.chat", 1, "a", 0, 0, 0,
				new Notification(), UserHandle.getUserHandleForUid(0), 1000L);
		return ReflectionHelpers.callConstructor(Message.class,
				ClassParameter.from(StatusBarNotification.class, sbn),
				ClassParameter.from(String.class, "Ann"),
				ClassParameter.from(String.class, "Hello"),
				ClassParameter.from(Notification.Action.class, reply));
	}

	private XfProjReplyComposer openComposer() {
		for (int i = 0; i < root.getChildCount(); i++) {
			if (root.getChildAt(i) instanceof XfProjReplyComposer c) return c;
		}
		return null;
	}

	/** The card's Reply button: the last child of its body. */
	private View replyButton(XfProjNotifBanner b) {
		ViewGroup body = (ViewGroup) ((ViewGroup) b.getChildAt(0)).getChildAt(0);
		return body.getChildAt(body.getChildCount() - 1);
	}

	private int broadcasts() {
		return shadowOf(activity.getApplication()).getBroadcastIntents().size();
	}

	@Test
	public void theCardWaitsForTheComposerAndOnlySendSendsTheReply() {
		XfProjNotifBanner b = banner();
		b.onMessage(message());
		idle(300);
		int before = broadcasts();
		replyButton(b).performClick();
		XfProjReplyComposer c = openComposer();
		assertNotNull(c);
		assertEquals(before, broadcasts());
		// The countdown is held while composing.
		idle(8000);
		assertEquals(1, b.getChildCount());
		c.voice.performClick();
		input.hear("Labas");
		idle(500);
		assertEquals("Labas", c.field.getText().toString());
		assertEquals(before, broadcasts());
		c.send.performClick();
		idle(0);
		assertEquals(before + 1, broadcasts());
		Intent sent = shadowOf(activity.getApplication()).getBroadcastIntents().get(before);
		Bundle results = RemoteInput.getResultsFromIntent(sent);
		assertNotNull(results);
		assertEquals("Labas", String.valueOf(results.getCharSequence(RESULT_KEY)));
		// "Sent", then the card closes as before.
		idle(500);
		assertNull(openComposer());
		idle(1500);
		assertEquals(0, b.getChildCount());
	}

	@Test
	public void cancelResumesTheCountdown() {
		XfProjNotifBanner b = banner();
		b.onMessage(message());
		idle(300);
		int before = broadcasts();
		replyButton(b).performClick();
		XfProjReplyComposer c = openComposer();
		idle(8000);
		assertEquals(1, b.getChildCount());
		c.cancel.performClick();
		idle(500);
		assertNull(openComposer());
		idle(7000);
		assertEquals(0, b.getChildCount());
		assertEquals(before, broadcasts());
	}
}
