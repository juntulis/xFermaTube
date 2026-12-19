package me.aap.fermata.xf;

import androidx.annotation.Nullable;

/**
 * xFermaTube: the way from the sync measurement (the web module's XfMicRecorder) to the car's own
 * microphone (the projection's CarMic, set by the auto flavor while the projection runs). The
 * second choice after the phone's microphone: it hears only the audible sync signal (16 kHz) and
 * its sound reaches the phone later by a constant the measurement learns per car.
 */
public final class XfCarMic {
	public interface Source {
		/** The sample rate (mono, 16-bit), 0 when the car has no microphone for us. */
		int rate();

		boolean open();

		/** The next samples and, in nano[0], the monotonic time they arrived at; null when none came in time. */
		@Nullable
		short[] read(long timeoutMs, long[] nano);

		void close();
	}

	@Nullable
	private static volatile Source source;

	private XfCarMic() {
	}

	public static synchronized void setSource(@Nullable Source s) {
		source = s;
	}

	/** Takes the source away only if it is still this one (a newer session may have set its own). */
	public static synchronized void clearSource(@Nullable Source s) {
		if (source == s) source = null;
	}

	/** The car's microphone, null when there is none right now. */
	@Nullable
	public static Source get() {
		Source s = source;
		try {
			return ((s != null) && (s.rate() > 0)) ? s : null;
		} catch (RuntimeException ex) {
			return null;
		}
	}
}
