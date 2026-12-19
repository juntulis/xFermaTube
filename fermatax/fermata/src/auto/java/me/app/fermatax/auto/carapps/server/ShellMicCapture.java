package me.app.fermatax.auto.carapps.server;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTimestamp;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.util.Log;

import androidx.annotation.Nullable;

import java.io.DataOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * The phone's microphone for one A/V sync measurement, recorded as the shell (as scrcpy does): the
 * app's own microphone is silenced by Android while the phone is locked in the car.
 * <p>
 * A recording is short by design: it ends when the app closes its end of the pipe and never lasts
 * longer than {@link #MAX_MS}. The pipe carries blocks of {@link #BLOCK_MS}: 8 bytes (a long, big
 * endian: the monotonic time of the recording's first sample in ns as known so far; below zero =
 * minus that time, only estimated from when the first block was read) and then the block's 16-bit
 * little endian mono samples.
 */
final class ShellMicCapture {
	private static final String TAG = "CarDisplayMic";
	static final int MAX_MS = 25_000;
	static final int BLOCK_MS = 10;

	@Nullable
	private volatile AudioRecord record;
	@Nullable
	private Thread pump;

	static boolean rateAllowed(int sampleRate) {
		return (sampleRate == 48000) || (sampleRate == 44100) || (sampleRate == 16000);
	}

	@SuppressLint("MissingPermission")
	@Nullable
	synchronized ParcelFileDescriptor start(int sampleRate) {
		stop();
		if (!rateAllowed(sampleRate)) return null;
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null; // the recording must say "the shell" (setContext)
		Context sys = Hidden.getSystemContext();
		if (sys == null) return null;
		AudioRecord r = null;
		ParcelFileDescriptor[] p = null;
		try {
			AudioFormat format = new AudioFormat.Builder()
					.setEncoding(AudioFormat.ENCODING_PCM_16BIT)
					.setSampleRate(sampleRate)
					.setChannelMask(AudioFormat.CHANNEL_IN_MONO)
					.build();
			int min = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
			AudioRecord made = r = new AudioRecord.Builder()
					.setContext(new ShellAudioCapture.ShellContext(sys))
					.setAudioSource(MediaRecorder.AudioSource.MIC)
					.setAudioFormat(format)
					.setBufferSizeInBytes(Math.max(sampleRate, min)) // half a second
					.build();
			r.startRecording();
			if (r.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IllegalStateException("not recording");
			p = ParcelFileDescriptor.createPipe();
			ParcelFileDescriptor write = p[1];
			Thread t = new Thread(() -> {
				pump(made, write, sampleRate);
				stopIf(made);
			}, "cardisplay-mic");
			// The limit holds also when the app neither reads nor closes its end (the pump then waits in
			// a write): the microphone is released on time whatever the pipe does.
			Thread limit = new Thread(() -> {
				try {
					Thread.sleep(MAX_MS + 1000);
				} catch (InterruptedException ignored) {
				}
				stopIf(made);
			}, "cardisplay-mic-limit");
			limit.setDaemon(true);
			record = r;
			pump = t;
			t.start();
			limit.start();
			Log.i(TAG, "microphone for a sync measurement, " + sampleRate + " Hz");
			return p[0];
		} catch (Throwable e) {
			Log.w(TAG, "microphone capture failed", e);
			if (record == r) record = null;
			if (r != null) r.release();
			if (p != null) {
				for (ParcelFileDescriptor f : p) {
					try {
						f.close();
					} catch (IOException ignored) {
					}
				}
			}
			return null;
		}
	}

	private void stopIf(AudioRecord r) {
		if (record == r) synchronized (this) {
			if (record == r) stop();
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
		Log.i(TAG, "microphone released");
	}

	private void pump(AudioRecord r, ParcelFileDescriptor write, int sampleRate) {
		try {
			Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
		} catch (Throwable ignored) {
		}
		int block = sampleRate * BLOCK_MS / 1000 * 2;
		int blocks = MAX_MS / BLOCK_MS;
		byte[] buf = new byte[block];
		AudioTimestamp ats = new AudioTimestamp();
		long readT0 = 0, t0 = 0;
		long end = android.os.SystemClock.elapsedRealtime() + MAX_MS;
		try (DataOutputStream out = new DataOutputStream(new FileOutputStream(write.getFileDescriptor()))) {
			for (int i = 0; (i < blocks) && (record == r) && (android.os.SystemClock.elapsedRealtime() < end); i++) {
				int got = 0;
				while (got < block) {
					int n = r.read(buf, got, block - got);
					if (n <= 0) return;
					got += n;
				}
				if (i == 0) readT0 = System.nanoTime() - BLOCK_MS * 1_000_000L;
				// The exact time from the audio driver, taken once it has settled. A driver that does not
				// count frames from the start of this recording gives a time far off: then the estimate stays.
				if ((t0 == 0) && (i >= 20) && (i % 10 == 0) &&
						(r.getTimestamp(ats, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS)) {
					long t = ats.nanoTime - Math.round(ats.framePosition * 1e9 / sampleRate);
					if (Math.abs(t - readT0) <= 300_000_000L) t0 = t;
				}
				out.writeLong((t0 != 0) ? t0 : -readT0);
				out.write(buf, 0, block);
				out.flush();
			}
		} catch (Throwable ignored) {
			// the app closed its end (the measurement is over), or the limit released the microphone
		} finally {
			try {
				write.close();
			} catch (IOException ignored) {
			}
		}
	}
}
