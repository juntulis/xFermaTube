package me.app.fermatax.auto.assistant;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import java.util.List;

import me.aap.fermata.xf.XfLog;

/**
 * The car's Bluetooth phone link (HFP) while the car UI runs.
 *
 * 2026-12-10: after a long press of the car's voice key the car played none of our sound for minutes, though it
 * took and acknowledged every chunk; a second long press brought the sound back. The car's long press starts
 * Bluetooth voice recognition: the car opens its "call" audio for the phone's assistant and mutes its media
 * until the phone ends that mode. Our assistant speaks through the media channel (Gemini on the phone's
 * speaker, captured), so that mode only silences us: it is ended, and the call audio is logged.
 *
 * A real call is left alone: ending voice recognition does nothing to a call, and nothing is done in one.
 */
final class CarHfpGuard {
	private static final String TAG = "XfAssistant";
	/** Checks after a voice key press or an assistant stop: the car's mode can come a moment later. */
	private static final long[] CHECKS_MS = {1_500, 6_000};

	private final Context app;
	private final Handler main = new Handler(Looper.getMainLooper());
	@Nullable private BluetoothAdapter adapter;
	@Nullable private BluetoothHeadset headset;
	@Nullable private BroadcastReceiver receiver;
	private boolean closed;

	CarHfpGuard(@NonNull Context app) {
		this.app = app;
		if (!allowed()) {
			XfLog.i(TAG, "car Bluetooth phone: not watched (no Bluetooth permission)");
			return;
		}
		try {
			BluetoothManager bm = app.getSystemService(BluetoothManager.class);
			BluetoothAdapter a = adapter = (bm == null) ? null : bm.getAdapter();
			if (a == null) return;
			a.getProfileProxy(app, new BluetoothProfile.ServiceListener() {
				@Override
				public void onServiceConnected(int profile, BluetoothProfile proxy) {
					main.post(() -> onHeadset((BluetoothHeadset) proxy));
				}

				@Override
				public void onServiceDisconnected(int profile) {
					main.post(() -> headset = null);
				}
			}, BluetoothProfile.HEADSET);
			BroadcastReceiver r = receiver = new BroadcastReceiver() {
				@Override
				public void onReceive(Context context, Intent intent) {
					int state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
					if (BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED.equals(intent.getAction())) {
						// For the log only (2026-12-18: a call's sound stayed on the phone). State number, no device.
						if (state == BluetoothProfile.STATE_CONNECTED || state == BluetoothProfile.STATE_DISCONNECTED) {
							XfLog.i(TAG, "car Bluetooth phone: hands-free "
									+ (state == BluetoothProfile.STATE_CONNECTED ? "connected" : "disconnected"));
						}
						return;
					}
					onAudioState(state);
				}
			};
			IntentFilter f = new IntentFilter(BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED);
			f.addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED);
			ContextCompat.registerReceiver(app, r, f, ContextCompat.RECEIVER_EXPORTED);
		} catch (RuntimeException e) {
			XfLog.w(TAG, "car Bluetooth phone: not watched: " + e.getClass().getSimpleName());
		}
	}

	/** The car's voice key was pressed or our assistant stopped: end the car's voice mode if it came. */
	void check(@NonNull String why) {
		if (closed || headset == null) return;
		for (long ms : CHECKS_MS) main.postDelayed(() -> end(why), ms);
	}

	/** A car is connected as the phone's Bluetooth hands-free (HFP). */
	boolean carConnected() {
		return !closed && allowed() && !devices().isEmpty();
	}

	/** For the log after an assistant session: is the car still in its Bluetooth call audio. Counts only. */
	@NonNull
	String state() {
		if (closed || !allowed()) return "not watched";
		List<BluetoothDevice> cars = devices();
		int audio = 0;
		for (BluetoothDevice d : cars) if (audioOn(d)) audio++;
		return "car phones " + cars.size() + ", call audio on " + audio;
	}

	void close() {
		if (closed) return;
		closed = true;
		main.removeCallbacksAndMessages(null);
		BroadcastReceiver r = receiver;
		receiver = null;
		if (r != null) {
			try {
				app.unregisterReceiver(r);
			} catch (RuntimeException ignore) {
			}
		}
		BluetoothHeadset h = headset;
		headset = null;
		BluetoothAdapter a = adapter;
		if (h != null && a != null) {
			try {
				a.closeProfileProxy(BluetoothProfile.HEADSET, h);
			} catch (RuntimeException ignore) {
			}
		}
	}

	private void onHeadset(BluetoothHeadset h) {
		if (closed) {
			BluetoothAdapter a = adapter;
			if (a != null) a.closeProfileProxy(BluetoothProfile.HEADSET, h);
			return;
		}
		headset = h;
		List<BluetoothDevice> cars = devices();
		int audio = 0;
		for (BluetoothDevice d : cars) if (audioOn(d)) audio++;
		XfLog.i(TAG, "car Bluetooth phone: " + cars.size() + " connected, call audio on " + audio);
		// A mode left from before this car UI (the last drive's long press) silences us from the start.
		if (audio > 0) end("at start");
	}

	private void onAudioState(int state) {
		if (closed) return;
		String s = (state == BluetoothHeadset.STATE_AUDIO_CONNECTED) ? "on"
				: (state == BluetoothHeadset.STATE_AUDIO_DISCONNECTED) ? "off"
				: (state == BluetoothHeadset.STATE_AUDIO_CONNECTING) ? "opening" : String.valueOf(state);
		XfLog.i(TAG, "car Bluetooth call audio " + s + " (mode " + mode() + ")");
		if (state == BluetoothHeadset.STATE_AUDIO_CONNECTED) end("call audio on");
	}

	/** Ends the car's Bluetooth voice recognition, unless in a call; logs only when there was something to end. */
	private void end(String why) {
		BluetoothHeadset h = headset;
		if (closed || h == null || !allowed()) return;
		int mode = mode();
		if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_RINGTONE) return;
		try {
			for (BluetoothDevice d : devices()) {
				boolean audio = audioOn(d);
				// False when the phone had no voice recognition going: then nothing to say, unless the call audio is on.
				boolean ended = h.stopVoiceRecognition(d);
				if (ended || audio) {
					XfLog.i(TAG, "car Bluetooth voice mode (" + why + "): ended " + ended + ", call audio was "
							+ (audio ? "on" : "off") + ", mode " + mode);
				}
			}
		} catch (RuntimeException e) {
			XfLog.w(TAG, "car Bluetooth voice mode: " + e.getClass().getSimpleName());
		}
	}

	private List<BluetoothDevice> devices() {
		BluetoothHeadset h = headset;
		try {
			if (h != null) return h.getConnectedDevices();
		} catch (RuntimeException ignore) {
		}
		return java.util.Collections.emptyList();
	}

	private boolean audioOn(BluetoothDevice d) {
		BluetoothHeadset h = headset;
		try {
			return h != null && h.isAudioConnected(d);
		} catch (RuntimeException e) {
			return false;
		}
	}

	private int mode() {
		AudioManager am = app.getSystemService(AudioManager.class);
		return (am == null) ? -1 : am.getMode();
	}

	private boolean allowed() {
		return Build.VERSION.SDK_INT < 31 || ContextCompat.checkSelfPermission(app,
				Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
	}
}
