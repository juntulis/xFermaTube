package me.aap.fermata.xf;

import android.os.ParcelFileDescriptor;

import androidx.annotation.Nullable;

/**
 * xFermaTube: the way from the sync measurement (the web module's XfMicRecorder) to the phone's
 * microphone as recorded by the shell server (the auto flavor's CarDisplayClient.startMicCapture).
 * Android silences the app's own microphone while the phone is locked; the server's still hears.
 * Set only while the projection runs; without it the measurement uses the app's own microphone.
 */
public final class XfShellMic {
	public interface Opener {
		/** A pipe of blocks (see the server's ShellMicCapture), null when there is none. */
		@Nullable
		ParcelFileDescriptor open(int sampleRate);
	}

	/** The pipe's block length (ShellMicCapture.BLOCK_MS). */
	public static final int BLOCK_MS = 10;
	@Nullable
	private static volatile Opener opener;

	private XfShellMic() {
	}

	public static synchronized void setOpener(@Nullable Opener o) {
		opener = o;
	}

	/** Takes the opener away only if it is still this one (a newer session may have set its own). */
	public static synchronized void clearOpener(@Nullable Opener o) {
		if (opener == o) opener = null;
	}

	public static boolean available() {
		return opener != null;
	}

	/** The microphone at this rate (48000, 44100 or 16000), null when it cannot be had. Close it to stop. */
	@Nullable
	public static ParcelFileDescriptor open(int sampleRate) {
		Opener o = opener;
		if (o == null) return null;
		try {
			return o.open(sampleRate);
		} catch (RuntimeException ex) {
			return null;
		}
	}
}
