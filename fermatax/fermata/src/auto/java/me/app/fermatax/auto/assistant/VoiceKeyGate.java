package me.app.fermatax.auto.assistant;

/**
 * The car's voice key as one press. A short press is down .. up; a long press is down .. down(long
 * press) .. up, and some cars (the Taycan PCM) send the voice key only as a long press: down(long) ..
 * up(long), with no plain down. Either way a press fires once: a long press when the car marks it
 * held (not waiting for the release), a short one on its release. Pure; main thread.
 */
public final class VoiceKeyGate {
	public static final int NONE = 0, SHORT = 1, LONG = 2;
	/** This press already fired (as a long press): its release does nothing. */
	private boolean fired;

	/** A key event of the voice key: what it fires, if anything. */
	public int onKey(boolean down, boolean longPress) {
		if (down) {
			if (!longPress) {
				// A new press (or a key repeat of a short one before the car marks it long).
				return NONE;
			}
			if (fired) return NONE;
			fired = true;
			return LONG;
		}
		if (fired) {
			fired = false;
			return NONE;
		}
		return longPress ? LONG : SHORT;
	}

	/** Forget a press in progress (the window lost the key). */
	public void reset() {
		fired = false;
	}
}
