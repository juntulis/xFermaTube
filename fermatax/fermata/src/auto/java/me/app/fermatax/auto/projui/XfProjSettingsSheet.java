package me.app.fermatax.auto.projui;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntPredicate;
import java.util.function.Supplier;

import me.aap.fermata.FermataApplication;
import me.aap.fermata.addon.FermataAddon;
import me.aap.fermata.ui.activity.MainActivityPrefs;
import me.aap.fermata.projection.ProjectionPrefs;
import me.aap.fermata.xf.XfConfig;
import me.aap.utils.function.BooleanSupplier;
import me.aap.utils.function.IntSupplier;
import me.aap.utils.pref.PreferenceStore;
import me.aap.utils.pref.PreferenceStore.Pref;
import me.app.fermatax.auto.assistant.AssistantChoice;
import me.app.fermatax.auto.assistant.XfAssistant;

import static me.app.fermatax.auto.projui.XfProjDashboardViews.*;
import static me.app.fermatax.auto.projui.XfProjHost.*;

/**
 * The car screen's one Settings (owner's pick 2026-12-09, docs/proto/settings-regroup.html, the car part): on
 * the left Back, the title and the tabs (Sync, Car screen, Menu &amp; Back, Voice &amp; apps, YouTube, Look); on
 * the right the chosen tab's big rows, with segmented choices and −/+ steppers. A row may open a page of its
 * own (the dashboard apps, the menu items, the app picker); Back closes the page, then the sheet, which leaves
 * the screen it was opened over as it was. Only what makes sense at the wheel: setup, account, certificates
 * and logs stay on the phone.
 * <p>
 * Preferences: xf_projection (the host's), the YouTube addon's own store (⏱, sync signal, quality, ads,
 * SponsorBlock: the same keys as the phone's Settings, so its listeners apply them at once) and the app's
 * (colours, player controls size).
 */
@SuppressLint("ViewConstructor")
public final class XfProjSettingsSheet extends FrameLayout {
	public static final String TAB_SYNC = "sync", TAB_SCREEN = "screen", TAB_RAIL = "rail", TAB_VOICE = "voice",
			TAB_YOUTUBE = "youtube", TAB_LOOK = "look";
	/** Not a tab: Car screen's Dashboard apps editor, opened at once (the dashboard's "Edit apps"). */
	public static final String PAGE_DASH_APPS = "dash_apps";
	private static final String TITLE = "Settings";
	private static final String[] LABELS = {"Back", "Dashboard", "YouTube", "Web", "History",
			"Bookmarks", "Phone", "Recent apps", "Sync", "Settings"};

	// The YouTube addon's preferences (YoutubeAddon, YoutubeSponsorBlock): names and defaults as there.
	static final Pref<BooleanSupplier> YT_SYNC_BADGE = Pref.b("XF_SYNC_BADGE", true);
	/** 0 off, 1 inaudible (default), 2 audible. */
	static final Pref<IntSupplier> YT_LINK_PROBE = Pref.i("XF_LINK_PROBE", 1);
	static final Pref<BooleanSupplier> YT_HIGHEST = Pref.b("YT_AUTO_HIGHEST_QUALITY", false);
	/** 0 720p, 1 1080p (default), 2 no limit. */
	static final Pref<IntSupplier> YT_MAX_QUALITY = Pref.i("XF_YT_MAX_QUALITY", 1);
	static final Pref<BooleanSupplier> YT_SKIP_ADS = Pref.b("YT_SKIP_ADD", true);
	static final Pref<BooleanSupplier> YT_SPONSOR_BLOCK = Pref.b("YT_SPONSOR_BLOCK", false);
	/** The player's controls size steps, as the phone's Settings and the player's More menu offer them. */
	static final int[] CONTROLS_SIZES = {70, 80, 90, 100, 110, 120, 130, 150};

	/** The YouTube addon's store, or null without the addon (its rows are left out then). */
	@VisibleForTesting
	static Supplier<PreferenceStore> youtubeStore = XfProjSettingsSheet::findYoutubeStore;
	/** The app's preferences (MainActivityPrefs), or null when not available. */
	@VisibleForTesting
	static Supplier<PreferenceStore> appStore = XfProjSettingsSheet::findAppStore;

	// The prototype's palette (settings-regroup.html .car).
	private static final int SHEET = 0xff0c1016, RAIL = 0xff0f141b, HAIR = 0x10ffffff, ROW = 0x0affffff;
	private static final int TAB_TEXT = 0xffc9d1dc, SUB = 0xffa3abb8, SEG = 0x0dffffff, ON_TEXT = 0xff111111;
	private static final int VIOLET = 0xffb48cff, SKY = 0xff6ea8ff, RED = 0xffff4e45, GRAY = 0xff8892a0;

	private final XfProjHost host;
	private final SharedPreferences prefs;
	@Nullable private final PreferenceStore yt, app;
	private final LinearLayout card, tabs;
	private final FrameLayout pane;
	private final ImageView back;
	private final List<Tab> tabList = new ArrayList<>();
	/** The right column's pages, the tab's first; the last one shows. */
	private final List<Runnable> pages = new ArrayList<>();
	private final List<String> order = new ArrayList<>();
	private final Set<String> enabled = new HashSet<>();
	private String current = TAB_SYNC;
	/** Set when the exit animation starts: the sheet ignores touches and a new one may open. */
	private boolean closing;

	private record Tab(String id, String icon, String name, int color, Runnable page) {
	}

	/** Opens the sheet on tab (null: Sync, the first); with a sheet already open, it moves to that tab. */
	public static void show(Context ctx, XfProjHost host, @Nullable String tab) {
		FrameLayout root = host.overlayRoot();
		for (int i = 0; i < root.getChildCount(); i++) {
			if (root.getChildAt(i) instanceof XfProjSettingsSheet s && !s.closing) {
				if (tab != null) s.select(tab);
				return;
			}
		}
		XfProjSettingsSheet sheet = new XfProjSettingsSheet(ctx, host, tab);
		root.addView(sheet, new LayoutParams(FULL, FULL));
		sheet.enter();
	}

	private XfProjSettingsSheet(Context c, XfProjHost host, @Nullable String tab) {
		super(c);
		this.host = host;
		prefs = host.prefs();
		yt = youtubeStore.get();
		app = appStore.get();
		setBackgroundColor(0xb307090d);
		setOnClickListener(v -> dismiss());
		card = new LinearLayout(c);
		card.setBackground(shape(c, SHEET, R_CARD, BORDER));
		card.setClipToOutline(true);
		card.setElevation(dp(c, 18));
		card.setClickable(true);
		addView(card, new LayoutParams(FULL, FULL, Gravity.CENTER));

		// Left: Back, the title and the tabs (.ctabs).
		ScrollView left = new ScrollView(c);
		left.setBackground(new android.graphics.drawable.LayerDrawable(new Drawable[]{
				new android.graphics.drawable.ColorDrawable(HAIR),
				new android.graphics.drawable.InsetDrawable(new android.graphics.drawable.ColorDrawable(RAIL),
						0, 0, dp(c, 1), 0)}));
		left.setVerticalScrollBarEnabled(false);
		card.addView(left, new LinearLayout.LayoutParams(dp(c, 230), FULL));
		tabs = column(c);
		tabs.setPadding(dp(c, 10), dp(c, 14), dp(c, 10), dp(c, 14));
		left.addView(tabs, FULL, WRAP);
		LinearLayout title = new LinearLayout(c);
		title.setGravity(Gravity.CENTER_VERTICAL);
		title.setPadding(dp(c, 4), 0, dp(c, 10), dp(c, 10));
		tabs.addView(title, FULL, WRAP);
		// A drawn arrow, not the "←" glyph: a font puts that low and off centre in the 56 dp button.
		back = new ImageView(c);
		back.setImageResource(me.aap.fermata.R.drawable.ic_arrow_back);
		back.setImageTintList(android.content.res.ColorStateList.valueOf(TEXT));
		back.setScaleType(ImageView.ScaleType.FIT_CENTER);
		back.setPadding(dp(c, 16), dp(c, 16), dp(c, 16), dp(c, 16));
		back.setBackground(shape(c, 0x12ffffff, 12, 0));
		back.setFocusable(true);
		back.setOnClickListener(v -> back());
		pressable(back, 12);
		title.addView(back, dp(c, 56), dp(c, 56));
		TextView name = text(c, TITLE, 18, TEXT);
		name.setTypeface(Typeface.DEFAULT_BOLD);
		name.setPadding(dp(c, 12), 0, 0, 0);
		title.addView(name, WRAP, WRAP);

		// Right: the tab's rows (.cbody).
		FrameLayout right = new FrameLayout(c);
		card.addView(right, new LinearLayout.LayoutParams(0, FULL, 1));
		pane = new FrameLayout(c);
		right.addView(pane, FULL, FULL);
		// ✕ top right, level with the page heading: closes the whole sheet from any page (← goes one page back).
		ImageView close = new ImageView(c);
		close.setImageResource(me.aap.utils.R.drawable.close);
		close.setImageTintList(android.content.res.ColorStateList.valueOf(TEXT));
		close.setScaleType(ImageView.ScaleType.FIT_CENTER);
		close.setPadding(dp(c, 13), dp(c, 13), dp(c, 13), dp(c, 13));
		close.setBackground(shape(c, 0x12ffffff, 12, 0));
		close.setFocusable(true);
		close.setContentDescription("Close settings");
		close.setOnClickListener(v -> dismiss());
		pressable(close, 12);
		LayoutParams clp = new LayoutParams(dp(c, 48), dp(c, 48), Gravity.TOP | Gravity.END);
		clp.setMargins(0, dp(c, 9), dp(c, 14), 0);
		right.addView(close, clp);

		tabList.add(new Tab(TAB_SYNC, "⏱", "Sync", ORANGE, this::syncPage));
		tabList.add(new Tab(TAB_SCREEN, "▦", "Car screen", SKY, this::screenPage));
		tabList.add(new Tab(TAB_RAIL, "☰", "Menu & Back", SKY, this::railPage));
		tabList.add(new Tab(TAB_VOICE, "🎙", "Voice & apps", VIOLET, this::voicePage));
		if (yt != null) tabList.add(new Tab(TAB_YOUTUBE, "▶", "YouTube", RED, this::youtubePage));
		tabList.add(new Tab(TAB_LOOK, "◐", "Look", GRAY, this::lookPage));
		for (Tab t : tabList) tabs.addView(tabView(t), tabParams());

		List<String> known = Arrays.asList(MENU_ITEMS);
		enabled.add("back");
		order.add("back");
		for (String id : prefs.getString(PREF_MENU_ITEMS, String.join(",", known)).split(",")) {
			id = id.trim();
			if (!id.equals("sync") && known.contains(id) && enabled.add(id)) order.add(id);
		}
		// The sync delay is in Settings (Sync) and on the video's ⏱: no menu row for it.
		for (String id : known) if (!id.equals("sync") && !enabled.contains(id)) order.add(id);
		// Older preferences may interleave sections. Keep their order within each group.
		order.sort((a, b) -> Integer.compare(menuGroup(a), menuGroup(b)));

		select(tab == null ? TAB_SYNC : tab);
	}

	// ------------------------------------------------------------------ open, close, Back

	/** The scrim fades in and the card rises 24 dp (240 ms); with reduce motion a 120 ms fade only. */
	private void enter() {
		Context c = getContext();
		boolean reduced = XfMotion.reduced(c);
		setAlpha(0f);
		animate().alpha(1f).setDuration(XfMotion.dur(c, 180)).setInterpolator(XfMotion.STANDARD).withLayer().start();
		if (reduced) return;
		card.setTranslationY(dp(c, 24));
		card.setScaleX(.98f);
		card.setScaleY(.98f);
		card.animate().translationY(0).scaleX(1f).scaleY(1f).setDuration(XfMotion.MEDIUM)
				.setInterpolator(XfMotion.EMPHASIZED_DECEL).start();
	}

	@Override
	public boolean onInterceptTouchEvent(android.view.MotionEvent ev) {
		return closing || super.onInterceptTouchEvent(ev);
	}

	@Override
	protected void onMeasure(int w, int h) {
		Context c = getContext();
		LayoutParams lp = (LayoutParams) card.getLayoutParams();
		lp.width = Math.max(0, Math.min(dp(c, 1180), MeasureSpec.getSize(w) - dp(c, 24)));
		lp.height = Math.max(0, MeasureSpec.getSize(h) - dp(c, 24));
		// A narrow screen: the tabs take a third at most.
		View left = card.getChildAt(0);
		left.getLayoutParams().width = Math.min(dp(c, 230), lp.width / 3);
		super.onMeasure(w, h);
	}

	/** Fades out with a 16 dp drop (160 ms, accelerate), then leaves the overlay: what was under it shows again. */
	private void dismiss() {
		if (closing || getParent() == null) return;
		closing = true;
		Context c = getContext();
		boolean reduced = XfMotion.reduced(c);
		card.animate().cancel();
		if (!reduced) {
			card.animate().translationY(dp(c, 16)).setDuration(160).setInterpolator(XfMotion.EMPHASIZED_ACCEL).start();
		}
		animate().cancel();
		animate().alpha(0f).setDuration(XfMotion.dur(c, 160)).setInterpolator(XfMotion.EMPHASIZED_ACCEL).withLayer()
				.withEndAction(() -> {
					if (getParent() != null) ((ViewGroup) getParent()).removeView(this);
				}).start();
	}

	/** Back: the page opened from a tab first (the app picker, the dashboard apps…), then the sheet. */
	private void back() {
		if (closing) return;
		if (pages.size() > 1) {
			pages.remove(pages.size() - 1);
			render();
		} else {
			dismiss();
		}
	}

	/**
	 * Back with the sheet open: its page, then the sheet. False if no sheet is shown. A sheet still closing
	 * takes the key too, so a quick second Back doesn't reach the screen below.
	 */
	public static boolean onBackKey(FrameLayout root) {
		for (int i = root.getChildCount() - 1; i >= 0; i--) {
			if (root.getChildAt(i) instanceof XfProjSettingsSheet s) {
				s.back();
				return true;
			}
		}
		return false;
	}

	// ------------------------------------------------------------------ tabs and pages

	/** Shows tab id (unknown: Sync) from its first page; {@link #PAGE_DASH_APPS}: Car screen's Dashboard apps. */
	private void select(String id) {
		if (PAGE_DASH_APPS.equals(id)) {
			select(TAB_SCREEN);
			open(this::dashboardAppsPage);
			return;
		}
		Tab tab = tabList.get(0);
		for (Tab t : tabList) if (t.id.equals(id)) tab = t;
		current = tab.id;
		for (int i = 0; i < tabList.size(); i++) styleTab((ViewGroup) tabs.getChildAt(i + 1), tabList.get(i).id.equals(current));
		pages.clear();
		pages.add(tab.page);
		render();
	}

	/** Opens a page over the tab's (Back returns). */
	private void open(Runnable page) {
		pages.add(page);
		render();
	}

	private void render() {
		Context c = getContext();
		pane.removeAllViews();
		pages.get(pages.size() - 1).run();
		boolean sub = pages.size() > 1;
		back.setContentDescription(sub ? "Back" : "Close settings");
		// A short fade, no slide: the tab changes in place.
		pane.setAlpha(0f);
		pane.animate().cancel();
		pane.animate().alpha(1f).setDuration(XfMotion.dur(c, XfMotion.SHORT)).setInterpolator(XfMotion.STANDARD).start();
	}

	/** A scrolling page with its heading (.cbody h2); returns the rows' column. */
	private LinearLayout page(String heading) {
		Context c = getContext();
		ScrollView scroll = new ScrollView(c);
		scroll.setFillViewport(true);
		pane.addView(scroll, FULL, FULL);
		LinearLayout body = column(c);
		body.setPadding(dp(c, 24), dp(c, 18), dp(c, 24), dp(c, 18));
		scroll.addView(body, FULL, WRAP);
		body.addView(heading(heading), FULL, WRAP);
		return body;
	}

	private TextView heading(String label) {
		Context c = getContext();
		TextView h = text(c, label, 20, TEXT);
		h.setTypeface(Typeface.DEFAULT_BOLD);
		h.setPadding(0, dp(c, 2), dp(c, 52), dp(c, 12)); // the right end is under the ✕
		h.setAccessibilityHeading(true);
		return h;
	}

	/** A tab (.tab): the icon tile and its name, 60 dp; chosen: orange tint and a 3 dp accent bar on the left. */
	private View tabView(Tab t) {
		Context c = getContext();
		FrameLayout v = new FrameLayout(c);
		v.setFocusable(true);
		v.setClipToOutline(true);
		v.setOnClickListener(x -> {
			if (!t.id.equals(current) || pages.size() > 1) select(t.id);
		});
		pressable(v, 14);
		LinearLayout r = new LinearLayout(c);
		r.setGravity(Gravity.CENTER_VERTICAL);
		r.setPadding(dp(c, 14), 0, dp(c, 14), 0);
		v.addView(r, new LayoutParams(FULL, FULL));
		TextView icon = text(c, t.icon, 16, t.color);
		icon.setGravity(Gravity.CENTER);
		icon.setIncludeFontPadding(false); // the glyph in the middle of its tile, not pushed down
		icon.setPadding(0, 0, 0, 0);
		icon.setBackground(shape(c, (t.color & 0xffffff) | 0x22000000, 10, 0));
		icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
		r.addView(icon, dp(c, 32), dp(c, 32));
		TextView name = text(c, t.name, 16, TAB_TEXT);
		name.setSingleLine(true);
		LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(0, WRAP, 1);
		np.leftMargin = dp(c, 12);
		r.addView(name, np);
		View bar = new View(c);
		bar.setBackgroundColor(ORANGE);
		v.addView(bar, new LayoutParams(dp(c, 3), FULL, Gravity.START));
		return v;
	}

	private LinearLayout.LayoutParams tabParams() {
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(FULL, dp(getContext(), 60));
		lp.topMargin = dp(getContext(), 6);
		return lp;
	}

	private void styleTab(ViewGroup v, boolean on) {
		Context c = getContext();
		v.setSelected(on);
		v.setBackground(shape(c, on ? 0x22ff9f43 : 0, 14, 0));
		TextView name = (TextView) ((ViewGroup) v.getChildAt(0)).getChildAt(1);
		name.setTextColor(on ? 0xffffffff : TAB_TEXT);
		name.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
		v.getChildAt(1).setVisibility(on ? VISIBLE : GONE);
		v.setContentDescription(name.getText() + (on ? ", selected" : ""));
	}

	// ------------------------------------------------------------------ the tabs' pages

	private void syncPage() {
		LinearLayout body = page("Sync");
		// The projection's delay as the live audio path and the pages have it (XfSyncPrefs d_proj).
		TextView[] value = new TextView[1];
		value[0] = stepper(body, "Delay now (projection)", delayLine(), () -> {
			String label = host.syncLabel();
			return label == null ? "0 ms" : label;
		}, step -> {
			host.adjustSync(step * 10);
			host.onSettingsChanged();
			subtitleOf(value[0]).setText(delayLine());
		});
		if (yt == null) return;
		choices(body, "⏱ badge on the video", "The ⏱ button on the video: touch it to change the delay. Sync keeps working when it is hidden",
				new String[]{"Off", "On"},
				yt.getBooleanPref(YT_SYNC_BADGE) ? 1 : 0, i -> yt.applyBooleanPref(YT_SYNC_BADGE, i == 1));
		int probe = yt.getIntPref(YT_LINK_PROBE);
		choices(body, "Sync signal", "During each 🎤 measurement the app plays a short signal and hears how late the car plays it, "
				+ "so automatic sync works on every site. Inaudible: a tone too high to hear. Audible: chirps you can hear. "
				+ "Off: where a site hides its sound, the delay is set by hand", new String[]{"Off", "Inaudible", "Audible"},
				probe < 0 || probe > 2 ? 0 : probe, i -> yt.applyIntPref(YT_LINK_PROBE, i));
	}

	/** Which side waits (above 0 the picture, below 0 the sound) and, when the car said, over which link. */
	private String delayLine() {
		String label = host.syncLabel(), via = host.syncProfile();
		boolean sound = label != null && label.startsWith("−");
		return (sound ? "Sound later than picture by" : "Picture later than sound by") + (via == null ? "" : " · " + via);
	}

	private void screenPage() {
		Context c = getContext();
		LinearLayout body = page("Car screen");
		choices(body, "On start", "What the car screen shows when the phone connects: the dashboard alone, or with the default side app beside it",
				new String[]{"Dashboard", "Dashboard + app"},
				"split".equals(prefs.getString(PREF_START_MODE, "dashboard")) ? 1 : 0,
				i -> save(prefs.edit().putString(PREF_START_MODE, i == 0 ? "dashboard" : "split")));
		App side = installed(c, prefs.getString(PREF_SIDE_APP, "com.waze"));
		TextView pick = big(side == null ? "Choose ›" : side.label + " ›", () -> chooseApp("Default side app",
				Collections.emptySet(), pkg -> save(prefs.edit().putString(PREF_SIDE_APP, pkg))));
		if (side != null) {
			int size = dp(c, 28);
			Drawable icon = side.icon.getConstantState() == null ? side.icon : side.icon.getConstantState().newDrawable();
			icon.setBounds(0, 0, size, size);
			pick.setCompoundDrawablesRelative(icon, null, null, null);
			pick.setCompoundDrawablePadding(dp(c, 10));
		}
		row(body, "Default side app", side == null ? "Not installed: choose another" :
				"Opens beside the dashboard when On start is Dashboard + app", pick);
		stepper(body, "Video side width", "How much of the screen YouTube, Web and the dashboard keep when an app opens beside them. "
				+ "An app whose width you set yourself keeps its own", () -> Math.round(fraction() * 100) + " %", step -> {
			float next = Math.max(.3f, Math.min(.8f, Math.round(fraction() * 20 + step) / 20f));
			save(prefs.edit().putFloat(PREF_SPLIT_FRACTION, next));
		}, dir -> dir < 0 ? fraction() > .3f + 1e-3f : fraction() < .8f - 1e-3f);
		List<String> names = new ArrayList<>();
		for (String pkg : dashApps(host)) {
			App a = installed(c, pkg);
			if (a != null) names.add(a.label.toString());
		}
		row(body, "Dashboard apps", names.isEmpty() ? "None" : String.join(", ", names),
				big("Edit ›", () -> open(this::dashboardAppsPage)));
		List<String> placed = new ArrayList<>();
		for (String pkg : placedApps()) {
			App a = installed(c, pkg);
			if (a != null) placed.add(a.label + " " + placeText(pkg));
		}
		row(body, "App place and width", (placed.isEmpty() ? "None set" : String.join(", ", placed))
						+ ". Each app opens on its own side and width; another app takes the dashboard's place beside it",
				big("Edit ›", () -> open(this::appPlacesPage)));
		// The projection reads it when a car connects (ProjectionPrefs); a synced video is still drawn at 30.
		choices(body, "Frames per second", "60 is smoother and needs a car that supports it; 30 uses less battery. A synced video is drawn at 30 either way. "
						+ "Applies from the next connection",
				new String[]{"30", "60"}, ProjectionPrefs.fps(c) >= ProjectionPrefs.FPS_60 ? 1 : 0,
				i -> ProjectionPrefs.setFps(c, i == 1 ? ProjectionPrefs.FPS_60 : ProjectionPrefs.FPS_30));
	}

	private float fraction() {
		return Math.max(.3f, Math.min(.8f, prefs.getFloat(PREF_SPLIT_FRACTION, .5f)));
	}

	private void railPage() {
		LinearLayout body = page("Menu & Back");
		// The island (docs/proto/nav-island2.html) next to the classic rail; the rail stays the default.
		boolean isNew = XfProjRail.on(prefs);
		choices(body, "Style", "New: a side menu with the apps you pinned; it folds into a small capsule. Edge: the earlier capsule on the "
				+ "screen edge. Floating: the earlier bar with notifications, hold it to move it anywhere",
				new String[]{"New", "Edge", "Floating"}, isNew ? 0 : menuIsland(prefs) ? 2 : 1, i -> {
					save(prefs.edit().putBoolean(XfProjRail.PREF_ON, i == 0)
							.putString(PREF_MENU_STYLE, i == 2 ? MENU_STYLE_ISLAND : MENU_STYLE_RAIL));
					render(); // each style has rows of its own
				});
		if (isNew) {
			choices(body, "Drag apps", "On: hold an app in the app list and drag it onto a side. Off: holding it asks for the side again",
					new String[]{"On", "Off"}, prefs.getBoolean(XfProjDrawer.PREF_DRAG, true) ? 0 : 1,
					i -> save(prefs.edit().putBoolean(XfProjDrawer.PREF_DRAG, i == 0)));
			choices(body, "App search", "A search field with its own keyboard at the top of the app list",
					new String[]{"On", "Off"}, prefs.getBoolean(XfProjDrawer.PREF_SEARCH, true) ? 0 : 1,
					i -> save(prefs.edit().putBoolean(XfProjDrawer.PREF_SEARCH, i == 0)));
		} else {
			// Left / Right, not "driver side": that is wrong in right-hand-drive cars.
			choices(body, "Screen edge", "Which side of the screen the menu is on", new String[]{"Left", "Right"},
					"right".equals(prefs.getString(PREF_MENU_EDGE, "driver")) ? 1 : 0,
					i -> save(prefs.edit().putString(PREF_MENU_EDGE, i == 0 ? "driver" : "right")));
			// Where on the edge (hold-and-drag places them anywhere in between).
			float y = prefs.getFloat(PREF_MENU_RAIL_Y, 0f);
			float[] places = {-1f, 0f, 1f};
			choices(body, "Place", "Edge capsule: how high it sits; or hold ☰ and drag it", new String[]{"Top", "Middle", "Bottom"},
					y < -.33f ? 0 : y > .33f ? 2 : 1, i -> save(prefs.edit().putFloat(PREF_MENU_RAIL_Y, places[i])));
		}
		choices(body, "Size", "How big the menu and its buttons are", new String[]{"S", "M", "L", "XL"},
				nearest(MENU_RAIL_SIZES, railScale(prefs)),
				i -> save(prefs.edit().putInt(PREF_MENU_RAIL_SIZE, MENU_RAIL_SIZES[i])));
		choices(body, "When idle", isNew ? "How visible the folded menu is while nobody touches it; the new menu never goes below 35 %" :
						"How visible the menu is while nobody touches it", new String[]{"15 %", "25 %", "50 %", "Solid"},
				nearest(MENU_RAIL_ALPHAS, railAlpha(prefs)),
				i -> save(prefs.edit().putInt(PREF_MENU_RAIL_ALPHA, MENU_RAIL_ALPHAS[i])));
		int timeout = prefs.getInt(PREF_MENU_TIMEOUT_S, 6);
		int[] seconds = {4, 6, 10};
		choices(body, "Menu closes after", "The open menu folds by itself this long after the last touch",
				new String[]{"4 s", "6 s", "10 s"}, timeout == 4 ? 0 : timeout == 10 ? 2 : 1,
				i -> save(prefs.edit().putInt(PREF_MENU_TIMEOUT_S, seconds[i])));
		if (isNew) return; // its items are the pinned apps (the app list's Pin)
		List<String> shown = new ArrayList<>();
		for (String id : order) {
			if (!id.equals("back") && enabled.contains(id)) shown.add(LABELS[Arrays.asList(MENU_ITEMS).indexOf(id)]);
		}
		row(body, "Menu items", shown.isEmpty() ? "Back only" : String.join(", ", shown),
				big("Edit ›", () -> open(this::menuItemsPage)));
	}

	private void voicePage() {
		LinearLayout body = page("Voice & apps");
		// The car's voice key and the dashboard's 🎙: our own conversation with Gemini through the owner's key
		// (no Gemini app, so a locked phone is no obstacle), or Off.
		List<View> live = new ArrayList<>();
		boolean isLive = AssistantChoice.LIVE.equals(AssistantChoice.of(prefs));
		choices(body, "Wheel key and 🎙", "What the steering wheel's voice key and the 🎙 button start. "
						+ "Gemini: it listens at once and answers over the car's speakers, with your own key",
				AssistantChoice.LABELS,
				AssistantChoice.indexOf(prefs.getString(AssistantChoice.PREF_ASSISTANT, null)), i -> {
					save(prefs.edit().putString(AssistantChoice.PREF_ASSISTANT, AssistantChoice.VALUES[i]));
					for (View v : live) v.setVisibility(i == 0 ? VISIBLE : GONE);
				});
		live.add(choices(body, "Gemini's voice", "Trial. Voice channel: the car plays Gemini where its own assistant and navigation speak. Media: with the music, as before",
				new String[]{"Media", "Voice channel"}, prefs.getBoolean(XfAssistant.PREF_CAR_VOICE, false) ? 1 : 0,
				i -> save(prefs.edit().putBoolean(XfAssistant.PREF_CAR_VOICE, i == 1))));
		TextView keyButton = big("On the phone ›", null);
		Row keyRow = row(body, "Gemini key", me.app.fermatax.auto.assistant.XfLiveKey.has(getContext())
						? "Saved on this phone, encrypted. To change or remove it, open it again"
						: "Not set. Your own key from Google AI Studio: typed on the phone's screen, kept there encrypted",
				keyButton);
		// The key is never typed on the car screen: say where the window went (the phone may be locked and dark).
		keyButton.setOnClickListener(v -> {
			boolean ok = me.app.fermatax.auto.assistant.XfLiveKeyActivity.open(getContext());
			View sub = ((ViewGroup) keyRow.getChildAt(0)).getChildAt(1);
			if (sub instanceof TextView) {
				((TextView) sub).setText(ok ? "Look at the phone: unlock it, and type the key in the window that opened there"
						: "The window could not be opened on the phone. Open the app on the phone and try again");
				((TextView) sub).setTextColor(0xffff9f43);
				sub.setVisibility(VISIBLE);
			}
		});
		live.add(keyRow);
		live.add(choices(body, "Gemini speaks", "Auto: the language you speak to it",
				new String[]{"Auto", "Lietuvių", "English"},
				me.app.fermatax.auto.assistant.XfLiveTools.langIndex(prefs.getString(XfAssistant.PREF_LIVE_LANG, null)),
				i -> save(prefs.edit().putString(XfAssistant.PREF_LIVE_LANG, me.app.fermatax.auto.assistant.XfLiveTools.LANG_VALUES[i]))));
		live.add(choices(body, "Voice", "How Gemini sounds. Kore and Aoede: women's voices. Puck and Charon: men's",
				new String[]{"Default", "Kore", "Puck", "Charon", "Aoede"},
				me.app.fermatax.auto.assistant.XfLiveTools.voiceIndex(prefs.getString(XfAssistant.PREF_LIVE_VOICE, null)),
				i -> save(prefs.edit().putString(XfAssistant.PREF_LIVE_VOICE, me.app.fermatax.auto.assistant.XfLiveTools.VOICES[i]))));
		String older = me.aap.fermata.projection.live.LiveProtocol.SPARE_MODEL;
		live.add(choices(body, "Model", "Newest: Gemini Live 1; once a free key's limit for the day is used up, Gemini 2.5 until the next day. "
						+ "Gemini 2.5: always the older one, whose limit is counted apart",
				new String[]{"Newest", "Gemini 2.5"}, older.equals(prefs.getString(XfAssistant.PREF_LIVE_MODEL, null)) ? 1 : 0,
				i -> save(prefs.edit().putString(XfAssistant.PREF_LIVE_MODEL, (i == 1) ? older : ""))));
		live.add(choices(body, "Microphone", "Car: the car's own microphone. Phone: the phone's; Android lets it hear only while the phone is unlocked with this app open on it",
				new String[]{"Car", "Phone"}, prefs.getBoolean(XfAssistant.PREF_LIVE_PHONE_MIC, false) ? 1 : 0,
				i -> save(prefs.edit().putBoolean(XfAssistant.PREF_LIVE_PHONE_MIC, i == 1))));
		live.add(choices(body, "While Gemini speaks", "Wait: the microphone rests until it has finished. "
						+ "Interrupt: you can talk over it; if it then cuts itself off, the car hears its own speakers",
				new String[]{"Wait", "Interrupt"}, prefs.getBoolean(XfAssistant.PREF_LIVE_BARGE_IN, false) ? 1 : 0,
				i -> save(prefs.edit().putBoolean(XfAssistant.PREF_LIVE_BARGE_IN, i == 1))));
		for (View v : live) v.setVisibility(isLive ? VISIBLE : GONE);
		choices(body, "GPS", "Trial. Car: the phone navigates by the car's GPS while connected, as Android Auto does. From the next connection",
				new String[]{"Phone", "Car"}, me.aap.fermata.projection.ProjectionLocation.wanted(getContext()) ? 1 : 0,
				i -> {
					me.aap.fermata.projection.ProjectionLocation.setWanted(getContext(), i == 1);
					// Off works at once; on needs the car asked, at the next connection.
					if (i == 0) me.app.fermatax.auto.carapps.XfCarGps.off();
				});
	}

	private void youtubePage() {
		PreferenceStore s = yt;
		if (s == null) return;
		LinearLayout body = page("YouTube");
		View[] upTo = new View[1];
		choices(body, "Highest quality", "On: a video starts at the best quality, up to the limit below. Off: YouTube chooses",
				new String[]{"Off", "On"}, s.getBooleanPref(YT_HIGHEST) ? 1 : 0, i -> {
			s.applyBooleanPref(YT_HIGHEST, i == 1);
			upTo[0].setVisibility(i == 1 ? VISIBLE : GONE);
		});
		int max = s.getIntPref(YT_MAX_QUALITY);
		upTo[0] = choices(body, "Up to", "The delayed picture is never drawn wider than 1280 px: more than 1080p only costs data and battery", new String[]{"720p", "1080p", "No limit"},
				max < 0 || max > 2 ? 1 : max, i -> s.applyIntPref(YT_MAX_QUALITY, i));
		upTo[0].setVisibility(s.getBooleanPref(YT_HIGHEST) ? VISIBLE : GONE);
		choices(body, "Skip ads", "Skips YouTube's video ads by itself", new String[]{"Off", "On"}, s.getBooleanPref(YT_SKIP_ADS) ? 1 : 0,
				i -> s.applyBooleanPref(YT_SKIP_ADS, i == 1));
		choices(body, "SponsorBlock", "Skips the sponsor segments inside a video that viewers have marked", new String[]{"Off", "On"},
				s.getBooleanPref(YT_SPONSOR_BLOCK) ? 1 : 0, i -> s.applyBooleanPref(YT_SPONSOR_BLOCK, i == 1));
	}

	private void lookPage() {
		LinearLayout body = page("Look");
		PreferenceStore a = app;
		Pref<IntSupplier> size = MainActivityPrefs.XF_CAR_CONTROLS_SIZE;
		if (a != null && size != null) {
			stepper(body, "Player controls", "The size of the player's bar and buttons. Auto fits the car screen", () -> {
				int v = CONTROLS_SIZES[nearest(CONTROLS_SIZES, a.getIntPref(size))];
				return v == 100 ? "Auto" : v + " %";
			}, step -> {
				int i = nearest(CONTROLS_SIZES, a.getIntPref(size)) + step;
				if (i >= 0 && i < CONTROLS_SIZES.length) a.applyIntPref(size, CONTROLS_SIZES[i]);
			}, dir -> {
				int i = nearest(CONTROLS_SIZES, a.getIntPref(size)) + dir;
				return i >= 0 && i < CONTROLS_SIZES.length;
			});
		}
		choices(body, "Motion", "Reduced: plain fades, nothing slides or grows", new String[]{"Full", "Reduced"},
				prefs.getBoolean(XfMotion.PREF_REDUCE_MOTION, false) ? 1 : 0,
				i -> save(prefs.edit().putBoolean(XfMotion.PREF_REDUCE_MOTION, i == 1)));
	}

	/** The dashboard's phone apps (Car screen → Dashboard apps): remove, add. */
	private void dashboardAppsPage() {
		Context c = getContext();
		LinearLayout body = page("Dashboard apps");
		LinkedHashSet<String> ids = dashApps(host);
		for (String id : ids) {
			App a = installed(c, id);
			LinearLayout r = listRow(body);
			if (a != null) {
				ImageView icon = new ImageView(c);
				icon.setImageDrawable(a.icon);
				LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(c, 36), dp(c, 36));
				lp.rightMargin = dp(c, 12);
				r.addView(icon, lp);
			}
			CharSequence label = a == null ? "App not installed" : a.label;
			r.addView(text(c, label, 16.5f, a == null ? MUTED : TEXT), new LinearLayout.LayoutParams(0, WRAP, 1));
			TextView remove = big("×", () -> {
				ids.remove(id);
				save(prefs.edit().putString(PREF_DASH_APPS, String.join(",", ids)));
				render();
			});
			remove.setTextSize(26);
			remove.setContentDescription("Remove " + label);
			r.addView(remove, dp(c, 52), dp(c, 52));
		}
		TextView add = big("Add app", () -> chooseApp("Add a dashboard app", ids, pkg -> {
			ids.add(pkg);
			save(prefs.edit().putString(PREF_DASH_APPS, String.join(",", ids)));
		}));
		XfProjMenuIcon plus = new XfProjMenuIcon("plus", BLUE);
		plus.setBounds(0, 0, dp(c, 24), dp(c, 24));
		add.setCompoundDrawablesRelative(plus, null, null, null);
		add.setCompoundDrawablePadding(dp(c, 8));
		body.addView(add, WRAP, dp(c, 52));
	}

	/** The apps with a place of their own: the phone app first (it has one until reset), then the others by name. */
	private List<String> placedApps() {
		List<String> pkgs = new ArrayList<>();
		for (String k : prefs.getAll().keySet()) {
			if (!k.startsWith(XfProjHost.PREF_APP_PLACE)) continue;
			String pkg = k.substring(XfProjHost.PREF_APP_PLACE.length());
			// The app list's own YouTube and Web keys move our side: set there, not here.
			if (!pkg.isEmpty() && !pkg.startsWith("xf:") && !host.appPlace(pkg).isEmpty()) pkgs.add(pkg);
		}
		Context c = getContext();
		pkgs.sort((x, y) -> String.valueOf(label(c, x)).compareToIgnoreCase(String.valueOf(label(c, y))));
		String dialer = host.dialerApp();
		if (dialer != null) {
			pkgs.remove(dialer);
			pkgs.add(0, dialer);
		}
		return pkgs;
	}

	private static CharSequence label(Context c, String pkg) {
		App a = installed(c, pkg);
		return (a == null) ? pkg : a.label;
	}

	/** "left, 40 %", "right", "whole screen". */
	private String placeText(String pkg) {
		String at = host.appPlace(pkg);
		if ("f".equals(at)) return "whole screen";
		int share = Math.round(host.appShare(pkg) * 100);
		return ("l".equals(at) ? "left" : "right") + ((share > 0) ? ", " + share + " %" : "");
	}

	/** Car screen → App place and width: each app's side (or the whole screen) and width; Add app, × to forget. */
	private void appPlacesPage() {
		Context c = getContext();
		LinearLayout body = page("App place and width");
		TextView note = text(c, "Opened from the menu, the app list, the dashboard or the wheel's keys, an app goes to its own side "
				+ "with its own width. With an app beside the dashboard, the next one takes the dashboard's place. Apps not listed "
				+ "open beside what is there", 13.5f, SUB);
		note.setPadding(0, 0, 0, dp(c, 12));
		body.addView(note, FULL, WRAP);
		List<String> pkgs = placedApps();
		for (String pkg : pkgs) {
			App a = installed(c, pkg);
			if (a != null) placeRow(body, pkg, a);
		}
		TextView add = big("Add app", () -> chooseApp("Add an app", new HashSet<>(pkgs), pkg -> save(prefs.edit()
				.putString(XfProjHost.PREF_APP_PLACE + pkg, "r").putFloat(XfProjHost.PREF_APP_SHARE + pkg, .5f))));
		XfProjMenuIcon plus = new XfProjMenuIcon("plus", BLUE);
		plus.setBounds(0, 0, dp(c, 24), dp(c, 24));
		add.setCompoundDrawablesRelative(plus, null, null, null);
		add.setCompoundDrawablePadding(dp(c, 8));
		body.addView(add, WRAP, dp(c, 52));
	}

	/** One app: Left / Right / Whole screen, its width under them, and × (the phone app: back to left, 40 %). */
	private void placeRow(LinearLayout body, String pkg, App a) {
		Context c = getContext();
		String at = host.appPlace(pkg);
		boolean whole = "f".equals(at);
		LinearLayout controls = column(c);
		LinearLayout top = new LinearLayout(c);
		top.setGravity(Gravity.CENTER_VERTICAL);
		top.addView(segmented(a.label + " place", new String[]{"Left", "Right", "Whole screen"},
				"l".equals(at) ? 0 : "r".equals(at) ? 1 : 2, i -> {
					SharedPreferences.Editor e = prefs.edit()
							.putString(XfProjHost.PREF_APP_PLACE + pkg, i == 0 ? "l" : i == 1 ? "r" : "f");
					float s = host.appShare(pkg);
					if (s > 0f) e.putFloat(XfProjHost.PREF_APP_SHARE + pkg, s); // the phone app's default made its own
					save(e);
					render();
				}));
		boolean dialer = pkg.equals(host.dialerApp());
		TextView forget = big("×", () -> {
			save(prefs.edit().remove(XfProjHost.PREF_APP_PLACE + pkg).remove(XfProjHost.PREF_APP_SHARE + pkg));
			render();
		});
		forget.setTextSize(26);
		forget.setContentDescription((dialer ? "Reset " : "Forget ") + a.label);
		LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(dp(c, 52), dp(c, 52));
		fp.leftMargin = dp(c, 10);
		top.addView(forget, fp);
		controls.addView(top, WRAP, WRAP);
		int[] shares = XfProjDrawer.SHARES;
		String[] labels = new String[shares.length];
		for (int i = 0; i < shares.length; i++) labels[i] = shares[i] + " %";
		int share = Math.round(host.appShare(pkg) * 100);
		LinearLayout widths = segmented(a.label + " width", labels, nearest(shares, (share > 0) ? share : 50), i -> {
			save(prefs.edit().putString(XfProjHost.PREF_APP_PLACE + pkg, host.appPlace(pkg))
					.putFloat(XfProjHost.PREF_APP_SHARE + pkg, shares[i] / 100f));
			render();
		});
		if (whole) {
			// The whole screen has no width to choose.
			widths.setAlpha(.35f);
			for (int i = 0; i < widths.getChildCount(); i++) widths.getChildAt(i).setEnabled(false);
		}
		LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(WRAP, WRAP);
		wp.topMargin = dp(c, 8);
		controls.addView(widths, wp);
		Row r = row(body, a.label.toString(), placeText(pkg) + (dialer ? " · the wheel's phone key too" : ""), controls);
		View title = ((ViewGroup) r.getChildAt(0)).getChildAt(0);
		if (title instanceof TextView) {
			int size = dp(c, 28);
			Drawable icon = (a.icon.getConstantState() == null) ? a.icon : a.icon.getConstantState().newDrawable();
			icon.setBounds(0, 0, size, size);
			((TextView) title).setCompoundDrawablesRelative(icon, null, null, null);
			((TextView) title).setCompoundDrawablePadding(dp(c, 10));
		}
	}

	/** The menu's items (Menu & Back → Menu items): on / off and their order within a group. */
	private void menuItemsPage() {
		Context c = getContext();
		LinearLayout body = page("Menu items");
		for (int i = 0; i < order.size(); i++) {
			String id = order.get(i);
			String label = LABELS[Arrays.asList(MENU_ITEMS).indexOf(id)];
			LinearLayout r = listRow(body);
			if (i == 0) {
				// Back is always in the menu: plain text, no switch or arrows (ux audit SS3).
				r.addView(text(c, label + " · always shown", 16.5f, MUTED), new LinearLayout.LayoutParams(0, WRAP, 1));
				continue;
			}
			Switch toggle = new Switch(c);
			int[][] states = {{android.R.attr.state_checked}, {}};
			toggle.setThumbTintList(new ColorStateList(states, new int[]{ORANGE, MUTED}));
			toggle.setTrackTintList(new ColorStateList(states, new int[]{0x88f97316, 0x44ffffff}));
			toggle.setText(label);
			toggle.setTextSize(16.5f);
			toggle.setTextColor(TEXT);
			toggle.setMinHeight(dp(c, 52));
			toggle.setChecked(enabled.contains(id));
			pressable(toggle, R_CONTROL);
			r.addView(toggle, new LinearLayout.LayoutParams(0, WRAP, 1));
			toggle.setOnCheckedChangeListener((b, on) -> {
				if (on) enabled.add(id);
				else enabled.remove(id);
				saveMenu();
				render();
			});
			for (int delta : new int[]{-1, 1}) {
				int next = i + delta;
				// Skip hidden items: every enabled arrow changes the stored, visible order.
				while (next > 0 && next < order.size() && !enabled.contains(order.get(next))) next += delta;
				int from = i, to = next;
				TextView arrow = big(delta < 0 ? "↑" : "↓", () -> {
					Collections.swap(order, from, to);
					saveMenu();
					render();
				});
				arrow.setContentDescription("Move " + label + (delta < 0 ? " up" : " down"));
				arrow.setEnabled(enabled.contains(id) && to >= 0 && to < order.size() &&
						menuGroup(id) == menuGroup(order.get(to)));
				arrow.setAlpha(arrow.isEnabled() ? 1f : .35f);
				LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(c, 52), dp(c, 52));
				lp.leftMargin = dp(c, 10);
				r.addView(arrow, lp);
			}
		}
	}

	private static int menuGroup(String id) {
		return switch (id) {
			case "back" -> 0; // Fixed footer action; always first in settings.
			case "dashboard" -> 1;
			case "youtube", "web" -> 2;
			case "history", "bookmarks" -> 3; // Share a single row.
			case "phone", "recent" -> 4;
			default -> 5; // Settings gear.
		};
	}

	private void saveMenu() {
		List<String> ids = new ArrayList<>(order);
		ids.retainAll(enabled);
		save(prefs.edit().putString(PREF_MENU_ITEMS, String.join(",", ids)));
	}

	/** The app grid (a side app, a dashboard app): a page of its own; a tap chooses and goes back. */
	private void chooseApp(String heading, Set<String> excluded, Consumer<String> choose) {
		open(() -> {
			Context c = getContext();
			PackageManager pm = c.getPackageManager();
			Set<String> seen = new HashSet<>(excluded);
			seen.add(c.getPackageName());
			List<ResolveInfo> apps = new ArrayList<>();
			Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
			for (ResolveInfo r : pm.queryIntentActivities(main, 0)) {
				if (r.activityInfo == null) continue;
				String pkg = r.activityInfo.packageName;
				if (!pkg.startsWith("com.google.android.apps.automotive.") && seen.add(pkg)) apps.add(r);
			}
			apps.sort(new ResolveInfo.DisplayNameComparator(pm));
			LinearLayout column = column(c);
			column.setPadding(dp(c, 24), dp(c, 18), dp(c, 24), 0);
			pane.addView(column, FULL, FULL);
			column.addView(heading(heading), FULL, WRAP);
			if (apps.isEmpty()) {
				column.addView(text(c, "No apps to add", T_BODY, MUTED), FULL, WRAP);
				return;
			}
			GridView grid = new GridView(c);
			grid.setNumColumns(GridView.AUTO_FIT);
			grid.setColumnWidth(dp(c, 130));
			grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
			grid.setAdapter(new BaseAdapter() {
				@Override public int getCount() { return apps.size(); }
				@Override public ResolveInfo getItem(int i) { return apps.get(i); }
				@Override public long getItemId(int i) { return i; }
				@Override public View getView(int i, View convert, ViewGroup parent) {
					TextView item = (TextView) convert;
					if (item == null) {
						item = text(c, "", T_BODY, TEXT);
						item.setGravity(Gravity.CENTER);
						item.setPadding(dp(c, 4), dp(c, 8), dp(c, 4), dp(c, 8));
						item.setMinHeight(dp(c, 96));
						item.setMaxLines(2);
						// GridView sets the item's pressed state: ripple + press scale + focus radius.
						pressable(item, R_CONTROL);
					}
					ResolveInfo a = getItem(i);
					item.setText(a.loadLabel(pm));
					Drawable icon = a.loadIcon(pm);
					icon.setBounds(0, 0, dp(c, 40), dp(c, 40));
					item.setCompoundDrawables(null, icon, null, null);
					return item;
				}
			});
			grid.setOnItemClickListener((g, v, position, id) -> {
				choose.accept(apps.get(position).activityInfo.packageName);
				back();
			});
			column.addView(grid, new LinearLayout.LayoutParams(FULL, 0, 1));
		});
	}

	// ------------------------------------------------------------------ rows and controls

	private void save(SharedPreferences.Editor editor) {
		editor.apply();
		host.onSettingsChanged();
	}

	/** The index of the value in {@code values} closest to {@code v}. */
	static int nearest(int[] values, int v) {
		int best = 0;
		for (int i = 1; i < values.length; i++) {
			if (Math.abs(values[i] - v) < Math.abs(values[best] - v)) best = i;
		}
		return best;
	}

	/** A row (.crow): the title (and a line under it) on the left, control on the right; returns the row. */
	private Row row(LinearLayout body, String title, @Nullable String sub, View control) {
		Context c = getContext();
		Row r = new Row(c);
		LinearLayout text = column(c);
		text.addView(text(c, title, 16.5f, TEXT), FULL, WRAP);
		TextView s = text(c, sub == null ? "" : sub, 13.5f, SUB);
		s.setMaxLines(4);
		s.setVisibility(sub == null || sub.isEmpty() ? GONE : VISIBLE);
		text.addView(s, FULL, WRAP);
		r.addView(text);
		r.addView(control);
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(FULL, WRAP);
		lp.bottomMargin = dp(c, 10);
		body.addView(r, lp);
		return r;
	}

	/** The line under a row's title, from its control's value (stepper) view. */
	private static TextView subtitleOf(View control) {
		View v = control;
		while (!(v instanceof Row)) v = (View) v.getParent();
		return (TextView) ((ViewGroup) ((Row) v).getChildAt(0)).getChildAt(1);
	}

	/** A plain list row (the dashboard apps, the menu items) in the rows' look. */
	private LinearLayout listRow(LinearLayout body) {
		Context c = getContext();
		LinearLayout r = new LinearLayout(c);
		r.setGravity(Gravity.CENTER_VERTICAL);
		r.setMinimumHeight(dp(c, 72));
		r.setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 10));
		r.setBackground(shape(c, ROW, 16, HAIR));
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(FULL, WRAP);
		lp.bottomMargin = dp(c, 10);
		body.addView(r, lp);
		return r;
	}

	/** Segmented choices (.seg): 48 dp segments, the chosen one orange; returns the row. */
	private View choices(LinearLayout body, String title, @Nullable String sub, String[] labels, int selected,
			IntConsumer changed) {
		return row(body, title, sub, segmented(title, labels, selected, changed));
	}

	/** The segments alone (.seg), for a row of its own or a row with more controls. */
	private LinearLayout segmented(String title, String[] labels, int selected, IntConsumer changed) {
		Context c = getContext();
		LinearLayout seg = new LinearLayout(c);
		int pad = dp(c, 3);
		seg.setPadding(pad, pad, pad, pad);
		seg.setBackground(shape(c, SEG, 12, 0));
		for (int i = 0; i < labels.length; i++) {
			int index = i;
			TextView b = text(c, labels[i], 14.5f, TAB_TEXT);
			b.setGravity(Gravity.CENTER);
			b.setSingleLine(true);
			b.setIncludeFontPadding(false);
			b.setMinWidth(dp(c, 74));
			b.setPadding(dp(c, 12), 0, dp(c, 12), 0);
			b.setFocusable(true);
			b.setOnClickListener(v -> {
				if (seg.getChildAt(index).isSelected()) return;
				select(seg, index, title);
				changed.accept(index);
			});
			pressable(b, 10);
			LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP, dp(c, 48));
			if (i > 0) lp.leftMargin = pad;
			seg.addView(b, lp);
		}
		select(seg, Math.max(0, Math.min(labels.length - 1, selected)), title);
		return seg;
	}

	private void select(LinearLayout seg, int index, String title) {
		for (int i = 0; i < seg.getChildCount(); i++) {
			TextView v = (TextView) seg.getChildAt(i);
			boolean on = i == index;
			v.setSelected(on);
			v.setTextColor(on ? ON_TEXT : TAB_TEXT);
			v.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
			v.setBackground(on ? shape(getContext(), ORANGE, 10, 0) : null);
			v.setContentDescription(title + ": " + v.getText() + (on ? ", selected" : ""));
		}
	}

	/** A −/+ stepper (.cstep) with 52 dp buttons; value shows its text. Returns the value view. */
	private TextView stepper(LinearLayout body, String title, @Nullable String sub, Supplier<String> value,
			IntConsumer step) {
		return stepper(body, title, sub, value, step, dir -> true);
	}

	private TextView stepper(LinearLayout body, String title, @Nullable String sub, Supplier<String> value,
			IntConsumer step, IntPredicate can) {
		Context c = getContext();
		LinearLayout r = new LinearLayout(c);
		r.setGravity(Gravity.CENTER_VERTICAL);
		TextView shown = text(c, "", 18, ORANGE_SOFT);
		shown.setGravity(Gravity.CENTER);
		shown.setMinWidth(dp(c, 84));
		TextView minus = big("−", null), plus = big("+", null);
		Runnable refresh = () -> {
			shown.setText(value.get());
			shown.setContentDescription(title + " " + shown.getText());
			for (TextView b : new TextView[]{minus, plus}) {
				boolean on = can.test(b == minus ? -1 : 1);
				b.setEnabled(on);
				b.setAlpha(on ? 1f : .35f);
			}
		};
		minus.setOnClickListener(v -> {
			step.accept(-1);
			refresh.run();
		});
		plus.setOnClickListener(v -> {
			step.accept(1);
			refresh.run();
		});
		minus.setContentDescription("Less " + title);
		plus.setContentDescription("More " + title);
		minus.setTextSize(22);
		plus.setTextSize(22);
		r.addView(minus, dp(c, 52), dp(c, 52));
		LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(WRAP, WRAP);
		vp.leftMargin = vp.rightMargin = dp(c, 10);
		r.addView(shown, vp);
		r.addView(plus, dp(c, 52), dp(c, 52));
		row(body, title, sub, r);
		refresh.run();
		return shown;
	}

	/** A 52 dp button (.big): a stepper's −/+, "Edit ›", the side app. */
	private TextView big(String label, @Nullable Runnable action) {
		Context c = getContext();
		TextView b = text(c, label, 15, TEXT);
		b.setGravity(Gravity.CENTER);
		b.setSingleLine(true);
		b.setIncludeFontPadding(false);
		b.setMinWidth(dp(c, 52));
		b.setMinHeight(dp(c, 52));
		b.setPadding(dp(c, 18), 0, dp(c, 18), 0);
		b.setBackground(shape(c, 0x10ffffff, 12, 0x22ffffff));
		b.setFocusable(true);
		if (action != null) b.setOnClickListener(v -> action.run());
		pressable(b, 12);
		return b;
	}

	/**
	 * A row's layout: the text column beside the control, or the control under the text when both don't fit
	 * (a narrow car screen, a long segmented choice). At least 72 dp tall.
	 */
	@VisibleForTesting
	static final class Row extends ViewGroup {
		private boolean stacked;

		Row(Context c) {
			super(c);
			setMinimumHeight(dp(c, 72));
			setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 10));
			setBackground(shape(c, ROW, 16, HAIR));
		}

		boolean isStacked() {
			return stacked;
		}

		@Override
		protected void onMeasure(int w, int h) {
			Context c = getContext();
			int width = MeasureSpec.getSize(w);
			int inner = Math.max(0, width - getPaddingLeft() - getPaddingRight());
			int gap = dp(c, 16);
			View text = getChildAt(0), control = getChildAt(1);
			control.measure(MeasureSpec.makeMeasureSpec(inner, MeasureSpec.AT_MOST),
					MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
			int cw = control.getMeasuredWidth();
			stacked = inner - cw - gap < dp(c, 150);
			int tw = stacked ? inner : inner - cw - gap;
			text.measure(MeasureSpec.makeMeasureSpec(tw, MeasureSpec.EXACTLY),
					MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
			int content = stacked ? text.getMeasuredHeight() + dp(c, 8) + control.getMeasuredHeight() :
					Math.max(text.getMeasuredHeight(), control.getMeasuredHeight());
			setMeasuredDimension(width, Math.max(getMinimumHeight(), content + getPaddingTop() + getPaddingBottom()));
		}

		@Override
		protected void onLayout(boolean changed, int l, int t, int r, int b) {
			View text = getChildAt(0), control = getChildAt(1);
			int left = getPaddingLeft(), right = r - l - getPaddingRight(), h = b - t;
			int tw = text.getMeasuredWidth(), th = text.getMeasuredHeight();
			int cw = control.getMeasuredWidth(), ch = control.getMeasuredHeight();
			boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
			if (stacked) {
				int top = (h - th - dp(getContext(), 8) - ch) / 2;
				text.layout(left, top, left + tw, top + th);
				int cl = rtl ? right - cw : left;
				int ct = top + th + dp(getContext(), 8);
				control.layout(cl, ct, cl + cw, ct + ch);
			} else {
				int tl = rtl ? right - tw : left, cl = rtl ? left : right - cw;
				text.layout(tl, (h - th) / 2, tl + tw, (h - th) / 2 + th);
				control.layout(cl, (h - ch) / 2, cl + cw, (h - ch) / 2 + ch);
			}
		}
	}

	// ------------------------------------------------------------------ stores

	@Nullable
	private static PreferenceStore findYoutubeStore() {
		try {
			FermataAddon a = FermataApplication.get().getAddonManager().getAddon(XfConfig.YOUTUBE_ADDON_CLASS);
			return a instanceof PreferenceStore s ? s : null;
		} catch (Throwable unavailable) {
			return null;
		}
	}

	@Nullable
	private static PreferenceStore findAppStore() {
		try {
			return MainActivityPrefs.get();
		} catch (Throwable unavailable) {
			return null;
		}
	}
}
