package me.app.fermatax.auto.assistant;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * The car's voice assistant, as a state machine; everything Android is behind {@link Env}, so it is
 * unit tested on the JVM. Main thread only.
 * <p>
 * Gemini runs out of sight (the car apps server's hidden display) and is "listening" while its
 * Live notification is there; the car shows a card with End. Claude and the system assistant just
 * open on the side. A locked phone gets "Unlock the phone…" and a retry on unlock (within
 * {@link #UNLOCK_WAIT_MS}). With the assistant Off the voice key only says so: our own "Where to?"
 * dictation is gone (2026-12-12), a route by voice is Gemini's job.
 * <p>
 * {@link AssistantChoice#LIVE} is our own conversation with Gemini through its API: no Gemini app, no lock
 * screen, and its states are told to us ({@link #onLiveState}, {@link #onLiveEnded}) instead of guessed.
 */
public final class AssistantController {
	/** What the car card shows. */
	public enum Card {
		HIDDEN,
		/** "Unlock the phone to talk to <assistant>". */
		UNLOCK,
		/** "Starting Gemini…". */
		STARTING,
		/** "Gemini is listening…" with End. */
		LISTENING,
		/** "Gemini is speaking…" with End (our own conversation only). */
		SPEAKING,
		/** "Gemini didn't start", or the text given (why our own conversation ended). */
		FAILED,
		/** "Voice assistant is off" (the voice key with the assistant Off). */
		OFF
	}

	public enum State {IDLE, WAITING_UNLOCK, STARTING, LISTENING}

	/** The Android side. */
	public interface Env {
		@NonNull String choice();

		boolean isPhoneLocked();

		/** Watch for the phone being unlocked (calls {@link #onUnlocked()}); false: stop watching. */
		void watchUnlock(boolean on);

		/** Starts Gemini Live out of sight; the result code (server's startGeminiLive) comes to {@link #onGeminiStarted}. */
		void startGemini(); // Not called since 2026-12-10: the car uses Gemini's overlay only (see start).

		/**
		 * Locked phone: Gemini's lock screen overlay, its microphone tapped; the result code (1 tapped, else not)
		 * comes to {@link #onGeminiStarted}.
		 */
		void startGeminiLocked();

		/** Watch for the lock screen Gemini going (calls {@link #onLockedGeminiGone()}); false: stop watching. */
		void watchLockedGemini(boolean on);

		/** Ends Live (its notification's end action, if any) and closes the hidden Gemini. */
		void stopGemini(boolean endLive);

		/**
		 * Starts our own conversation with Gemini (its API); {@link #onLiveState} and {@link #onLiveEnded} follow.
		 */
		void startLive();

		/** Ends our own conversation (also called when it ended by itself: gives the sound back). */
		void stopLive();

		void openClaude();

		void openSystemAssistant();

		void render(@NonNull Card card, @Nullable String assistant, @Nullable String text);

		void schedule(@NonNull Runnable r, long delayMs);

		void cancel(@NonNull Runnable r);
	}

	public static final long UNLOCK_WAIT_MS = 30_000;
	/**
	 * How long Gemini gets from the start to its Live notification: the car apps server may have to
	 * start first, then it looks for the Live button for up to 8 s.
	 */
	public static final long LIVE_WAIT_MS = 20_000;
	/** How long our own conversation gets to connect and be ready. */
	public static final long API_WAIT_MS = 12_000;
	/** How long a short message (failed, the assistant is off) stays. */
	public static final long NOTE_MS = 3_000;

	private final Env env;
	private State state = State.IDLE;
	/** What waits for the unlock: an assistant to start. */
	@Nullable private String pendingChoice;
	/** The Gemini that runs (or starts) is the lock screen one. */
	private boolean lockedGemini;
	/** What runs (or starts) is our own conversation through the API. */
	private boolean liveApi;
	private final Runnable unlockTimeout = this::unlockTimedOut;
	private final Runnable liveTimeout = this::liveTimedOut;
	private final Runnable hideNote = this::hideNote;

	public AssistantController(@NonNull Env env) {
		this.env = env;
	}

	@NonNull
	public State state() {
		return state;
	}

	public boolean isBusy() {
		return state != State.IDLE;
	}

	// ------------------------------------------------------------ inputs

	/**
	 * The car's voice key ({@link VoiceKeyGate#SHORT} or {@link VoiceKeyGate#LONG}). A second press stops
	 * whatever runs. With the assistant Off, a press only says that it is off (nothing listens).
	 */
	public void onVoiceKey(boolean longPress) {
		if (state != State.IDLE) {
			end();
			return;
		}
		String c = env.choice();
		if (AssistantChoice.OFF.equals(c)) note(Card.OFF, null);
		else start(c);
	}

	/** The card's End / Cancel, the voice key again, or Back. */
	public void end() {
		stopAll(true);
		env.cancel(hideNote);
		env.render(Card.HIDDEN, null, null);
	}

	/** Back: cancels the wait for an unlock (not a running Gemini: End does that). True if it did. */
	public boolean back() {
		if (state != State.WAITING_UNLOCK) return false;
		end();
		return true;
	}

	public void onUnlocked() {
		if (state != State.WAITING_UNLOCK) return;
		env.watchUnlock(false);
		env.cancel(unlockTimeout);
		String c = pendingChoice;
		pendingChoice = null;
		state = State.IDLE;
		if (c != null) start(c);
	}

	/** The server's answer to {@link Env#startGemini()}: negative failed, 0 no Live button, 1 Live clicked. */
	public void onGeminiStarted(int code) {
		if (state != State.STARTING || liveApi) return;
		if (lockedGemini) {
			if (code >= 1) {
				env.cancel(liveTimeout);
				env.cancel(hideNote);
				state = State.LISTENING;
				env.watchLockedGemini(true);
				env.render(Card.LISTENING, "Gemini", null);
			} else {
				lockedFallback();
			}
			return;
		}
		if (code < 0) {
			failGemini();
		} else if (code >= 1) { // 2, 3: tapped where Gemini came up instead of the hidden display
			// Live was tapped: it listens now. Its notification may come much later (or only once it leaves the screen).
			env.cancel(liveTimeout);
			env.cancel(hideNote);
			state = State.LISTENING;
			env.render(Card.LISTENING, "Gemini", null);
		}
		// 0: wait for Live's notification (it may have opened straight into Live).
	}

	/** Gemini Live's notification came (live) or went. */
	public void onLiveChanged(boolean live) {
		if (liveApi) return;
		if (live) {
			if ((state == State.STARTING || state == State.IDLE) && !lockedGemini) {
				env.cancel(liveTimeout);
				env.cancel(hideNote);
				state = State.LISTENING;
				env.render(Card.LISTENING, "Gemini", null);
			}
		} else if (state == State.LISTENING && !lockedGemini) {
			// Live ended on its own (or from the phone): close the hidden Gemini too.
			state = State.IDLE;
			env.stopGemini(false);
			env.render(Card.HIDDEN, null, null);
		}
	}

	/** The lock screen Gemini went (it answered, or heard nothing): the card goes too. */
	public void onLockedGeminiGone() {
		if (state != State.LISTENING || !lockedGemini) return;
		stopAll(false);
		env.render(Card.HIDDEN, null, null);
	}

	/** Our own conversation is ready and listens, or Gemini speaks now. */
	public void onLiveState(boolean speaking) {
		if (!liveApi || (state != State.STARTING && state != State.LISTENING)) return;
		env.cancel(liveTimeout);
		env.cancel(hideNote);
		state = State.LISTENING;
		env.render(speaking ? Card.SPEAKING : Card.LISTENING, "Gemini", null);
	}

	/**
	 * Our own conversation ended by itself (goodbye, silence, no connection…): the card goes, after showing
	 * [why] for a moment when there is something the driver should know.
	 */
	public void onLiveEnded(@Nullable String why) {
		if (!liveApi || (state != State.STARTING && state != State.LISTENING)) return;
		stopAll(false);
		if (why == null) {
			env.cancel(hideNote);
			env.render(Card.HIDDEN, null, null);
		} else {
			note(Card.FAILED, "Gemini", why);
		}
	}

	/** The car UI is going away. */
	public void dispose() {
		stopAll(true);
		env.cancel(hideNote);
	}

	// ------------------------------------------------------------ internals

	private void start(String choice) {
		boolean gemini = !AssistantChoice.CLAUDE.equals(choice) && !AssistantChoice.SYSTEM.equals(choice);
		if (AssistantChoice.LIVE.equals(choice)) {
			// Locked or not: nothing of it is on the phone's screen.
			liveApi = true;
			state = State.STARTING;
			env.render(Card.STARTING, "Gemini", null);
			env.schedule(liveTimeout, API_WAIT_MS);
			env.startLive();
			return;
		}
		boolean locked = env.isPhoneLocked();
		if (gemini) {
			// Gemini's overlay (ASSIST + its microphone), locked or not: on the lock screen when its own setting
			// allows it (Unlock only if that fails). Never Live in the car (2026-12-10, Taycan): with the car as
			// the Bluetooth hands-free it opens the car's call audio, which mutes our sound for minutes; without
			// it (the car drops it after a reinstall) Live talks into the phone's earpiece and nobody hears it.
			lockedGemini = true;
			state = State.STARTING;
			env.render(Card.STARTING, "Gemini", null);
			env.schedule(liveTimeout, LIVE_WAIT_MS);
			env.startGeminiLocked();
			return;
		}
		if (locked) {
			waitForUnlock(choice);
			return;
		}
		if (AssistantChoice.CLAUDE.equals(choice)) env.openClaude();
		else env.openSystemAssistant();
	}

	/**
	 * Gemini's overlay did not start: locked, unlocking tries it again; unlocked it failed (Live is never
	 * tried in the car, see start).
	 */
	private void lockedFallback() {
		stopAll(false);
		if (env.isPhoneLocked()) waitForUnlock(AssistantChoice.GEMINI);
		else note(Card.FAILED, "Gemini");
	}

	private void waitForUnlock(String choice) {
		state = State.WAITING_UNLOCK;
		pendingChoice = choice;
		env.watchUnlock(true);
		env.schedule(unlockTimeout, UNLOCK_WAIT_MS);
		env.render(Card.UNLOCK, AssistantChoice.label(choice), null);
	}

	private void stopAll(boolean endLive) {
		State s = state;
		state = State.IDLE;
		if (lockedGemini) {
			lockedGemini = false;
			env.watchLockedGemini(false);
		}
		env.cancel(unlockTimeout);
		env.cancel(liveTimeout);
		pendingChoice = null;
		boolean liveApi = this.liveApi;
		this.liveApi = false;
		switch (s) {
			case WAITING_UNLOCK:
				env.watchUnlock(false);
				break;
			case STARTING:
			case LISTENING:
				if (liveApi) env.stopLive();
				else env.stopGemini(endLive);
				break;
			default:
		}
	}

	private void unlockTimedOut() {
		if (state != State.WAITING_UNLOCK) return;
		end();
	}

	private void liveTimedOut() {
		if (state != State.STARTING) return;
		if (liveApi) {
			stopAll(false);
			note(Card.FAILED, "Gemini");
		} else if (lockedGemini) lockedFallback();
		else failGemini();
	}

	private void failGemini() {
		env.cancel(liveTimeout);
		state = State.IDLE;
		env.stopGemini(false);
		note(Card.FAILED, "Gemini");
	}

	/** A short message, then the card goes. */
	private void note(Card card, @Nullable String assistant) {
		note(card, assistant, null);
	}

	private void note(Card card, @Nullable String assistant, @Nullable String text) {
		state = State.IDLE;
		env.render(card, assistant, text);
		env.cancel(hideNote);
		env.schedule(hideNote, NOTE_MS);
	}

	private void hideNote() {
		if (state == State.IDLE) env.render(Card.HIDDEN, null, null);
	}
}
