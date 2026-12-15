package me.app.fermatax.auto.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import me.app.fermatax.auto.assistant.AssistantController.Card;
import me.app.fermatax.auto.assistant.AssistantController.State;

/** The voice key and the assistant's state machine: no Android needed. */
public class AssistantLogicTest {
	// ------------------------------------------------------------ VoiceKeyGate

	@Test
	public void shortPressFiresOnRelease() {
		VoiceKeyGate g = new VoiceKeyGate();
		assertEquals(VoiceKeyGate.NONE, g.onKey(true, false));
		assertEquals(VoiceKeyGate.SHORT, g.onKey(false, false));
	}

	@Test
	public void longPressFiresOnceWhenMarked() {
		VoiceKeyGate g = new VoiceKeyGate();
		assertEquals(VoiceKeyGate.NONE, g.onKey(true, false));
		assertEquals(VoiceKeyGate.LONG, g.onKey(true, true));
		assertEquals(VoiceKeyGate.NONE, g.onKey(true, true));
		assertEquals(VoiceKeyGate.NONE, g.onKey(false, true));
		// The next press is new.
		assertEquals(VoiceKeyGate.NONE, g.onKey(true, false));
		assertEquals(VoiceKeyGate.SHORT, g.onKey(false, false));
	}

	@Test
	public void taycanSendsOnlyTheLongPress() {
		VoiceKeyGate g = new VoiceKeyGate();
		assertEquals(VoiceKeyGate.LONG, g.onKey(true, true));
		assertEquals(VoiceKeyGate.NONE, g.onKey(false, true));
		// Only a release marked long, no down at all.
		assertEquals(VoiceKeyGate.LONG, g.onKey(false, true));
	}

	// ------------------------------------------------------------ AssistantChoice

	@Test
	public void choices() {
		assertEquals("gemini", AssistantChoice.normalize(null));
		assertEquals("gemini", AssistantChoice.normalize("bogus"));
		assertEquals("off", AssistantChoice.normalize("off"));
		assertEquals(3, AssistantChoice.indexOf("off"));
		assertEquals("Claude", AssistantChoice.label("claude"));
	}

	// ------------------------------------------------------------ AssistantController

	private FakeEnv env;
	private AssistantController c;

	@Before
	public void setUp() {
		env = new FakeEnv();
		c = new AssistantController(env);
	}

	@Test
	public void geminiStartsThenListensThenEnds() {
		c.onVoiceKey(true);
		assertEquals(State.STARTING, c.state());
		assertEquals(Card.STARTING, env.card);
		assertEquals(1, env.lockedStarts);
		c.onGeminiStarted(1);
		assertEquals(State.LISTENING, c.state());
		assertEquals(Card.LISTENING, env.card);
		// A second press while listening stops it.
		c.onVoiceKey(false);
		assertEquals(State.IDLE, c.state());
		assertEquals(Card.HIDDEN, env.card);
		assertEquals(List.of(true), env.stops);
		assertTrue(env.timers.isEmpty());
	}

	@Test
	public void geminiFailsOrTimesOut() {
		c.onVoiceKey(false);
		c.onGeminiStarted(-3);
		assertEquals(State.IDLE, c.state());
		assertEquals(Card.FAILED, env.card);
		assertEquals(List.of(false), env.stops);
		env.fire(AssistantController.NOTE_MS);
		assertEquals(Card.HIDDEN, env.card);

		c.onVoiceKey(false);
		assertEquals(State.STARTING, c.state());
		env.fire(AssistantController.LIVE_WAIT_MS);
		assertEquals(State.IDLE, c.state());
		assertEquals(Card.FAILED, env.card);
		assertEquals(2, env.stops.size());
	}

	@Test
	public void lockedPhoneAsksGeminiOnTheLockScreen() {
		env.locked = true;
		c.onVoiceKey(false);
		assertEquals(State.STARTING, c.state());
		assertEquals(1, env.lockedStarts);
		assertEquals(0, env.geminiStarts);
		c.onGeminiStarted(1);
		assertEquals(State.LISTENING, c.state());
		assertEquals(Card.LISTENING, env.card);
		assertTrue(env.lockedWatching);
		// Live's notification has nothing to do with it.
		c.onLiveChanged(false);
		assertEquals(State.LISTENING, c.state());
		c.onLockedGeminiGone();
		assertEquals(State.IDLE, c.state());
		assertEquals(Card.HIDDEN, env.card);
		assertFalse(env.lockedWatching);
		assertEquals(List.of(false), env.stops);
	}

	@Test
	public void voiceKeyEndsTheLockScreenGemini() {
		env.locked = true;
		c.onVoiceKey(false);
		c.onGeminiStarted(1);
		c.onVoiceKey(false);
		assertEquals(State.IDLE, c.state());
		assertFalse(env.lockedWatching);
		assertEquals(List.of(true), env.stops);
		c.onLockedGeminiGone();
		assertEquals(Card.HIDDEN, env.card);
		assertEquals(1, env.stops.size());
	}

	@Test
	public void lockScreenGeminiTimesOutToUnlock() {
		env.locked = true;
		c.onVoiceKey(false);
		env.fire(AssistantController.LIVE_WAIT_MS);
		assertEquals(State.WAITING_UNLOCK, c.state());
		assertEquals(Card.UNLOCK, env.card);
	}

	@Test
	public void unlockedGeminiUsesTheOverlayNotLive() {
		c.onVoiceKey(false);
		assertEquals(1, env.lockedStarts);
		assertEquals(0, env.geminiStarts);
		c.onGeminiStarted(2); // Gemini up without a microphone tap
		assertEquals(State.LISTENING, c.state());
		c.end();
		// It fails unlocked: a short note, no unlock wait and no Live.
		c.onVoiceKey(false);
		c.onGeminiStarted(0);
		assertEquals(State.IDLE, c.state());
		assertEquals(Card.FAILED, env.card);
		assertFalse(env.watching);
		assertEquals(0, env.geminiStarts);
	}

	@Test
	public void lockedClaudeWaitsForUnlock() {
		env.locked = true;
		env.choice = AssistantChoice.CLAUDE;
		c.onVoiceKey(true);
		assertEquals(State.WAITING_UNLOCK, c.state());
		assertEquals(0, env.lockedStarts);
		env.locked = false;
		c.onUnlocked();
		assertEquals(1, env.claude);
	}

	@Test
	public void lockedPhoneWaitsForUnlock() {
		env.locked = true;
		c.onVoiceKey(true);
		// No lock screen Gemini (its setting off, or no overlay): unlocking starts it as usual.
		c.onGeminiStarted(0);
		assertEquals(List.of(false), env.stops);
		assertFalse(env.lockedWatching);
		assertEquals(State.WAITING_UNLOCK, c.state());
		assertEquals(Card.UNLOCK, env.card);
		assertEquals("Gemini", env.assistant);
		assertTrue(env.watching);
		assertEquals(0, env.geminiStarts);
		env.locked = false;
		c.onUnlocked();
		assertFalse(env.watching);
		assertEquals(State.STARTING, c.state());
		// Unlocked it is the overlay again, never Live.
		assertEquals(2, env.lockedStarts);
		assertEquals(0, env.geminiStarts);
	}

	@Test
	public void unlockWaitGivesUp() {
		env.locked = true;
		c.onVoiceKey(true);
		c.onGeminiStarted(-1);
		env.fire(AssistantController.UNLOCK_WAIT_MS);
		assertEquals(State.IDLE, c.state());
		assertEquals(Card.HIDDEN, env.card);
		assertFalse(env.watching);
		c.onUnlocked();
		assertEquals(0, env.geminiStarts);
	}

	@Test
	public void claudeAndSystemOpenOnTheSide() {
		env.choice = AssistantChoice.CLAUDE;
		c.onVoiceKey(true);
		assertEquals(1, env.claude);
		assertEquals(State.IDLE, c.state());
		env.choice = AssistantChoice.SYSTEM;
		c.onVoiceKey(false);
		assertEquals(1, env.system);
	}

	@Test
	public void offOnlySaysThatItIsOff() {
		env.choice = AssistantChoice.OFF;
		c.onVoiceKey(true);
		// Nothing starts and nothing listens: a short note, then the card goes.
		assertEquals(State.IDLE, c.state());
		assertEquals(Card.OFF, env.card);
		assertEquals(0, env.geminiStarts);
		assertEquals(0, env.lockedStarts);
		assertEquals(0, env.claude + env.system);
		assertTrue(env.stops.isEmpty());
		assertFalse(c.back());
		env.fire(AssistantController.NOTE_MS);
		assertEquals(Card.HIDDEN, env.card);
		// Turned on again, the key starts the assistant as before.
		env.choice = AssistantChoice.GEMINI;
		c.onVoiceKey(true);
		assertEquals(State.STARTING, c.state());
	}

	@Test
	public void backCancelsTheUnlockWait() {
		env.locked = true;
		env.choice = AssistantChoice.CLAUDE;
		c.onVoiceKey(true);
		assertEquals(State.WAITING_UNLOCK, c.state());
		assertTrue(c.back());
		assertEquals(State.IDLE, c.state());
		assertEquals(Card.HIDDEN, env.card);
		assertFalse(env.watching);
	}

	@Test
	public void backLeavesGeminiAlone() {
		c.onVoiceKey(true);
		c.onGeminiStarted(1);
		assertFalse(c.back());
		assertEquals(State.LISTENING, c.state());
	}

	private static final class FakeEnv implements AssistantController.Env {
		String choice = AssistantChoice.GEMINI;
		boolean locked, watching, lockedWatching;
		int geminiStarts, lockedStarts, claude, system;
		final List<Boolean> stops = new ArrayList<>();
		Card card = Card.HIDDEN;
		String assistant, text;
		final Map<Runnable, Long> timers = new LinkedHashMap<>();

		/** Runs the timers due within ms. */
		void fire(long ms) {
			for (Map.Entry<Runnable, Long> e : new ArrayList<>(timers.entrySet())) {
				if (e.getValue() <= ms && timers.remove(e.getKey()) != null) e.getKey().run();
			}
		}

		@NonNull
		@Override
		public String choice() {
			return choice;
		}

		@Override
		public boolean isPhoneLocked() {
			return locked;
		}

		@Override
		public void watchUnlock(boolean on) {
			watching = on;
		}

		@Override
		public void startGemini() {
			geminiStarts++;
		}

		@Override
		public void startGeminiLocked() {
			lockedStarts++;
		}

		@Override
		public void watchLockedGemini(boolean on) {
			lockedWatching = on;
		}

		@Override
		public void stopGemini(boolean endLive) {
			stops.add(endLive);
		}

		@Override
		public void openClaude() {
			claude++;
		}

		@Override
		public void openSystemAssistant() {
			system++;
		}

		@Override
		public void render(@NonNull Card card, @Nullable String assistant, @Nullable String text) {
			this.card = card;
			this.assistant = assistant;
			this.text = text;
		}

		@Override
		public void schedule(@NonNull Runnable r, long delayMs) {
			timers.put(r, delayMs);
		}

		@Override
		public void cancel(@NonNull Runnable r) {
			timers.remove(r);
		}
	}
}
