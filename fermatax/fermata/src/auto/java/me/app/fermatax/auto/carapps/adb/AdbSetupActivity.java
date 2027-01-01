package me.app.fermatax.auto.carapps.adb;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.graphics.ColorUtils;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.util.function.Consumer;

import me.aap.fermata.FermataApplication;
import me.aap.fermata.R;
import me.aap.fermata.auto.AutomotiveConnectionState;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.fermata.ui.carapps.CarAppsChecks;
import me.aap.fermata.ui.carapps.CarAppsFeature;
import me.aap.fermata.ui.carapps.PhoneAppsGuide;
import me.aap.fermata.ui.carapps.PhoneAppsGuide.Channel;
import me.aap.fermata.ui.carapps.PhoneAppsGuide.Mode;
import me.aap.fermata.ui.carapps.PhoneAppsGuide.Page;
import me.aap.fermata.ui.carapps.PhoneAppsGuide.SetupStep;
import me.aap.fermata.ui.carapps.PhoneAppsGuide.StepState;
import me.aap.fermata.xf.XfSettingsLinks;
import me.aap.utils.pref.PreferenceStore;
import me.app.fermatax.auto.carapps.VirtualDisplayFlags;

/**
 * The Phone Apps guide on the phone: the setup steps of the channel in use (root, or without root Developer options,
 * Wi-Fi, Wireless debugging, then the pairing code typed into the field here, with Wireless debugging opened next to
 * this screen on a large screen, or into the notification, see AdbPairing), and "How to use".
 * With no root seen it offers one way, "Set up on this phone", and keeps the root question behind Advanced.
 * A key already paired (for the install fix) is used without a new code. "Done" comes once the server answers.
 * With notifications off it asks for them (Android 13+), and opens their settings page once Android no longer asks.
 * Every settings button lands on the exact switch (XfSettingsLinks).
 */
public final class AdbSetupActivity extends Activity {
	public static final String EXTRA_PAGE = "page";
	private static final int REQUEST_NOTIFICATIONS = 1;
	private static final String STATE_REPAIR_STARTED = "repairStarted";
	private static final String STATE_ADVANCED = "advanced";
	private final Runnable stateListener = () -> runOnUiThread(this::render);
	/** Wi-Fi came or went: the screen and the code notification follow (only on a change, callbacks repeat). */
	private final ConnectivityManager.NetworkCallback networkListener = new ConnectivityManager.NetworkCallback() {
		@Override
		public void onAvailable(Network network) {
			runOnUiThread(AdbSetupActivity.this::wifiChanged);
		}

		@Override
		public void onLost(Network network) {
			runOnUiThread(AdbSetupActivity.this::wifiChanged);
		}
	};
	private boolean networkListening;
	private boolean lastWifi;
	/** The root question is shown: the user asked for it (Advanced, Choose another way) or root is seen. */
	private boolean advanced;
	private Page page;
	private TextView title;
	private LinearLayout steps;
	private TextView body;
	private LinearLayout sections;
	private Button primary;
	/** The pairing code typed here: the hint, the field, Pair, the result line and, with notifications off, their way. */
	private LinearLayout codePanel;
	private TextView codeHint;
	private EditText codeField;
	private Button pairButton;
	private TextView codeStatus;
	private Button notifButton;
	/** The field is filled from elsewhere (AdbPairing.submitCode): that code is already being paired. */
	private boolean filling;
	/** The pairing state the code panel last showed: a new wrong code clears the field once. */
	private AdbPairing.State codeState;
	private final Consumer<String> codeListener = code -> runOnUiThread(() -> fillCode(code));
	/** The second way on the choice, then "Choose another way" on the steps. */
	private Button secondary;
	/** Set up again: a new pairing was started here; the old one stays recorded until the new one replaces it. */
	private boolean repairStarted;

	/** Set up again pairs anew without forgetting the old pairing: backing out keeps a working one. */
	public static Intent intent(Context ctx, Page page) {
		Intent i = new Intent(ctx, AdbSetupActivity.class).putExtra(EXTRA_PAGE, page.name());
		if (!(ctx instanceof Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
		return i;
	}

	static Page page(Intent intent) {
		String name = (intent == null) ? null : intent.getStringExtra(EXTRA_PAGE);
		try {
			return (name == null) ? Page.SETUP : Page.valueOf(name);
		} catch (IllegalArgumentException ex) {
			return Page.SETUP;
		}
	}

	/** Title and body string pairs; the phone screen text follows what the screen does on this Android. */
	static int[] usageSections(Channel channel, int sdk) {
		int[] common = {R.string.car_apps_guide_open_title, R.string.car_apps_guide_open_body,
				R.string.car_apps_guide_drawer_title, R.string.car_apps_guide_drawer_body,
				R.string.car_apps_guide_keyboard_title, R.string.car_apps_guide_keyboard_body,
				R.string.car_apps_guide_buttons_title, R.string.car_apps_guide_buttons_body,
				R.string.car_apps_guide_screen_title, VirtualDisplayFlags.usesVirtualDevice(sdk) ?
				R.string.car_apps_guide_screen_body_sleep : R.string.car_apps_guide_screen_body_dark};
		int[] wifi = (channel == Channel.ADB) ? new int[]{R.string.car_apps_guide_wifi_title,
				R.string.car_apps_guide_wifi_body} : new int[0];
		int[] end = {R.string.car_apps_guide_off_title, R.string.car_apps_guide_off_body,
				R.string.car_apps_guide_report_title, R.string.car_apps_guide_report_body};
		int[] all = new int[common.length + wifi.length + end.length];
		System.arraycopy(common, 0, all, 0, common.length);
		System.arraycopy(wifi, 0, all, common.length, wifi.length);
		System.arraycopy(end, 0, all, common.length + wifi.length, end.length);
		return all;
	}

	/** The guide follows the language chosen in the app, not the phone's. */
	@Override
	protected void attachBaseContext(Context base) {
		super.attachBaseContext(MainActivityDelegate.attachBaseContext(base));
	}

	@Override
	protected void onCreate(Bundle b) {
		super.onCreate(b);
		page = page(getIntent());
		if (b != null) {
			page = page(new Intent().putExtra(EXTRA_PAGE, b.getString(EXTRA_PAGE)));
			repairStarted = b.getBoolean(STATE_REPAIR_STARTED);
			advanced = b.getBoolean(STATE_ADVANCED);
		}
		float dp = getResources().getDisplayMetrics().density;
		int pad = Math.round(24 * dp);
		LinearLayout column = new LinearLayout(this);
		column.setOrientation(LinearLayout.VERTICAL);
		column.setPadding(pad, pad, pad, pad);

		title = new TextView(this);
		title.setTextSize(22f);
		title.setAccessibilityHeading(true);
		column.addView(title);

		steps = new LinearLayout(this);
		steps.setOrientation(LinearLayout.VERTICAL);
		steps.setPadding(0, pad / 2, 0, 0);
		column.addView(steps);

		body = new TextView(this);
		body.setTextSize(16f);
		body.setPadding(0, pad / 2, 0, pad / 2);
		body.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
		column.addView(body);

		sections = new LinearLayout(this);
		sections.setOrientation(LinearLayout.VERTICAL);
		sections.setVisibility(View.GONE);
		column.addView(sections);

		primary = new Button(this);
		primary.setMinHeight(Math.round(48 * dp));
		styleButton(primary);
		column.addView(primary);

		column.addView(createCodePanel(dp, pad));

		secondary = new Button(this);
		secondary.setMinHeight(Math.round(48 * dp));
		styleButton(secondary);
		secondary.setVisibility(View.GONE);
		column.addView(secondary);

		ScrollView scroll = new ScrollView(this);
		scroll.addView(column);
		// Edge-to-edge (forced from Android 15): keep the content clear of the status, navigation bars and cutout,
		// and of the keyboard while the code is typed (the window is not resized for it there)
		ViewCompat.setOnApplyWindowInsetsListener(scroll, (v, insets) -> {
			Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
			int ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom;
			v.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, ime));
			return WindowInsetsCompat.CONSUMED;
		});
		// The keyboard comes when the field is tapped, not over the steps on opening
		getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
				| WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
		setContentView(scroll);
	}

	/**
	 * The field the 6-digit code is typed into, next to Wireless debugging opened beside this screen: the code goes
	 * the same way as the notification reply (AdbPairing.submit), as soon as 6 digits are in, or with Pair.
	 */
	private LinearLayout createCodePanel(float dp, int pad) {
		codePanel = new LinearLayout(this);
		codePanel.setOrientation(LinearLayout.VERTICAL);
		codePanel.setPadding(0, pad / 2, 0, pad / 2);
		codePanel.setVisibility(View.GONE);

		codeHint = new TextView(this);
		codeHint.setTextSize(16f);
		codeHint.setTypeface(Typeface.DEFAULT_BOLD);
		codePanel.addView(codeHint);

		codeField = new EditText(this);
		codeField.setInputType(InputType.TYPE_CLASS_NUMBER);
		codeField.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
		codeField.setTextSize(32f);
		codeField.setLetterSpacing(0.3f);
		codeField.setTypeface(Typeface.MONOSPACE);
		codeField.setGravity(Gravity.CENTER);
		codeField.setSingleLine(true);
		codeField.setMinHeight(Math.round(64 * dp));
		codeField.setHint("••••••");
		codeField.setContentDescription(getString(R.string.car_apps_setup_code_field));
		codeField.setImeOptions(EditorInfo.IME_ACTION_DONE);
		codeField.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
		codeField.setSaveEnabled(false); // the code is not kept in the saved state
		codeField.addTextChangedListener(new TextWatcher() {
			@Override
			public void beforeTextChanged(CharSequence s, int start, int count, int after) {
			}

			@Override
			public void onTextChanged(CharSequence s, int start, int before, int count) {
			}

			@Override
			public void afterTextChanged(Editable s) {
				boolean complete = AdbPairing.validCode(s.toString());
				pairButton.setEnabled(complete && !AdbPairing.busy());
				if (complete && !filling) submitCode();
			}
		});
		codeField.setOnEditorActionListener((v, action, event) -> {
			if (action != EditorInfo.IME_ACTION_DONE) return false;
			submitCode();
			return true;
		});
		LinearLayout.LayoutParams fieldLp = new LinearLayout.LayoutParams(
				LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
		fieldLp.topMargin = Math.round(8 * dp);
		codePanel.addView(codeField, fieldLp);

		pairButton = new Button(this);
		pairButton.setMinHeight(Math.round(48 * dp));
		styleButton(pairButton);
		String pair = getString(R.string.car_apps_setup_pair);
		pairButton.setText(pair);
		pairButton.setContentDescription(pair);
		pairButton.setEnabled(false);
		pairButton.setOnClickListener(v -> submitCode());
		codePanel.addView(pairButton);

		codeStatus = new TextView(this);
		codeStatus.setTextSize(16f);
		codeStatus.setPadding(0, Math.round(8 * dp), 0, 0);
		codeStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
		codeStatus.setVisibility(View.GONE);
		codePanel.addView(codeStatus);

		notifButton = new Button(this);
		notifButton.setMinHeight(Math.round(48 * dp));
		styleButton(notifButton);
		notifButton.setVisibility(View.GONE);
		codePanel.addView(notifButton);
		return codePanel;
	}

	/** Pairs with the 6 digits in the field; nothing while a pairing runs (a stray tap must not disturb it). */
	private void submitCode() {
		String code = codeField.getText().toString();
		if (!AdbPairing.validCode(code) || AdbPairing.busy()) return;
		hideKeyboard();
		AdbPairing.submit(this, code);
	}

	/** A code read elsewhere (AdbPairing.submitCode) is shown in the field; it is already on its way. */
	private void fillCode(String code) {
		if (isFinishing() || isDestroyed()) return;
		filling = true;
		try {
			codeField.setText(code);
			codeField.setSelection(codeField.length());
		} finally {
			filling = false;
		}
	}

	private void hideKeyboard() {
		InputMethodManager imm = getSystemService(InputMethodManager.class);
		if (imm != null) imm.hideSoftInputFromWindow(codeField.getWindowToken(), 0);
	}

	/** The default grey button with the theme's light text is unreadable: fill it with the theme accent and pick the text. */
	private void styleButton(Button button) {
		android.util.TypedValue accent = new android.util.TypedValue();
		if (!getTheme().resolveAttribute(androidx.appcompat.R.attr.colorAccent, accent, true)) return;
		int fill = accent.data | 0xFF000000;
		button.setBackgroundTintList(ColorStateList.valueOf(fill));
		button.setTextColor((ColorUtils.calculateContrast(Color.BLACK, fill) >= ColorUtils.calculateContrast(Color.WHITE, fill))
				? Color.BLACK : Color.WHITE);
	}

	@Override
	protected void onSaveInstanceState(Bundle out) {
		super.onSaveInstanceState(out);
		out.putString(EXTRA_PAGE, page.name());
		out.putBoolean(STATE_REPAIR_STARTED, repairStarted);
		out.putBoolean(STATE_ADVANCED, advanced);
	}

	@Override
	protected void onStart() {
		super.onStart();
		AdbPairing.addListener(stateListener);
		AdbPairing.addCodeListener(codeListener);
		CarAppsFeature.addListener(stateListener);
		lastWifi = AdbPairingSetup.onWifi(this);
		try {
			ConnectivityManager cm = getSystemService(ConnectivityManager.class);
			if (cm != null) {
				// Any Wi-Fi, also one without internet that is not the default network (mobile data stays default)
				cm.registerNetworkCallback(new android.net.NetworkRequest.Builder()
						.addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
						.removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
						.build(), networkListener);
				networkListening = true;
			}
		} catch (RuntimeException ex) {
			me.aap.utils.log.Log.e(ex, "Cannot watch the network");
		}
	}

	@Override
	protected void onResume() {
		super.onResume();
		postPairingIfNeeded();
		render();
	}

	private void wifiChanged() {
		boolean wifi = AdbPairingSetup.onWifi(this);
		if (wifi == lastWifi || isFinishing()) return;
		lastWifi = wifi;
		postPairingIfNeeded();
		render();
	}

	/**
	 * The reply notification times out and can be swiped away: post it again (it replaces the old one). Not before
	 * Wi-Fi: the screen asks for it first. A key already on the phone is tried before a code is asked.
	 */
	private void postPairingIfNeeded() {
		if ((page != Page.USAGE) && (step() == SetupStep.ADB) && !AdbPairing.busy() && !adbPaired() && developerOptionsOn()
				&& AdbPairingSetup.onWifi(this)) {
			AdbPairing.start(this, true);
			if (page == Page.SETUP_AGAIN) repairStarted = true;
		}
	}

	@Override
	protected void onStop() {
		AdbPairing.removeListener(stateListener);
		AdbPairing.removeCodeListener(codeListener);
		CarAppsFeature.removeListener(stateListener);
		if (networkListening) {
			networkListening = false;
			try {
				getSystemService(ConnectivityManager.class).unregisterNetworkCallback(networkListener);
			} catch (RuntimeException ex) {
				me.aap.utils.log.Log.e(ex, "Cannot stop watching the network");
			}
		}
		super.onStop();
	}

	/** Leaving the "not supported" page forgets the pick: once rooted, the setup asks again. Rotation keeps it. */
	@Override
	protected void onDestroy() {
		if (isFinishing() && (page != Page.USAGE) && (step() == SetupStep.NO_ROOT_UNSUPPORTED)) {
			store().removePref(PhoneAppsGuide.PREF_MODE);
		}
		super.onDestroy();
	}

	private static Channel channel() {
		return PhoneAppsGuide.channel(CarAppsFeature.state(), Build.VERSION.SDK_INT);
	}

	private PreferenceStore store() {
		return ((FermataApplication) getApplication()).getPreferenceStore();
	}

	/** A pairing on record keeps the setup without root, also while Set up again pairs anew. */
	private SetupStep step() {
		return PhoneAppsGuide.setupStep(CarAppsFeature.state(), CarAppsFeature.isAdbPaired(), Build.VERSION.SDK_INT,
				PhoneAppsGuide.mode(store()));
	}

	private void choose(Mode mode) {
		PhoneAppsGuide.choose(store(), mode, Build.VERSION.SDK_INT);
		postPairingIfNeeded();
		render();
	}

	/** Another way was asked for: the root question, not the one-button start again. */
	private void chooseAgain() {
		store().removePref(PhoneAppsGuide.PREF_MODE);
		advanced = true;
		render();
	}

	/** Set up again counts only the pairing made here; an earlier one may have its authorization revoked. */
	private boolean adbPaired() {
		if (page != Page.SETUP_AGAIN) return CarAppsFeature.isAdbPaired();
		return repairStarted && (AdbPairing.state() == AdbPairing.State.DONE) && CarAppsFeature.isAdbPaired();
	}

	private boolean developerOptionsOn() {
		return Settings.Global.getInt(getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1;
	}

	private void render() {
		codePanel.setVisibility(View.GONE); // only the code step shows it
		if (page == Page.USAGE) {
			renderUsage();
			return;
		}
		title.setText(R.string.car_apps_setup_title);
		sections.setVisibility(View.GONE);
		body.setVisibility(View.VISIBLE);
		secondary.setVisibility(View.GONE);
		switch (step()) {
			case CHOOSE -> renderChoice();
			case ROOT -> renderRoot();
			case ADB -> renderAdb();
			case NO_ROOT_UNSUPPORTED -> {
				steps.setVisibility(View.GONE);
				show(getString(R.string.car_apps_mode_no_root_unsupported), getString(android.R.string.ok), this::finish);
				showSecondary(R.string.car_apps_mode_change, this::chooseAgain);
			}
			case NONE -> {
				steps.setVisibility(View.GONE);
				show(getString(R.string.car_apps_status_unsupported), getString(android.R.string.ok), this::finish);
			}
		}
	}

	/**
	 * The first step: the user says how the phone runs Phone Apps; nothing is asked of the system yet. With no root
	 * seen, one button sets it up without root, and the root question waits behind Advanced (root may be hidden).
	 */
	private void renderChoice() {
		steps.setVisibility(View.GONE);
		if (!advanced && AdbPairingSetup.simpleChoice(CarAppsFeature.state(), Build.VERSION.SDK_INT)) {
			// Up front: debugging stays on, which apps may mind, how to undo it
			show(getString(R.string.car_apps_mode_this_phone_note) + "\n\n" + getString(R.string.car_apps_setup_debug_note),
					getString(R.string.car_apps_mode_this_phone), () -> choose(Mode.NO_ROOT));
			showSecondary(R.string.car_apps_mode_advanced, () -> {
				advanced = true;
				render();
			});
			return;
		}
		show(getString(R.string.car_apps_mode_question), getString(R.string.car_apps_mode_root), () -> choose(Mode.ROOT));
		showSecondary(R.string.car_apps_mode_no_root, () -> choose(Mode.NO_ROOT));
	}

	private void showSecondary(int label, Runnable action) {
		String text = getString(label);
		secondary.setEnabled(true);
		secondary.setText(text);
		secondary.setContentDescription(text);
		secondary.setOnClickListener(v -> action.run());
		secondary.setVisibility(View.VISIBLE);
	}

	private void renderRoot() {
		boolean granted = CarAppsFeature.usable(CarAppsFeature.state());
		AutomotiveConnectionState car = AutomotiveConnectionState.get();
		boolean connected = car.hasConnectionObservation()
				&& (car.state() != AutomotiveConnectionState.State.DISCONNECTED);
		// a server reported its capabilities: it has run on the car before
		boolean opened = (CarAppsFeature.capabilities() & CarAppsChecks.CAP_VD) != 0;
		showSteps(new int[]{R.string.car_apps_step_allow_root, R.string.car_apps_step_connect_car,
				R.string.car_apps_step_open_on_car}, PhoneAppsGuide.progress(granted, granted && connected, granted && opened));
		if (granted) {
			showDone(AdbPairing.Outcome.READY);
		} else {
			show(getString(R.string.car_apps_setup_root_note), getString(R.string.car_apps_grant_root), this::requestRoot);
			showSecondary(R.string.car_apps_mode_change, this::chooseAgain);
		}
	}

	private void requestRoot() {
		CarAppsFeature.Backend b = CarAppsFeature.backend();
		if (b == null) return;
		primary.setEnabled(false); // one su prompt at a time
		secondary.setEnabled(false);
		b.requestRoot().onCompletion((granted, err) -> runOnUiThread(() -> {
			if (!Boolean.TRUE.equals(granted) && !isFinishing()) {
				Toast.makeText(this, R.string.car_apps_grant_root_blocked, Toast.LENGTH_LONG).show();
			}
			render();
		}));
	}

	private void renderAdb() {
		AdbPairing.State state = AdbPairing.state();
		boolean paired = adbPaired();
		boolean dev = developerOptionsOn();
		// Paired is recorded before the grant runs: until the outcome is known it is not "Done" yet
		boolean starting = (state == AdbPairing.State.STARTING) || (paired && (state == AdbPairing.State.WORKING));
		boolean typed = (state == AdbPairing.State.WORKING) || starting || (state == AdbPairing.State.WRONG_CODE)
				|| (state == AdbPairing.State.FAILED);
		// A pairing under way keeps its screen when the network blinks; one that failed without Wi-Fi asks for Wi-Fi
		boolean wifi = typed && (state != AdbPairing.State.WRONG_CODE) && (state != AdbPairing.State.FAILED)
				|| AdbPairingSetup.onWifi(this);
		typed &= wifi;
		boolean wireless = wifi && AdbPairingSetup.wirelessDebuggingOn(this);
		showSteps(new int[]{R.string.car_apps_step_dev_options, R.string.car_apps_step_wireless_debugging,
						R.string.car_apps_step_pair_dialog, R.string.car_apps_step_type_code},
				PhoneAppsGuide.progress(dev, wireless || typed, typed, paired && !starting));
		if (state == AdbPairing.State.CHECKING) {
			show(getString(R.string.car_apps_setup_checking), null, null);
		} else if (starting) {
			show(getString(R.string.car_apps_setup_starting), null, null);
		} else if (paired) {
			// The outcome of a setup finished here; a pairing from before is simply done
			showDone((AdbPairing.state() == AdbPairing.State.DONE) ? AdbPairing.outcome() : AdbPairing.Outcome.READY);
		} else if (!dev) {
			show(getString(R.string.car_apps_setup_dev_off), getString(R.string.car_apps_setup_open_about),
					() -> XfSettingsLinks.openBuildNumber(this));
		} else if (!wifi) {
			show(getString(R.string.car_apps_setup_wifi_first), getString(R.string.car_apps_setup_open_wifi),
					() -> AdbPairingSetup.openWifi(this));
		} else {
			// The code: waiting for it, pairing, after a wrong one or a failure, also with notifications off (the field
			// here takes it). Wireless debugging opens next to this screen where it fits, so the code can be typed here.
			boolean working = (state == AdbPairing.State.WORKING);
			String note = getString(R.string.car_apps_setup_allow_network) + "\n\n" + getString(R.string.car_apps_setup_adb_note)
					+ "\n\n" + getString(R.string.car_apps_setup_debug_note);
			show(note, working ? null : getString(R.string.car_apps_setup_open_dev),
					working ? null : () -> AdbPairingSetup.openWirelessDebugging(this));
			showCodePanel(state);
		}
		if (!paired && !AdbPairing.busy()) showSecondary(R.string.car_apps_mode_change, this::chooseAgain);
	}

	/** The code field with the pairing's progress and result under it; a new wrong code empties it for the next one. */
	private void showCodePanel(AdbPairing.State state) {
		codePanel.setVisibility(View.VISIBLE);
		codeHint.setText(AdbPairingSetup.beside(this) ? R.string.car_apps_setup_code_hint_beside
				: R.string.car_apps_setup_code_hint);
		boolean working = (state == AdbPairing.State.WORKING);
		if (state != codeState) {
			codeState = state;
			if (state == AdbPairing.State.WRONG_CODE) {
				filling = true;
				try {
					codeField.setText("");
				} finally {
					filling = false;
				}
				codeField.requestFocus();
			}
		}
		codeField.setEnabled(!working);
		pairButton.setEnabled(!working && AdbPairing.validCode(codeField.getText().toString()));
		int status = working ? R.string.car_apps_setup_working
				: (state == AdbPairing.State.WRONG_CODE) ? R.string.car_apps_setup_wrong_code
				: (state == AdbPairing.State.FAILED) ? R.string.car_apps_setup_failed : 0;
		if (status != 0) codeStatus.setText(status);
		if (!working && !AdbPairing.notificationsOn(this)) {
			// Only the fallback needs them; Android 13+: the system dialog first, its settings page once it no longer asks
			boolean ask = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
					&& XfSettingsLinks.canAsk(this, Manifest.permission.POST_NOTIFICATIONS);
			String notif = getString(R.string.car_apps_setup_notif_off);
			codeStatus.setText((status == 0) ? notif : getString(status) + "\n\n" + notif);
			status = -1;
			String label = getString(ask ? R.string.xf_link_allow_notif : R.string.car_apps_setup_open_notif);
			notifButton.setText(label);
			notifButton.setContentDescription(label);
			notifButton.setOnClickListener(v -> XfSettingsLinks.allowNotifications(this, REQUEST_NOTIFICATIONS));
			notifButton.setVisibility(View.VISIBLE);
		} else {
			notifButton.setVisibility(View.GONE);
		}
		codeStatus.setVisibility((status == 0) ? View.GONE : View.VISIBLE);
	}

	/** Done says how it ended; without the grant, the way to Wireless debugging is offered next to How to use. */
	private void showDone(AdbPairing.Outcome outcome) {
		show(getString(AdbPairing.doneText(outcome)), getString(R.string.car_apps_settings_how_to), () -> {
			page = Page.USAGE;
			render();
		});
		if (outcome == AdbPairing.Outcome.NO_GRANT) {
			showSecondary(R.string.car_apps_setup_open_dev, () -> XfSettingsLinks.openWirelessDebugging(this));
		}
	}

	private void renderUsage() {
		title.setText(R.string.car_apps_guide_title);
		steps.setVisibility(View.GONE);
		body.setVisibility(View.GONE);
		secondary.setVisibility(View.GONE);
		if (sections.getChildCount() == 0) {
			int[] s = usageSections(channel(), Build.VERSION.SDK_INT);
			float dp = getResources().getDisplayMetrics().density;
			for (int i = 0; i < s.length; i += 2) {
				TextView heading = new TextView(this);
				heading.setText(s[i]);
				heading.setTextSize(18f);
				heading.setTypeface(Typeface.DEFAULT_BOLD);
				heading.setAccessibilityHeading(true);
				heading.setPadding(0, Math.round(16 * dp), 0, Math.round(4 * dp));
				sections.addView(heading);
				TextView text = new TextView(this);
				text.setText(s[i + 1]);
				text.setTextSize(16f);
				sections.addView(text);
			}
			sections.setPadding(0, 0, 0, Math.round(24 * dp));
		}
		sections.setVisibility(View.VISIBLE);
		show(null, getString(R.string.car_apps_guide_got_it), this::finish);
	}

	/** Each step says whether it is done, the one to do now, or still to come, also to TalkBack. */
	private void showSteps(int[] labels, StepState[] states) {
		steps.setVisibility(View.VISIBLE);
		steps.removeAllViews();
		float dp = getResources().getDisplayMetrics().density;
		for (int i = 0; i < labels.length; i++) {
			String label = getString(labels[i]);
			TextView row = new TextView(this);
			row.setTextSize(16f);
			row.setPadding(0, Math.round(6 * dp), 0, Math.round(6 * dp));
			switch (states[i]) {
				case DONE -> {
					row.setText("✓  " + label);
					row.setContentDescription(getString(R.string.car_apps_step_done, label));
				}
				case CURRENT -> {
					row.setText("▶  " + label);
					row.setTypeface(Typeface.DEFAULT_BOLD);
					row.setContentDescription(getString(R.string.car_apps_step_current, label));
				}
				case TODO -> {
					row.setText("○  " + label);
					row.setContentDescription(getString(R.string.car_apps_step_todo, label));
				}
			}
			steps.addView(row);
		}
	}

	/** A null label hides the button while the work runs: nothing can be pressed twice. */
	private void show(String text, String label, Runnable action) {
		if (text != null) body.setText(text);
		primary.setEnabled(true);
		primary.setVisibility((label == null) ? View.GONE : View.VISIBLE);
		primary.setText(label);
		primary.setContentDescription(label);
		primary.setOnClickListener((action == null) ? null : v -> action.run());
	}

	/** The notifications answer: allowed, the pairing notification is posted at once (it replaces any earlier one). */
	@Override
	public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
		super.onRequestPermissionsResult(code, permissions, results);
		if (code != REQUEST_NOTIFICATIONS) return;
		postPairingIfNeeded();
		render();
	}
}
