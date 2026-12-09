package me.app.fermatax.auto.carapps.server;

import android.annotation.SuppressLint;
import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.util.Log;

import androidx.annotation.Nullable;

import java.io.FileOutputStream;
import java.io.IOException;

/**
 * Records the "remote submix", everything the phone plays, as scrcpy and AARE do: the shell holds
 * CAPTURE_AUDIO_OUTPUT. While it records, the phone itself goes quiet, so the sound plays only in
 * the car. The PCM goes to the app through a pipe; when the app closes its end, recording stops.
 */
final class ShellAudioCapture {
	private static final String TAG = "CarDisplayAudio";
	private static final String SHELL_PACKAGE = "com.android.shell";

	@Nullable
	private volatile AudioRecord record;
	@Nullable
	private Thread pump;

	@SuppressLint({"MissingPermission", "WrongConstant"})
	@Nullable
	synchronized ParcelFileDescriptor start(int sampleRate, int channels) {
		stop();
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null; // the recording must say "the shell" (setContext)
		Context sys = Hidden.getSystemContext();
		if (sys == null) return null;
		try {
			AudioFormat format = new AudioFormat.Builder()
					.setEncoding(AudioFormat.ENCODING_PCM_16BIT)
					.setSampleRate(sampleRate)
					.setChannelMask((channels == 2) ? AudioFormat.CHANNEL_IN_STEREO : AudioFormat.CHANNEL_IN_MONO)
					.build();
			int chunk = sampleRate / 50 * channels * 2; // 20 ms
			int min = AudioRecord.getMinBufferSize(sampleRate, format.getChannelMask(), format.getEncoding());
			AudioRecord r = new AudioRecord.Builder()
					.setContext(new ShellContext(sys))
					.setAudioSource(MediaRecorder.AudioSource.REMOTE_SUBMIX)
					.setAudioFormat(format)
					.setBufferSizeInBytes(Math.max(chunk * 8, min))
					.build();
			r.startRecording();
			record = r;
			ParcelFileDescriptor[] p = ParcelFileDescriptor.createPipe();
			ParcelFileDescriptor write = p[1];
			Thread t = new Thread(() -> {
				pump(r, write, chunk);
				// The app closed the pipe without stop(), or went away: don't keep the phone silent.
				// (Checked first without the lock: stop() holds it while it waits for this thread.)
				if (record == r) synchronized (this) {
					if (record == r) {
						Log.i(TAG, "capture pipe closed; stopping");
						stop();
					}
				}
			}, "cardisplay-audio");
			pump = t;
			t.start();
			Log.i(TAG, "capturing the phone's sound " + sampleRate + " Hz x" + channels);
			return p[0];
		} catch (Throwable e) {
			Log.w(TAG, "remote submix capture failed", e);
			stop();
			return null;
		}
	}

	boolean isCapturing() {
		return record != null;
	}

	synchronized void stop() {
		AudioRecord r = record;
		if (r == null) return;
		record = null;
		try {
			r.stop();
		} catch (Throwable ignored) {
		}
		Thread t = pump;
		pump = null;
		if ((t != null) && (t != Thread.currentThread())) {
			try {
				t.join(500);
			} catch (InterruptedException ignored) {
			}
		}
		r.release();
		Log.i(TAG, "capture stopped");
	}

	/** Copies [r] into [write] at audio priority: a pump that wakes late loses a burst (crackle in the car). */
	private void pump(AudioRecord r, ParcelFileDescriptor write, int chunk) {
		try {
			Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
		} catch (Throwable ignored) {
		}
		byte[] buf = new byte[chunk];
		try (FileOutputStream out = new FileOutputStream(write.getFileDescriptor())) {
			while (record == r) {
				int n = r.read(buf, 0, buf.length);
				if (n < 0) break;
				if (n > 0) out.write(buf, 0, n);
			}
		} catch (IOException ignored) {
			// the app closed its end
		}
		try {
			write.close();
		} catch (IOException ignored) {
		}
	}

	/** Says "the shell", so the recording is attributed to the uid that may capture the phone's output. */
	private static final class ShellContext extends ContextWrapper {
		ShellContext(Context base) {
			super(base);
		}

		@Override
		public String getPackageName() {
			return SHELL_PACKAGE;
		}

		@Override
		public String getOpPackageName() {
			return SHELL_PACKAGE;
		}

		@Override
		public Context getApplicationContext() {
			return this;
		}

		@SuppressLint("NewApi")
		@Override
		public AttributionSource getAttributionSource() {
			return new AttributionSource.Builder(Process.myUid()).setPackageName(SHELL_PACKAGE).build();
		}
	}
}
