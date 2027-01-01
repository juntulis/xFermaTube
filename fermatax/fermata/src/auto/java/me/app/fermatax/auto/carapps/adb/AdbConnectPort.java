package me.app.fermatax.auto.carapps.adb;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;

import java.util.function.IntConsumer;

import io.github.muntashirakon.adb.android.AdbMdns;
import me.aap.utils.async.FutureSupplier;
import me.aap.utils.async.Promise;

/** Finds the port of this phone's own wireless-debugging connect service; it changes whenever the service restarts. */
public final class AdbConnectPort {
	/**
	 * One look asks the system once, and it may answer from its memory: with the port of an adbd that has just gone the
	 * answer is dropped, and no other comes. Each start begun as the phone changed its USB mode, which restarts adbd,
	 * waited its whole 12 s for that (Taycan, 2026-12-22 16:49, no helper for the rest of the drive). So it is asked anew
	 * this often; a service that is there answers within a second or two.
	 */
	static final long LOOK_MS = 3_000;

	/** One look, which goes on until it is stopped. */
	interface Look {
		void stop();
	}

	interface Looks {
		Look begin(Context ctx, @AdbMdns.ServiceType String serviceType, IntConsumer onPort);
	}

	/** Replaced by the tests: there is no NSD on the host. */
	static volatile Looks looks = (ctx, serviceType, onPort) -> {
		AdbMdns mdns = new AdbMdns(ctx, serviceType, (host, p) -> onPort.accept(p));
		mdns.start();
		return mdns::stop;
	};

	private AdbConnectPort() {
	}

	/** AdbMdns reports only services whose host is a local interface. Fails with TimeoutException if there is none. */
	public static FutureSupplier<Integer> find(Context ctx, long timeoutMs) {
		return find(ctx, AdbMdns.SERVICE_TYPE_TLS_CONNECT, timeoutMs);
	}

	/** The same lookup for another service type, e.g. AdbMdns.SERVICE_TYPE_TLS_PAIRING while a pairing dialog is open. */
	public static FutureSupplier<Integer> find(Context ctx, @AdbMdns.ServiceType String serviceType, long timeoutMs) {
		Promise<Integer> port = new Promise<>();
		FutureSupplier<Integer> result = port.timeout(timeoutMs);
		Search search = new Search(ctx.getApplicationContext(), serviceType, port);
		result.onCompletion((r, err) -> search.end());
		search.look();
		return result;
	}

	/** Looks one after another until end(); the last one is replaced only once the next has begun. */
	private static final class Search {
		private final Context ctx;
		private final String serviceType;
		private final Promise<Integer> port;
		private final Handler handler = new Handler(Looper.getMainLooper());
		private final Runnable again = this::lookAgain;
		@Nullable private Look current;
		private boolean ended;

		Search(Context ctx, String serviceType, Promise<Integer> port) {
			this.ctx = ctx;
			this.serviceType = serviceType;
			this.port = port;
		}

		/** Throws when the system refuses to look. */
		void look() {
			Look next = looks.begin(ctx, serviceType, p -> {
				if (p > 0) port.complete(p);
			});
			Look over;
			synchronized (this) {
				over = ended ? next : current;
				if (!ended) {
					current = next;
					handler.postDelayed(again, LOOK_MS);
				}
			}
			stop(over);
		}

		private void lookAgain() {
			synchronized (this) {
				if (ended) return;
			}
			try {
				look();
			} catch (RuntimeException e) {
				// (it did not begin) the look before goes on, and the next one is due all the same
				me.aap.utils.log.Log.e(e, "Cannot look for the wireless debugging port again");
				synchronized (this) {
					if (!ended) handler.postDelayed(again, LOOK_MS);
				}
			}
		}

		void end() {
			Look last;
			synchronized (this) {
				ended = true;
				last = current;
				current = null;
			}
			handler.removeCallbacks(again);
			stop(last);
		}

		/** A look that is over is no reason to fail, nor to begin yet another one. */
		private static void stop(@Nullable Look look) {
			if (look == null) return;
			try {
				look.stop();
			} catch (RuntimeException e) {
				me.aap.utils.log.Log.e(e, "Cannot stop looking for the wireless debugging port");
			}
		}
	}
}
