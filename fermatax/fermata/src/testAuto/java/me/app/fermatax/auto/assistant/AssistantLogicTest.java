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
		assertEquals(VoiceKeyGate.NONE, g.onKey(true, false, 0));
		assertEquals(VoiceKeyGate.SHORT, g.onKey(false, false, 0));
	}

	@Test
	public void longPressFiresOnceWhenMarked() {
		VoiceKeyGate g = new VoiceKeyGate();
		assertEquals(VoiceKeyGate.NONE, g.onKey(true, false, 0));
		assertEquals(VoiceKeyGate.LONG, g.onKey(true, true, 0));
		assertEquals(VoiceKeyGate.NONE, g.onKey(true, true, 0));
		assertEquals(VoiceKeyGate.NONE, g.onKey(false, true, 0));
		// The next press is new.
		assertEquals(VoiceKeyGate.NONE, g.onKey(true, false, 0));
		assertEquals(VoiceKeyGate.SHORT, g.onKey(false, false, 0));
	}

	@Test
	public void taycanSendsOnlyTheLongPress() {
		VoiceKeyGate g = new VoiceKeyGate();
		assertEquals(VoiceKeyGate.LONG, g.onKey(true, true, 0));
		assertEquals(VoiceKeyGate.NONE, g.onKey(false, true, 0));
		// Only a release marked long, no down at all.
		assertEquals(VoiceKeyGate.LONG, g.onKey(false, true, 0));
	}

	@Test
	public void lostReleaseDoesNotSwallowTheNextLongPress() {
		VoiceKeyGate g = new VoiceKeyGate();
		assertEquals(VoiceKeyGate.LONG, g.onKey(true, true, 1_000));
		// Its release never came; the next press, much later, is a press of its own.
		assertEquals(VoiceKeyGate.LONG, g.onKey(true, true, 20_000));
		assertEquals(VoiceKeyGate.NONE, g.onKey(false, true, 20_400));
	}

	@Test
	public void lostReleaseDoesNotSwallowTheNextShortPress() {
		VoiceKeyGate g = new VoiceKeyGate();
		assertEquals(VoiceKeyGate.LONG, g.onKey(true, true, 1_000));
		assertEquals(VoiceKeyGate.NONE, g.onKey(true, false, 20_000));
		assertEquals(VoiceKeyGate.SHORT, g.onKey(false, false, 20_150));
	}

	@Test
	public void keyHeldForLongFiresOnce() {
		VoiceKeyGate g = new VoiceKeyGate();
		// The Taycan's way: nothing between the long mark and the release, however long it is held.
		assertEquals(VoiceKeyGate.LONG, g.onKey(true, true, 1_000));
		assertEquals(VoiceKeyGate.NONE, g.onKey(false, true, 9_000));
		// A key that repeats while held: the repeats, marked long or not, belong to the same press.
		assertEquals(VoiceKeyGate.NONE, g.onKey(true, false, 10_000));
		assertEquals(VoiceKeyGate.LONG, g.onKey(true, true, 10_500));
		for (long t = 10_550; t < 16_000; t += 50) {
			assertEquals(VoiceKeyGate.NONE, g.onKey(true, (t % 100) == 0, t));
		}
		assertEquals(VoiceKeyGate.NONE, g.onKey(false, false, 16_000));
	}

	// ------------------------------------------------------------ AssistantChoice

	@Test
	public void choices() {
		// Only our own Gemini conversation and Off are offered; the older choices read as the default.
		assertEquals("gemini_live", AssistantChoice.normalize(null));
		assertEquals("gemini_live", AssistantChoice.normalize("bogus"));
		assertEquals("gemini_live", AssistantChoice.normalize("gemini"));
		assertEquals("gemini_live", AssistantChoice.normalize("claude"));
		assertEquals("gemini_live", AssistantChoice.normalize("system"));
		assertEquals("off", AssistantChoice.normalize("off"));
		assertEquals(1, AssistantChoice.indexOf("off"));
		assertEquals(0, AssistantChoice.indexOf("gemini_live"));
		assertEquals(0, AssistantChoice.indexOf("claude"));
		assertEquals("Gemini", AssistantChoice.label("gemini_live"));
		assertEquals("Off", AssistantChoice.label("off"));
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

	// ------------------------------------------------------------ our own conversation (the API)

	@Test
	public void liveStartsListensSpeaksAndEndsOnTheKey() {
		env.choice = AssistantChoice.LIVE;
		env.locked = true; // no unlock asked: nothing of it is on the phone
		c.onVoiceKey(true);
		assertEquals(State.STARTING, c.state());
		assertEquals(Card.STARTING, env.card);
		assertEquals(1, env.liveStarts);
		assertEquals(0, env.lockedStarts);
		c.onLiveState(false);
		assertEquals(State.LISTENING, c.state());
		assertEquals(Card.LISTENING, env.card);
		assertTrue(env.timers.isEmpty());
		c.onLiveState(true);
		assertEquals(Card.SPEAKING, env.card);
		c.onLiveState(false);
		assertEquals(Card.LISTENING, env.card);
		c.onVoiceKey(false);
		assertEquals(State.IDLE, c.state());
		assertEquals(Card.HIDDEN, env.card);
		assertEquals(1, env.liveStops);
		assertTrue(env.stops.isEmpty());
	}

	@Test
	public void liveEndsByItselfQuietlyOrWithAReason() {
		env.choice = AssistantChoice.LIVE;
		c.onVoiceKey(false);
		c.onLiveState(false);
		c.onLiveEnded(null);
		assertEquals(State.IDLE, c.state());
		assertEquals(Card.HIDDEN, env.card);
		assertEquals(1, env.liveStops);

		c.onVoiceKey(false);
		c.onLiveEnded("No connection to Gemini");
		assertEquals(State.IDLE, c.state());
		assertEquals(Card.FAILED, env.card);
		assertEquals("No connection to Gemini", env.text);
		assertEquals(2, env.liveStops);
		env.fire(AssistantController.NOTE_MS);
		assertEquals(Card.HIDDEN, env.card);
		// A late word from a conversation that is over changes nothing.
		c.onLiveState(true);
		c.onLiveEnded("late");
		assertEquals(Card.HIDDEN, env.card);
		assertEquals(2, env.liveStops);
	}

	@Test
	public void liveThatNeverGetsReadyFails() {
		env.choice = AssistantChoice.LIVE;
		c.onVoiceKey(false);
		env.fire(AssistantController.API_WAIT_MS);
		assertEquals(State.IDLE, c.state());
		assertEquals(Card.FAILED, env.card);
		assertEquals(1, env.liveStops);
	}

	@Test
	public void liveIgnoresTheGeminiAppsSignals() {
		env.choice = AssistantChoice.LIVE;
		c.onVoiceKey(false);
		c.onGeminiStarted(-1);
		assertEquals(State.STARTING, c.state());
		c.onLiveState(false);
		c.onLiveChanged(false);
		c.onLockedGeminiGone();
		assertEquals(State.LISTENING, c.state());
		assertEquals(0, env.liveStops);
		// The next press with the Gemini app chosen is the app's again.
		c.end();
		env.choice = AssistantChoice.GEMINI;
		c.onVoiceKey(false);
		assertEquals(1, env.lockedStarts);
		c.onGeminiStarted(1);
		assertEquals(State.LISTENING, c.state());
		c.end();
		assertEquals(List.of(true), env.stops);
		assertEquals(1, env.liveStops);
	}

	private static final class FakeEnv implements AssistantController.Env {
		String choice = AssistantChoice.GEMINI;
		boolean locked, watching, lockedWatching;
		int geminiStarts, lockedStarts, claude, system, liveStarts, liveStops;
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
		public void startLive() {
			liveStarts++;
		}

		@Override
		public void stopLive() {
			liveStops++;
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
