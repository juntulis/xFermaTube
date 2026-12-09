package me.app.fermatax.auto.assistant;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * The car's voice assistant and "Where to?", as a state machine; everything Android is behind
 * {@link Env}, so it is unit tested on the JVM. Main thread only.
 * <p>
 * Gemini runs out of sight (the car apps server's hidden display) and is "listening" while its
 * Live notification is there; the car shows a card with End. Claude and the system assistant just
 * open on the side. A locked phone gets "Unlock the phone…" and a retry on unlock (within
 * {@link #UNLOCK_WAIT_MS}). "Where to?" listens itself, shows what it heard for
 * {@link #CONFIRM_MS} with Cancel, and only then opens Waze: never navigates without that chance.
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
		/** "Gemini didn't start". */
		FAILED,
		/** "Where to?" listening, with Cancel. */
		WHERE_TO,
		/** "Navigating to <text>" for a moment, with Cancel. */
		WHERE_TO_CONFIRM,
		/** "Didn't catch a destination". */
		WHERE_TO_NOTHING,
		/** "Couldn't open Waze". */
		NAV_FAILED
	}

	public enum State {IDLE, WAITING_UNLOCK, STARTING, LISTENING, WHERE_TO, WHERE_TO_CONFIRM}

	/** The Android side. */
	public interface Env {
		@NonNull String choice();

		boolean isPhoneLocked();

		/** Watch for the phone being unlocked (calls {@link #onUnlocked()}); false: stop watching. */
		void watchUnlock(boolean on);

		/** Starts Gemini Live out of sight; the result code (server's startGeminiLive) comes to {@link #onGeminiStarted}. */
		void startGemini();

		/** Ends Live (its notification's end action, if any) and closes the hidden Gemini. */
		void stopGemini(boolean endLive);

		void openClaude();

		void openSystemAssistant();

		/** Our own speech recognizer; the transcript (null: nothing) comes to {@link #onHeard}. False if it can't. */
		boolean startListening();

		void cancelListening();

		/** Opens Waze on the side and navigates to [destination]; false if it can't. */
		boolean navigate(@NonNull String destination);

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
	public static final long CONFIRM_MS = 2_000;
	/** How long a short message (failed, nothing heard) stays. */
	public static final long NOTE_MS = 3_000;

	private final Env env;
	private State state = State.IDLE;
	/** What waits for the unlock: an assistant to start. */
	@Nullable private String pendingChoice;
	@Nullable private String heard;
	private final Runnable unlockTimeout = this::unlockTimedOut;
	private final Runnable liveTimeout = this::liveTimedOut;
	private final Runnable confirmDone = this::confirmed;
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
	 * whatever runs. With the assistant Off, a press starts "Where to?".
	 */
	public void onVoiceKey(boolean longPress) {
		if (state != State.IDLE) {
			end();
			return;
		}
		String c = env.choice();
		if (AssistantChoice.OFF.equals(c)) whereTo();
		else start(c);
	}

	/** "Where to?" (the voice key or the dashboard's mic with the assistant Off). */
	public void whereTo() {
		if (state != State.IDLE) stopAll(true);
		env.cancel(hideNote);
		state = State.WHERE_TO;
		heard = null;
		if (!env.startListening()) {
			note(Card.WHERE_TO_NOTHING, null);
			return;
		}
		env.render(Card.WHERE_TO, null, null);
	}

	/** The card's End / Cancel, the voice key again, or Back. */
	public void end() {
		stopAll(true);
		env.cancel(hideNote);
		env.render(Card.HIDDEN, null, null);
	}

	/** Back: cancels what is cancellable (not a running Gemini Live: End does that). True if it did. */
	public boolean back() {
		switch (state) {
			case WAITING_UNLOCK:
			case WHERE_TO:
			case WHERE_TO_CONFIRM:
				end();
				return true;
			default:
				return false;
		}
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
		if (state != State.STARTING) return;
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
		if (live) {
			if (state == State.STARTING || state == State.IDLE) {
				env.cancel(liveTimeout);
				env.cancel(hideNote);
				state = State.LISTENING;
				env.render(Card.LISTENING, "Gemini", null);
			}
		} else if (state == State.LISTENING) {
			// Live ended on its own (or from the phone): close the hidden Gemini too.
			state = State.IDLE;
			env.stopGemini(false);
			env.render(Card.HIDDEN, null, null);
		}
	}

	/** What the recognizer heard for "Where to?" (null: nothing). */
	public void onHeard(@Nullable String text) {
		if (state != State.WHERE_TO) return;
		String t = (text == null) ? "" : text.trim();
		if (t.isEmpty()) {
			note(Card.WHERE_TO_NOTHING, null);
			return;
		}
		heard = t;
		state = State.WHERE_TO_CONFIRM;
		env.render(Card.WHERE_TO_CONFIRM, null, t);
		env.schedule(confirmDone, CONFIRM_MS);
	}

	/** The car UI is going away. */
	public void dispose() {
		stopAll(true);
		env.cancel(hideNote);
	}

	// ------------------------------------------------------------ internals

	private void start(String choice) {
		if (env.isPhoneLocked()) {
			state = State.WAITING_UNLOCK;
			pendingChoice = choice;
			env.watchUnlock(true);
			env.schedule(unlockTimeout, UNLOCK_WAIT_MS);
			env.render(Card.UNLOCK, AssistantChoice.label(choice), null);
			return;
		}
		switch (choice) {
			case AssistantChoice.CLAUDE:
				env.openClaude();
				break;
			case AssistantChoice.SYSTEM:
				env.openSystemAssistant();
				break;
			default:
				state = State.STARTING;
				env.render(Card.STARTING, "Gemini", null);
				env.schedule(liveTimeout, LIVE_WAIT_MS);
				env.startGemini();
		}
	}

	private void stopAll(boolean endLive) {
		State s = state;
		state = State.IDLE;
		env.cancel(unlockTimeout);
		env.cancel(liveTimeout);
		env.cancel(confirmDone);
		pendingChoice = null;
		heard = null;
		switch (s) {
			case WAITING_UNLOCK:
				env.watchUnlock(false);
				break;
			case STARTING:
			case LISTENING:
				env.stopGemini(endLive);
				break;
			case WHERE_TO:
				env.cancelListening();
				break;
			default:
		}
	}

	private void unlockTimedOut() {
		if (state != State.WAITING_UNLOCK) return;
		end();
	}

	private void liveTimedOut() {
		if (state == State.STARTING) failGemini();
	}

	private void failGemini() {
		env.cancel(liveTimeout);
		state = State.IDLE;
		env.stopGemini(false);
		note(Card.FAILED, "Gemini");
	}

	private void confirmed() {
		if (state != State.WHERE_TO_CONFIRM) return;
		String d = heard;
		state = State.IDLE;
		heard = null;
		if ((d != null) && env.navigate(d)) env.render(Card.HIDDEN, null, null);
		else note(Card.NAV_FAILED, null);
	}

	/** A short message, then the card goes. */
	private void note(Card card, @Nullable String assistant) {
		state = State.IDLE;
		env.render(card, assistant, null);
		env.cancel(hideNote);
		env.schedule(hideNote, NOTE_MS);
	}

	private void hideNote() {
		if (state == State.IDLE) env.render(Card.HIDDEN, null, null);
	}
}
