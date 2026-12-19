package me.aap.fermata.ui.carapps;

import androidx.annotation.Nullable;

/**
 * The driver's words for why car sound and Waze (the Phone Apps helper) is not running: one mapping for the car
 * pane and the phone's Settings row, so both say the same thing. The reason codes (no_wifi, adb_failed, ...) stay
 * in the journal and the app log; none is ever shown. Plain English, like the rest of the xFermaTube UI.
 */
public final class PhoneAppsReasonText {
	/** The phone's page, in the labels the phone really shows. */
	public static final String SETTINGS = "Settings › Car sound and Waze";
	/** The car's pointer to that page: the driver acts on it only when parked. */
	public static final String WHEN_PARKED = "When parked: on the phone, " + SETTINGS;
	/** The checkbox of Android's "Allow wireless debugging on this network?" dialog; without it the next start is refused. */
	public static final String ALWAYS_ALLOW = "Always allow on this network";

	public enum Kind {
		/** Never set up here (no root, no pairing). */
		SETUP,
		/** The pairing was revoked: only a new one helps. */
		PAIR_AGAIN,
		/** No Wi-Fi, and nothing queued to start it on the next one. */
		NO_WIFI,
		/** The recovery job is queued: it starts by itself on the next Wi-Fi. */
		WAITING_FOR_WIFI,
		/** Android turned wireless debugging off on this Wi-Fi and asks on the phone. */
		WIFI_REFUSED,
		/** Anything else (a port not found in time, a stale announcement, a timeout): a retry may well work. */
		RETRY
	}

	private PhoneAppsReasonText() {
	}

	/**
	 * Null when there is nothing to explain (not failed, nothing queued). A failure the job will retry on the next
	 * Wi-Fi reads as waiting; one that needs the user (a pairing, a dialog on the phone) does not.
	 */
	@Nullable
	public static Kind kind(boolean failed, @Nullable String reason, boolean jobPending) {
		if (!failed) return jobPending ? Kind.WAITING_FOR_WIFI : null;
		switch (String.valueOf(reason)) {
			case "no_channel":
				return Kind.SETUP;
			case "adb_pairing_required":
				return Kind.PAIR_AGAIN;
			case "no_wifi":
				return jobPending ? Kind.WAITING_FOR_WIFI : Kind.NO_WIFI;
			case "adb_wifi_refused":
				return Kind.WIFI_REFUSED;
			default:
				return Kind.RETRY;
		}
	}

	/**
	 * Only these failures are cured by pairing again, so only they offer Fix: a retry or Wi-Fi cures the rest, and
	 * re-pairing for them is a needless trip through the setup.
	 */
	public static boolean needsPairing(@Nullable String reason) {
		return "adb_pairing_required".equals(reason) || "no_channel".equals(reason);
	}

	/** The car pane's headline. */
	public static String carHeadline(Kind k) {
		switch (k) {
			case SETUP:
				return "One-time setup needed";
			case PAIR_AGAIN:
				return "Pair once more on the phone";
			case NO_WIFI:
				return "Needs Wi‑Fi to start";
			case WAITING_FOR_WIFI:
				return "Starts by itself on Wi‑Fi";
			case WIFI_REFUSED:
				return "Phone blocked the connection";
			default:
				return "Couldn't start phone apps";
		}
	}

	/** The car pane's one line under the headline; empty when the button says it all. */
	public static String carLine(Kind k) {
		switch (k) {
			case SETUP:
				return WHEN_PARKED + " › Set up";
			case PAIR_AGAIN:
				return WHEN_PARKED + " (2 min, needs Wi‑Fi)";
			case NO_WIFI:
				return "Connect the phone to Wi‑Fi, then try again";
			case WAITING_FOR_WIFI:
				return "Car sound and Waze start by themselves when the phone is next on Wi‑Fi.";
			case WIFI_REFUSED:
				return "On the phone, allow wireless debugging for this Wi‑Fi (tick “" + ALWAYS_ALLOW + "”), then try again";
			default:
				return "";
		}
	}

	/** The phone's Settings row (Start now, or the status line of a failed start). */
	public static String phoneText(Kind k) {
		switch (k) {
			case SETUP:
				return "Not set up yet. Tap Set up (2 min, needs Wi‑Fi).";
			case PAIR_AGAIN:
				return "Pair once more (2 min, needs Wi‑Fi).";
			case NO_WIFI:
				return "Needs Wi‑Fi to start. Connect to Wi‑Fi, then tap here.";
			case WAITING_FOR_WIFI:
				return "Waiting for Wi‑Fi: starts by itself";
			case WIFI_REFUSED:
				return "Turn on Wireless debugging (Developer options › Wireless debugging) and, when the phone asks, tick “"
						+ ALWAYS_ALLOW + "” and tap Allow. Then tap here.";
			default:
				return "Could not start. Tap to try again.";
		}
	}
}
