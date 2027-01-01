package me.app.fermatax.auto.carapps;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.SystemClock;

import androidx.core.content.ContextCompat;

import java.util.Locale;

import me.aap.fermata.xf.XfLog;
import me.aap.utils.log.Log;

/**
 * The cable in the app's log: what the phone is to the other end (car accessory, debugging, files), as it changes. A
 * car switches the phone's USB mode, and Android restarts its debugging service for that, which may take the helper with
 * it (Taycan, 2026-12-22: no phone sound after the cable, nor over Wi-Fi after that). With these lines next to the
 * helper's the log tells whether it was the cable; the phone's uptime at the app's start tells a phone restart.
 */
public final class XfUsbLog {
	private static final String TAG = "Usb";
	/** UsbManager.ACTION_USB_STATE (hidden): sticky, sent by the system only. */
	static final String USB_STATE = "android.hardware.usb.action.USB_STATE";
	/** Its extras worth a word: the functions the phone offers over the cable. */
	private static final String[] FUNCTIONS = {"accessory", "adb", "mtp", "ptp", "rndis", "ncm", "midi"};
	private static boolean installed;
	private static String last;

	private static final BroadcastReceiver receiver = new BroadcastReceiver() {
		@Override
		public void onReceive(Context context, Intent intent) {
			changed(intent);
		}
	};

	private XfUsbLog() {
	}

	/** At app start; once per process. */
	public static synchronized void install(Context context) {
		if (installed) return;
		installed = true;
		try {
			Context app = context.getApplicationContext();
			XfLog.i(TAG, "app started, phone up " + upTime(SystemClock.elapsedRealtime()));
			changed(ContextCompat.registerReceiver(app, receiver, new IntentFilter(USB_STATE),
					ContextCompat.RECEIVER_NOT_EXPORTED));
		} catch (Throwable t) {
			Log.e(t, "Cannot follow the USB state");
		}
	}

	private static synchronized void changed(Intent i) {
		if (i == null) return;
		String now = describe(i);
		if (now.equals(last)) return; // sent again for changes that are not shown here
		last = now;
		XfLog.i(TAG, now);
	}

	/** "cable: connected, accessory, adb"; "no cable". */
	static String describe(Intent i) {
		if (i.getBooleanExtra("host_connected", false)) return "cable: a device on the phone";
		if (!i.getBooleanExtra("connected", false)) return "no cable";
		StringBuilder b = new StringBuilder("cable: ")
				.append(i.getBooleanExtra("configured", false) ? "connected" : "connecting");
		for (String f : FUNCTIONS) if (i.getBooleanExtra(f, false)) b.append(", ").append(f);
		return b.toString();
	}

	static String upTime(long ms) {
		long min = ms / 60_000L;
		return (min < 60) ? min + " min" : String.format(Locale.ROOT, "%d h %d min", min / 60, min % 60);
	}
}
