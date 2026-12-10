package me.app.fermatax.auto.carapps;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;

import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.IOException;
import java.io.InputStream;

import me.aap.fermata.projection.ProjLog;
import me.aap.fermata.projection.audio.PcmSource;

/**
 * xFermaTube Projection mode: the phone's sound for the car. The "Phone apps" shell server records
 * everything the phone plays (YouTube's web player included) and the projection sends it on the
 * car's media channel, so the sound comes from the car with the picture, not from the phone.
 * Named in the ProjectionService manifest entry (meta-data me.aap.fermata.projection.AUDIO).
 */
@Keep
public final class XfPhoneSound implements PcmSource.Factory {
	private static final String TAG = "XfPhoneSound";
	private static final long START_EVERY_MS = 60_000;
	/** The gap between helper starts doubles after each one that brought no sound, up to this. */
	private static final long START_EVERY_MAX_MS = 10 * 60_000;
	private static volatile long lastStartMs;
	private static volatile long startGapMs = START_EVERY_MS;
	/** The source whose sound actually flows from the phone to the car (not just "the helper is up"). */
	@Nullable
	private static volatile Object capturing;
	private static final java.util.Set<Runnable> listeners = new java.util.concurrent.CopyOnWriteArraySet<>();

	/** Whether the phone's sound is being captured for the car right now (dashboard "Car sound ✓"). */
	public static boolean isCapturing() {
		return capturing != null;
	}

	/** [l] runs (any thread) when [isCapturing] changes. */
	public static void addListener(Runnable l) {
		listeners.add(l);
	}

	public static void removeListener(Runnable l) {
		listeners.remove(l);
	}

	/**
	 * [src] started (on) or stopped capturing. An old session's late stop doesn't clear a newer source's mark.
	 */
	private static void setCapturing(Object src, boolean on) {
		boolean was;
		synchronized (listeners) {
			was = capturing != null;
			if (on) capturing = src;
			else if (capturing == src) capturing = null;
			else return;
		}
		if (was != (capturing != null)) for (Runnable l : listeners) l.run();
	}

	@Nullable
	@Override
	public PcmSource create(@NonNull Context context, int sampleRate, int channels) {
		return new Source(context.getApplicationContext(), sampleRate, channels);
	}

	private static final class Source implements PcmSource {
		private final Context context;
		private final int sampleRate;
		private final int channels;
		@Nullable
		private InputStream in;

		Source(Context context, int sampleRate, int channels) {
			this.context = context;
			this.sampleRate = sampleRate;
			this.channels = channels;
		}

		@Override
		public boolean start() {
			CarDisplayClient client = CarDisplayClient.get();
			CarDisplayClient.State state = client.state();
			if (state != CarDisplayClient.State.READY) {
				// A server started over adb outlives the app: ask it to hand its binder over again.
				CarDisplayClient.pingServer(context);
				// Nothing else starts one when the split screen is not shown. Not more often than once a
				// minute, and less often after each one that did not help (1, 2, 4, 8, 10 min): a start may
				// switch wireless debugging on for its command and so bring Android's "Allow" dialog back.
				long now = SystemClock.elapsedRealtime();
				if ((state != CarDisplayClient.State.STARTING) && (state != CarDisplayClient.State.RETRYING)
						&& ((lastStartMs == 0) || (now - lastStartMs > startGapMs))) {
					if (lastStartMs != 0) startGapMs = Math.min(startGapMs * 2, START_EVERY_MAX_MS);
					lastStartMs = now;
					new Handler(Looper.getMainLooper()).post(() -> client.ensureRunning(context, "projection_sound"));
				}
				ProjLog.i(TAG, "no shell server yet (" + state + ", " + client.lastFailure() + ")");
				return false;
			}
			ParcelFileDescriptor pfd = client.startAudioCapture(sampleRate, channels);
			if (pfd == null) {
				ProjLog.w(TAG, "the shell server refused to capture the sound");
				return false;
			}
			in = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
			startGapMs = START_EVERY_MS; // the helper works: the next outage starts with a 1 min gap again
			lastStartMs = 0;
			setCapturing(this, true);
			ProjLog.i(TAG, "capturing the phone's sound " + sampleRate + " Hz x" + channels);
			return true;
		}

		@Override
		public int read(@NonNull byte[] buf, int off, int len) {
			InputStream s = in;
			if (s == null) return -1;
			int n;
			try {
				n = s.read(buf, off, len);
			} catch (IOException e) {
				n = -1;
			}
			if (n < 0) {
				setCapturing(this, false);
				return -1;
			}
			if (n > 0) delay(buf, off, n);
			return n;
		}

		// The sound waits (XfSoundDelay): what was read goes into a line and comes out that much later.
		private byte[] line;
		private int lineHead;
		private int lineSize;

		private void delay(byte[] buf, int off, int n) {
			int frame = channels * 2;
			int want = (int) ((long) me.aap.fermata.xf.XfSoundDelay.get(context) * sampleRate / 1000) * frame;
			if ((want == 0) && (lineSize == 0)) return;
			int max = (int) ((long) me.aap.fermata.xf.XfSoundDelay.MAX_MS * sampleRate / 1000) * frame;
			if ((line == null) || (line.length < max + n)) {
				byte[] grown = new byte[max + Math.max(n, 16384)];
				for (int i = 0; i < lineSize; i++) grown[i] = line[(lineHead + i) % line.length];
				line = grown;
				lineHead = 0;
			}
			// In: the new block at the end of the line
			int tail = (lineHead + lineSize) % line.length;
			int first = Math.min(n, line.length - tail);
			System.arraycopy(buf, off, line, tail, first);
			System.arraycopy(buf, off + first, line, 0, n - first);
			lineSize += n;
			// Out: n bytes, leaving `want` in the line. A longer delay starts with silence, a shorter
			// one skips what no longer has to wait.
			int ready = lineSize - want;
			if (ready > n) {
				int skip = ready - n;
				lineHead = (lineHead + skip) % line.length;
				lineSize -= skip;
				ready = n;
			}
			int silence = n - Math.max(0, ready);
			java.util.Arrays.fill(buf, off, off + silence, (byte) 0);
			int out = n - silence;
			first = Math.min(out, line.length - lineHead);
			System.arraycopy(line, lineHead, buf, off + silence, first);
			System.arraycopy(line, 0, buf, off + silence + first, out - first);
			lineHead = (lineHead + out) % line.length;
			lineSize -= out;
		}

		@Override
		public void release() {
			InputStream s = in;
			in = null;
			if (s != null) {
				setCapturing(this, false);
				// Only our end of the pipe: the server's pump stops on the broken pipe (ShellAudioCapture). A
				// stopAudioCapture() here stopped whatever capture was current, and an old session's late
				// release (after a quick reconnect) cut the new session's sound.
				try {
					s.close();
				} catch (IOException ignored) {
				}
			}
		}
	}
}
