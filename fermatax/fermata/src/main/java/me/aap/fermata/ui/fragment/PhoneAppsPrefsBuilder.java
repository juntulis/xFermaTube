package me.aap.fermata.ui.fragment;

import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import me.aap.fermata.R;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.fermata.ui.carapps.CarAppsChecks;
import me.aap.fermata.ui.carapps.CarAppsFeature;
import me.aap.fermata.ui.carapps.CarAppsReadinessModel;
import me.aap.fermata.ui.carapps.PhoneAppsGuide;
import me.aap.fermata.ui.carapps.PhoneAppsReasonText;
import me.aap.fermata.ui.carapps.PhoneAppsStatus;
import me.aap.fermata.ui.policy.RuntimeHostMode;
import me.aap.utils.function.Consumer;
import me.aap.utils.pref.BasicPreferenceStore;
import me.aap.utils.pref.PreferenceSet;
import me.aap.utils.pref.PreferenceStore;
import me.aap.utils.pref.PreferenceView;

/**
 * Settings > Car sound and Waze (Phone Apps): the switch the car's Addons catalog also flips, the live status, setup
 * and the usage guide; its report and technical checks sit in Help &amp; diagnostics ({@link #addHelpRows}). Phone
 * settings of the Auto flavor only.
 */
final class PhoneAppsPrefsBuilder implements Consumer<PreferenceView.Opts> {
	private final MainActivityDelegate activity;
	private final PreferenceStore store;
	private final BooleanSupplier uiActive;
	private final Runnable featureListener = this::scheduleRefresh;
	// Held here: the store keeps listeners weakly. The switch writes the pref itself; this applies it.
	private final PreferenceStore.Listener storeListener = (s, prefs) -> {
		if (prefs.contains(CarAppsFeature.PREF_ENABLED)) CarAppsFeature.syncEnabled(s);
	};
	/** Android's own setting, shown as a switch: read into {@link #keepStore} on every build, never stored by the app. */
	private static final PreferenceStore.Pref<me.aap.utils.function.BooleanSupplier> KEEP_PAIRING =
			PreferenceStore.Pref.b("XF_KEEP_PAIRING", false);
	private final PreferenceStore keepStore = new BasicPreferenceStore();
	private boolean readingKeep;
	private final PreferenceStore.Listener keepListener = (s, prefs) -> {
		if (!readingKeep && prefs.contains(KEEP_PAIRING)) keepPairing(s.getBooleanPref(KEEP_PAIRING));
	};
	private PreferenceSet set;
	private boolean closed;

	PhoneAppsPrefsBuilder(MainActivityDelegate activity, PreferenceStore store, BooleanSupplier uiActive) {
		this.activity = activity;
		this.store = store;
		this.uiActive = uiActive;
		store.addBroadcastListener(storeListener);
		keepStore.addBroadcastListener(keepListener);
		CarAppsFeature.addListener(featureListener);
		CarAppsFeature.Backend b = CarAppsFeature.backend();
		if (b != null) b.addServerListener(featureListener);
	}

	static boolean shouldAdd(boolean autoBuild, boolean supported, RuntimeHostMode host) {
		return autoBuild && supported && (host == RuntimeHostMode.PHONE);
	}

	static boolean shouldAddReport(boolean autoBuild, boolean supported, boolean hasBackend, RuntimeHostMode host) {
		return shouldAdd(autoBuild, supported, host) && hasBackend;
	}

	/** "Set up" while something is missing, "Fix" when the paired channel failed, nothing when it works or is off. */
	static int primaryAction(PhoneAppsStatus s) {
		if (!s.needsAction) return 0;
		return (s == PhoneAppsStatus.FAILED) ? R.string.car_apps_settings_fix : R.string.car_apps_settings_setup;
	}

	/** Fix pairs again (a revoked authorization is only cured that way); the old pairing stays until replaced. */
	static PhoneAppsGuide.Page setupPage(PhoneAppsStatus s) {
		return (s == PhoneAppsStatus.FAILED) ? PhoneAppsGuide.Page.SETUP_AGAIN : PhoneAppsGuide.Page.SETUP;
	}

	/** "Not applicable" rows tell the user nothing (the report still has them); none until the server can run. */
	static List<CarAppsChecks.Check> detailChecks(boolean canRun, List<CarAppsChecks.Check> checks) {
		List<CarAppsChecks.Check> out = new ArrayList<>();
		if (!canRun) return out;
		for (CarAppsChecks.Check c : checks) if (c.status != CarAppsChecks.Status.NA) out.add(c);
		return out;
	}

	/**
	 * The Start now row's text: the failure reason (in the car's words) or the state's own line, then how the last
	 * pairing ended when it did not end well (outcome: a string resource, 0 for none).
	 */
	static String startRowText(android.content.Context ctx, boolean running, boolean starting,
			@androidx.annotation.Nullable String reason, int outcome) {
		String text = (reason != null) ? reason : ctx.getString(running ? R.string.xf_phone_apps_running_sub :
				starting ? R.string.xf_phone_apps_starting_sub : R.string.xf_phone_apps_start_sub);
		if (running || starting || (outcome == 0)) return text;
		// Without a reason the outcome replaces the generic "Not running. Tap to start…"
		return (reason != null) ? text + "\n" + ctx.getString(outcome) : ctx.getString(outcome);
	}

	/**
	 * The phone refused the app's key while the helper may still run: everything looks fine until the helper ends (a
	 * phone restart, the cable), so the way out has its own row. Not next to Set up or Fix, which do the same.
	 */
	static boolean pairOnceMore(int primaryAction, boolean canRun, boolean keyRefused) {
		return (primaryAction == 0) && canRun && keyRefused;
	}

	/** The Keep the pairing row's text; endsAt: wall clock, 0 when not known. */
	static String keepText(android.content.Context ctx, boolean kept, long endsAt) {
		if (kept || (endsAt <= 0)) return ctx.getString(R.string.xf_phone_apps_keep_sub);
		return ctx.getString(R.string.xf_phone_apps_keep_sub_until,
				android.text.format.DateFormat.getMediumDateFormat(ctx).format(new java.util.Date(endsAt)));
	}

	static int detailsEmptyText(boolean enabled) {
		return enabled ? R.string.car_apps_settings_details_empty : R.string.car_apps_turned_off;
	}

	@Override
	public void accept(PreferenceView.Opts o) {
		o.title = R.string.car_apps_title;
		o.icon = R.drawable.ic_car_apps;
		PhoneAppsStatus status = PhoneAppsStatus.current();
		CarAppsFeature.Backend b = CarAppsFeature.backend();
		String text = failedText(status, (b == null) ? null : b.failureReason());
		o.csubtitle = (text != null) ? text : activity.getString(status.textRes);
	}

	void configure(PreferenceSet target) {
		if (closed) return;
		set = target;
		PhoneAppsStatus status = PhoneAppsStatus.current();

		target.addBooleanPref(o -> {
			o.store = store;
			o.pref = CarAppsFeature.PREF_ENABLED;
			o.title = R.string.car_apps_settings_enable;
			o.csubtitle = statusLine(status);
		});

		int action = primaryAction(status);
		if (action != 0) {
			target.addButton(o -> {
				o.title = action;
				o.subtitle = (status == PhoneAppsStatus.FAILED) ? R.string.car_apps_settings_fix_sub :
						R.string.car_apps_settings_setup_sub;
				o.onClick = () -> open(setupPage(status));
			});
		}

		// xFermaTube: set up but not running (after a restart or an app update): start it here, on
		// Wi-Fi, instead of finding out in the car, where there is no Wi-Fi to start it with. The row
		// follows the helper's state (serverListener), so it shows Starting, Running or why not.
		CarAppsFeature.Backend backend = CarAppsFeature.backend();
		if ((backend != null) && pairOnceMore(action, CarAppsFeature.canRun(), backend.keyRefused(activity.getContext()))) {
			target.addButton(o -> {
				o.title = R.string.xf_phone_apps_pair;
				o.subtitle = R.string.xf_phone_apps_pair_sub;
				o.onClick = () -> open(PhoneAppsGuide.Page.SETUP_AGAIN);
			});
		}
		if ((backend != null) && CarAppsFeature.canRun()) {
			boolean running = backend.serverRunning();
			boolean starting = !running && backend.serverStarting();
			String reason = backend.failureReason();
			PhoneAppsReasonText.Kind why = (running || starting) ? null :
					PhoneAppsReasonText.kind(reason != null, reason, backend.recoveryPending(activity.getContext()));
			// A setup that just ended with "grant failed" or "did not start" says so here too: the guide may be closed
			int outcome = (running || starting) ? 0 : backend.pairingOutcomeText();
			target.addButton(o -> {
				o.title = running ? R.string.xf_phone_apps_running :
						starting ? R.string.xf_phone_apps_starting : R.string.xf_phone_apps_start;
				o.csubtitle = startRowText(activity.getContext(), running, starting,
						(why != null) ? PhoneAppsReasonText.phoneText(why) : null, outcome);
				o.hideChevron = true;
				if (!running && !starting) o.onClick = () -> backend.start(activity.getContext());
			});
		}

		if ((backend != null) && CarAppsFeature.canRun() && backend.canKeepPairing(activity.getContext())) {
			boolean kept = backend.keepsPairing(activity.getContext());
			readingKeep = true; // only the user's tap may write the setting
			keepStore.applyBooleanPref(KEEP_PAIRING, kept);
			readingKeep = false;
			String text = keepText(activity.getContext(), kept, backend.pairingEndsAt(activity.getContext()));
			target.addBooleanPref(o -> {
				o.store = keepStore;
				o.pref = KEEP_PAIRING;
				o.title = R.string.xf_phone_apps_keep;
				o.csubtitle = text;
			});
		}

		target.addButton(o -> {
			o.title = R.string.car_apps_settings_how_to;
			o.subtitle = R.string.car_apps_settings_how_to_sub;
			o.onClick = () -> open(PhoneAppsGuide.Page.USAGE);
		});

		// The report and the technical checks: Settings → Help & diagnostics (addHelpRows)
	}

	/** Help &amp; diagnostics: Share helper report (when the helper exists) and the Technical checks page. */
	void addHelpRows(PreferenceSet help) {
		if (CarAppsFeature.backend() != null) {
			help.addButton(o -> {
				o.title = R.string.xf_set_share_report;
				o.subtitle = R.string.car_apps_share_report_sub;
				o.icon = R.drawable.xf_ic_log;
				o.onClick = () -> {
					if (isActive()) SettingsDiagnosticsManager.sharePhoneAppsReport(activity, uiActive);
				};
			});
		}
		PreferenceSet details = help.subSet(o -> {
			o.title = R.string.xf_set_tech_checks;
			o.subtitle = R.string.car_apps_settings_details_sub;
			o.icon = R.drawable.xf_ic_build;
		});
		details.configure(this::addDetails);
	}

	private void addDetails(PreferenceSet target) {
		CarAppsReadinessModel model = CarAppsReadinessModel.from(CarAppsFeature.state(), CarAppsFeature.capabilities());
		List<CarAppsChecks.Check> checks = detailChecks(CarAppsFeature.canRun(), model.checks);
		if (checks.isEmpty()) {
			target.addButton(o -> {
				o.title = detailsEmptyText(CarAppsFeature.isEnabled());
				o.hideChevron = true;
			});
			return;
		}
		for (CarAppsChecks.Check check : checks) {
			int color = switch (check.status) {
				case FAIL -> 0xFFEF4444;
				case WARN -> 0xFFF59E0B;
				case OK -> 0xFF22C55E;
				case NA -> 0xFF9CA3AF;
			};
			target.addButton(o -> {
				o.ctitle = dot(activity.getString(check.summaryRes), color);
				o.csubtitle = (check.fixRes != 0) ? activity.getString(check.fixRes) : null; // "" keeps an empty line
				o.hideChevron = true;
			});
		}
	}

	private CharSequence statusLine(PhoneAppsStatus status) {
		int color = status.needsAction ? 0xFFEF4444 :
				((status == PhoneAppsStatus.OFF) || (status == PhoneAppsStatus.NOT_SUPPORTED)) ? 0xFF94A3B8 : 0xFF22C55E;
		CarAppsFeature.Backend b = CarAppsFeature.backend();
		String reason = (b == null) ? null : b.failureReason();
		CharSequence text = failedText(status, reason);
		return dot((text != null) ? text : activity.getString(status.textRes), color);
	}

	/**
	 * A failed start says why in the words the car uses too; null: the status's own text. A revoked pairing has
	 * already cleared the paired flag (status NEEDS_SETUP), yet the car says "pair once more": so does the phone.
	 */
	@androidx.annotation.Nullable
	static String failedText(PhoneAppsStatus status, @androidx.annotation.Nullable String reason) {
		if (reason == null) return null;
		boolean revoked = (status == PhoneAppsStatus.NEEDS_SETUP) && "adb_pairing_required".equals(reason);
		if ((status != PhoneAppsStatus.FAILED) && !revoked) return null;
		return PhoneAppsReasonText.phoneText(PhoneAppsReasonText.kind(true, reason, false));
	}

	private static SpannableString dot(CharSequence text, int color) {
		SpannableString s = new SpannableString("● " + text);
		s.setSpan(new ForegroundColorSpan(color), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
		return s;
	}

	/** The user moved the switch. */
	private void keepPairing(boolean keep) {
		CarAppsFeature.Backend b = CarAppsFeature.backend();
		android.content.Context ctx = activity.getContext();
		if ((b == null) || closed || (b.keepsPairing(ctx) == keep)) return;
		if (!b.keepPairing(ctx, keep)) {
			android.widget.Toast.makeText(ctx, R.string.xf_phone_apps_keep_failed, android.widget.Toast.LENGTH_LONG).show();
		}
		scheduleRefresh(); // the row's date; after a failure the switch goes back to what Android has
	}

	private void open(PhoneAppsGuide.Page page) {
		if (isActive()) PhoneAppsGuide.open(activity.getContext(), page);
	}

	private boolean isActive() {
		return ReadinessPrefsBuilder.isRefreshAllowed(uiActive, closed);
	}

	private void scheduleRefresh() {
		activity.getHandler().post(() -> {
			PreferenceSet s = set;
			if ((s != null) && isActive()) s.configure(this::configure);
		});
	}

	void close() {
		if (closed) return;
		closed = true;
		set = null;
		store.removeBroadcastListener(storeListener);
		keepStore.removeBroadcastListener(keepListener);
		CarAppsFeature.removeListener(featureListener);
		CarAppsFeature.Backend b = CarAppsFeature.backend();
		if (b != null) b.removeServerListener(featureListener);
	}
}
