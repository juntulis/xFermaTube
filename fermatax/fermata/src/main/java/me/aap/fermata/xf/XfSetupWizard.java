package me.aap.fermata.xf;

import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import me.aap.fermata.R;
import me.aap.fermata.ui.carapps.PhoneAppsReasonText;
import me.aap.fermata.ui.carapps.PhoneAppsStatus;

/**
 * Car setup checklist ("Check car setup", and the same list in guided mode): pure state logic, no Android calls.
 * <p>
 * {@link #rows} turns a {@link Snapshot} of the live state (read by {@link XfSetupProbe}: permissions, settings, the
 * Phone Apps helper, the connection mode) into green, amber or red rows, each with at most one fix. Nothing here
 * comes from "was asked" flags; the only stored answers are the per-row skips of the guided mode and the driver's
 * word for Android Auto's Unknown sources, which no app can read.
 * <p>
 * The report ({@link #report}) holds only row keys, statuses and short tokens made from the snapshot: no Wi-Fi name,
 * address, Bluetooth name, account or certificate subject can get in, because the snapshot has none.
 */
public final class XfSetupWizard {
	public enum Status {OK, WARN, FAIL, INFO}

	/** What the row's Fix does; the page maps each to a system page, a dialog or a guide. */
	public enum Action {
		NONE, CHANGE_MODE, ANDROID_AUTO_APP, GET_ANDROID_AUTO, INSTALL_FIX, AA_SOURCES_DONE, PHONE_APPS_SETUP,
		PHONE_APPS_SETUP_AGAIN, BUILD_NUMBER, DEVELOPER_OPTIONS, START_HELPER, ALLOW_NOTIFICATIONS, NOTIFICATION_ACCESS,
		RESTRICTED_SETTINGS, WEATHER, MICROPHONE, CERTIFICATE, WIRELESS_PERMISSIONS
	}

	// Row keys: stable, they name stored skips and appear in the report
	public static final String MODE = "connection_mode";
	public static final String WIRELESS = "wireless_permissions";
	public static final String AA_APP = "android_auto_app";
	public static final String INSTALL = "install_record";
	public static final String AA_SOURCES = "android_auto_unknown_sources";
	public static final String PAIRING = "car_sound_pairing";
	public static final String DEV_OPTIONS = "developer_options";
	public static final String WSS = "write_secure_settings";
	public static final String HELPER = "car_sound_helper";
	public static final String NOTIFICATIONS = "notifications";
	public static final String LOCATION = "weather_location";
	public static final String CALLS = "calls_notification_access";
	public static final String MICROPHONE = "microphone";
	public static final String CERTIFICATE = "phone_certificate";

	/** Live state the rows are computed from. Plain values only (see the class comment on privacy). */
	public static final class Snapshot {
		/** This build has xFermaTube Projection. */
		public boolean projectionAvailable;
		public boolean projection;
		/** Projection over the car's Wi-Fi (else by cable): only then are Bluetooth and Nearby devices needed. */
		public boolean wireless;
		/** Bluetooth and Nearby devices are granted (what wireless projection needs). */
		public boolean wirelessPermissions;
		/** Google's Android Auto app: null when not installed. */
		@Nullable
		public Boolean androidAutoOn;
		/** Install record verdict (Android Auto mode). */
		@Nullable
		public XfInstallFix.Verdict install;
		public boolean installFixAvailable;
		/** The driver said Unknown sources is ticked in Android Auto (not readable by an app). */
		public boolean aaSourcesConfirmed;
		/** Phone Apps (car sound and Waze) status; null where it is not offered or turned off. */
		@Nullable
		public PhoneAppsStatus phoneApps;
		/** files/adb/identity exists: the key the pairing was made with. */
		public boolean adbKeyPresent;
		/** Settings.Global values: 1 on, 0 off, -1 unreadable. */
		public int developerOptions = -1;
		public int usbDebugging = -1;
		public boolean writeSecureSettings;
		public boolean helperRunning;
		public boolean helperStarting;
		/** Reason code of the last failed start, null when not failed. */
		@Nullable
		public String helperFailure;
		public boolean recoveryPending;
		public boolean notificationsEnabled;
		public boolean notificationAccess;
		/** Back from the listener page with access still off on Android 13+ (restricted setting). */
		public boolean restrictedHint;
		public boolean coarseLocation;
		/** Approximate location "all the time" (what the weather needs). */
		public boolean weatherLocation;
		/** The driver typed a city for the weather: no location needed. */
		public boolean weatherCity;
		public boolean microphone;
		public int certificates;
	}

	public static final class Row {
		public final String key;
		public final Status status;
		/** A red required row opens the guided setup at the next app start. */
		public final boolean required;
		public final Action action;
		@StringRes
		public final int title;
		@StringRes
		public final int text;
		/** Used instead of {@link #text} when not null (the Phone Apps reason texts). */
		@Nullable
		public final String literal;
		@StringRes
		public final int actionLabel;
		/** Short report token, e.g. "projection" or "dev=1 adb=0". */
		public final String token;

		Row(String key, Status status, boolean required, Action action, int title, int text, @Nullable String literal,
				int actionLabel, String token) {
			this.key = key;
			this.status = status;
			this.required = required;
			this.action = action;
			this.title = title;
			this.text = text;
			this.literal = literal;
			this.actionLabel = actionLabel;
			this.token = token;
		}

		/** Something the driver can do now: amber or red, with a fix. */
		public boolean actionable() {
			return ((status == Status.FAIL) || (status == Status.WARN)) && (action != Action.NONE);
		}

		@Override
		public String toString() {
			return key + ": " + status.name().toLowerCase(Locale.ROOT) + (required ? " required" : "") + " (" + token + ')';
		}
	}

	private XfSetupWizard() {
	}

	/** The checklist in setup order. */
	public static List<Row> rows(Snapshot s) {
		List<Row> r = new ArrayList<>();
		if (s.projectionAvailable) {
			r.add(new Row(MODE, Status.OK, false, Action.CHANGE_MODE, R.string.xf_setup_mode_title,
					!s.projection ? R.string.xf_setup_mode_aa :
							(s.wireless && s.wirelessPermissions) ? R.string.xf_setup_mode_proj_wireless : R.string.xf_setup_mode_proj_cable, null,
					R.string.xf_setup_do_change, s.projection ? "projection" : "android_auto"));
			// Not required: a cable works without them, wireless starts working once they are allowed
			if (s.projection && s.wireless) {
				r.add(s.wirelessPermissions ?
						row(WIRELESS, Status.OK, Action.NONE, R.string.xf_setup_wireless_title, R.string.xf_setup_wireless_on, 0,
								"granted") :
						new Row(WIRELESS, Status.WARN, false, Action.WIRELESS_PERMISSIONS, R.string.xf_setup_wireless_title,
								R.string.xf_setup_wireless_off, null, R.string.xf_setup_do_allow, "missing"));
			}
		}
		addAndroidAuto(r, s);
		if (!s.projection) {
			addInstall(r, s);
			r.add(s.aaSourcesConfirmed ?
					new Row(AA_SOURCES, Status.OK, false, Action.NONE, R.string.xf_setup_sources_title,
							R.string.xf_setup_sources_done, null, 0, "confirmed") :
					new Row(AA_SOURCES, Status.WARN, false, Action.AA_SOURCES_DONE, R.string.xf_setup_sources_title,
							R.string.xf_setup_sources_todo, null, R.string.xf_setup_do_did_it, "not_confirmed"));
		}
		addPhoneApps(r, s);
		if (s.projection) {
			r.add(s.weatherCity ?
					row(LOCATION, Status.OK, Action.WEATHER, R.string.xf_link_weather_title, R.string.xf_setup_weather_city,
							R.string.xf_setup_do_change, "city") :
					s.weatherLocation ?
					row(LOCATION, Status.OK, Action.WEATHER, R.string.xf_link_weather_title, R.string.xf_link_weather_on,
							R.string.xf_setup_do_open, "all_the_time") :
					row(LOCATION, Status.WARN, Action.WEATHER, R.string.xf_link_weather_title,
							s.coarseLocation ? R.string.xf_link_weather_almost : R.string.xf_link_weather_off,
							R.string.xf_setup_do_allow, s.coarseLocation ? "while_in_use" : "off"));
			if (s.notificationAccess) {
				r.add(row(CALLS, Status.OK, Action.NOTIFICATION_ACCESS, R.string.xf_link_calls_title,
						R.string.xf_link_calls_on, R.string.xf_setup_do_open, "on"));
			} else if (s.restrictedHint) {
				r.add(row(CALLS, Status.WARN, Action.RESTRICTED_SETTINGS, R.string.xf_link_calls_title,
						R.string.xf_link_calls_restricted, R.string.xf_setup_do_open, "restricted"));
			} else {
				r.add(row(CALLS, Status.WARN, Action.NOTIFICATION_ACCESS, R.string.xf_link_calls_title,
						R.string.xf_link_calls_off, R.string.xf_setup_do_allow, "off"));
			}
		}
		r.add(s.microphone ?
				row(MICROPHONE, Status.OK, Action.NONE, R.string.xf_setup_mic_title, R.string.xf_setup_mic_on, 0, "granted") :
				row(MICROPHONE, Status.WARN, Action.MICROPHONE, R.string.xf_setup_mic_title, R.string.xf_setup_mic_off,
						R.string.xf_setup_do_allow, "not_granted"));
		if (s.projection) {
			r.add((s.certificates > 0) ?
					row(CERTIFICATE, Status.OK, Action.CERTIFICATE, R.string.xf_cert_title, R.string.xf_setup_cert_on,
							R.string.xf_setup_do_import, "stored") :
					row(CERTIFICATE, Status.INFO, Action.CERTIFICATE, R.string.xf_cert_title, R.string.xf_setup_cert_none,
							R.string.xf_setup_do_import, "none"));
		}
		return r;
	}

	private static void addAndroidAuto(List<Row> r, Snapshot s) {
		Boolean on = s.androidAutoOn;
		if (s.projection) {
			if (on == null) {
				r.add(row(AA_APP, Status.OK, Action.NONE, R.string.xf_setup_aa_title, R.string.xf_setup_aa_missing_ok, 0,
						"not_installed"));
			} else if (on) {
				r.add(new Row(AA_APP, Status.FAIL, true, Action.ANDROID_AUTO_APP, R.string.xf_setup_aa_title,
						R.string.xf_setup_aa_on_proj, null, R.string.xf_setup_do_turn_off, "on"));
			} else {
				r.add(row(AA_APP, Status.OK, Action.ANDROID_AUTO_APP, R.string.xf_setup_aa_title,
						R.string.xf_setup_aa_off_proj, R.string.xf_setup_do_open, "off"));
			}
		} else if (on == null) {
			r.add(new Row(AA_APP, Status.FAIL, true, Action.GET_ANDROID_AUTO, R.string.xf_setup_aa_title,
					R.string.xf_setup_aa_missing, null, R.string.xf_setup_do_install, "not_installed"));
		} else if (!on) {
			r.add(new Row(AA_APP, Status.FAIL, true, Action.ANDROID_AUTO_APP, R.string.xf_setup_aa_title,
					R.string.xf_setup_aa_off, null, R.string.xf_setup_do_turn_on, "off"));
		} else {
			r.add(row(AA_APP, Status.OK, Action.ANDROID_AUTO_APP, R.string.xf_setup_aa_title, R.string.xf_setup_aa_on,
					R.string.xf_setup_do_open, "on"));
		}
	}

	private static void addInstall(List<Row> r, Snapshot s) {
		XfInstallFix.Verdict v = (s.install == null) ? XfInstallFix.Verdict.UNKNOWN : s.install;
		String token = v.name().toLowerCase(Locale.ROOT);
		Action fix = s.installFixAvailable ? Action.INSTALL_FIX : Action.NONE;
		int label = s.installFixAvailable ? R.string.xf_setup_do_fix : 0;
		switch (v) {
			case GOOD -> r.add(row(INSTALL, Status.OK, Action.NONE, R.string.xf_setup_install_title,
					R.string.xf_setup_install_good, 0, token));
			case BAD -> r.add(new Row(INSTALL, Status.FAIL, true, fix, R.string.xf_setup_install_title,
					s.installFixAvailable ? R.string.xf_setup_install_bad : R.string.xf_setup_install_bad_manual, null,
					label, token));
			default -> r.add(new Row(INSTALL, Status.WARN, false, fix, R.string.xf_setup_install_title,
					R.string.xf_setup_install_unknown, null, label, token));
		}
	}

	private static void addPhoneApps(List<Row> r, Snapshot s) {
		PhoneAppsStatus p = s.phoneApps;
		if ((p == null) || (p == PhoneAppsStatus.OFF) || (p == PhoneAppsStatus.NOT_SUPPORTED)) return;
		boolean revoked = "adb_pairing_required".equals(s.helperFailure);
		switch (p) {
			case READY_ROOT -> {
				r.add(row(PAIRING, Status.OK, Action.NONE, R.string.xf_setup_pairing_title, R.string.xf_setup_pairing_root,
						0, "root"));
				addHelper(r, s);
				return;
			}
			case NEEDS_ROOT_GRANT, NEEDS_SETUP -> {
				// A pairing Android revoked clears the paired flag: it was set up, so this is broken, not optional
				if (revoked) {
					r.add(new Row(PAIRING, Status.FAIL, true, Action.PHONE_APPS_SETUP_AGAIN, R.string.xf_setup_pairing_title,
							0, PhoneAppsReasonText.phoneText(PhoneAppsReasonText.Kind.PAIR_AGAIN), R.string.xf_setup_do_pair,
							"revoked"));
				} else {
					r.add(row(PAIRING, Status.WARN, Action.PHONE_APPS_SETUP, R.string.xf_setup_pairing_title,
							R.string.xf_setup_pairing_none, R.string.xf_setup_do_set_up,
							(p == PhoneAppsStatus.NEEDS_ROOT_GRANT) ? "needs_root_grant" : "not_set_up"));
				}
				addNotifications(r, s);
				return;
			}
			default -> {
				// READY_ADB or FAILED: paired over the phone's own wireless debugging
			}
		}
		if (p == PhoneAppsStatus.FAILED) {
			r.add(new Row(PAIRING, Status.FAIL, true, Action.PHONE_APPS_SETUP_AGAIN, R.string.xf_setup_pairing_title, 0,
					PhoneAppsReasonText.phoneText(PhoneAppsReasonText.Kind.PAIR_AGAIN), R.string.xf_setup_do_pair,
					"paired key=" + s.adbKeyPresent + " failed"));
		} else if (!s.adbKeyPresent) {
			// F1: the pairing key was deleted; the next start of the helper would ask for a new pairing
			r.add(new Row(PAIRING, Status.FAIL, true, Action.PHONE_APPS_SETUP_AGAIN, R.string.xf_setup_pairing_title,
					R.string.xf_setup_pairing_no_key, null, R.string.xf_setup_do_pair, "paired key=false"));
		} else {
			r.add(row(PAIRING, Status.OK, Action.NONE, R.string.xf_setup_pairing_title, R.string.xf_setup_pairing_ok, 0,
					"paired key=true"));
		}
		String devToken = "dev=" + s.developerOptions + " adb=" + s.usbDebugging;
		// A known "off" wins over an unreadable USB debugging value
		if (s.developerOptions == 0) {
			r.add(row(DEV_OPTIONS, Status.FAIL, Action.BUILD_NUMBER, R.string.xf_setup_dev_title, R.string.xf_setup_dev_off,
					R.string.xf_setup_do_open, devToken));
		} else if ((s.developerOptions < 0) || (s.usbDebugging < 0)) {
			r.add(row(DEV_OPTIONS, Status.INFO, Action.DEVELOPER_OPTIONS, R.string.xf_setup_dev_title,
					R.string.xf_setup_dev_unknown, R.string.xf_setup_do_open, devToken));
		} else if (s.usbDebugging == 0) {
			r.add(row(DEV_OPTIONS, Status.WARN, Action.DEVELOPER_OPTIONS, R.string.xf_setup_dev_title,
					s.writeSecureSettings ? R.string.xf_setup_dev_adb_off_auto : R.string.xf_setup_dev_adb_off,
					R.string.xf_setup_do_open, devToken));
		} else {
			r.add(row(DEV_OPTIONS, Status.OK, Action.DEVELOPER_OPTIONS, R.string.xf_setup_dev_title, R.string.xf_setup_dev_on,
					R.string.xf_setup_do_open, devToken));
		}
		r.add(s.writeSecureSettings ?
				row(WSS, Status.OK, Action.NONE, R.string.xf_setup_wss_title, R.string.xf_setup_wss_on, 0, "granted") :
				row(WSS, Status.WARN, Action.DEVELOPER_OPTIONS, R.string.xf_setup_wss_title, R.string.xf_setup_wss_off,
						R.string.xf_setup_do_open, "not_granted"));
		addHelper(r, s);
		addNotifications(r, s);
	}

	private static void addHelper(List<Row> r, Snapshot s) {
		if (s.helperRunning) {
			r.add(row(HELPER, Status.OK, Action.NONE, R.string.xf_setup_helper_title, R.string.xf_phone_apps_running_sub, 0,
					"running"));
			return;
		}
		if (s.helperStarting) {
			r.add(row(HELPER, Status.INFO, Action.NONE, R.string.xf_setup_helper_title, R.string.xf_phone_apps_starting_sub,
					0, "starting"));
			return;
		}
		PhoneAppsReasonText.Kind why = PhoneAppsReasonText.kind(s.helperFailure != null, s.helperFailure,
				s.recoveryPending);
		if (why == null) {
			r.add(row(HELPER, Status.WARN, Action.START_HELPER, R.string.xf_setup_helper_title,
					R.string.xf_phone_apps_start_sub, R.string.xf_setup_do_start, "not_running"));
			return;
		}
		String token = why.name().toLowerCase(Locale.ROOT);
		switch (why) {
			// The pairing row already says "pair once more"; here the same fix
			case SETUP, PAIR_AGAIN -> r.add(new Row(HELPER, Status.FAIL, false, Action.PHONE_APPS_SETUP_AGAIN,
					R.string.xf_setup_helper_title, 0, PhoneAppsReasonText.phoneText(why), R.string.xf_setup_do_pair, token));
			// Starts by itself: nothing to do but wait for Wi-Fi (Start now is still offered)
			case WAITING_FOR_WIFI -> r.add(new Row(HELPER, Status.WARN, false, Action.START_HELPER,
					R.string.xf_setup_helper_title, 0, PhoneAppsReasonText.phoneText(why), R.string.xf_setup_do_start, token));
			default -> r.add(new Row(HELPER, Status.WARN, false, Action.START_HELPER, R.string.xf_setup_helper_title, 0,
					PhoneAppsReasonText.phoneText(why), R.string.xf_setup_do_start, token));
		}
	}

	/** The pairing code and the "could not start" notice are notifications. */
	private static void addNotifications(List<Row> r, Snapshot s) {
		r.add(s.notificationsEnabled ?
				row(NOTIFICATIONS, Status.OK, Action.NONE, R.string.xf_setup_notif_title, R.string.xf_setup_notif_on, 0, "on") :
				row(NOTIFICATIONS, Status.WARN, Action.ALLOW_NOTIFICATIONS, R.string.xf_setup_notif_title,
						R.string.xf_setup_notif_off, R.string.xf_setup_do_allow, "off"));
	}

	private static Row row(String key, Status status, Action action, int title, int text, int actionLabel, String token) {
		return new Row(key, status, false, action, title, text, null, actionLabel, token);
	}

	// ---- Guided mode ----

	/**
	 * The guided mode's next step: the first red required row, else the first row the driver can act on; skipped rows
	 * are passed over (they stay in the list). Null when nothing is left.
	 */
	@Nullable
	public static Row nextStep(List<Row> rows, Collection<String> skipped) {
		for (Row r : rows) {
			if (r.required && (r.status == Status.FAIL) && r.actionable() && !skipped.contains(r.key)) return r;
		}
		for (Row r : rows) {
			if (r.actionable() && !skipped.contains(r.key)) return r;
		}
		return null;
	}

	/** A skip lasts until its row turns green: if it goes wrong again later, it is a new problem. */
	public static Set<String> keepSkips(List<Row> rows, Collection<String> skipped) {
		Set<String> out = new LinkedHashSet<>(skipped);
		for (Row r : rows) if (r.status == Status.OK) out.remove(r.key);
		return out;
	}

	/** Keys of the red required rows. */
	public static Set<String> redRequired(List<Row> rows) {
		Set<String> out = new LinkedHashSet<>();
		for (Row r : rows) if (r.required && (r.status == Status.FAIL)) out.add(r.key);
		return out;
	}

	/**
	 * Open the guided setup at this app start: never shown on this phone yet, or a required row turned red since it
	 * was last shown ({@code redBefore}: the red required rows then, minus those that turned green since).
	 */
	public static boolean dueAtStart(boolean shownBefore, Set<String> redNow, Set<String> redBefore) {
		if (!shownBefore) return true;
		for (String k : redNow) if (!redBefore.contains(k)) return true;
		return false;
	}

	/** What to remember at a start that did not open the guided setup: rows that turned green are forgotten. */
	public static Set<String> stillRed(Set<String> redNow, Set<String> redBefore) {
		Set<String> out = new LinkedHashSet<>(redBefore);
		out.retainAll(redNow);
		return out;
	}

	/** {fail, warn}: red rows, and amber rows not skipped. */
	public static int[] counts(List<Row> rows, Collection<String> skipped) {
		int fail = 0, warn = 0;
		for (Row r : rows) {
			if (r.status == Status.FAIL) fail++;
			else if ((r.status == Status.WARN) && !skipped.contains(r.key)) warn++;
		}
		return new int[]{fail, warn};
	}

	/** One line per row: "key: status [required] [skipped] (token)". */
	public static String report(List<Row> rows, Collection<String> skipped) {
		StringBuilder b = new StringBuilder();
		for (Row r : rows) {
			b.append(r.key).append(": ").append(r.status.name().toLowerCase(Locale.ROOT));
			if (r.required) b.append(" required");
			if (skipped.contains(r.key)) b.append(" skipped");
			b.append(" (").append(r.token).append(")\n");
		}
		return b.toString();
	}
}
