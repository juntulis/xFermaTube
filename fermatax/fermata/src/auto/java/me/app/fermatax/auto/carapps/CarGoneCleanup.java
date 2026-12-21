package me.app.fermatax.auto.carapps;

import android.os.Handler;
import android.os.HandlerThread;

import me.aap.fermata.projection.CarLinkState;
import me.aap.fermata.xf.XfLog;

/**
 * Waze is the car's navigation here: a minute after the car went away (and did not come back) it is closed, so it does
 * not keep running on the phone. The minute keeps a route through a short Wi-Fi drop.
 * <p>
 * The shell server counts the minute, told at once when the car goes: the app lets go of the server some seconds
 * later, and may be frozen itself by then (2026-12-21: asked after the minute, there was no server left to ask).
 */
public final class CarGoneCleanup {

	private static final String TAG = "CarGone";
	static final long CLOSE_AFTER_MS = 60_000;
	private static boolean installed;
	private static boolean wasConnected;
	/** One thread, so "the car went" and "it is back" reach the server in that order. */
	private static Handler worker;

	private CarGoneCleanup() {
	}

	/** Main thread; once per process (later calls do nothing). The car is connected when this is first called. */
	public static void install() {
		if (installed) return;
		installed = true;
		HandlerThread t = new HandlerThread("xf-car-gone");
		t.start();
		worker = new Handler(t.getLooper());
		wasConnected = CarLinkState.transport() != null;
		CarLinkState.addListener(CarGoneCleanup::onLinkChanged);
	}

	private static void onLinkChanged() {
		boolean connected = CarLinkState.transport() != null;
		if (connected == wasConnected) return; // night mode, or cable instead of Wi-Fi
		wasConnected = connected;
		worker.post(() -> {
			boolean told = CarDisplayClient.get().closeWazeLater(connected ? 0 : CLOSE_AFTER_MS);
			if (!connected) XfLog.i(TAG, told ? "the navigation closes in a minute" : "the navigation stays open: the helper is not running");
		});
	}
}
