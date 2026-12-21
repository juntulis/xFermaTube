package me.app.fermatax.auto.carapps.server;

import android.os.Handler;

import androidx.annotation.NonNull;

import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;

/**
 * Closes something some time after the car went, unless the car came back meanwhile: also when it came back while the
 * close was on its way to the worker. One Handler for good: removeCallbacks finds only its own Handler's messages.
 */
final class DelayedClose {
	private final Handler timer;
	private final Executor worker;
	private final BooleanSupplier carHere;
	private final Runnable close;
	/** Counts the calls below: a close asked for before the last one is void. */
	private int asked;

	/** The timer runs on that handler; close runs on the worker, as it takes a while. */
	DelayedClose(@NonNull Handler timer, @NonNull Executor worker, @NonNull BooleanSupplier carHere, @NonNull Runnable close) {
		this.timer = timer;
		this.worker = worker;
		this.carHere = carHere;
		this.close = close;
	}

	/** Any thread. Closes after ms, counted anew by a second call. */
	synchronized boolean in(long ms) {
		int mine = ++asked;
		timer.removeCallbacksAndMessages(null);
		return timer.postDelayed(() -> worker.execute(() -> {
			if (stands(mine)) close.run();
		}), ms);
	}

	/** Any thread: the car is back, nothing is closed. */
	synchronized void cancel() {
		asked++;
		timer.removeCallbacksAndMessages(null);
	}

	private synchronized boolean stands(int mine) {
		return (mine == asked) && !carHere.getAsBoolean();
	}
}
