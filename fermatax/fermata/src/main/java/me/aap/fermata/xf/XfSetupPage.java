package me.aap.fermata.xf;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.widget.Toast;

import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

import me.aap.fermata.R;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.fermata.ui.carapps.CarAppsFeature;
import me.aap.fermata.ui.carapps.PhoneAppsGuide;
import me.aap.utils.log.Log;
import me.aap.utils.pref.PreferenceSet;
import me.aap.utils.pref.PreferenceView;

/**
 * Settings → Check car setup: the {@link XfSetupWizard} rows as one list, green, amber or red, each row its own Fix
 * (its report is copied from Help &amp; diagnostics, {@link #copyReport}). Guided mode is the same list with Next step and Skip on top; it opens by itself at the first start
 * and when a required row turns red (MainActivityDelegate). Rebuilt on every return to the page, so each row shows
 * what was changed in a system page.
 */
public final class XfSetupPage {
	/** Intent extra naming a Settings page to open (AdbRecoveryNotice uses it too). */
	public static final String EXTRA_OPEN = "XF_OPEN";
	/** The check list. */
	public static final String OPEN_CHECK = "car_setup";
	/** The guided setup. */
	public static final String OPEN_GUIDED = "car_setup_guided";
	/** Settings → Car sound and Waze (the tap on AdbRecoveryNotice). */
	public static final String OPEN_CAR_SOUND = "car_sound_and_waze";

	/** Settings → Car connection → Advanced, with the phone certificate (the app's own notice, no XF_OPEN target). */
	public static final String OPEN_CERT = "phone_certificate";

	/** One of the XF_OPEN targets above (anything else in the extra is ignored). */
	public static boolean isTarget(String target) {
		return OPEN_CHECK.equals(target) || OPEN_GUIDED.equals(target) || OPEN_CAR_SOUND.equals(target);
	}

	private static final int RED = 0xFFEF4444;
	private static final int AMBER = 0xFFF59E0B;
	private static final int GREEN = 0xFF22C55E;
	private static final int GREY = 0xFF9CA3AF;

	private final MainActivityDelegate activity;
	private final BooleanSupplier uiActive;
	/** Leaves the page (All done). */
	private final Runnable leave;
	private final Runnable featureListener = this::refresh;
	private PreferenceSet set;
	private boolean guided;
	private boolean closed;
	/** The page is what Settings shows (the set is built ahead, with the Settings root). */
	private boolean onScreen;

	public XfSetupPage(MainActivityDelegate activity, BooleanSupplier uiActive, Runnable leave) {
		this.activity = activity;
		this.uiActive = uiActive;
		this.leave = leave;
		CarAppsFeature.addListener(featureListener);
		CarAppsFeature.Backend b = CarAppsFeature.backend();
		if (b != null) b.addServerListener(featureListener);
	}

	/** The Settings row that opens the page: the summary is read again on every bind. */
	public void entry(PreferenceView.Opts o) {
		o.title = guided ? R.string.xf_setup_title_guided : R.string.xf_setup_title;
		o.icon = R.drawable.xf_ic_verified;
		if (closed) return;
		try {
			Context ctx = activity.getContext();
			List<XfSetupWizard.Row> rows = XfSetupProbe.rows(ctx);
			int[] n = XfSetupWizard.counts(rows, XfSetupProbe.skips(ctx, rows));
			if (n[0] > 0) o.csubtitle = ctx.getString(R.string.xf_setup_entry_fail, n[0]);
			else if (n[1] > 0) o.csubtitle = ctx.getString(R.string.xf_setup_entry_warn, n[1]);
			else o.subtitle = R.string.xf_setup_entry_ok;
		} catch (RuntimeException ex) {
			Log.e(ex, "Car setup summary failed");
		}
	}

	/**
	 * The Settings status card (the same page as {@link #entry}): green "All set", or amber / red with how many rows
	 * need a look and the next one to do.
	 */
	public void statusCard(PreferenceView.Opts o) {
		o.icon = R.drawable.xf_ic_verified;
		Context ctx = activity.getContext();
		int level = 0;
		CharSequence sub = ctx.getString(R.string.xf_set_status_ok);
		if (!closed) {
			try {
				List<XfSetupWizard.Row> rows = XfSetupProbe.rows(ctx);
				Set<String> skipped = XfSetupProbe.skips(ctx, rows);
				int[] n = XfSetupWizard.counts(rows, skipped);
				XfSetupWizard.Row next = XfSetupWizard.nextStep(rows, skipped);
				if ((n[0] > 0) || (n[1] > 0)) {
					level = (n[0] > 0) ? 2 : 1;
					String what = (next != null) ? ctx.getString(next.title) : "";
					sub = ctx.getString((level == 2) ? R.string.xf_set_status_fail : R.string.xf_set_status_warn,
							(level == 2) ? n[0] : n[1], what);
				}
			} catch (RuntimeException ex) {
				Log.e(ex, "Car setup summary failed");
			}
		}
		o.ctitle = XfSettingsMarks.status(ctx.getString(guided ? R.string.xf_setup_title_guided :
				R.string.xf_set_status_title), level);
		o.csubtitle = sub;
	}

	/** Help &amp; diagnostics: the setup report to the clipboard. */
	public static void copyReport(Context ctx) {
		if (XfLog.copy(ctx, XfSetupProbe.report(ctx)))
			Toast.makeText(ctx, R.string.xf_setup_copied, Toast.LENGTH_SHORT).show();
	}

	public boolean isGuided() {
		return guided;
	}

	/** Switches between the check list and the guided mode; the page is rebuilt if shown. */
	public void setGuided(boolean guided) {
		if (this.guided == guided) return;
		this.guided = guided;
		refresh();
	}

	/**
	 * Settings calls this whenever it shows a page: coming on screen, this page is built again from the live state
	 * (it was built with the Settings root, maybe long before), and only then counts as seen.
	 */
	public void setOnScreen(boolean on) {
		boolean was = onScreen;
		onScreen = on;
		PreferenceSet s = set;
		if (on && !was && !closed && (s != null)) s.configure(this::configure);
	}

	public void configure(PreferenceSet target) {
		if (closed) return;
		set = target;
		Context ctx = activity.getContext();
		List<XfSetupWizard.Row> rows;
		Set<String> skipped;
		try {
			rows = XfSetupProbe.rows(ctx);
			skipped = XfSetupProbe.skips(ctx, rows);
		} catch (RuntimeException ex) {
			// One system check throwing must not crash the whole page (entry() and statusCard() guard the same).
			Log.e(ex, "Car setup checks failed");
			XfLog.w("XfSetup", "setup checks failed: " + ex.getClass().getSimpleName());
			target.addButton(o -> {
				o.title = R.string.xf_setup_title;
				o.csubtitle = "Couldn't check the setup (" + ex.getClass().getSimpleName() + "). Copy the report from Help & diagnostics.";
			});
			return;
		}
		// What is red now has been seen: only a row that turns red later opens the guided setup again
		if (onScreen) XfSetupProbe.markShown(ctx, rows);

		if (guided) {
			XfSetupWizard.Row next = XfSetupWizard.nextStep(rows, skipped);
			if (next != null) {
				target.addButton(o -> {
					o.ctitle = dot(ctx.getString(R.string.xf_setup_next, ctx.getString(next.title)), color(next.status));
					o.csubtitle = text(ctx, next);
					o.onClick = () -> run(next);
				});
				target.addButton(o -> {
					o.title = R.string.xf_setup_skip;
					o.subtitle = R.string.xf_setup_skip_sub;
					o.onClick = () -> {
						XfSetupProbe.skip(ctx, next.key);
						refresh();
					};
				});
			} else {
				target.addButton(o -> {
					o.title = R.string.xf_setup_all_done;
					o.subtitle = R.string.xf_setup_all_done_sub;
					o.onClick = () -> {
						guided = false;
						leave.run();
					};
				});
			}
		} else {
			target.addButton(o -> {
				o.title = R.string.xf_setup_guided_start;
				o.subtitle = R.string.xf_setup_guided_start_sub;
				o.onClick = () -> setGuided(true);
			});
			target.addButton(o -> {
				o.subtitle = R.string.xf_setup_intro;
				o.hideChevron = true;
			});
		}

		for (XfSetupWizard.Row r : rows) {
			boolean skip = skipped.contains(r.key) && (r.status != XfSetupWizard.Status.OK);
			target.addButton(o -> {
				String title = ctx.getString(r.title);
				if (skip) title += " · " + ctx.getString(R.string.xf_setup_skipped);
				o.ctitle = dot(title, color(r.status));
				o.csubtitle = text(ctx, r);
				if (r.action == XfSetupWizard.Action.NONE) o.hideChevron = true;
				else o.onClick = () -> run(r);
			});
		}
		// Copy report: Settings → Help & diagnostics, with the other reports
	}

	/** Rebuilds the page (main thread, later) while it is shown; a hidden page is rebuilt as it comes on screen. */
	public void refresh() {
		activity.getHandler().post(() -> {
			PreferenceSet s = set;
			if ((s != null) && !closed && onScreen && uiActive.getAsBoolean()) s.configure(this::configure);
		});
	}

	public void close() {
		if (closed) return;
		closed = true;
		set = null;
		CarAppsFeature.removeListener(featureListener);
		CarAppsFeature.Backend b = CarAppsFeature.backend();
		if (b != null) b.removeServerListener(featureListener);
	}

	// ---- Fixes ----

	private void run(XfSetupWizard.Row r) {
		if (closed || !uiActive.getAsBoolean()) return;
		Context ctx = activity.getContext();
		Runnable refresh = this::refresh;
		try {
			switch (r.action) {
				// Android Auto, Projection by cable, or wireless (only that one asks for Bluetooth and Nearby devices)
				case CHANGE_MODE -> XfCarMode.choose(activity, true, refresh);
				case WIRELESS_PERMISSIONS -> XfCarMode.askWirelessPermissions(activity, refresh);
				case ANDROID_AUTO_APP -> XfCarMode.openAndroidAuto(ctx);
				case GET_ANDROID_AUTO -> openPlayStore(ctx);
				case INSTALL_FIX -> XfInstallFix.open(ctx);
				case AA_SOURCES_DONE -> {
					XfSetupProbe.confirmAaSources(ctx);
					refresh.run();
				}
				case PHONE_APPS_SETUP -> PhoneAppsGuide.open(ctx, PhoneAppsGuide.Page.SETUP);
				case PHONE_APPS_SETUP_AGAIN -> PhoneAppsGuide.open(ctx, PhoneAppsGuide.Page.SETUP_AGAIN);
				case BUILD_NUMBER -> XfSettingsLinks.openBuildNumber(ctx);
				case DEVELOPER_OPTIONS -> XfSettingsLinks.openWirelessDebugging(ctx);
				case START_HELPER -> {
					CarAppsFeature.Backend b = CarAppsFeature.backend();
					if (b != null) b.start(ctx);
					refresh.run();
				}
				case ALLOW_NOTIFICATIONS -> {
					if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
						askOrOpen(ctx, Manifest.permission.POST_NOTIFICATIONS,
								() -> XfSettingsLinks.openAppNotificationSettings(ctx));
					} else {
						XfSettingsLinks.openAppNotificationSettings(ctx);
					}
				}
				case NOTIFICATION_ACCESS -> XfSettingsLinks.openNotificationAccess(ctx);
				case RESTRICTED_SETTINGS -> XfSettingsLinks.openRestrictedSettings(ctx);
				case WEATHER -> XfWeatherSetup.choose(activity, refresh);
				case MICROPHONE -> askOrOpen(ctx, Manifest.permission.RECORD_AUDIO,
						() -> XfSettingsLinks.openAppDetails(ctx, R.string.xf_setup_hint_mic));
				case CERTIFICATE -> XfCarCert.importFrom(activity, refresh);
				default -> {
				}
			}
		} catch (RuntimeException ex) {
			Log.e(ex, "Car setup fix failed: ", r.key);
		}
	}

	/** The system dialog while Android still shows it, else the settings page. */
	private void askOrOpen(Context ctx, String permission, Runnable open) {
		if (!XfSettingsLinks.canAsk(ctx, permission)) {
			open.run();
			return;
		}
		XfSettingsLinks.markAsked(ctx, permission);
		activity.getAppActivity().checkPermissions(permission).onCompletion((res, err) -> {
			if (err != null) Log.e(err, "Permission request failed: ", permission);
			refresh();
		});
	}

	private static void openPlayStore(Context ctx) {
		String id = XfCarMode.ANDROID_AUTO;
		for (String uri : new String[]{"market://details?id=" + id, "https://play.google.com/store/apps/details?id=" + id}) {
			try {
				ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
				return;
			} catch (RuntimeException ignored) {
				// the next one, then the toast
			}
		}
		Toast.makeText(ctx, R.string.xf_setup_play_store_failed, Toast.LENGTH_LONG).show();
	}

	// ---- Text ----

	private static CharSequence text(Context ctx, XfSetupWizard.Row r) {
		String t = (r.literal != null) ? r.literal : (r.text != 0) ? ctx.getString(r.text) : "";
		if ((r.action != XfSetupWizard.Action.NONE) && (r.actionLabel != 0)) {
			t += "\n" + ctx.getString(R.string.xf_setup_tap, ctx.getString(r.actionLabel));
		}
		return t;
	}

	private static int color(XfSetupWizard.Status s) {
		return switch (s) {
			case OK -> GREEN;
			case WARN -> AMBER;
			case FAIL -> RED;
			case INFO -> GREY;
		};
	}

	private static SpannableString dot(CharSequence text, int color) {
		SpannableString s = new SpannableString("● " + text);
		s.setSpan(new ForegroundColorSpan(color), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
		return s;
	}
}
