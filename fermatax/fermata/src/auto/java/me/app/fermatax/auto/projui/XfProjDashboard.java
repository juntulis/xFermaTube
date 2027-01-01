package me.app.fermatax.auto.projui;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;

import me.aap.fermata.ui.carapps.PhoneAppsStatus;
import me.aap.fermata.ui.glass.nav.AutomotiveNavNotificationService;
import me.aap.fermata.ui.glass.nav.NavTurnInfo;
import me.aap.fermata.xf.XfContinueSource;
import me.aap.fermata.xf.XfDayNight;
import me.aap.fermata.xf.XfLog;
import me.aap.fermata.xf.XfNotifState;
import me.app.fermatax.auto.carapps.CarDisplayClient;

/**
 * The car screen's dashboard, "Horizon" (docs/design/dashboard-v5.html): the sky of the next ten hours
 * ({@link XfHorizon}) with the assistant and settings over it, what plays below ({@link XfProjDock}), and
 * everything else one tap away in {@link XfProjLibrary}. One look by day and night: the sky itself is what changes.
 */
@SuppressLint("ViewConstructor")
public final class XfProjDashboard extends FrameLayout {
	private static final String TAG = "XfProjDashboard";
	/** The round buttons in design px: the disc, how far around it a touch still counts, their place. */
	private static final float DISC = 96, EDGE = 9, BUTTON_TOP = 22, BUTTON_GAP = 20, BUTTON_ICON = 42;
	private static final int DISC_COLOUR = 0x9e0a0f1a;
	/** The headline's top: over the player, beside another app ("•••" is above it), under the buttons. */
	private static final float HEAD_TOP = 32, HEAD_TOP_NARROW = 92, HEAD_TOP_TINY = 134;

	static final int HELPER_HIDDEN = 0, HELPER_OK = 1, HELPER_WAIT = 2, HELPER_FAILED = 3;

	/** The dashboard the pages beside it take their colours from; the colours are in the log already. */
	@Nullable private static WeakReference<XfProjDashboard> painter;
	private static boolean loggedColours;

	private final XfProjHost host;
	private final XfHorizon horizon;
	private final XfProjDock dock;
	private final ImageView mic, settings, more;
	@Nullable private XfProjLibrary library;
	private boolean libraryOpen, weatherPending, reduced;
	private XfDashGeo geo;
	/** The menu island over our top corners: how far it reaches down at the left, in from the right (px). */
	private int islandLeft, islandRight;

	private final Runnable minuteTick = this::onMinute, weatherTick = this::refreshWeather, navCheck = this::refreshNav,
			playChanged = this::refreshPlayer;
	private final AutomotiveNavNotificationService.NavListener navListener = i -> refreshNav();
	// A field: XfWeather keeps only a weak reference, so the dashboard isn't held while it waits.
	private final XfWeather.Callback weatherCallback = this::onWeather;
	private final XfNotifState.Listener messages = new XfNotifState.Listener() {
		@Override
		public void onMessage(XfNotifState.Message m) {
			dock.showMessage();
		}

		@Override
		public void onMessageRemoved(String key) {
			dock.showMessage();
		}

		@Override
		public void onCountsChanged() {
			dock.showMessage();
		}
	};

	public XfProjDashboard(Context c, XfProjHost host) {
		super(c);
		this.host = host;
		setClickable(true);
		// The side menu lies over the sky, not beside it (our padding is its room).
		setClipToPadding(false);
		horizon = new XfHorizon(c, this::openNav);
		addView(horizon);
		dock = new XfProjDock(c, host, this::openLibrary, horizon::setFilmEnds);
		addView(dock);
		more = button(apps(), "Apps", this::openLibrary);
		mic = button(icon(XfSkyIcons.MIC), "Voice assistant", host::startVoiceAssistant);
		settings = button(icon(XfSkyIcons.SETTINGS), "Settings", () -> host.showSettings(null));
		reduced = XfMotion.reduced(c);
	}

	/** The side menu's Apps icon: {@link XfProjLibrary} is the same thing, one touch away. */
	static Drawable apps() {
		return new XfProjRail.Grid(0xffffffff, XfProjRail.PRI);
	}

	private static Drawable icon(String path) {
		return new XfProjDashboardViews.LineIcon(path, 0xffffffff, 1.9f);
	}

	private ImageView button(Drawable icon, String name, Runnable action) {
		ImageView b = new ImageView(getContext());
		b.setImageDrawable(icon);
		b.setContentDescription(name);
		b.setFocusable(true);
		b.setOnClickListener(v -> action.run());
		XfMotion.press(b);
		addView(b);
		return b;
	}

	// ------------------------------------------------------------------ layout

	@Override
	protected void onMeasure(int w, int h) {
		int width = MeasureSpec.getSize(w), height = MeasureSpec.getSize(h);
		setMeasuredDimension(width, height);
		if (width == 0 || height == 0) return;
		XfDashGeo g = XfDashGeo.of(width, height, getPaddingLeft(), getResources().getDisplayMetrics().density);
		if (geo == null || geo.s() != g.s()) dress(g.s());
		geo = g;
		more.setVisibility(g.tiny() ? VISIBLE : GONE);
		float headTop = g.tiny() ? HEAD_TOP_TINY : g.narrow() ? HEAD_TOP_NARROW : HEAD_TOP;
		if (islandLeft > 0) headTop = Math.max(headTop, islandLeft / g.s() + 12);
		float headRight = g.tiny() ? g.w() - g.right() : buttonsRight() / g.s() - 2 * DISC - BUTTON_GAP - 24;
		horizon.setFrame(g, headTop, headRight);
		dock.setFrame(g);
		exactly(horizon, width, height);
		exactly(dock, Math.round(g.avail() * g.s()), Math.round(XfProjDock.HEIGHT * g.s()));
		int touch = Math.round((DISC + 2 * EDGE) * g.s());
		for (View b : new View[]{more, mic, settings}) exactly(b, touch, touch);
		if (library != null) {
			library.setFrame(getPaddingLeft(), g.s());
			exactly(library, width, height);
		}
	}

	private static void exactly(View v, int w, int h) {
		v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
	}

	/** The right edge of the last round button (px). */
	private float buttonsRight() {
		return Math.min(geo.w() * geo.s() - geo.right() * geo.s(), getMeasuredWidth() - islandRight);
	}

	@Override
	protected void onLayout(boolean changed, int l, int t, int r, int b) {
		if (geo == null) return;
		float s = geo.s();
		place(horizon, 0, 0);
		place(dock, Math.round(geo.left() * s), Math.round((XfProjDock.TOP + geo.off()) * s));
		float x = buttonsRight() - (DISC + EDGE) * s;
		int y = Math.round((BUTTON_TOP - EDGE) * s);
		for (View v : new View[]{settings, mic, more}) {
			place(v, Math.round(x), y);
			x -= (DISC + BUTTON_GAP) * s;
		}
		if (library != null) place(library, 0, 0);
		// Also when only a parent moved (the split's sides swapped); not during the layout pass: a change
		// asks for another one (and changes nothing the next time, so it settles).
		post(this::avoidIsland);
	}

	private static void place(View v, int x, int y) {
		if (v.getVisibility() != GONE) v.layout(x, y, x + v.getMeasuredWidth(), y + v.getMeasuredHeight());
	}

	/** The round buttons at this scale. */
	private void dress(float s) {
		int edge = Math.round(EDGE * s), pad = Math.round((DISC + 2 * EDGE - BUTTON_ICON) / 2 * s);
		for (ImageView b : new ImageView[]{more, mic, settings}) {
			GradientDrawable disc = new GradientDrawable();
			disc.setShape(GradientDrawable.OVAL);
			disc.setColor(DISC_COLOUR);
			Drawable back = new InsetDrawable(disc, edge);
			b.setBackground(back);
			// After the background: an InsetDrawable sets its insets as the view's padding.
			b.setPadding(pad, pad, pad, pad);
			XfProjDock.feedback(b, (DISC / 2 + EDGE) * s);
			b.setForeground(new InsetDrawable(b.getForeground(), edge));
		}
	}

	@Override
	protected void onSizeChanged(int w, int h, int oldW, int oldH) {
		super.onSizeChanged(w, h, oldW, oldH);
		// An app came beside us or went away: perhaps the navigation itself.
		post(navCheck);
	}

	/**
	 * The menu island floats over the top corner of its edge: the headline goes under it, the buttons beside it.
	 * In a split with the dashboard away from the island's edge nothing moves.
	 */
	public void avoidIsland() {
		Rect isle = host.menuIslandRect();
		int fromTop = 0, fromRight = 0;
		if (isle != null && getWidth() > 0 && geo != null) {
			int[] at = new int[2];
			getLocationInWindow(at);
			int left = at[0], right = at[0] + getWidth(), top = at[1];
			boolean over = isle.top < top + 200 * geo.s() && isle.bottom > top && isle.right > left && isle.left < right;
			if (over && isle.centerX() < (left + right) / 2) fromTop = isle.bottom - top;
			// At most what still leaves the headline its room.
			else if (over) fromRight = Math.min(getWidth() / 3, right - isle.left + Math.round(12 * geo.s()));
		}
		if (fromTop == islandLeft && fromRight == islandRight) return;
		islandLeft = fromTop;
		islandRight = fromRight;
		requestLayout();
	}

	// ------------------------------------------------------------------ Library

	private void openLibrary() {
		if (libraryOpen) return;
		libraryOpen = true;
		if (library == null) {
			library = new XfProjLibrary(getContext(), host, this::closeLibrary);
			if (geo != null) library.setFrame(getPaddingLeft(), geo.s());
			addView(library);
		} else {
			library.refresh();
		}
		library.enter();
		horizon.setCovered(true);
	}

	private void closeLibrary() {
		XfProjLibrary l = library;
		if (!libraryOpen || l == null) return;
		libraryOpen = false;
		horizon.setCovered(false);
		l.exit(() -> {
			if (!libraryOpen) l.setVisibility(GONE);
		});
	}

	/** Back: Library closes. False when it wasn't open (there is nowhere further back from here). */
	public boolean back() {
		if (!libraryOpen) return false;
		closeLibrary();
		return true;
	}

	/** The message that just came is seen here, below the sky: it need not lie over it as well. */
	public boolean shows(@NonNull XfNotifState.Message m) {
		return isShown() && !libraryOpen && dock.shows(m);
	}

	// ------------------------------------------------------------------ lifecycle

	@Override
	protected void onAttachedToWindow() {
		super.onAttachedToWindow();
		XfNotifState.get().addListener(messages);
		XfContinueSource.addListener(playChanged);
		host.addPlaybackListener(playChanged);
		painter = new WeakReference<>(this);
		refresh();
		onMinute();
		// Calls back at once with the current maneuver.
		AutomotiveNavNotificationService.registerListener(navListener);
	}

	@Override
	protected void onDetachedFromWindow() {
		removeCallbacks(minuteTick);
		removeCallbacks(weatherTick);
		removeCallbacks(navCheck);
		// Off the car screen: the pages go back to the app's own look (unless a newer dashboard took over).
		WeakReference<XfProjDashboard> p = painter;
		if (p == null || p.get() == this || p.get() == null) {
			painter = null;
			loggedColours = false;
			XfDayNight.setCarNight(null);
		}
		AutomotiveNavNotificationService.unregisterListener(navListener);
		host.removePlaybackListener(playChanged);
		XfContinueSource.removeListener(playChanged);
		XfNotifState.get().removeListener(messages);
		super.onDetachedFromWindow();
	}

	@Override
	public void onVisibilityAggregated(boolean isVisible) {
		super.onVisibilityAggregated(isVisible);
		if (isVisible) {
			// Refresh only while the dashboard is on screen; coming back catches up at once.
			horizon.tick();
			refreshWeather();
			return;
		}
		removeCallbacks(weatherTick);
		// Something was opened, from here or elsewhere: the next time starts with the sky.
		if (!libraryOpen || library == null) return;
		libraryOpen = false;
		library.setVisibility(GONE);
		horizon.setCovered(false);
	}

	public void refresh() {
		boolean less = XfMotion.reduced(getContext());
		if (less != reduced) {
			reduced = less;
			for (View b : new View[]{more, mic, settings}) XfMotion.press(b);
			dock.rebuild();
		}
		// With the side menu there is a clock on the screen already.
		horizon.setShowClock(!XfProjRail.on(host.prefs()));
		horizon.tick();
		dock.refresh();
		if (libraryOpen && library != null) library.refresh();
		refreshNav();
		refreshWeather();
		applyColours();
	}

	private void refreshPlayer() {
		dock.refresh();
	}

	private void onMinute() {
		removeCallbacks(minuteTick);
		if (!isAttachedToWindow()) return;
		if (isShown()) horizon.tick();
		// The pages' colours follow the forecast also while a page of ours covers the dashboard.
		else if (XfWeather.untilNextFetch() == 0) refreshWeather();
		applyColours();
		postDelayed(minuteTick, 60_000L - System.currentTimeMillis() % 60_000L + 250);
	}

	/** One look, day and night: the pages beside the dashboard are told so. */
	private void applyColours() {
		if (!isAttachedToWindow()) return;
		XfDayNight.setCarNight(false);
		if (loggedColours) return;
		loggedColours = true;
		XfLog.i(TAG, "colours: light (auto)");
	}

	// ------------------------------------------------------------------ navigation

	private void refreshNav() {
		removeCallbacks(navCheck);
		NavTurnInfo i = AutomotiveNavNotificationService.getCurrentInfo();
		long now = System.currentTimeMillis();
		if (!XfProjNavCard.showable(i, now)) {
			horizon.setNav(null, false);
			return;
		}
		// Beside us it shows its next turn itself.
		horizon.setNav(i, !(host.isSplitOpen() && navApp(i).equals(host.sideApp())));
		// It goes by itself once nothing new came for a while.
		postDelayed(navCheck, Math.max(1000, i.getTimestamp() + XfProjNavCard.STALE_MS - now + 50));
	}

	private static String navApp(NavTurnInfo i) {
		return i.getPackageName().isEmpty() ? XfProjNavCard.DEFAULT_NAV_APP : i.getPackageName();
	}

	private void openNav() {
		host.openAppAt(navApp(AutomotiveNavNotificationService.getCurrentInfo()), XfProjHost.SIDE_DEFAULT);
	}

	// ------------------------------------------------------------------ weather

	private void refreshWeather() {
		removeCallbacks(weatherTick);
		if (!isAttachedToWindow() || weatherPending) return;
		weatherPending = true;
		XfWeather.load(getContext(), weatherCallback);
	}

	private void onWeather(@Nullable XfWeather result, @NonNull XfWeather.Status state) {
		weatherPending = false;
		if (!isAttachedToWindow()) return;
		showWeather(result, state);
		// While the dashboard stays open: when XfWeather would fetch again (15 min after a success, 60 s after
		// a failure), and at least a minute apart (no permission: check again in a minute).
		removeCallbacks(weatherTick);
		if (isShown()) postDelayed(weatherTick, Math.max(XfWeather.RETRY_MS, XfWeather.untilNextFetch()));
	}

	void showWeather(@Nullable XfWeather result, @NonNull XfWeather.Status state) {
		horizon.setForecast(result, switch (state) {
			case READY -> null;
			case NO_PERMISSION -> "Allow location on the phone for the weather";
			case UNAVAILABLE -> "Weather couldn't update";
		});
	}

	// ------------------------------------------------------------------ shared with Library and the menu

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

	/** "+466 ms", "0 ms", "−120 ms". */
	public static String delayLabel(int ms) {
		return ms < 0 ? "−" + (-(long) ms) + " ms" : ms == 0 ? "0 ms" : "+" + ms + " ms";
	}
}
