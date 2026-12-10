package me.app.fermatax.auto.projui;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.BatteryManager;
import android.os.Build;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextClock;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

import me.aap.fermata.projection.CarLinkState;
import me.aap.fermata.ui.carapps.PhoneAppsStatus;
import me.aap.fermata.xf.XfCallState;
import me.aap.fermata.xf.XfNotifState;
import me.app.fermatax.auto.carapps.CarDisplayClient;
import me.app.fermatax.auto.carapps.XfPhoneSound;

import static me.app.fermatax.auto.projui.XfProjDashboardViews.*;

/**
 * The car screen's dashboard, after the dashboard mockup (docs/proto/dashboard-ideas.html, sizes in dp):
 * <ul>
 * <li>header: clock over a status line (link, car sound, phone battery), the audio delay chip, the
 * day / night button and the settings button;</li>
 * <li>two hero cards (YouTube with its mini player, Web), 262 dp high; on screens at most 560 dp high
 * (compact) 150 dp, with tighter spacing, so the tile row shows without scrolling;</li>
 * <li>below: the tiles with Continue watching under them, and the navigation card over the weather:
 * stacked under 1000 dp wide, beside the tiles from there, and in two columns of their own (three in
 * all) from 1100 dp on a 1920 px wide screen. The rest scrolls, with a "scroll" fade at the bottom.</li>
 * </ul>
 */
@SuppressLint("ViewConstructor")
public final class XfProjDashboard extends FrameLayout {
	/** App tiles (dp): wide enough for a 16 sp label. */
	private static final int TILE_W = 104, TILE_H = 96, TILE_GAP = 8;
	/** Delay chip: 10 ms a tap, 50 ms a repeat while held; folds after 5 s untouched. */
	private static final int STEP_MS = 10, REPEAT_STEP_MS = 50;
	private static final long REPEAT_EVERY_MS = 150, CHIP_IDLE_MS = 5000;
	/** Mockup breakpoints: compact up to 560 dp high, stacked under 1000 dp wide, three columns from 1100 dp and ~1920 px. */
	static final int COMPACT_MAX_H = 560, NARROW_W = 1000, WIDE_W = 1100, WIDE_PX = 1900;
	/** Helper states for the status line's dot. */
	static final int HELPER_HIDDEN = 0, HELPER_OK = 1, HELPER_WAIT = 2, HELPER_FAILED = 3;
	/** What the night palette changes on a view (see {@link #style}). */
	private static final int ROLE_TEXT = 0, ROLE_MUTED = 1, ROLE_STATUS = 2, ROLE_SYNC = 3, ROLE_PHONES = 4,
			ROLE_FILTER = 5, ROLE_TILE = 6, ROLE_TILE_CURRENT = 7, ROLE_CTL = 8, ROLE_CUTOUT = 9;
	/** The day / night button's choice, until the car's own signal changes (process-wide, like the car link). */
	@Nullable private static Boolean nightOverride, overrideCar;

	private final XfProjHost host;
	private final ScrollView scroll;
	private final LinearLayout body, header, launchers, bottom, leftCol, groups, statusArea, side;
	private final Hero resume;
	private final ImageView gear, moon, mic;
	private final TextView resumeTitle;
	private final XfProjWeatherTile weather;
	private final XfProjNavCard navCard;
	private final XfProjContinueRow continueRow;
	private final FrameLayout continueSlot;
	private final XfProjMiniPlayer miniPlayer;
	private final FrameLayout fold;
	private boolean foldOn;
	/** The heroes' height last set while measuring (-1: not yet). */
	private int heroPx = -1;
	private boolean weatherPending;
	private final Tiles phones;
	private final View youtubeTile, webTile;
	/** Built once in the constructor: their press animator follows the reduce-motion setting on refresh. */
	private final List<View> pressables = new ArrayList<>();
	private final List<Hero> heroes = new ArrayList<>();
	/** Views the night palette restyles, with their role (weak: phone tiles are rebuilt). */
	private final Map<View, Integer> roles = new WeakHashMap<>();
	/** §4.5: what each card or tile looks like, for a later shared-element expand into the player. */
	private final Map<View, Supplier<Drawable>> artworks = new WeakHashMap<>();
	@Nullable private WeakReference<View> lastTapped;
	@Nullable private String phonesKey;
	private boolean pressReduced;

	// Status line: link · car sound · phone battery.
	private final TextView link, helperText, battery;
	private final LinearLayout linkItem, helper, batteryItem;
	private final View linkDot, helperDot;
	private final BatteryIcon batteryIcon;
	private int batteryPct = -1;

	// The delay chip.
	private final LinearLayout chip, chipBody;
	private final TextView chipLabel, profile, value, minus, plus, done;
	private boolean chipOpen;
	@Nullable private View repeating;
	private int repeatSign;

	// Unread / missed-call badges on the phone app tiles.
	private static final class Badge {
		final String pkg;
		final CharSequence label;
		final View tile;
		final TextView bubble;
		final PingDot dot;

		Badge(String pkg, CharSequence label, View tile, TextView bubble, PingDot dot) {
			this.pkg = pkg;
			this.label = label;
			this.tile = tile;
			this.bubble = bubble;
			this.dot = dot;
		}
	}

	private final Map<String, Badge> badges = new HashMap<>();
	@Nullable private String dialer;
	private boolean night;

	public XfProjDashboard(Context c, XfProjHost host) {
		super(c);
		this.host = host;
		setBackground(ambient(c, false));
		setClickable(true);
		scroll = new ScrollView(c);
		scroll.setVerticalScrollBarEnabled(false);
		addView(scroll, new LayoutParams(FULL, FULL));
		body = column(c);
		body.setPadding(d(24), d(16), d(24), d(14));
		scroll.addView(body);

		// Header: clock over the status line · audio delay chip · day / night · settings.
		header = new LinearLayout(c);
		header.setGravity(Gravity.CENTER_VERTICAL);
		header.setMinimumHeight(d(64));
		body.addView(header, FULL, WRAP);
		LinearLayout hello = column(c);
		header.addView(hello, WRAP, WRAP);
		TextClock clock = new TextClock(c);
		// The phone's 12/24-hour choice (TextClock picks the pattern by DateFormat.is24HourFormat).
		clock.setFormat12Hour("h:mm");
		clock.setFormat24Hour("HH:mm");
		clock.setTextSize(23);
		clock.setTypeface(Typeface.DEFAULT_BOLD);
		clock.setIncludeFontPadding(false);
		register(clock, ROLE_TEXT);
		hello.addView(clock, WRAP, WRAP);
		// Small facts under the clock: how the phone is linked, the car sound helper, the phone's battery.
		LinearLayout statusLine = new LinearLayout(c);
		statusLine.setGravity(Gravity.CENTER_VERTICAL);
		LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(WRAP, WRAP);
		slp.topMargin = d(3);
		// WRAP: a match-parent child doesn't count towards a wrap-content column's width (it'd be cut to the clock's).
		hello.addView(statusLine, slp);
		link = statusText(c);
		linkItem = dotLabel(c, link, LIVE, 7, 6);
		linkDot = linkItem.getChildAt(0);
		statusLine.addView(linkItem, WRAP, WRAP);
		helperText = statusText(c);
		helper = dotLabel(c, helperText, LIVE, 7, 6);
		helperDot = helper.getChildAt(0);
		statusLine.addView(helper, WRAP, WRAP);
		battery = statusText(c);
		batteryItem = new LinearLayout(c);
		batteryItem.setGravity(Gravity.CENTER_VERTICAL);
		ImageView batteryView = new ImageView(c);
		batteryIcon = new BatteryIcon(STATUS);
		batteryView.setImageDrawable(batteryIcon);
		LinearLayout.LayoutParams bip = new LinearLayout.LayoutParams(d(22), d(12));
		bip.rightMargin = d(6);
		batteryItem.addView(batteryView, bip);
		batteryItem.addView(battery, WRAP, WRAP);
		statusLine.addView(batteryItem, WRAP, WRAP);

		// Audio delay chip: "Audio delay +466 ms ⇕"; tap opens [USB] (−) 466 ms (+) (✓).
		chip = new LinearLayout(c);
		chip.setGravity(Gravity.CENTER_VERTICAL);
		chipBody = new LinearLayout(c);
		chipBody.setGravity(Gravity.CENTER_VERTICAL);
		chipBody.setPadding(d(16), 0, d(14), 0);
		chipBody.setFocusable(true);
		feedback(chipBody, 24);
		chipBody.setOnClickListener(v -> setChipOpen(true));
		View chipDot = new View(c);
		GradientDrawable grey = new GradientDrawable();
		grey.setShape(GradientDrawable.OVAL);
		grey.setColor(DASH_MUTED);
		chipDot.setBackground(grey);
		LinearLayout.LayoutParams cdp = new LinearLayout.LayoutParams(d(8), d(8));
		cdp.rightMargin = d(10);
		chipBody.addView(chipDot, cdp);
		chipLabel = text(c, "", 15.5f, TEXT);
		chipLabel.setSingleLine();
		register(chipLabel, ROLE_TEXT);
		chipBody.addView(chipLabel, WRAP, WRAP);
		ImageView tune = new ImageView(c);
		tune.setImageDrawable(new LineIcon(TUNE, 0xffcbd5e1));
		LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(d(18), d(18));
		tp.leftMargin = d(8);
		chipBody.addView(tune, tp);
		chip.addView(chipBody, WRAP, d(48));
		profile = text(c, "", 12, 0xff9ff0c9);
		profile.setTypeface(Typeface.DEFAULT_BOLD);
		profile.setLetterSpacing(.1f);
		profile.setGravity(Gravity.CENTER);
		profile.setPadding(d(11), 0, d(11), 0);
		profile.setBackground(shape(c, 0x1f3ee6a0, 15, 0x553ee6a0));
		LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(WRAP, d(30));
		pp.leftMargin = d(8);
		chip.addView(profile, pp);
		minus = chipButton(c, "−", 0x14ffffff, TEXT, "Less audio delay");
		stepper(minus, -1);
		chip.addView(minus, d(48), d(48));
		value = text(c, "", T_BODY, TEXT);
		value.setTypeface(Typeface.DEFAULT_BOLD);
		value.setGravity(Gravity.CENTER);
		value.setMinWidth(d(78));
		value.setFontFeatureSettings("tnum");
		chip.addView(value, WRAP, d(48));
		plus = chipButton(c, "+", 0x14ffffff, TEXT, "More audio delay");
		stepper(plus, 1);
		chip.addView(plus, d(48), d(48));
		done = chipButton(c, "✓", LIVE, 0xff06261a, "Done");
		done.setTextSize(T_BODY);
		done.setTypeface(Typeface.DEFAULT_BOLD);
		done.setOnClickListener(v -> setChipOpen(false));
		chip.addView(done, d(48), d(48));
		// The chip shrinks (and goes on a narrow screen) before the fixed-size buttons do.
		statusArea = new LinearLayout(c);
		statusArea.setGravity(Gravity.CENTER_VERTICAL);
		statusArea.setPadding(d(16), 0, 0, 0);
		header.addView(statusArea, new LinearLayout.LayoutParams(0, WRAP, 1));
		statusArea.addView(chip, WRAP, WRAP);
		// The voice assistant, as the car's voice key ("Where to?" with the assistant Off).
		mic = control(header, new LineIcon(MIC, 0xffe6ebf2), 52, "Voice assistant", host::startVoiceAssistant);
		moon = control(header, new LineIcon(MOON, 0xffe6ebf2), 52, "Switch to night colours", this::toggleNight);
		gear = control(header, new XfProjMenuIcon("settings", 0xffe6ebf2), 64, "Settings",
				() -> host.showSettings(null));

		launchers = new LinearLayout(c);
		body.addView(launchers, spaced(16));
		Hero youtube = hero(text(c, "YouTube", T_DISPLAY, TEXT), "Videos with synced sound", false, false, this::youtubeHeroTap);
		launchers.addView(youtube);
		launchers.addView(hero(text(c, "Web", T_DISPLAY, TEXT), "Video sites with synced sound", true, false, host::openWeb));
		// Something playing: the YouTube card becomes its mini player (title, play/pause, ±10 s, progress).
		miniPlayer = new XfProjMiniPlayer(c, host);
		youtube.setPlayer(miniPlayer);
		resumeTitle = text(c, "", T_DISPLAY, TEXT);
		resume = hero(resumeTitle, null, false, true, null);
		LinearLayout.LayoutParams rlp = spaced(16);
		rlp.height = d(262);
		body.addView(resume, rlp);
		resume.setVisibility(GONE);

		// Below the heroes: the tiles with Continue watching under them, and the nav card and weather.
		bottom = new LinearLayout(c);
		bottom.setBaselineAligned(false);
		body.addView(bottom, spaced(16));
		leftCol = column(c);
		bottom.addView(leftCol, FULL, WRAP);
		groups = new LinearLayout(c);
		groups.setClipChildren(false);
		leftCol.addView(groups, FULL, WRAP);
		Tiles sync = section("Play here · sound synced", ROLE_SYNC);
		phones = section("Phone apps · open beside", ROLE_PHONES);
		// d9f186: with a video loaded the tile goes back to it as it is (fullscreen), not to YouTube's home.
		youtubeTile = tile(sync, "YouTube", "youtube", null, null, this::youtubeHeroTap);
		webTile = tile(sync, "Web", "web", null, null, host::openWeb);
		tile(sync, "History", "history", null, null, host::openYoutubeHistory);
		tile(sync, "Bookmarks", "bookmarks", null, null, host::openWebBookmarks);
		youtubeTile.setVisibility(GONE);
		webTile.setVisibility(GONE);
		continueSlot = new FrameLayout(c);
		continueRow = new XfProjContinueRow(c, host);
		continueSlot.addView(continueRow, new LayoutParams(FULL, WRAP));
		leftCol.addView(continueSlot, spaced(18));
		side = column(c);
		navCard = new XfProjNavCard(c, host);
		register(navCard, ROLE_FILTER);
		side.addView(navCard, FULL, WRAP);
		weather = new XfProjWeatherTile(c);
		side.addView(weather, FULL, WRAP);
		bottom.addView(side, FULL, WRAP);

		// More below the fold: a dark fade and "scroll" at the bottom edge (touches go through).
		fold = new FrameLayout(c);
		fold.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0, 0xa8000000}));
		fold.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
		fold.setAlpha(0f);
		TextView more = text(c, "Scroll", 11, 0xa0ffffff);
		more.setTypeface(Typeface.DEFAULT_BOLD);
		more.setLetterSpacing(.14f);
		more.setAllCaps(true);
		LayoutParams mp = new LayoutParams(WRAP, WRAP, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
		mp.bottomMargin = d(8);
		fold.addView(more, mp);
		addView(fold, new LayoutParams(FULL, d(56), Gravity.BOTTOM));
		scroll.setOnScrollChangeListener((v, x, y, ox, oy) -> updateFold());

		pressReduced = XfMotion.reduced(c);
		setChipOpen(false);
		refresh();
	}

	private int d(float n) { return dp(getContext(), n); }

	private LinearLayout.LayoutParams spaced(int margin) {
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(FULL, WRAP);
		lp.topMargin = d(margin);
		return lp;
	}

	private TextView statusText(Context c) {
		TextView t = text(c, "", 13.5f, STATUS);
		t.setSingleLine();
		register(t, ROLE_STATUS);
		return t;
	}

	/** A round header button (mockup .ctl: 64 dp, or 52 for .ctl.sm) with a 28 dp icon. */
	private ImageView control(LinearLayout header, Drawable icon, int size, String label, Runnable action) {
		ImageView image = new ImageView(getContext());
		image.setImageDrawable(icon);
		int p = d((size - 28) / 2f);
		image.setPadding(p, p, p, p);
		GradientDrawable bg = new GradientDrawable();
		bg.setShape(GradientDrawable.OVAL);
		image.setBackground(bg);
		register(image, ROLE_CTL);
		feedback(image, size / 2);
		image.setContentDescription(label);
		image.setFocusable(true);
		image.setOnClickListener(v -> action.run());
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(d(size), d(size));
		lp.leftMargin = d(16);
		header.addView(image, lp);
		return image;
	}

	/** Sets a header button's size (and its icon's 28 dp) only when it changes: called while measuring. */
	private void sizeControl(ImageView v, int size) {
		ViewGroup.LayoutParams lp = v.getLayoutParams();
		if (lp.width == d(size)) return;
		lp.width = lp.height = d(size);
		int p = d((size - 28) / 2f);
		v.setPadding(p, p, p, p);
	}

	/** Ripple, .97 press scale (§4.8) and the focus ring's radius. */
	private void feedback(View view, int radius) {
		pressable(view, radius);
		pressables.add(view);
	}

	// ------------------------------------------------------------------ night palette

	private void register(View v, int role) {
		roles.put(v, role);
		style(v, role);
	}

	/** Applies the day or night palette to one view, by its role. */
	private void style(View v, int role) {
		boolean n = night;
		switch (role) {
			case ROLE_TEXT:
				((TextView) v).setTextColor(n ? NIGHT_TEXT : TEXT);
				break;
			case ROLE_MUTED:
				((TextView) v).setTextColor(n ? NIGHT_MUTED : DASH_MUTED);
				break;
			case ROLE_STATUS:
				((TextView) v).setTextColor(n ? NIGHT_STATUS : STATUS);
				break;
			case ROLE_SYNC:
			case ROLE_PHONES: {
				int color = role == ROLE_SYNC ? (n ? NIGHT_SYNC_LABEL : ORANGE_SOFT) : (n ? NIGHT_PHONE_LABEL : BLUE_SOFT);
				LinearLayout row = (LinearLayout) v;
				((GradientDrawable) row.getChildAt(0).getBackground()).setColor(color);
				((TextView) row.getChildAt(1)).setTextColor(color);
				break;
			}
			case ROLE_FILTER:
				nightFilter(v, n);
				break;
			case ROLE_TILE:
			case ROLE_TILE_CURRENT: {
				GradientDrawable g = (GradientDrawable) v.getBackground();
				g.setColor(n ? NIGHT_GLASS : DASH_GLASS);
				g.setStroke(d(1), role == ROLE_TILE_CURRENT ? BLUE_SOFT : n ? NIGHT_LINE : BORDER);
				break;
			}
			case ROLE_CTL: {
				GradientDrawable g = (GradientDrawable) v.getBackground();
				g.setColor(n ? 0x08ffffff : DASH_GLASS);
				g.setStroke(d(1), n ? NIGHT_LINE : BORDER);
				break;
			}
			case ROLE_CUTOUT:
				((GradientDrawable) v.getBackground()).setStroke(d(2), n ? NIGHT_BG : DASH_BG);
				break;
			default:
				break;
		}
	}

	/** The day / night button: the other palette now, until the car's own day / night signal changes. */
	private void toggleNight() {
		nightOverride = !night;
		overrideCar = CarLinkState.nightMode();
		applyNight();
	}

	/** Settings' Colours changed: the day / night button's choice gives way to it. */
	static void clearNightOverride() {
		nightOverride = null;
	}

	/**
	 * The day / night button's choice, else Settings' Colours when Day or Night, else (Auto) the car's night signal,
	 * else the phone's own night look.
	 */
	private boolean isNight() {
		Boolean car = CarLinkState.nightMode();
		Boolean chosen = nightOverride;
		if (chosen != null) {
			if (Objects.equals(car, overrideCar)) return chosen;
			nightOverride = null;
		}
		String colours = host.prefs().getString(XfProjHost.PREF_COLOURS, XfProjHost.COLOURS_AUTO);
		if (XfProjHost.COLOURS_DAY.equals(colours)) return false;
		if (XfProjHost.COLOURS_NIGHT.equals(colours)) return true;
		if (car != null) return car;
		try {
			return me.aap.fermata.ui.activity.MainActivityPrefs.get().isGlassNightMode();
		} catch (Throwable unavailable) {
			return false;
		}
	}

	private void applyNight() {
		boolean n = isNight();
		if (n == night) return;
		night = n;
		setBackground(ambient(getContext(), n));
		for (Map.Entry<View, Integer> e : new ArrayList<>(roles.entrySet())) style(e.getKey(), e.getValue());
		weather.setNight(n);
		moon.setImageDrawable(new LineIcon(n ? SUN : MOON, 0xffe6ebf2));
		moon.setContentDescription(n ? "Switch to day colours" : "Switch to night colours");
		showChip();
		refreshStatus();
		refreshBadges();
	}

	// ------------------------------------------------------------------ delay chip

	/** The delay as the chip shows it: "+466 ms", "0 ms", "−120 ms" (a real minus sign). */
	public static String delayLabel(int ms) {
		return ms < 0 ? "−" + (-(long) ms) + " ms" : ms == 0 ? "0 ms" : "+" + ms + " ms";
	}

	/** A 48 dp touch target drawing a 32 dp disc (mockup .pm), its label centred. */
	private TextView chipButton(Context c, String label, int fill, int color, String description) {
		TextView b = text(c, label, 20, color);
		b.setGravity(Gravity.CENTER);
		b.setIncludeFontPadding(false);
		GradientDrawable disc = new GradientDrawable();
		disc.setShape(GradientDrawable.OVAL);
		disc.setColor(fill);
		b.setBackground(new InsetDrawable(disc, d(8)));
		b.setContentDescription(description);
		b.setFocusable(true);
		feedback(b, 24);
		return b;
	}

	private void stepper(TextView b, int sign) {
		b.setOnClickListener(v -> step(sign * STEP_MS));
		// Held: 50 ms steps while it stays pressed (touch or the rotary's centre key).
		b.setOnLongClickListener(v -> {
			repeating = v;
			repeatSign = sign;
			removeCallbacks(repeat);
			step(sign * REPEAT_STEP_MS);
			postDelayed(repeat, REPEAT_EVERY_MS);
			return true;
		});
		// Held, the chip stays open; let go: stop at once (not one more step on the next tick).
		b.setOnTouchListener((v, e) -> {
			int a = e.getActionMasked();
			if (a == MotionEvent.ACTION_DOWN) holdChip(true);
			else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) holdChip(false);
			return false;
		});
		b.setOnKeyListener((v, code, e) -> {
			if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
					|| code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
				if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) holdChip(true);
				else if (e.getAction() == KeyEvent.ACTION_UP) holdChip(false);
			}
			return false;
		});
	}

	/** A (−) or (+) pressed: the chip doesn't fold under the finger; released: the repeat stops, the idle timer restarts. */
	private void holdChip(boolean down) {
		removeCallbacks(foldChip);
		if (down) return;
		stopRepeat();
		if (chipOpen) postDelayed(foldChip, CHIP_IDLE_MS);
	}

	private void stopRepeat() {
		removeCallbacks(repeat);
		repeating = null;
	}

	private final Runnable repeat = new Runnable() {
		@Override
		public void run() {
			View v = repeating;
			if (v == null || !v.isPressed() || !chipOpen || !isAttachedToWindow()) {
				repeating = null;
				return;
			}
			step(repeatSign * REPEAT_STEP_MS);
			postDelayed(this, REPEAT_EVERY_MS);
		}
	};

	private final Runnable foldChip = () -> setChipOpen(false);

	private void step(int deltaMs) {
		host.adjustSync(deltaMs);
		showChip();
		removeCallbacks(foldChip);
		postDelayed(foldChip, CHIP_IDLE_MS);
	}

	private void setChipOpen(boolean open) {
		boolean focused = chip.hasFocus();
		chipOpen = open;
		removeCallbacks(foldChip);
		if (!open) stopRepeat();
		chipBody.setVisibility(open ? GONE : VISIBLE);
		for (View v : new View[]{minus, value, plus, done}) v.setVisibility(open ? VISIBLE : GONE);
		showChip();
		// Focus stays in the chip: on (−) when it opens, on the chip when it folds.
		if (focused || open) (open ? minus : chipBody).requestFocus();
		if (open) postDelayed(foldChip, CHIP_IDLE_MS);
	}

	private void showChip() {
		String delay = host.syncLabel();
		if (delay == null) {
			chip.setVisibility(GONE);
			return;
		}
		chip.setVisibility(VISIBLE);
		Context c = getContext();
		String via = host.syncProfile();
		chipLabel.setText("Audio delay " + delay);
		value.setText(delay.startsWith("+") ? delay.substring(1) : delay);
		profile.setText(via == null ? "" : via.toUpperCase(java.util.Locale.ROOT));
		profile.setVisibility(chipOpen && via != null ? VISIBLE : GONE);
		chip.setPadding(0, 0, 0, 0);
		if (chipOpen) {
			// Mockup .chip.ed: dark fill, green hairline and a 4 dp green halo around the 40 dp chip.
			chip.setBackground(new LayerDrawable(new Drawable[]{shape(c, 0x143ee6a0, 24, 0),
					new InsetDrawable(shape(c, 0xff141a24, 20, 0x553ee6a0), d(4))}));
		} else {
			chip.setBackground(new InsetDrawable(shape(c, night ? 0x08ffffff : 0x12ffffff, 20, night ? NIGHT_LINE : BORDER),
					0, d(4), 0, d(4)));
		}
		String spoken = "Audio delay " + delay + (via == null ? "" : ", " + via);
		chipBody.setContentDescription(spoken + ". Tap to adjust");
		value.setContentDescription(spoken);
	}

	// ------------------------------------------------------------------ cards and tiles

	private Hero hero(TextView title, String sub, boolean web, boolean continued, Runnable action) {
		Context c = getContext();
		Hero card = new Hero(c);
		heroes.add(card);
		register(card, ROLE_FILTER);
		card.setBackground(shape(c, CARD, R_CARD, 0));
		card.setClipToOutline(true);
		feedback(card, R_CARD);
		View art = new View(c);
		art.setBackground(artwork(c, web));
		card.addView(art, FULL, FULL);
		artworks.put(card, () -> artwork(c, web));
		card.badgeText = eyebrow(c, continued ? "Continue watching" : "Play here", TEXT);
		LinearLayout badge = dotLabel(c, card.badgeText, ORANGE);
		badge.setPadding(d(12), 0, d(14), 0);
		badge.setBackground(shape(c, 0x6607090d, 16, 0x14ffffff));
		LayoutParams bp = new LayoutParams(WRAP, d(32), Gravity.TOP | Gravity.LEFT);
		bp.setMargins(d(16), d(14), 0, 0);
		card.addView(badge, bp);
		card.badge = badge;
		FrameLayout ring = new FrameLayout(c);
		GradientDrawable halo = new GradientDrawable();
		halo.setShape(GradientDrawable.OVAL);
		halo.setColor(0x36ffffff);
		ring.setBackground(halo);
		LayoutParams rp = new LayoutParams(d(80), d(80), Gravity.RIGHT | Gravity.CENTER_VERTICAL);
		rp.rightMargin = d(20);
		card.addView(ring, rp);
		card.ring = ring;
		ImageView play = glyph(c, web ? "web" : "play", BG, 18);
		GradientDrawable disc = new GradientDrawable();
		disc.setShape(GradientDrawable.OVAL);
		disc.setColor(0xffffffff);
		play.setBackground(disc);
		ring.addView(play, new LayoutParams(d(66), d(66), Gravity.CENTER));
		card.play = play;
		LinearLayout info = column(c);
		LayoutParams ip = new LayoutParams(FULL, WRAP, Gravity.BOTTOM);
		ip.setMargins(d(22), 0, d(120), d(20));
		card.addView(info, ip);
		card.info = info;
		title.setTypeface(Typeface.DEFAULT_BOLD);
		title.setMaxLines(2);
		title.setIncludeFontPadding(false);
		info.addView(title);
		card.title = title;
		// Continue watching: no position is known, so no progress track (an empty one reads as 0 %).
		if (!continued) {
			card.sub = text(c, sub, 16.5f, 0xffeef1f6);
			card.sub.setSingleLine();
			info.addView(card.sub, spaced(4));
		}
		if (action != null) bind(card, null, action);
		return card;
	}

	/**
	 * A hero card. With a mini player in it that shows (something plays), the card's own badge, title
	 * and play disc step aside for it; a tap outside the player's buttons still opens the program.
	 */
	private static final class Hero extends FrameLayout {
		View badge, info, play;
		TextView badgeText, title;
		@Nullable TextView sub;
		FrameLayout ring;
		@Nullable View player;
		@Nullable private Boolean small;

		Hero(Context c) {
			super(c);
		}

		void setPlayer(View player) {
			this.player = player;
			addView(player, new LayoutParams(FULL, FULL));
		}

		/** Mockup .compact .hero (short screens, also the stacked pair): smaller badge, disc and title. */
		void style(boolean compact) {
			if (small != null && small == compact) return;
			small = compact;
			Context c = getContext();
			LayoutParams bp = (LayoutParams) badge.getLayoutParams();
			bp.height = dp(c, compact ? 28 : 32);
			bp.topMargin = dp(c, compact ? 12 : 14);
			badgeText.setTextSize(compact ? 12 : T_EYEBROW);
			LayoutParams rp = (LayoutParams) ring.getLayoutParams();
			rp.width = rp.height = dp(c, compact ? 62 : 80);
			rp.rightMargin = dp(c, compact ? 16 : 20);
			ViewGroup.LayoutParams pp = play.getLayoutParams();
			pp.width = pp.height = dp(c, compact ? 50 : 66);
			int p = dp(c, compact ? 13 : 18);
			play.setPadding(p, p, p, p);
			LayoutParams ip = (LayoutParams) info.getLayoutParams();
			ip.setMargins(dp(c, compact ? 18 : 22), 0, dp(c, compact ? 96 : 120), dp(c, compact ? 14 : 20));
			title.setTextSize(compact ? 25 : T_DISPLAY);
			if (sub != null) {
				sub.setTextSize(compact ? 14 : 16.5f);
				((LinearLayout.LayoutParams) sub.getLayoutParams()).topMargin = dp(c, compact ? 2 : 4);
			}
		}

		@Override
		protected void onMeasure(int w, int h) {
			// The player sets its own visibility (GONE when nothing plays), which asks for a layout.
			int deco = player != null && player.getVisibility() == VISIBLE ? INVISIBLE : VISIBLE;
			if (badge.getVisibility() != deco) {
				badge.setVisibility(deco);
				ring.setVisibility(deco);
				info.setVisibility(deco);
			}
			super.onMeasure(w, h);
		}
	}

	private Tiles section(String title, int role) {
		Context c = getContext();
		LinearLayout group = column(c);
		// The missed-call ping may reach a little past a tile's top edge.
		group.setClipChildren(false);
		groups.addView(group);
		TextView label = eyebrow(c, title, ORANGE_SOFT);
		label.setTextSize(13.5f);
		LinearLayout head = dotLabel(c, label, ORANGE_SOFT, 8, 9);
		register(head, role);
		group.addView(head);
		Tiles grid = new Tiles(c, TILE_W, TILE_H);
		grid.setClipChildren(false);
		group.addView(grid, spaced(10));
		return grid;
	}

	private FrameLayout tile(Tiles list, CharSequence label, String id, @Nullable Drawable app,
			@Nullable String pkg, Runnable action) {
		Context c = getContext();
		boolean edit = id.equals("edit"), current = pkg != null && pkg.equals(host.sideApp());
		FrameLayout tile = new FrameLayout(c);
		GradientDrawable bg = shape(c, 0, R_CONTROL, 0);
		tile.setBackground(bg);
		// Mockup .tile.edit: no fill, a 1.5 dp dashed outline.
		if (edit) bg.setStroke(Math.max(1, d(1.5f)), 0x40ffffff, d(5), d(4));
		else register(tile, current ? ROLE_TILE_CURRENT : ROLE_TILE);
		pressable(tile, R_CONTROL);
		// The fixed sync tiles live as long as the dashboard; phone tiles are rebuilt when motion changes.
		if (pkg == null && !edit) pressables.add(tile);
		list.addView(tile);
		ImageView icon = glyph(c, id, edit ? 0xffcbd5e1 : TEXT, 10);
		if (app != null) {
			icon.setImageDrawable(app);
			icon.setPadding(0, 0, 0, 0);
		}
		if (!edit) {
			int[] colors = destinationColors(pkg != null ? null : id);
			icon.setBackground(gradient(c, 13, colors));
			icon.setClipToOutline(true);
			artworks.put(tile, () -> gradient(c, 13, colors));
			register(icon, ROLE_FILTER);
		}
		LayoutParams ip = new LayoutParams(d(46), d(46), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
		ip.topMargin = d(10);
		tile.addView(icon, ip);
		if (!edit) {
			// Mockup .bd: where it plays (stopwatch: synced on our side, phone: beside), cut out of the icon.
			ImageView where = glyph(c, pkg == null ? "sync" : "phone", BG, 5);
			GradientDrawable cut = new GradientDrawable();
			cut.setShape(GradientDrawable.OVAL);
			cut.setColor(pkg == null ? ORANGE : 0xff8fb6ff);
			where.setBackground(cut);
			register(where, ROLE_CUTOUT);
			LayoutParams bp = new LayoutParams(d(22), d(22), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
			bp.topMargin = d(38);
			where.setTranslationX(d(21));
			tile.addView(where, bp);
		}
		TextView name = text(c, label, T_BODY, TEXT);
		name.setSingleLine();
		name.setGravity(Gravity.CENTER);
		register(name, edit ? ROLE_MUTED : ROLE_TEXT);
		LayoutParams np = new LayoutParams(FULL, d(26), Gravity.BOTTOM);
		np.setMargins(d(3), 0, d(3), d(6));
		tile.addView(name, np);
		if (current) {
			View mark = new View(c);
			mark.setBackground(shape(c, BLUE, 2, 0));
			LayoutParams mp = new LayoutParams(d(30), d(3), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
			mp.bottomMargin = d(3);
			tile.addView(mark, mp);
		}
		if (pkg != null && !edit) {
			// Mockup .ub: unread messages, a red count whose left edge is 11 dp right of the tile's centre.
			TextView bubble = text(c, "", 13, 0xffffffff);
			bubble.setTypeface(Typeface.DEFAULT_BOLD);
			bubble.setGravity(Gravity.CENTER);
			bubble.setIncludeFontPadding(false);
			bubble.setMinWidth(d(24));
			bubble.setPadding(d(6), 0, d(6), 0);
			bubble.setBackground(shape(c, BADGE, 12, 0));
			bubble.setVisibility(GONE);
			bubble.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
			bubble.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> v.setTranslationX(d(11) + (r - l) / 2f));
			LayoutParams up = new LayoutParams(WRAP, d(24), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
			up.topMargin = d(3);
			tile.addView(bubble, up);
			// Mockup .md: a missed call, a 15 dp red dot (5 dp down, 15 dp right of the centre) with a ping.
			PingDot dot = new PingDot(c);
			dot.setVisibility(GONE);
			dot.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
			LayoutParams dp = new LayoutParams(d(40), d(40), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
			dp.topMargin = Math.round(dp(c, 12.5f) - dp(c, 20));
			dot.setTranslationX(dp(c, 22.5f));
			tile.addView(dot, dp);
			badges.put(pkg, new Badge(pkg, label, tile, bubble, dot));
		}
		if (edit) {
			// Not draggable: dropping "Edit" on a half used to move our side (ux audit D4).
			tile.setFocusable(true);
			tile.setOnClickListener(v -> action.run());
		} else {
			bind(tile, pkg, action);
		}
		return tile;
	}

	/**
	 * The missed-call dot (15 dp, a 2 dp cut-out ring) and its ping: a ring growing 0.5 → 1.4 and fading in 2 s.
	 * It pings 3 times each time it comes on screen, then stands still: an endless ping redrew the car picture
	 * 60 times a second for as long as the call stayed missed.
	 */
	private static final class PingDot extends View {
		static final long PING_MS = 2000, PINGS = 3;
		private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
		private int color = BADGE, cut = DASH_BG;
		private boolean ping;
		/** When the current burst of pings began; -1 = begins at the next draw. */
		private long pingStart = -1;

		PingDot(Context c) {
			super(c);
		}

		void set(int color, int cut, boolean ping) {
			this.color = color;
			this.cut = cut;
			this.ping = ping;
			invalidate();
		}

		@Override
		public void onVisibilityAggregated(boolean isVisible) {
			super.onVisibilityAggregated(isVisible);
			if (isVisible) {
				pingStart = -1;
				invalidate();
			}
		}

		@Override
		protected void onDraw(@NonNull Canvas canvas) {
			float dens = getResources().getDisplayMetrics().density;
			float cx = getWidth() / 2f, cy = getHeight() / 2f;
			long now = android.os.SystemClock.uptimeMillis();
			if (ping && pingStart < 0) pingStart = now;
			long elapsed = now - pingStart;
			if (ping && elapsed < PING_MS * PINGS) {
				float t = (elapsed % PING_MS) / (float) PING_MS;
				float e = 1f - (1f - t) * (1f - t) * (1f - t);
				float scale = .5f + .9f * e;
				paint.setStyle(Paint.Style.STROKE);
				paint.setStrokeWidth(2 * dens * scale);
				paint.setColor(color);
				paint.setAlpha(Math.round(255 * .9f * (1f - e)));
				canvas.drawCircle(cx, cy, 12.5f * dens * scale, paint);
				paint.setAlpha(255);
				postInvalidateOnAnimation();
			}
			paint.setStyle(Paint.Style.FILL);
			paint.setColor(cut);
			canvas.drawCircle(cx, cy, 7.5f * dens, paint);
			paint.setColor(color);
			canvas.drawCircle(cx, cy, 5.5f * dens, paint);
		}
	}

	private void bind(View tile, @Nullable String pkg, Runnable action) {
		tile.setFocusable(true);
		tile.setOnClickListener(v -> {
			lastTapped = new WeakReference<>(v);
			action.run();
		});
		XfSideDrop.bind(host, tile, pkg, pkg == null ? action : null);
	}

	/**
	 * §4.5 (dashboard → player shared element, later phase): the hero card or tile the driver tapped
	 * last, or null. Read it in the action the tap runs (e.g. hideDashboard) to grow the player from it.
	 */
	@Nullable
	public View lastTapped() {
		View v = lastTapped == null ? null : lastTapped.get();
		return v != null && v.isAttachedToWindow() ? v : null;
	}

	/**
	 * §4.5: a new copy of what the card or tile shows (a hero's artwork, a tile's icon gradient), for
	 * the expanding shell; null for other views. A copy, so it can be drawn while the card still is.
	 */
	@Nullable
	public Drawable artworkOf(@Nullable View origin) {
		Supplier<Drawable> art = origin == null ? null : artworks.get(origin);
		return art == null ? null : art.get();
	}

	private static int tilesWidth(Context c, int count) {
		return Math.max(0, count * (dp(c, TILE_W) + dp(c, TILE_GAP)) - dp(c, TILE_GAP));
	}

	// ------------------------------------------------------------------ layout

	@Override
	protected void onMeasure(int w, int h) {
		Context c = getContext();
		int width = MeasureSpec.getSize(w);
		boolean bounded = MeasureSpec.getMode(h) != MeasureSpec.UNSPECIFIED;
		int height = bounded ? MeasureSpec.getSize(h) : Integer.MAX_VALUE;
		boolean compact = bounded && height <= d(COMPACT_MAX_H);
		boolean narrow = width < d(NARROW_W), stack = width < d(760);
		int pad = d(24), gap = d(compact ? 12 : 16);
		body.setPadding(pad, d(compact ? 12 : 16), pad, d(14));
		header.setMinimumHeight(d(compact ? 56 : 64));
		sizeControl(gear, compact ? 56 : 64);
		sizeControl(moon, compact ? 48 : 52);
		sizeControl(mic, compact ? 48 : 52);
		statusArea.setVisibility(width < d(640) ? GONE : VISIBLE);
		((LinearLayout.LayoutParams) launchers.getLayoutParams()).topMargin = gap;
		((LinearLayout.LayoutParams) resume.getLayoutParams()).topMargin = gap;
		((LinearLayout.LayoutParams) bottom.getLayoutParams()).topMargin = gap;

		// The heroes side by side (14 dp apart); stacked only on a pane narrower than the mockup's 800 dp.
		launchers.setOrientation(stack ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
		for (int i = 0; i < launchers.getChildCount(); i++) {
			LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) launchers.getChildAt(i).getLayoutParams();
			lp.width = stack ? FULL : 0;
			lp.weight = stack ? 0 : 1;
			lp.topMargin = stack && i > 0 ? d(12) : 0;
			lp.leftMargin = !stack && i > 0 ? d(14) : 0;
		}
		for (Hero hero : heroes) hero.style(compact || stack);

		// The tiles: both groups in a row (22 dp apart) when they fit, else one over the other.
		int available = width - 2 * pad;
		int syncWidth = tilesWidth(c, resume.getVisibility() == VISIBLE ? 4 : 2);
		int phoneWidth = Math.max(d(240), tilesWidth(c, phones.getChildCount()));
		int appWidth = syncWidth + d(22) + phoneWidth;
		boolean beside = available >= appWidth;
		groups.setOrientation(beside ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
		LinearLayout.LayoutParams first = (LinearLayout.LayoutParams) groups.getChildAt(0).getLayoutParams();
		first.width = beside ? syncWidth : FULL;
		first.height = WRAP;
		LinearLayout.LayoutParams second = (LinearLayout.LayoutParams) groups.getChildAt(1).getLayoutParams();
		second.width = beside ? 0 : FULL;
		second.height = WRAP;
		second.weight = beside ? 1 : 0;
		second.leftMargin = beside ? d(22) : 0;
		second.topMargin = beside ? 0 : d(16);

		// The nav card and the weather: under everything (narrow), a column beside the tiles, or (wide)
		// a column each, as tall as the row.
		boolean navOn = navCard.getVisibility() == VISIBLE, weatherOn = weather.hasContent();
		int cards = (navOn ? 1 : 0) + (weatherOn ? 1 : 0);
		int leftWidth = beside ? appWidth : available, rest = available - leftWidth - d(16);
		boolean wide3 = cards > 0 && !narrow && width >= d(WIDE_W) && width >= WIDE_PX
				&& (rest - (cards - 1) * d(16)) / cards >= d(260);
		boolean twoCol = cards > 0 && !narrow && !wide3 && rest >= d(300);
		boolean row = wide3 || twoCol;
		bottom.setOrientation(row ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
		LinearLayout.LayoutParams lc = (LinearLayout.LayoutParams) leftCol.getLayoutParams();
		lc.width = row ? leftWidth : FULL;
		LinearLayout.LayoutParams sp = (LinearLayout.LayoutParams) side.getLayoutParams();
		sp.width = row ? 0 : FULL;
		sp.height = wide3 ? FULL : WRAP;
		sp.weight = row ? 1 : 0;
		sp.leftMargin = row ? d(16) : 0;
		sp.topMargin = row ? 0 : d(16);
		side.setOrientation(wide3 ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
		LinearLayout.LayoutParams np = (LinearLayout.LayoutParams) navCard.getLayoutParams();
		np.width = wide3 ? 0 : FULL;
		np.height = wide3 ? FULL : WRAP;
		np.weight = wide3 ? 1 : 0;
		LinearLayout.LayoutParams wp = (LinearLayout.LayoutParams) weather.getLayoutParams();
		wp.width = wide3 ? 0 : FULL;
		wp.height = wide3 ? FULL : WRAP;
		wp.weight = wide3 ? 1 : 0;
		wp.leftMargin = wide3 && navOn ? d(16) : 0;
		wp.topMargin = !wide3 && navOn ? d(14) : 0;
		weather.setDense(wide3);
		side.setVisibility(navOn || weather.getVisibility() == VISIBLE ? VISIBLE : GONE);
		continueSlot.setVisibility(continueRow.getVisibility() == VISIBLE ? VISIBLE : GONE);
		((LinearLayout.LayoutParams) continueSlot.getLayoutParams()).topMargin = d(wide3 ? 14 : 18);

		// The heroes: 262 dp (compact 150), lower only if the tile row would not show in full.
		boolean pair = launchers.getVisibility() == VISIBLE, two = pair && stack;
		int target = d(two ? 136 : compact ? 150 : 262), min = d(two || compact ? 104 : 132);
		setHeroHeight(target);
		if (bounded) {
			body.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
			int above = body.getPaddingTop() + header.getMeasuredHeight() + 2 * gap + groups.getMeasuredHeight()
					+ body.getPaddingBottom();
			setHeroHeight(heroHeight(height - above - (two ? d(12) : 0), two ? 2 : 1, min, target));
		}
		super.onMeasure(w, h);
	}

	@Override
	protected void onLayout(boolean changed, int l, int t, int r, int b) {
		super.onLayout(changed, l, t, r, b);
		updateFold();
	}

	/** The bottom fade shows while there is more below (mockup .fold, 200 ms). */
	private void updateFold() {
		boolean on = scroll.canScrollVertically(1);
		if (on == foldOn) return;
		foldOn = on;
		fold.animate().cancel();
		fold.animate().alpha(on ? 1f : 0f).setDuration(XfMotion.reduced(getContext()) ? 0 : 200).start();
	}

	/**
	 * Sets the heroes' height while measuring. A change (up or down) also clears the measurements the
	 * views cached by spec, so the next measure pass uses it.
	 */
	private void setHeroHeight(int px) {
		if (heroPx == px) return;
		heroPx = px;
		for (int i = 0; i < launchers.getChildCount(); i++) launchers.getChildAt(i).getLayoutParams().height = px;
		resume.getLayoutParams().height = px;
		for (Hero hero : heroes) hero.forceLayout();
		launchers.forceLayout();
		body.forceLayout();
		scroll.forceLayout();
	}

	// ------------------------------------------------------------------ lifecycle and live state

	@Override
	protected void onAttachedToWindow() {
		super.onAttachedToWindow();
		Context app = getContext().getApplicationContext();
		IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
		Intent sticky = Build.VERSION.SDK_INT >= 33
				? app.registerReceiver(batteryReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
				: app.registerReceiver(batteryReceiver, filter);
		onBattery(sticky);
		CarDisplayClient.get().addStateListener(helperListener);
		XfPhoneSound.addListener(soundListener);
		CarLinkState.addListener(linkListener);
		XfNotifState.get().addListener(notifListener);
		XfCallState.get().addMissedListener(badgeUpdate);
		refreshStatus();
		refreshBadges();
		applyNight();
		refreshWeather();
	}

	@Override
	protected void onDetachedFromWindow() {
		removeCallbacks(weatherTick);
		removeCallbacks(foldChip);
		stopRepeat();
		try {
			getContext().getApplicationContext().unregisterReceiver(batteryReceiver);
		} catch (IllegalArgumentException notRegistered) {
			// Already gone.
		}
		CarDisplayClient.get().removeStateListener(helperListener);
		XfPhoneSound.removeListener(soundListener);
		CarLinkState.removeListener(linkListener);
		XfNotifState.get().removeListener(notifListener);
		XfCallState.get().removeMissedListener(badgeUpdate);
		super.onDetachedFromWindow();
	}

	private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
		@Override
		public void onReceive(Context context, Intent intent) {
			onBattery(intent);
		}
	};

	private void onBattery(@Nullable Intent intent) {
		if (intent == null) return;
		int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
		int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
		int pct = level < 0 || scale <= 0 ? -1 : Math.round(level * 100f / scale);
		if (pct == batteryPct) return;
		batteryPct = pct;
		refreshStatus();
	}

	/** The helper's state changes on its own threads: shown on the main one. */
	private final Consumer<CarDisplayClient.State> helperListener = s -> post(this::refreshStatus);
	private final Runnable soundListener = () -> post(this::refreshStatus);
	private final Runnable linkListener = () -> post(this::onLinkChanged);

	/** USB / Wi‑Fi or the car's day / night changed. */
	private void onLinkChanged() {
		refreshStatus();
		showChip();
		applyNight();
	}

	private final Runnable badgeUpdate = () -> post(this::refreshBadges);
	private final XfNotifState.Listener notifListener = new XfNotifState.Listener() {
		@Override
		public void onMessage(XfNotifState.Message m) {
			post(XfProjDashboard.this::refreshBadges);
		}

		@Override
		public void onMessageRemoved(String key) {
			post(XfProjDashboard.this::refreshBadges);
		}

		@Override
		public void onCountsChanged() {
			post(XfProjDashboard.this::refreshBadges);
		}
	};

	/**
	 * The status line's dot for the helper that shows phone apps on the car screen and carries the car's
	 * sound: hidden without the feature, green running, amber starting or waiting, red failed.
	 */
	static int helperState(@Nullable CarDisplayClient.State state, @Nullable PhoneAppsStatus status) {
		if (status == PhoneAppsStatus.NOT_SUPPORTED || status == PhoneAppsStatus.OFF) return HELPER_HIDDEN;
		if (state == CarDisplayClient.State.READY) return HELPER_OK;
		if (state == CarDisplayClient.State.FAILED || status == PhoneAppsStatus.FAILED) return HELPER_FAILED;
		if (status == null) return HELPER_HIDDEN;
		return HELPER_WAIT;
	}

	private void refreshStatus() {
		int live = night ? NIGHT_LIVE : LIVE;
		String via = host.syncProfile();
		link.setText(via == null ? "" : via);
		linkItem.setVisibility(via == null ? GONE : VISIBLE);
		((GradientDrawable) linkDot.getBackground()).setColor(live);
		int state;
		try {
			state = helperState(CarDisplayClient.get().state(), PhoneAppsStatus.current());
		} catch (RuntimeException unavailable) {
			state = HELPER_HIDDEN;
		}
		helper.setVisibility(state == HELPER_HIDDEN ? GONE : VISIBLE);
		int color = state == HELPER_OK ? live : state == HELPER_FAILED ? DANGER : ORANGE;
		((GradientDrawable) helperDot.getBackground()).setColor(color);
		// Mockup: "Car sound ✓", the mark in the state's colour and bold. ✓ only while the phone's sound is
		// really captured for the car: a ready helper alone showed ✓ with a silent car (2026-12-09).
		boolean flowing = state == HELPER_OK && XfPhoneSound.isCapturing();
		int soundColor = flowing ? live : state == HELPER_FAILED ? DANGER : ORANGE;
		SpannableStringBuilder sound = new SpannableStringBuilder("Car sound ");
		int at = sound.length();
		sound.append(flowing ? "✓" : state == HELPER_FAILED ? "✕" : "…");
		sound.setSpan(new ForegroundColorSpan(soundColor), at, sound.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
		sound.setSpan(new StyleSpan(Typeface.BOLD), at, sound.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
		helperText.setText(sound);
		helper.setContentDescription("Car sound and Waze helper: "
				+ (flowing ? "running" : state == HELPER_FAILED ? "failed" : "waiting"));
		battery.setText(batteryPct < 0 ? "" : batteryPct + " %");
		batteryItem.setVisibility(batteryPct < 0 ? GONE : VISIBLE);
		batteryItem.setContentDescription(batteryPct < 0 ? null : "Phone battery " + batteryPct + " percent");
		batteryIcon.setColor(night ? NIGHT_STATUS : STATUS);
		batteryIcon.setLevel(Math.max(0, batteryPct));
		// 12 dp between the items that show.
		boolean any = false;
		for (View v : new View[]{linkItem, helper, batteryItem}) {
			if (v.getVisibility() != VISIBLE) continue;
			((LinearLayout.LayoutParams) v.getLayoutParams()).leftMargin = any ? d(12) : 0;
			any = true;
		}
	}

	private void refreshBadges() {
		if (badges.isEmpty()) return;
		XfNotifState notif = XfNotifState.get();
		boolean missed = XfCallState.get().hasMissedCall();
		boolean ping = !XfMotion.reduced(getContext());
		int red = night ? NIGHT_BADGE : BADGE, cut = night ? NIGHT_BG : DASH_BG;
		for (Badge b : badges.values()) {
			int count = notif.unreadCount(b.pkg);
			boolean dot = count <= 0 && missed && b.pkg.equals(dialer);
			GradientDrawable bg = (GradientDrawable) b.bubble.getBackground();
			bg.setColor(red);
			bg.setStroke(d(2), cut);
			b.bubble.setText(unreadLabel(count));
			b.bubble.setVisibility(count > 0 ? VISIBLE : GONE);
			b.dot.set(red, cut, ping);
			b.dot.setVisibility(dot ? VISIBLE : GONE);
			StringBuilder sb = new StringBuilder(b.label);
			if (count > 0) sb.append(", ").append(count).append(count == 1 ? " unread message" : " unread messages");
			if (missed && b.pkg.equals(dialer)) sb.append(", missed call");
			b.tile.setContentDescription(sb);
		}
	}

	// ------------------------------------------------------------------ weather

	@Override
	public void onVisibilityAggregated(boolean isVisible) {
		super.onVisibilityAggregated(isVisible);
		// Refresh only while the dashboard is on screen; coming back catches up at once.
		if (isVisible) refreshWeather();
		else removeCallbacks(weatherTick);
	}

	private void refreshWeather() {
		removeCallbacks(weatherTick);
		if (!isAttachedToWindow() || weatherPending) return;
		weatherPending = true;
		XfWeather.load(getContext(), weatherCallback);
	}

	// A field: XfWeather keeps only a weak reference, so the dashboard isn't held while it waits.
	private final XfWeather.Callback weatherCallback = this::onWeather;
	private final Runnable weatherTick = this::refreshWeather;

	private void onWeather(@Nullable XfWeather result, @NonNull XfWeather.Status state) {
		weatherPending = false;
		if (!isAttachedToWindow()) return;
		weather.setForecast(result, state);
		scheduleWeather();
	}

	/**
	 * The next refresh while the dashboard stays open: when XfWeather would fetch again (15 min after a
	 * success, 60 s after a failure), and at least a minute apart (no permission: check again in a minute).
	 */
	private void scheduleWeather() {
		removeCallbacks(weatherTick);
		if (!isAttachedToWindow() || !isShown()) return;
		postDelayed(weatherTick, Math.max(XfWeather.RETRY_MS, XfWeather.untilNextFetch()));
	}

	// ------------------------------------------------------------------ refresh

	/** The YouTube card: back to the playing video as it is (mini player shown), else YouTube's home. */
	private void youtubeHeroTap() {
		if (miniPlayer.getVisibility() == VISIBLE) host.showYoutube();
		else host.openYoutube();
	}

	public void refresh() {
		Context c = getContext();
		refreshWeather();
		refreshStatus();
		// The delay as the sync settings have it now (changed from the app's settings meanwhile).
		showChip();
		applyNight();
		miniPlayer.refresh();
		continueRow.refresh();
		navCard.refresh();
		boolean reduced = XfMotion.reduced(c);
		if (reduced != pressReduced) {
			pressReduced = reduced;
			for (View v : pressables) XfMotion.press(v);
		}
		// Rebuild the phone tiles only when they change (perf audit #15): each costs PackageManager calls.
		LinkedHashSet<String> pkgs = dashApps(host);
		dialer = host.dialerApp();
		String key = String.join(",", pkgs) + "|" + host.sideApp() + "|" + reduced;
		if (!key.equals(phonesKey)) {
			phonesKey = key;
			phones.removeAllViews();
			badges.clear();
			for (String pkg : pkgs) {
				App app = installed(c, pkg);
				if (app != null) tile(phones, app.label, "phone", app.icon, pkg,
						() -> host.openSideApp(pkg, XfProjHost.SIDE_DEFAULT));
			}
			tile(phones, "Edit apps", "edit", null, null, () -> host.showSettings(XfProjSettingsSheet.PAGE_DASH_APPS));
		}
		refreshBadges();
	}

	public void setContinueWatching(@Nullable CharSequence title, @Nullable Runnable open) {
		boolean show = title != null && title.length() != 0 && open != null;
		resumeTitle.setText(title);
		resume.setVisibility(show ? VISIBLE : GONE);
		launchers.setVisibility(show ? GONE : VISIBLE);
		youtubeTile.setVisibility(show ? VISIBLE : GONE);
		webTile.setVisibility(show ? VISIBLE : GONE);
		if (show) bind(resume, null, open);
		else {
			resume.setOnClickListener(null);
			resume.setOnTouchListener(null);
		}
	}
}
