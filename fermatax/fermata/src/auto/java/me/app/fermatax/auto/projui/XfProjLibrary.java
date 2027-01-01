package me.app.fermatax.auto.projui;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.BatteryManager;
import android.os.Build;
import android.os.SystemClock;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.function.Consumer;

import me.aap.fermata.projection.CarLinkState;
import me.aap.fermata.ui.carapps.PhoneAppsStatus;
import me.aap.fermata.xf.XfCallState;
import me.aap.fermata.xf.XfNotifState;
import me.app.fermatax.auto.carapps.CarDisplayClient;
import me.app.fermatax.auto.carapps.XfPhoneSound;

import static me.app.fermatax.auto.projui.XfProjDashboardViews.*;

/**
 * Everything the horizon does not show (docs/design/dashboard-v5.html, its Library button; on the screen it is
 * called Apps): our own pages, the phone apps, and how the car link does. It covers the whole dashboard; the ×
 * button closes it, and so does opening anything from it (back on the dashboard, the sky shows).
 * <p>
 * Sizes are design px (Taycan's 1602 × 720), text included, times the scale of {@link #setFrame}. The tiles that
 * don't fit scroll between the title and the status line, which both stay.
 */
@SuppressLint("ViewConstructor")
final class XfProjLibrary extends FrameLayout {
	/** Opaque: the sky and the big headline under it must not get in the way of reading. */
	private static final int PANEL = 0xff0b111b, TILE = 0xff1e2734, TILE_QUIET = 0xff151d28, CLOSE = 0x1affffff;
	/** Unread count: white on it has 4.8 : 1. */
	private static final int UNREAD = 0xffd92c3f;
	/** Left of the content past the side menu; right of it, and under NARROW_W (an app beside us). */
	private static final int PAD_LEFT = 24, PAD_RIGHT = 48, PAD_RIGHT_NARROW = 29, NARROW_W = 1200;
	private static final int TOP = 22, HEAD_H = 96, SCROLL_TOP = 126, STATUS_H = 56, STATUS_BOTTOM = 18;
	/** Tiles: at least TILE_MIN wide, as many in a row as fit; ICON is the box of a glyph or an app's icon. */
	private static final int TILE_MIN = 160, TILE_H = 150, TILE_GAP = 18, TILE_RADIUS = 28, ICON = 64;
	/** × : a 96 px disc that takes touches 9 px around it (114 px, 76 dp). */
	private static final int CLOSE_TOUCH = 114, CLOSE_EDGE = 9, CLOSE_ICON = 56;
	private static final int RISE = 24;
	private static final long ENTER_MS = 260, EXIT_MS = 160;

	private final XfProjHost host;
	private final Runnable onClose;
	private int leftInset;
	private float scale = 1f;
	/** On screen now: the listeners redraw only then, coming back catches up at once. */
	private boolean seen;
	/** Going away: no more taps, and close is asked for once. */
	private boolean leaving;

	// Built again when the scale or reduce motion changes (build).
	private FrameLayout panel;
	private TextView title;
	private ImageView closeButton;
	private ScrollView scroll;
	private Grid play, phones;
	private LinearLayout status, linkItem, soundItem, batteryItem;
	private TextView link, sound, battery;
	private GradientDrawable soundDot;
	private BatteryIcon batteryIcon;
	private boolean builtReduced;
	private int batteryPct = -1;

	private final Map<String, Badge> badges = new HashMap<>();
	@Nullable private String phonesKey, dialer;

	/** Unread / missed-call badge of a phone app's tile. */
	private static final class Badge {
		final CharSequence label;
		final View tile;
		final TextView bubble;
		final PingDot dot;

		Badge(CharSequence label, View tile, TextView bubble, PingDot dot) {
			this.label = label;
			this.tile = tile;
			this.bubble = bubble;
			this.dot = dot;
		}
	}

	/** @param close the × button, and anything opened from here: hides the panel (with {@link #exit}) */
	XfProjLibrary(Context c, XfProjHost host, Runnable close) {
		super(c);
		this.host = host;
		onClose = close;
		// Between the tiles a touch does nothing: it neither closes the panel nor reaches the sky.
		setClickable(true);
		setBackgroundColor(PANEL);
		build();
		refresh();
	}

	private int px(float design) { return Math.round(design * scale); }

	/** px of the left edge taken by the side menu, and the design scale (view px a design px; Taycan 1.0). */
	void setFrame(int leftInset, float scale) {
		if ((leftInset == this.leftInset) && (scale == this.scale)) return;
		boolean rescaled = scale != this.scale;
		this.leftInset = leftInset;
		this.scale = scale;
		if (rescaled) {
			build();
			refresh();
		}
		panel.requestLayout();
	}

	private void build() {
		Context c = getContext();
		builtReduced = XfMotion.reduced(c);
		removeAllViews();
		badges.clear();
		phonesKey = null;
		// Its content moves on the way in and out, the background only fades.
		panel = new FrameLayout(c);
		addView(panel, new LayoutParams(FULL, FULL));

		LinearLayout body = column(c);
		scroll = new ScrollView(c);
		scroll.setVerticalScrollBarEnabled(false);
		// More above or below: the tiles fade out at that edge.
		scroll.setVerticalFadingEdgeEnabled(true);
		scroll.setFadingEdgeLength(px(48));
		scroll.addView(body, new LayoutParams(FULL, WRAP));
		panel.addView(scroll, new LayoutParams(FULL, FULL));
		play = section(body, "Play here", 8);
		tile(play, "YouTube", "youtube", this::openYoutube);
		tile(play, "Web", "web", host::openWeb);
		tile(play, "History", "history", host::openYoutubeHistory);
		tile(play, "Bookmarks", "bookmarks", host::openWebBookmarks);
		tile(play, "Files", "files", host::openFiles);
		phones = section(body, "Phone apps, open beside", 30);

		title = label("Apps", 46, TEXT);
		title.setTypeface(Typeface.create(Typeface.DEFAULT, 600, false));
		panel.addView(title, new LayoutParams(FULL, px(HEAD_H)));
		closeButton = new ImageView(c);
		closeButton.setImageDrawable(new LineIcon("M6 6l12 12M18 6l-12 12", TEXT, 2f));
		closeButton.setBackground(new InsetDrawable(round(CLOSE, HEAD_H / 2f), px(CLOSE_EDGE)));
		// After the background: an InsetDrawable sets its insets as the view's padding.
		int p = px((CLOSE_TOUCH - CLOSE_ICON) / 2f);
		closeButton.setPadding(p, p, p, p);
		closeButton.setContentDescription("Close library");
		closeButton.setFocusable(true);
		closeButton.setOnClickListener(v -> close());
		feedback(closeButton, HEAD_H / 2f, CLOSE_EDGE);
		panel.addView(closeButton, new LayoutParams(px(CLOSE_TOUCH), px(CLOSE_TOUCH), Gravity.TOP | Gravity.RIGHT));

		// How the phone is linked · the car sound helper · the phone's battery.
		status = new LinearLayout(c);
		status.setGravity(Gravity.CENTER_VERTICAL);
		panel.addView(status, new LayoutParams(FULL, px(STATUS_H), Gravity.BOTTOM));
		link = label("", 28, LIGHT_STATUS);
		linkItem = statusItem(round(LIVE, 7), 14, 14, link);
		sound = label("", 28, LIGHT_STATUS);
		soundDot = round(ORANGE_SOFT, 7);
		soundItem = statusItem(soundDot, 14, 14, sound);
		battery = label("", 28, LIGHT_STATUS);
		battery.setFontFeatureSettings("tnum");
		batteryIcon = new BatteryIcon(LIGHT_STATUS);
		batteryItem = statusItem(batteryIcon, 46, 25, battery);
	}

	private LinearLayout statusItem(Drawable mark, int w, int h, TextView text) {
		LinearLayout item = new LinearLayout(getContext());
		item.setGravity(Gravity.CENTER_VERTICAL);
		ImageView v = new ImageView(getContext());
		v.setScaleType(ImageView.ScaleType.FIT_XY);
		v.setImageDrawable(mark);
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(w), px(h));
		lp.rightMargin = px(12);
		item.addView(v, lp);
		item.addView(text, WRAP, WRAP);
		LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(WRAP, WRAP);
		ip.rightMargin = px(36);
		status.addView(item, ip);
		return item;
	}

	private Grid section(LinearLayout body, String name, int above) {
		TextView head = label(name, 28, LIGHT_STATUS);
		LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(FULL, WRAP);
		hp.topMargin = px(above);
		body.addView(head, hp);
		Grid grid = new Grid(getContext());
		LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(FULL, WRAP);
		gp.topMargin = px(14);
		gp.bottomMargin = px(4);
		body.addView(grid, gp);
		return grid;
	}

	/** One of our own pages. Dragged to a half, it opens there (XfSideDrop). */
	private void tile(Grid grid, String name, String id, Runnable action) {
		FrameLayout tile = tile(grid, name, new XfProjMenuIcon(id, TEXT), TILE, TEXT);
		tile.setOnClickListener(v -> open(action));
		XfSideDrop.bind(host, tile, null, action);
	}

	private void phoneTile(App app) {
		Context c = getContext();
		FrameLayout tile = tile(phones, app.label, app.icon, TILE, TEXT);
		tile.setOnClickListener(v -> open(() -> host.openAppAt(app.pkg, XfProjHost.SIDE_DEFAULT)));
		XfSideDrop.bind(host, tile, app.pkg, null);
		if (app.pkg.equals(host.sideApp())) {
			// The app beside us now.
			View mark = new View(c);
			mark.setBackground(round(BLUE, 3));
			LayoutParams mp = new LayoutParams(px(46), px(5), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
			mp.bottomMargin = px(9);
			tile.addView(mark, mp);
		}
		// Unread messages: the count's left edge stays over the icon's right side, however wide it is.
		TextView bubble = label("", 22, 0xffffffff);
		bubble.setTypeface(Typeface.DEFAULT_BOLD);
		bubble.setGravity(Gravity.CENTER);
		bubble.setMinWidth(px(36));
		bubble.setPadding(px(9), 0, px(9), 0);
		GradientDrawable red = round(UNREAD, 18);
		red.setStroke(px(3), TILE);
		bubble.setBackground(red);
		bubble.setVisibility(GONE);
		bubble.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
		bubble.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> v.setTranslationX(px(14) + (r - l) / 2f));
		LayoutParams up = new LayoutParams(WRAP, px(36), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
		up.topMargin = px(8);
		tile.addView(bubble, up);
		// A missed call: a dot with a ping over the icon's corner.
		PingDot dot = new PingDot(c, scale);
		dot.setVisibility(GONE);
		dot.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
		LayoutParams dp = new LayoutParams(px(PingDot.BOX), px(PingDot.BOX), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
		dot.setTranslationX(px(ICON / 2f));
		tile.addView(dot, dp);
		badges.put(app.pkg, new Badge(app.label, tile, bubble, dot));
	}

	private FrameLayout tile(Grid grid, CharSequence name, Drawable icon, int color, int ink) {
		Context c = getContext();
		FrameLayout tile = new FrameLayout(c);
		tile.setBackground(round(color, TILE_RADIUS));
		tile.setFocusable(true);
		tile.setContentDescription(name);
		feedback(tile, TILE_RADIUS, 0);
		ImageView image = new ImageView(c);
		image.setImageDrawable(icon);
		if (icon instanceof XfProjMenuIcon) {
			int p = px(4);
			image.setPadding(p, p, p, p);
		}
		LayoutParams ip = new LayoutParams(px(ICON), px(ICON), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
		ip.topMargin = px(20);
		tile.addView(image, ip);
		TextView text = label(name, 27, ink);
		text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
		text.setGravity(Gravity.CENTER);
		LayoutParams tp = new LayoutParams(FULL, px(40), Gravity.BOTTOM);
		tp.setMargins(px(5), 0, px(5), px(18));
		tile.addView(text, tp);
		grid.addView(tile);
		return tile;
	}

	private TextView label(CharSequence s, int size, int color) {
		TextView t = new TextView(getContext());
		t.setText(s);
		t.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * scale);
		t.setTextColor(color);
		t.setGravity(Gravity.CENTER_VERTICAL);
		t.setIncludeFontPadding(false);
		t.setSingleLine();
		t.setEllipsize(TextUtils.TruncateAt.END);
		return t;
	}

	private GradientDrawable round(int color, float radius) {
		GradientDrawable d = new GradientDrawable();
		d.setColor(color);
		d.setCornerRadius(radius * scale);
		return d;
	}

	/** {@link XfProjDashboardViews#pressable} in design px: ripple, press scale and the focus ring's radius. */
	private void feedback(View v, float radius, int inset) {
		v.setForeground(new RippleDrawable(ColorStateList.valueOf(PRESSED), null,
				new InsetDrawable(round(0xffffffff, radius), px(inset))));
		XfMotion.press(v);
		XfFocusRing.setRadius(v, radius * scale / getResources().getDisplayMetrics().density);
	}

	// ------------------------------------------------------------------ opening and closing

	/** Back to the video that plays or waits, as it is; with none, YouTube's home. */
	private void openYoutube() {
		String playing = host.nowPlayingTitle();
		if ((playing == null) || playing.isEmpty()) host.openYoutube();
		else host.showYoutube();
	}

	private void open(Runnable action) {
		if (leaving) return;
		action.run();
		close();
	}

	private void close() {
		if (!leaving) onClose.run();
	}

	/** Comes in over the sky: fades in while its content rises 24 px. */
	void enter() {
		Context c = getContext();
		leaving = false;
		animate().cancel();
		panel.animate().cancel();
		scroll.scrollTo(0, 0);
		setVisibility(VISIBLE);
		setAlpha(0f);
		long ms = XfMotion.dur(c, ENTER_MS);
		animate().alpha(1f).setDuration(ms).setInterpolator(XfMotion.STANDARD).start();
		panel.setTranslationY(XfMotion.reduced(c) ? 0 : px(RISE));
		panel.animate().translationY(0).setDuration(ms).setInterpolator(XfMotion.EMPHASIZED_DECEL).start();
	}

	/** Fades out, then end runs (it removes or hides the panel); dropped when {@link #enter} comes first. */
	void exit(@Nullable Runnable end) {
		Context c = getContext();
		leaving = true;
		animate().cancel();
		panel.animate().cancel();
		long ms = XfMotion.dur(c, EXIT_MS);
		if (!XfMotion.reduced(c)) {
			panel.animate().translationY(px(RISE)).setDuration(ms).setInterpolator(XfMotion.EMPHASIZED_ACCEL).start();
		}
		animate().alpha(0f).setDuration(ms).setInterpolator(XfMotion.EMPHASIZED_ACCEL).withEndAction(end).start();
	}

	@Override
	public boolean onInterceptTouchEvent(MotionEvent e) {
		return leaving || super.onInterceptTouchEvent(e);
	}

	// ------------------------------------------------------------------ layout

	@Override
	protected void onMeasure(int w, int h) {
		int width = MeasureSpec.getSize(w);
		int left = leftInset + px(PAD_LEFT), right = px(width < px(NARROW_W) ? PAD_RIGHT_NARROW : PAD_RIGHT);
		margins(title, left, px(TOP), right + px(CLOSE_TOUCH), 0);
		margins(closeButton, 0, px(TOP - CLOSE_EDGE), right - px(CLOSE_EDGE), 0);
		margins(scroll, left, px(SCROLL_TOP), right, px(STATUS_BOTTOM + STATUS_H + 6));
		margins(status, left, 0, right, px(STATUS_BOTTOM));
		// Both rows on one grid: as many tiles as the longer one needs, if they fit.
		int fit = (width - left - right + px(TILE_GAP)) / (px(TILE_MIN) + px(TILE_GAP));
		int columns = Math.max(1, Math.min(fit, Math.max(play.getChildCount(), phones.getChildCount())));
		play.setColumns(columns);
		phones.setColumns(columns);
		super.onMeasure(w, h);
	}

	private static void margins(View v, int l, int t, int r, int b) {
		((LayoutParams) v.getLayoutParams()).setMargins(l, t, r, b);
	}

	/**
	 * Equal tiles over the whole width. A tile dragged to a half of the screen is opened there by XfSideDrop,
	 * past the tile's click: the panel then closes from here.
	 */
	private final class Grid extends ViewGroup {
		private int columns = 1;
		private float downX, downY;
		private boolean moved, dragged;

		Grid(Context c) {
			super(c);
		}

		void setColumns(int n) {
			if (n == columns) return;
			columns = n;
			// Measured again also when its width is the same.
			forceLayout();
		}

		private int x(int column, int width) {
			return Math.round(column * (width + px(TILE_GAP)) / (float) columns);
		}

		@Override
		protected void onMeasure(int w, int h) {
			int width = MeasureSpec.getSize(w), n = getChildCount(), gap = px(TILE_GAP);
			for (int i = 0; i < n; i++) {
				int col = i % columns;
				getChildAt(i).measure(MeasureSpec.makeMeasureSpec(x(col + 1, width) - gap - x(col, width), MeasureSpec.EXACTLY),
						MeasureSpec.makeMeasureSpec(px(TILE_H), MeasureSpec.EXACTLY));
			}
			int rows = (n + columns - 1) / columns;
			setMeasuredDimension(width, Math.max(0, rows * (px(TILE_H) + gap) - gap));
		}

		@Override
		protected void onLayout(boolean changed, int l, int t, int r, int b) {
			for (int i = 0; i < getChildCount(); i++) {
				View v = getChildAt(i);
				int x = x(i % columns, r - l), y = i / columns * (px(TILE_H) + px(TILE_GAP));
				v.layout(x, y, x + v.getMeasuredWidth(), y + v.getMeasuredHeight());
			}
		}

		/** XfSideDrop asks for it when a drag begins (and gives it back after). */
		@Override
		public void requestDisallowInterceptTouchEvent(boolean disallow) {
			dragged |= disallow;
			super.requestDisallowInterceptTouchEvent(disallow);
		}

		@Override
		public boolean dispatchTouchEvent(MotionEvent e) {
			int a = e.getActionMasked();
			if (a == MotionEvent.ACTION_DOWN) {
				moved = dragged = false;
				downX = e.getRawX();
				downY = e.getRawY();
			}
			// XfSideDrop's own threshold: held without moving, it only shows where the app would open.
			moved |= Math.hypot(e.getRawX() - downX, e.getRawY() - downY) > dp(getContext(), 10);
			boolean taken = super.dispatchTouchEvent(e);
			if (a == MotionEvent.ACTION_POINTER_DOWN) dragged = false; // a second finger calls the drag off
			else if ((a == MotionEvent.ACTION_UP) && dragged && moved) close();
			return taken;
		}
	}

	// ------------------------------------------------------------------ live state

	@Override
	protected void onAttachedToWindow() {
		super.onAttachedToWindow();
		Context app = getContext().getApplicationContext();
		IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
		onBattery(Build.VERSION.SDK_INT >= 33 ? app.registerReceiver(batteryReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
				: app.registerReceiver(batteryReceiver, filter));
		CarDisplayClient.get().addStateListener(helperListener);
		XfPhoneSound.addListener(statusUpdate);
		CarLinkState.addListener(statusUpdate);
		XfNotifState.get().addListener(notifListener);
		XfCallState.get().addMissedListener(badgeUpdate);
	}

	@Override
	protected void onDetachedFromWindow() {
		seen = false;
		try {
			getContext().getApplicationContext().unregisterReceiver(batteryReceiver);
		} catch (IllegalArgumentException notRegistered) {
			// Already gone.
		}
		CarDisplayClient.get().removeStateListener(helperListener);
		XfPhoneSound.removeListener(statusUpdate);
		CarLinkState.removeListener(statusUpdate);
		XfNotifState.get().removeListener(notifListener);
		XfCallState.get().removeMissedListener(badgeUpdate);
		super.onDetachedFromWindow();
	}

	@Override
	public void onVisibilityAggregated(boolean isVisible) {
		super.onVisibilityAggregated(isVisible);
		seen = isVisible;
		if (isVisible) refresh();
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
		int max = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
		int pct = (level < 0) || (max <= 0) ? -1 : Math.round(level * 100f / max);
		if (pct == batteryPct) return;
		batteryPct = pct;
		if (seen) refreshStatus();
	}

	/** These come on any thread: shown on the main one, and only while the panel is on screen. */
	private final Runnable statusUpdate = () -> post(() -> {
		if (seen) refreshStatus();
	});
	private final Runnable badgeUpdate = () -> post(() -> {
		if (seen) refreshBadges();
	});
	private final Consumer<CarDisplayClient.State> helperListener = s -> statusUpdate.run();
	private final XfNotifState.Listener notifListener = new XfNotifState.Listener() {
		@Override
		public void onMessage(XfNotifState.Message m) {
			badgeUpdate.run();
		}

		@Override
		public void onMessageRemoved(String key) {
			badgeUpdate.run();
		}

		@Override
		public void onCountsChanged() {
			badgeUpdate.run();
		}
	};

	/** Rebuilds the phone app tiles when they changed, updates the status line and the badges. */
	void refresh() {
		Context c = getContext();
		// The press animators are set when the tiles are built.
		boolean reduced = XfMotion.reduced(c);
		if (reduced != builtReduced) build();
		// Each tile costs PackageManager calls: built again only when they change.
		LinkedHashSet<String> pkgs = dashApps(host);
		dialer = host.dialerApp();
		String key = String.join(",", pkgs) + "|" + host.sideApp();
		if (!key.equals(phonesKey)) {
			phonesKey = key;
			phones.removeAllViews();
			badges.clear();
			for (String pkg : pkgs) {
				App app = installed(c, pkg);
				if (app != null) phoneTile(app);
			}
			// Not draggable: it is a settings page, not an app.
			tile(phones, "Edit apps", new XfProjMenuIcon("edit", LIGHT_STATUS), TILE_QUIET, LIGHT_STATUS)
					.setOnClickListener(v -> open(() -> host.showSettings(XfProjSettingsSheet.PAGE_DASH_APPS)));
		}
		refreshStatus();
		refreshBadges();
	}

	private void refreshStatus() {
		String via = host.syncProfile();
		link.setText(via);
		linkItem.setVisibility(via == null ? GONE : VISIBLE);
		int state;
		try {
			state = XfProjDashboard.helperState(CarDisplayClient.get().state(), PhoneAppsStatus.current());
		} catch (RuntimeException unavailable) {
			state = XfProjDashboard.HELPER_HIDDEN;
		}
		soundItem.setVisibility(state == XfProjDashboard.HELPER_HIDDEN ? GONE : VISIBLE);
		boolean failed = state == XfProjDashboard.HELPER_FAILED;
		// ✓ only while the phone's sound is really captured for the car: a ready helper alone may be a silent car.
		boolean flowing = (state == XfProjDashboard.HELPER_OK) && XfPhoneSound.isCapturing();
		soundDot.setColor(state == XfProjDashboard.HELPER_OK ? LIVE : failed ? DANGER : ORANGE_SOFT);
		SpannableStringBuilder text = new SpannableStringBuilder("Car sound ");
		int at = text.length();
		text.append(flowing ? "✓" : failed ? "✕" : "…");
		text.setSpan(new ForegroundColorSpan(flowing ? LIVE : failed ? DANGER : ORANGE_SOFT), at, text.length(),
				Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
		text.setSpan(new StyleSpan(Typeface.BOLD), at, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
		sound.setText(text);
		soundItem.setContentDescription("Car sound and Waze helper: " + (flowing ? "running" : failed ? "failed" : "waiting"));
		batteryItem.setVisibility(batteryPct < 0 ? GONE : VISIBLE);
		if (batteryPct < 0) return;
		battery.setText(batteryPct + "%");
		batteryItem.setContentDescription("Phone battery " + batteryPct + " percent");
		batteryIcon.setLevel(batteryPct);
		batteryIcon.invalidateSelf();
	}

	private void refreshBadges() {
		XfNotifState notif = XfNotifState.get();
		boolean missed = XfCallState.get().hasMissedCall();
		for (Map.Entry<String, Badge> e : badges.entrySet()) {
			Badge b = e.getValue();
			int count = notif.unreadCount(e.getKey());
			boolean call = missed && e.getKey().equals(dialer);
			b.bubble.setText(unreadLabel(count));
			b.bubble.setVisibility(count > 0 ? VISIBLE : GONE);
			b.dot.setPing(!builtReduced);
			b.dot.setVisibility(call && (count <= 0) ? VISIBLE : GONE);
			StringBuilder sb = new StringBuilder(b.label);
			if (count > 0) sb.append(", ").append(count).append(count == 1 ? " unread message" : " unread messages");
			if (call) sb.append(", missed call");
			b.tile.setContentDescription(sb);
		}
	}

	/**
	 * The missed-call dot and its ping: a ring growing 0.5 → 1.4 and fading in 2 s. It pings 3 times each time it
	 * comes on screen, then stands still: an endless ping redrew the car picture 60 times a second for as long as
	 * the call stayed missed.
	 */
	private static final class PingDot extends View {
		static final int BOX = 60;
		private static final long PING_MS = 2000, PINGS = 3;
		private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final float scale;
		private boolean ping;
		/** When the current burst of pings began; -1 = begins at the next draw. */
		private long pingStart = -1;

		PingDot(Context c, float scale) {
			super(c);
			this.scale = scale;
		}

		void setPing(boolean on) {
			if (on == ping) return;
			ping = on;
			invalidate();
		}

		@Override
		public void onVisibilityAggregated(boolean isVisible) {
			super.onVisibilityAggregated(isVisible);
			if (!isVisible) return;
			pingStart = -1;
			invalidate();
		}

		@Override
		protected void onDraw(@NonNull Canvas canvas) {
			float cx = getWidth() / 2f, cy = getHeight() / 2f;
			long now = SystemClock.uptimeMillis();
			if (ping && (pingStart < 0)) pingStart = now;
			long elapsed = now - pingStart;
			if (ping && (elapsed < PING_MS * PINGS)) {
				float t = (elapsed % PING_MS) / (float) PING_MS;
				float e = 1f - (1f - t) * (1f - t) * (1f - t);
				float grow = .5f + .9f * e;
				paint.setStyle(Paint.Style.STROKE);
				paint.setStrokeWidth(3 * scale * grow);
				paint.setColor(LIGHT_BADGE);
				paint.setAlpha(Math.round(255 * .9f * (1f - e)));
				canvas.drawCircle(cx, cy, 18.5f * scale * grow, paint);
				postInvalidateOnAnimation();
			}
			paint.setStyle(Paint.Style.FILL);
			paint.setColor(TILE);
			canvas.drawCircle(cx, cy, 12 * scale, paint);
			paint.setColor(LIGHT_BADGE);
			canvas.drawCircle(cx, cy, 9 * scale, paint);
		}
	}
}
