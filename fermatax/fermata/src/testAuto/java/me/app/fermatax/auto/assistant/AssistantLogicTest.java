package me.app.fermatax.auto.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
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

/** The voice key, the assistant's state machine and the Waze link: no Android needed. */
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

	// ------------------------------------------------------------ WazeUri

	@Test
	public void wazeUri() {
		assertEquals("waze://?q=Laisv%C4%97s%20al.%2010%2C%20Kaunas&navigate=yes",
				WazeUri.navigate("  Laisvės al. 10, Kaunas "));
		assertEquals("waze://?q=a%20b&navigate=yes", WazeUri.navigate("a\nb"));
		assertEquals("waze://?q=%26navigate%3Dno&navigate=yes", WazeUri.navigate("&navigate=no"));
		assertNull(WazeUri.navigate("   "));
		assertNull(WazeUri.navigate(null));
		String longOne = WazeUri.navigate("ą".repeat(500));
		assertTrue(longOne.length() < 600);
		assertFalse(longOne.contains(" "));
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
		assertEquals(1, env.geminiStarts);
		c.onGeminiStarted(1);
		c.onLiveChanged(true);
		assertEquals(State.LISTENING, c.state());
		assertEquals(Card.LISTENING, env.card);
		// A second press while listening stops it, ending Live.
		c.onVoiceKey(false);
		assertEquals(State.IDLE, c.state());
		assertEquals(Card.HIDDEN, env.card);
		assertEquals(List.of(true), env.stops);
		assertTrue(env.timers.isEmpty());
	}

	@Test
	public void liveEndedElsewhereClosesHiddenGemini() {
		c.onVoiceKey(false);
		c.onLiveChanged(true);
		c.onLiveChanged(false);
		assertEquals(State.IDLE, c.state());
		assertEquals(Card.HIDDEN, env.card);
		assertEquals(List.of(false), env.stops);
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
		c.onGeminiStarted(0);
		assertEquals(State.STARTING, c.state());
		env.fire(AssistantController.LIVE_WAIT_MS);
		assertEquals(Card.FAILED, env.card);
		assertEquals(2, env.stops.size());
	}

	@Test
	public void lockedPhoneWaitsForUnlock() {
		env.locked = true;
		c.onVoiceKey(true);
		assertEquals(State.WAITING_UNLOCK, c.state());
		assertEquals(Card.UNLOCK, env.card);
		assertEquals("Gemini", env.assistant);
		assertTrue(env.watching);
		assertEquals(0, env.geminiStarts);
		env.locked = false;
		c.onUnlocked();
		assertFalse(env.watching);
		assertEquals(State.STARTING, c.state());
		assertEquals(1, env.geminiStarts);
	}

	@Test
	public void unlockWaitGivesUp() {
		env.locked = true;
		c.onVoiceKey(true);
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
	public void whereToConfirmsBeforeNavigating() {
		c.whereTo();
		assertEquals(State.WHERE_TO, c.state());
		assertEquals(Card.WHERE_TO, env.card);
		c.onHeard("Kaunas");
		assertEquals(Card.WHERE_TO_CONFIRM, env.card);
		assertEquals("Kaunas", env.text);
		assertTrue(env.navigated.isEmpty());
		env.fire(AssistantController.CONFIRM_MS);
		assertEquals(List.of("Kaunas"), env.navigated);
		assertEquals(Card.HIDDEN, env.card);
	}

	@Test
	public void whereToCancel() {
		c.whereTo();
		c.onHeard("Vilnius");
		assertTrue(c.back());
		env.fire(AssistantController.CONFIRM_MS);
		assertTrue(env.navigated.isEmpty());
		assertEquals(Card.HIDDEN, env.card);

		c.whereTo();
		c.end();
		assertEquals(1, env.listenCancels);
		c.onHeard("late");
		assertEquals(State.IDLE, c.state());
	}

	@Test
	public void whereToHeardNothing() {
		c.whereTo();
		c.onHeard(null);
		assertEquals(Card.WHERE_TO_NOTHING, env.card);
		assertEquals(State.IDLE, c.state());
	}

	@Test
	public void offMakesTheVoiceKeyWhereTo() {
		env.choice = AssistantChoice.OFF;
		c.onVoiceKey(true);
		assertEquals(State.WHERE_TO, c.state());
		assertEquals(0, env.geminiStarts);
	}

	@Test
	public void backLeavesLiveAlone() {
		c.onVoiceKey(true);
		c.onLiveChanged(true);
		assertFalse(c.back());
		assertEquals(State.LISTENING, c.state());
	}

	private static final class FakeEnv implements AssistantController.Env {
		String choice = AssistantChoice.GEMINI;
		boolean locked, watching;
		int geminiStarts, claude, system, listenCancels;
		final List<Boolean> stops = new ArrayList<>();
		final List<String> navigated = new ArrayList<>();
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
		public boolean startListening() {
			return true;
		}

		@Override
		public void cancelListening() {
			listenCancels++;
		}

		@Override
		public boolean navigate(@NonNull String destination) {
			navigated.add(destination);
			return true;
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
