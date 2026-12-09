package me.app.fermatax.auto.carapps;

import android.os.Handler;
import android.os.Looper;

import me.aap.fermata.projection.CarLinkState;
import me.aap.fermata.xf.XfLog;

/**
 * Waze is the car's navigation here: a minute after the car went away (and did not come back) it is closed, so it does
 * not keep running on the phone. The minute keeps a route through a short Wi-Fi drop.
 */
public final class CarGoneCleanup {

	private static final String TAG = "CarGone";
	static final long CLOSE_AFTER_MS = 60_000;
	private static boolean installed;
	private static boolean wasConnected;
	private static Handler main;

	private static final Runnable close = () -> {
		if (CarLinkState.transport() != null) return; // back in the car
		new Thread(() -> {
			if (CarLinkState.transport() != null) return; // came back just now
			XfLog.i(TAG, CarDisplayClient.get().stopWaze() ? "waze closed" : "waze not closed");
		}, "xf-car-gone").start();
	};

	private CarGoneCleanup() {
	}

	/** Main thread; once per process (later calls do nothing). The car is connected when this is first called. */
	public static void install() {
		if (installed) return;
		installed = true;
		main = new Handler(Looper.getMainLooper());
		wasConnected = CarLinkState.transport() != null;
		CarLinkState.addListener(CarGoneCleanup::onLinkChanged);
	}

	private static void onLinkChanged() {
		boolean connected = CarLinkState.transport() != null;
		if (connected) {
			main.removeCallbacks(close);
		} else if (wasConnected) {
			main.removeCallbacks(close);
			main.postDelayed(close, CLOSE_AFTER_MS);
		}
		wasConnected = connected;
	}
}
