package me.app.fermatax.auto.carapps.adb;

/**
 * When the daily keep-alive connects, from facts only. Android takes back an ADB key's authorization when no connection
 * was made with it for adb_allowed_connection_time (7 days unless changed); a helper that runs for a week makes no
 * connection, so one short connection a day keeps the key without a new pairing.
 */
public final class AdbKeepAlivePolicy {
	public static final long DAY_MS = 24L * 60 * 60 * 1000;
	/** A connection younger than this (any: a helper start, a pairing's grant, an earlier keep-alive) is enough. */
	public static final long RECENT_MS = DAY_MS;
	/** Android's default for adb_allowed_connection_time. */
	public static final long DEFAULT_ALLOWED_MS = 7 * DAY_MS;
	/** Under this much left before the timeout, a failed keep-alive says how much is left. */
	public static final long WARN_MS = 2 * DAY_MS;

	public enum Decision {
		/** Not paired, root phone, or Phone Apps off: nothing to keep. */
		NOT_ELIGIBLE,
		/** A connection succeeded in the last 24 h. */
		RECENT,
		/** A helper start is in flight: it connects with the same key and owns the wireless debugging setting. */
		BUSY,
		/** No Wi-Fi (or one where Android refused wireless debugging): no port to connect to. */
		WAIT_WIFI,
		/** Wireless debugging is off and the app may not switch it on. */
		ADB_WIFI_OFF,
		/** Wireless debugging is on: connect. */
		CONNECT,
		/** Switch wireless debugging on (marker first, as the start does), connect, give the user's value back. */
		ENABLE_AND_CONNECT
	}

	private AdbKeepAlivePolicy() {
	}

	/** lastOkMs: wall clock of the last successful connection, 0 when none is known. */
	public static Decision decide(boolean eligible, long nowMs, long lastOkMs, boolean starting, boolean wifi,
	                              boolean adbWifiOn, boolean canWriteSecure) {
		if (!eligible) return Decision.NOT_ELIGIBLE;
		if (recent(nowMs, lastOkMs)) return Decision.RECENT;
		if (starting) return Decision.BUSY;
		if (!wifi) return Decision.WAIT_WIFI;
		if (adbWifiOn) return Decision.CONNECT;
		return canWriteSecure ? Decision.ENABLE_AND_CONNECT : Decision.ADB_WIFI_OFF;
	}

	/** A clock set back (last in the future) does not count as recent: one extra connection is harmless, a missed one is not. */
	public static boolean recent(long nowMs, long lastOkMs) {
		if (lastOkMs <= 0) return false;
		long age = nowMs - lastOkMs;
		return (age >= 0) && (age < RECENT_MS);
	}

	/**
	 * What is left before Android may take the key back, as far as the app knows (its own record of the last connection):
	 * Long.MAX_VALUE when there is no timeout (allowed 0 = "Disable adb authorization timeout"), -1 when no connection is
	 * recorded, 0 when it has passed.
	 */
	public static long remainingMs(long nowMs, long lastOkMs, long allowedMs) {
		if (allowedMs <= 0) return Long.MAX_VALUE;
		if (lastOkMs <= 0) return -1;
		long left = lastOkMs + allowedMs - nowMs;
		return Math.max(0, left);
	}

	/** Only a known, short remainder is worth a line; no record or no timeout says nothing. */
	public static boolean warn(long remainingMs) {
		return (remainingMs >= 0) && (remainingMs < WARN_MS);
	}

	/** Whole days, rounded down: "0 days" means under one. */
	public static long days(long ms) {
		return Math.max(0, ms) / DAY_MS;
	}
}
