package me.app.fermatax.auto.projui;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.dp;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.text;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.telephony.SignalStrength;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyDisplayInfo;
import android.telephony.TelephonyManager;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

import me.aap.fermata.xf.XfLog;
import me.aap.fermata.xf.XfNotifState;

/**
 * The car screen's side menu of the 2026-12 design (docs/design/m3-expressive.html): a tall rounded bar on
 * the left edge with the phone's status (signal, battery, clock, unread count), the apps the driver pinned,
 * the app drawer and Back at the bottom (Gemini: the wheel key or the home screen). Left alone for a few seconds it folds into a small
 * see-through capsule (Expand on top, the clock, Back at the bottom) so that what is shown reaches the edge.
 * It lies over the content: a phone app beside it is never resized by the menu folding.
 */
public final class XfProjRail {
	private static final String TAG = "XfProjRail";
	/** The new side menu is used (default); off: the older edge capsule or floating bar. */
	public static final String PREF_ON = "menu_new";
	/** Comma-separated pinned apps (packages, or {@link XfProjDrawer#YOUTUBE} / {@link XfProjDrawer#WEB}). */
	public static final String PREF_PINS = "rail_pins";
	// The prototype's palette.
	static final int SURF = 0xff151922, SURF2 = 0xff1d2330, SURF3 = 0xff283041, TEXT = 0xffeef1f6, MUTED = 0xff9aa4b2;
	static final int PRI = 0xff8fd3ff, PRI_ON = 0xff04263a, BADGE = 0xffff4d5e, GLASS = 0x99151922;
	/** The bar in the app drawer's colour, the system buttons a shade lighter, the battery green as Android Auto's. */
	static final int BAR = SURF, SYS = SURF2, GREEN = 0xff35c759, GREEN_ON = 0xff04210d;
	static final String SPARK = "M12 2.5c.7 5 4.5 8.8 9.5 9.5-5 .7-8.8 4.5-9.5 9.5-.7-5-4.5-8.8-9.5-9.5 5-.7 8.8-4.5 9.5-9.5z";
	static final String BOLT = "M13 2L5 14h6l-1 8 8-12h-6z";
	/** dp at 100 %: the bar, its buttons, the folded capsule (the size setting scales them). */
	private static final int W = 84, BTN = 72, GAP = 5, EDGE = 10, MINI_W = 60, MINI_BTN = 48, MIN_BTN = 42;
	private static final long FOLD_MS = 220, STATUS_MS = 30_000;
	static final String EXPAND = "M9 6l6 6-6 6";

	private final Context ctx;
	private final XfProjHost host;
	private final Handler handler = new Handler(Looper.getMainLooper());
	private final Runnable fold = () -> setExpanded(false);
	private final Runnable statusTick = this::refreshStatus;
	private final List<TextView> badges = new ArrayList<>();
	private final XfNotifState.Listener counts = new XfNotifState.Listener() {
		@Override
		public void onMessage(XfNotifState.Message m) {
			// A newer message in a conversation already counted: the open list shows it.
			XfProjDrawer d = drawer;
			if (d != null) d.notesChanged();
		}

		@Override
		public void onMessageRemoved(String key) {
		}

		@Override
		public void onCountsChanged() {
			refreshBadge();
			XfProjDrawer d = drawer;
			if (d != null) d.notesChanged();
		}
	};
	private final View.OnLayoutChangeListener rootLayout = (v, l, t, r, b, ol, ot, or, ob) -> {
		if ((b - t) != (ob - ot)) v.post(this::build);
	};
	private FrameLayout root;
	private Bar bar;
	private LinearLayout full, mini;
	private View countdown;
	private Bars bars;
	private Battery battery;
	private Object netCallback;
	private String net = "";
	private XfProjDrawer drawer;
	private boolean expanded = true;
	private float scale = 1f;
	private long timeout = 6000;
	private String shownPins;
	/** The drawer is choosing pins: the menu's icons shake and are dragged to their places. */
	private boolean arranging;
	private final List<View> pinViews = new ArrayList<>();
	private final List<String> pinKeys = new ArrayList<>();
	private final List<android.animation.Animator> wiggles = new ArrayList<>();
	private int slot;

	public XfProjRail(Context ctx, XfProjHost host) {
		this.ctx = ctx;
		this.host = host;
	}

	public static boolean on(@Nullable SharedPreferences prefs) {
		return (prefs == null) || prefs.getBoolean(PREF_ON, true);
	}

	/** The pinned apps: until the driver pins some, the phone and the navigation. */
	static List<String> pins(XfProjHost host) {
		String s = host.prefs().getString(PREF_PINS, null);
		if (s != null) return XfProjPlan.parse(s);
		List<String> l = new ArrayList<>();
		String dialer = host.dialerApp();
		if ((dialer != null) && !dialer.isEmpty()) l.add(dialer);
		String nav = host.prefs().getString(XfProjHost.PREF_SIDE_APP, "com.waze");
		if ((nav != null) && !nav.isEmpty() && !l.contains(nav)) l.add(nav);
		return l;
	}

	public void attach() {
		if (root != null) return;
		root = host.overlayRoot();
		bar = new Bar();
		drawer = new XfProjDrawer(ctx, host, this);
		drawer.warm();
		FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT, Gravity.LEFT);
		root.addView(bar, lp);
		root.addOnLayoutChangeListener(rootLayout);
		XfNotifState.get().addListener(counts);
		watchNetwork();
		applySettings();
		XfLog.i(TAG, "side menu attached");
	}

	public void detach() {
		if (root == null) return;
		handler.removeCallbacksAndMessages(null);
		XfNotifState.get().removeListener(counts);
		unwatchNetwork();
		root.removeOnLayoutChangeListener(rootLayout);
		drawer.dismiss();
		stopAnimations();
		root.removeView(bar);
		badges.clear();
		root = null;
		bar = null;
		drawer = null;
	}

	public void applySettings() {
		if (root == null) return;
		scale = XfProjHost.railScale(host.prefs()) / 100f;
		timeout = Math.max(1000L, host.prefs().getInt(XfProjHost.PREF_MENU_TIMEOUT_S, 6) * 1000L);
		build();
	}

	/** The drawer, its "where?" question or the notification list is open (Back closes it first). */
	public boolean isShowing() {
		return (drawer != null) && drawer.isOpen();
	}

	public boolean onBackKey() {
		return (drawer != null) && drawer.back();
	}

	/** Where the drawer's layer goes among the screen's layers: just under the menu's bar. */
	int layerIndex() {
		return Math.max(0, root.indexOfChild(bar));
	}

	/** How much of the left edge the menu covers now, px: what the home screen keeps clear of. */
	public int inset() {
		if (root == null) return 0;
		return expanded ? px(W + EDGE + 6) : px(MINI_W + 8);
	}

	private int px(float n) {
		return dp(ctx, n * scale);
	}

	// ------------------------------------------------------------------ building

	private void build() {
		if (root == null) return;
		List<String> pins = pins(host);
		shownPins = XfProjPlan.format(pins);
		stopAnimations();
		bar.removeAllViews();
		badges.clear();
		pinViews.clear();
		pinKeys.clear();
		View top = status(true);
		top.measure(View.MeasureSpec.makeMeasureSpec(px(W), View.MeasureSpec.EXACTLY),
				View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
		int btn = fitButton(pins.size(), top.getMeasuredHeight());
		slot = btn + px(GAP);

		full = new LinearLayout(ctx);
		full.setOrientation(LinearLayout.VERTICAL);
		full.setGravity(Gravity.CENTER_HORIZONTAL);
		full.setPadding(0, px(PAD), 0, px(PAD));
		full.setBackground(round(BAR, px(W / 2f)));
		full.setElevation(dp(ctx, 6));
		full.setClickable(true);
		top.setContentDescription("Notifications");
		top.setOnClickListener(v -> drawer.toggleNotes());
		full.addView(top, new LinearLayout.LayoutParams(px(W), WRAP_CONTENT));
		for (String pin : pins) {
			ImageView b = XfProjDrawer.appButton(ctx, pin, btn);
			if (b == null) continue;
			if (arranging) {
				draggable(b);
			} else {
				b.setOnClickListener(v -> {
					drawer.launch(pin);
					// The app is on its way: the menu steps aside at once (unless it asks where to put it).
					if (!drawer.isOpen()) setExpanded(false);
				});
			}
			pinViews.add(b);
			pinKeys.add(pin);
			full.addView(b, gapped(btn));
		}
		full.addView(new View(ctx), new LinearLayout.LayoutParams(1, 0, 1f));
		// One button for two things: a touch opens the apps, held it starts Gemini (the star in its middle).
		ImageView apps = button(new Grid(0xffffffff, PRI), SYS, btn, "Apps", () -> drawer.toggle());
		apps.setOnLongClickListener(v -> {
			host.startVoiceAssistant();
			return true;
		});
		full.addView(new HoldRing(apps, btn), gapped(btn));
		countdown = new View(ctx);
		countdown.setBackground(round(0x66ffffff, px(2)));
		LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(px(BTN - 16), px(3));
		clp.topMargin = px(GAP);
		full.addView(countdown, clp);
		full.addView(button(new XfProjMenuIcon("arrow", 0xffc4c7cc), 0, btn, "Back", host::backActive), gapped(btn));
		FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(px(W), MATCH_PARENT, Gravity.LEFT);
		flp.setMargins(px(EDGE), px(EDGE_V), 0, px(EDGE_V));
		bar.addView(full, flp);

		mini = new LinearLayout(ctx);
		mini.setOrientation(LinearLayout.VERTICAL);
		mini.setGravity(Gravity.CENTER_HORIZONTAL);
		mini.setPadding(0, px(6), 0, px(6));
		mini.setBackground(round(GLASS, px(MINI_W / 2f)));
		mini.setClickable(true);
		mini.setAlpha(Math.max(.35f, XfProjHost.railAlpha(host.prefs()) / 100f));
		int mb = px(MINI_BTN);
		mini.addView(button(new XfProjDashboardViews.LineIcon(EXPAND, TEXT, 2.2f), 0x33ffffff, mb, "Show the menu",
				() -> setExpanded(true)), new LinearLayout.LayoutParams(mb, mb));
		View st = status(false);
		st.setOnClickListener(v -> setExpanded(true));
		mini.addView(st, new LinearLayout.LayoutParams(px(MINI_W), WRAP_CONTENT));
		mini.addView(button(new XfProjMenuIcon("arrow", TEXT), 0x33ffffff, mb, "Back", host::backActive),
				new LinearLayout.LayoutParams(mb, mb));
		FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(px(MINI_W), WRAP_CONTENT,
				Gravity.LEFT | Gravity.CENTER_VERTICAL);
		mlp.leftMargin = px(4);
		bar.addView(mini, mlp);

		show(expanded, false);
		refreshStatus();
		refreshBadge();
		if (expanded) arm();
	}

	/** The views about to go away stop moving (a running animation would keep them alive). */
	private void stopAnimations() {
		for (View v : new View[]{bar, full, mini, countdown}) if (v != null) v.animate().cancel();
		for (android.animation.Animator a : wiggles) a.cancel();
		wiggles.clear();
	}

	/** The bar's own padding and its distance from the screen's top and bottom, dp: small, the icons get the room. */
	private static final int PAD = 6, EDGE_V = 6;

	/**
	 * The button size (px) with which the status (statusH px high), the pins, the drawer button and Back fit the
	 * screen's height: as large as the bar's width takes, the bar itself no wider.
	 */
	private int fitButton(int pins, int statusH) {
		int h = root.getHeight() - root.getPaddingTop() - root.getPaddingBottom();
		int want = px(BTN);
		if (h <= 0) return want;
		int room = h - px(2 * EDGE_V + 2 * PAD + 3 + GAP) - statusH;
		int each = room / (pins + 2) - px(GAP);
		return Math.max(px(MIN_BTN), Math.min(want, each));
	}

	private LinearLayout.LayoutParams gapped(int size) {
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
		lp.topMargin = px(GAP);
		return lp;
	}

	/** Signal and battery over the clock, the unread count on its corner; the folded one: the clock only. */
	private View status(boolean whole) {
		FrameLayout box = new FrameLayout(ctx);
		LinearLayout col = new LinearLayout(ctx);
		col.setOrientation(LinearLayout.VERTICAL);
		col.setGravity(Gravity.CENTER_HORIZONTAL);
		// Folded: the same room over and under the clock, so it sits midway between the two buttons.
		col.setPadding(0, px(whole ? 16 : 9), 0, px(whole ? 4 : 9));
		if (whole) {
			LinearLayout row = new LinearLayout(ctx);
			row.setGravity(Gravity.CENTER);
			ImageView sig = new ImageView(ctx);
			sig.setImageDrawable(bars = new Bars());
			bars.setLabel(net);
			row.addView(sig, new LinearLayout.LayoutParams(px(net.isEmpty() ? 20 : 40), px(16)));
			ImageView bat = new ImageView(ctx);
			bat.setImageDrawable(battery = new Battery());
			LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(px(36), px(16));
			blp.leftMargin = px(4);
			row.addView(bat, blp);
			col.addView(row, WRAP_CONTENT, WRAP_CONTENT);
		}
		TextClock clock = new TextClock(ctx);
		clock.setFormat12Hour("H:mm");
		clock.setFormat24Hour("H:mm");
		clock.setTextColor(whole ? 0xffffffff : TEXT);
		clock.setTextSize((whole ? 24 : 15) * scale);
		clock.setTypeface(Typeface.DEFAULT_BOLD);
		clock.setGravity(Gravity.CENTER);
		clock.setIncludeFontPadding(false);
		LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(whole ? WRAP_CONTENT : MATCH_PARENT, WRAP_CONTENT);
		tlp.topMargin = px(whole ? 1 : 0);
		col.addView(clock, tlp);
		box.addView(col, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
		TextView badge = text(ctx, "", 12 * scale, 0xffffffff);
		badge.setTypeface(Typeface.DEFAULT_BOLD);
		badge.setGravity(Gravity.CENTER);
		badge.setMinWidth(px(20));
		badge.setPadding(px(5), 0, px(5), 0);
		badge.setBackground(round(BADGE, px(10)));
		badge.setVisibility(View.GONE);
		if (whole) {
			// On the clock's corner in the bar.
			FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(WRAP_CONTENT, px(20), Gravity.TOP | Gravity.RIGHT);
			lp.setMargins(0, 0, px(6), 0);
			box.addView(badge, lp);
		} else {
			// Folded: over the clock, taking room only while there is something unread.
			LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP_CONTENT, px(20));
			lp.bottomMargin = px(3);
			col.addView(badge, 0, lp);
		}
		badges.add(badge);
		box.setContentDescription("Phone status");
		return box;
	}

	private ImageView button(Drawable icon, int color, int size, String description, Runnable action) {
		ImageView b = new ImageView(ctx);
		b.setImageDrawable(icon);
		int p = Math.round(size * .26f);
		b.setPadding(p, p, p, p);
		b.setBackground(round(color, size / 2f));
		b.setContentDescription(description);
		b.setFocusable(true);
		b.setOnClickListener(v -> action.run());
		XfProjDashboardViews.pressable(b, Math.round(size / 2f / ctx.getResources().getDisplayMetrics().density));
		return b;
	}

	static GradientDrawable round(int color, float radiusPx) {
		GradientDrawable d = new GradientDrawable();
		d.setColor(color);
		d.setCornerRadius(radiusPx);
		return d;
	}

	// ------------------------------------------------------------------ folding

	/** The driver touched the menu or closed its drawer: the fold countdown starts over. */
	void arm() {
		handler.removeCallbacks(fold);
		View c = countdown;
		if (c != null) {
			c.animate().cancel();
			c.setScaleX(1f);
		}
		if (!expanded || (root == null) || isShowing()) return;
		handler.postDelayed(fold, timeout);
		if ((c != null) && !XfMotion.reduced(ctx)) {
			c.animate().scaleX(0f).setDuration(timeout).setInterpolator(new android.view.animation.LinearInterpolator());
		}
	}

	/** A car key or the knob was used: with the focus on the menu it doesn't fold. */
	public void keyUsed() {
		if ((bar != null) && expanded && bar.hasFocus()) arm();
	}

	/** The drawer opened: the menu stays whole while it is open. */
	void hold() {
		handler.removeCallbacks(fold);
		View c = countdown;
		if (c != null) {
			c.animate().cancel();
			c.setScaleX(1f);
		}
	}

	void setArranging(boolean on) {
		if (on == arranging) return;
		arranging = on;
		if (root != null) build();
	}

	/** A pinned icon while the pins are chosen: it shakes, and a finger carries it up or down the menu. */
	private void draggable(View b) {
		if (!XfMotion.reduced(ctx)) {
			android.animation.ObjectAnimator w = android.animation.ObjectAnimator.ofFloat(b, View.ROTATION, -3f, 3f);
			w.setDuration(140);
			w.setStartDelay(45L * pinViews.size());
			w.setRepeatCount(android.animation.ValueAnimator.INFINITE);
			w.setRepeatMode(android.animation.ValueAnimator.REVERSE);
			w.start();
			wiggles.add(w);
		}
		b.setOnTouchListener(new View.OnTouchListener() {
			private float downY;
			private int from = -1, to;

			@Override
			public boolean onTouch(View v, MotionEvent e) {
				switch (e.getActionMasked()) {
					case MotionEvent.ACTION_DOWN:
						from = to = pinViews.indexOf(v);
						if (from < 0) return false;
						downY = e.getRawY();
						v.setTranslationZ(dp(ctx, 8));
						v.setScaleX(1.1f);
						v.setScaleY(1.1f);
						return true;
					case MotionEvent.ACTION_MOVE: {
						if (from < 0) return false;
						float dy = Math.max(-from * slot, Math.min((pinViews.size() - 1 - from) * slot, e.getRawY() - downY));
						v.setTranslationY(dy);
						int t = from + Math.round(dy / slot);
						if (t != to) {
							to = t;
							// The others make room.
							for (int j = 0; j < pinViews.size(); j++) {
								if (j == from) continue;
								float ty = ((from < to) && (j > from) && (j <= to)) ? -slot
										: ((to < from) && (j >= to) && (j < from)) ? slot : 0f;
								pinViews.get(j).animate().translationY(ty).setDuration(120);
							}
						}
						return true;
					}
					case MotionEvent.ACTION_UP:
					case MotionEvent.ACTION_CANCEL: {
						if (from < 0) return false;
						int f = from, t = (e.getActionMasked() == MotionEvent.ACTION_UP) ? to : from;
						from = -1;
						movePin(f, t);
						return true;
					}
					default:
						return false;
				}
			}
		});
	}

	/** The shown pin at one place goes to another's; the menu is drawn again either way. */
	void movePin(int from, int to) {
		if ((from != to) && (from >= 0) && (to >= 0) && (from < pinKeys.size()) && (to < pinKeys.size())) {
			List<String> all = new ArrayList<>(pins(host));
			String key = pinKeys.get(from), target = pinKeys.get(to);
			if (all.remove(key)) {
				int at = all.indexOf(target);
				if (at >= 0) {
					all.add((to > from) ? at + 1 : at, key);
					host.prefs().edit().putString(PREF_PINS, XfProjPlan.format(all)).apply();
					XfLog.i(TAG, "pins put in a new order");
				}
			}
		}
		build();
	}

	/** The drawer pinned or unpinned an app: show it at once. */
	void pinsChanged() {
		if ((root != null) && !XfProjPlan.format(pins(host)).equals(shownPins)) build();
	}

	/** Whole (not folded to the small capsule): the windows' buttons rest while it is folded. */
	public boolean isExpanded() {
		return expanded;
	}

	void setExpanded(boolean on) {
		if (root == null) return;
		if (on != expanded) {
			expanded = on;
			show(on, !XfMotion.reduced(ctx));
			XfLog.i(TAG, on ? "side menu: whole" : "side menu: folded");
			host.railInsetChanged();
		}
		if (on) {
			// The pins may have changed in the drawer.
			if (!XfProjPlan.format(pins(host)).equals(shownPins)) build();
			else arm();
		}
	}

	private void show(boolean whole, boolean animate) {
		View in = whole ? full : mini, out = whole ? mini : full;
		in.animate().cancel();
		out.animate().cancel();
		float rest = whole ? 1f : Math.max(.35f, XfProjHost.railAlpha(host.prefs()) / 100f);
		in.setVisibility(View.VISIBLE);
		if (!animate) {
			out.setVisibility(View.GONE);
			in.setAlpha(rest);
			in.setTranslationX(0f);
			return;
		}
		out.animate().alpha(0f).translationX(-px(24)).setDuration(FOLD_MS).setInterpolator(XfMotion.STANDARD)
				.withEndAction(() -> out.setVisibility(View.GONE));
		in.setAlpha(0f);
		in.setTranslationX(-px(24));
		in.animate().alpha(rest).translationX(0f).setDuration(FOLD_MS).setInterpolator(XfMotion.EMPHASIZED_DECEL);
	}

	// ------------------------------------------------------------------ status

	private void refreshBadge() {
		int n = XfNotifState.get().unreadTotal();
		String label = XfProjDashboardViews.unreadLabel(n);
		for (TextView b : badges) {
			b.setText(label);
			b.setVisibility(n > 0 ? View.VISIBLE : View.GONE);
		}
	}

	private void refreshStatus() {
		handler.removeCallbacks(statusTick);
		if (root == null) return;
		try {
			Intent i = ctx.getApplicationContext().registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
			int level = (i == null) ? -1 : i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
			int max = (i == null) ? -1 : i.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
			boolean charging = (i != null) && (i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0);
			if ((battery != null) && (level >= 0) && (max > 0)) battery.set(level * 100 / max, charging);
		} catch (RuntimeException e) {
			XfLog.i(TAG, "battery level not read: " + e.getClass().getSimpleName());
		}
		if (netCallback == null) setNet(polledNet());
		if (bars != null) bars.set(signalLevel());
		handler.postDelayed(statusTick, STATUS_MS);
	}

	/** The mobile signal, 0–4 bars, or -1 when the phone doesn't tell. */
	private int signalLevel() {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return -1;
		try {
			TelephonyManager tm = ctx.getSystemService(TelephonyManager.class);
			SignalStrength s = (tm == null) ? null : tm.getSignalStrength();
			return (s == null) ? -1 : s.getLevel();
		} catch (RuntimeException e) {
			return -1;
		}
	}

	// ------------------------------------------------------------------ network kind

	/** What the phone's own status bar would write beside the signal: 5G+, 5G, 4G+, 4G, 3G, 2G; "" unknown. */
	static String netLabel(int type, int override) {
		switch (override) {
			case TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED:
				return "5G+";
			case TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA:
			case 4: // NR_NSA_MMWAVE of Android 11
				return "5G";
			case TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_CA:
			case TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO:
				return "4G+";
			default:
		}
		switch (type) {
			case TelephonyManager.NETWORK_TYPE_NR:
				return "5G";
			case TelephonyManager.NETWORK_TYPE_LTE:
				return "4G";
			case TelephonyManager.NETWORK_TYPE_UMTS:
			case TelephonyManager.NETWORK_TYPE_HSDPA:
			case TelephonyManager.NETWORK_TYPE_HSUPA:
			case TelephonyManager.NETWORK_TYPE_HSPA:
			case TelephonyManager.NETWORK_TYPE_HSPAP:
			case TelephonyManager.NETWORK_TYPE_TD_SCDMA:
				return "3G";
			case TelephonyManager.NETWORK_TYPE_GPRS:
			case TelephonyManager.NETWORK_TYPE_EDGE:
			case TelephonyManager.NETWORK_TYPE_GSM:
				return "2G";
			default:
				return "";
		}
	}

	void setNet(String label) {
		if (label.equals(net)) return;
		boolean resize = label.isEmpty() != net.isEmpty();
		net = label;
		if (bars != null) bars.setLabel(label);
		// The signal's place is wider with the label beside it.
		if (resize && (root != null) && (bar != null)) build();
	}

	/** The phone tells when the network's kind changes (Android 12+); refused or older: asked with the signal. */
	private void watchNetwork() {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return;
		try {
			TelephonyManager tm = ctx.getSystemService(TelephonyManager.class);
			if (tm == null) return;
			NetWatch w = new NetWatch(this);
			tm.registerTelephonyCallback(ctx.getMainExecutor(), w);
			netCallback = w;
		} catch (RuntimeException e) {
			XfLog.i(TAG, "network kind not watched: " + e.getClass().getSimpleName());
		}
	}

	private void unwatchNetwork() {
		Object w = netCallback;
		netCallback = null;
		if ((w == null) || (Build.VERSION.SDK_INT < Build.VERSION_CODES.S)) return;
		try {
			TelephonyManager tm = ctx.getSystemService(TelephonyManager.class);
			if (tm != null) tm.unregisterTelephonyCallback((TelephonyCallback) w);
		} catch (RuntimeException ignored) {
		}
	}

	@android.annotation.SuppressLint("MissingPermission")
	private String polledNet() {
		try {
			TelephonyManager tm = ctx.getSystemService(TelephonyManager.class);
			return (tm == null) ? "" : netLabel(tm.getDataNetworkType(), 0);
		} catch (RuntimeException e) {
			return "";
		}
	}

	@androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
	private static final class NetWatch extends TelephonyCallback implements TelephonyCallback.DisplayInfoListener {
		private final XfProjRail rail;

		NetWatch(XfProjRail rail) {
			this.rail = rail;
		}

		@Override
		public void onDisplayInfoChanged(TelephonyDisplayInfo info) {
			rail.setNet(netLabel(info.getNetworkType(), info.getOverrideNetworkType()));
		}
	}

	// ------------------------------------------------------------------ views

	/** The menu's layer: only its bar or capsule takes touches, the rest of the edge goes to what is under it. */
	private final class Bar extends FrameLayout {
		Bar() {
			super(ctx);
			setClipChildren(false);
			setClipToPadding(false);
		}

		@Override
		public boolean dispatchTouchEvent(MotionEvent e) {
			boolean handled = super.dispatchTouchEvent(e);
			if (handled && (e.getActionMasked() == MotionEvent.ACTION_DOWN) && expanded) arm();
			return handled;
		}
	}

	/** Four signal bars, the weak ones dimmed; nothing known: all dimmed. */
	private static final class Bars extends Drawable {
		private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final RectF r = new RectF();
		private int level = -1;
		private String label = "";

		Bars() {
			paint.setTypeface(Typeface.DEFAULT_BOLD);
		}

		void set(int level) {
			if (level == this.level) return;
			this.level = level;
			invalidateSelf();
		}

		/** The network's kind, written small before the bars. */
		void setLabel(String label) {
			if (label.equals(this.label)) return;
			this.label = label;
			invalidateSelf();
		}

		@Override
		public void draw(Canvas canvas) {
			Rect b = getBounds();
			if (b.isEmpty()) return;
			float all = Math.min(b.width(), b.height() * 1.15f), w = all / 4f, gap = w * .28f;
			float x = label.isEmpty() ? b.exactCenterX() - all / 2f : b.right - all;
			for (int i = 0; i < 4; i++) {
				float h = b.height() * (.4f + .2f * i);
				paint.setColor((i < level) ? 0xffffffff : 0x4dffffff);
				r.set(x + i * w, b.bottom - h, x + (i + 1) * w - gap, b.bottom);
				canvas.drawRoundRect(r, gap, gap, paint);
			}
			if (label.isEmpty()) return;
			paint.setColor(0xffffffff);
			paint.setTextSize(b.height() * .66f);
			paint.setTextAlign(Paint.Align.RIGHT);
			canvas.drawText(label, x - gap * 2f, b.bottom - b.height() * .04f, paint);
		}

		@Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
		@Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
		@Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
	}

	/** The battery as Android Auto shows it: a green pill with the percent in it, a bolt beside while charging. */
	static final class Battery extends Drawable {
		private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final RectF r = new RectF();
		private final android.graphics.Path bolt = androidx.core.graphics.PathParser.createPathFromPathData(BOLT);
		private int pct = -1;
		private boolean charging;

		Battery() {
			paint.setTypeface(Typeface.DEFAULT_BOLD);
			paint.setTextAlign(Paint.Align.CENTER);
		}

		void set(int pct, boolean charging) {
			pct = Math.max(0, Math.min(100, pct));
			if ((pct == this.pct) && (charging == this.charging)) return;
			this.pct = pct;
			this.charging = charging;
			invalidateSelf();
		}

		@Override
		public void draw(Canvas canvas) {
			Rect b = getBounds();
			if (b.isEmpty()) return;
			// 36 x 16 units: the pill 0–24, its nub to 26.5, the bolt 28–36.
			float s = Math.min(b.width() / 36f, b.height() / 16f);
			int save = canvas.save();
			canvas.translate(b.exactCenterX() - 18 * s, b.exactCenterY() - 8 * s);
			canvas.scale(s, s);
			boolean low = (pct >= 0) && (pct <= 15) && !charging;
			paint.setColor(low ? BADGE : GREEN);
			r.set(0, 1.5f, 24, 14.5f);
			canvas.drawRoundRect(r, 4.5f, 4.5f, paint);
			r.set(24.6f, 5.5f, 26.5f, 10.5f);
			canvas.drawRoundRect(r, .9f, .9f, paint);
			if (pct >= 0) {
				paint.setColor(low ? 0xffffffff : GREEN_ON);
				paint.setTextSize(pct == 100 ? 9.5f : 11f);
				canvas.drawText(String.valueOf(pct), 12, 8 - (paint.ascent() + paint.descent()) / 2f, paint);
			}
			if (charging) {
				paint.setColor(0xffffffff);
				canvas.translate(27.5f, 2.5f);
				canvas.scale(11f / 24f, 11f / 24f);
				canvas.drawPath(bolt, paint);
			}
			canvas.restoreToCount(save);
		}

		@Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
		@Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
		@Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
	}

	/** Around a button that also acts when held: a ring that runs while the finger stays on it. */
	private final class HoldRing extends FrameLayout {
		private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final RectF r = new RectF();
		private android.animation.ValueAnimator run;
		private float progress;

		HoldRing(View button, int size) {
			super(ctx);
			paint.setStyle(Paint.Style.STROKE);
			paint.setStrokeCap(Paint.Cap.ROUND);
			paint.setStrokeWidth(dp(ctx, 3));
			paint.setColor(PRI);
			addView(button, size, size);
		}

		@Override
		public boolean dispatchTouchEvent(MotionEvent e) {
			int a = e.getActionMasked();
			if (a == MotionEvent.ACTION_DOWN) start();
			else if ((a == MotionEvent.ACTION_UP) || (a == MotionEvent.ACTION_CANCEL)) stop();
			return super.dispatchTouchEvent(e);
		}

		private void start() {
			stop();
			if (XfMotion.reduced(ctx)) return;
			run = android.animation.ValueAnimator.ofFloat(0f, 1f);
			run.setDuration(android.view.ViewConfiguration.getLongPressTimeout());
			run.setInterpolator(new android.view.animation.LinearInterpolator());
			run.addUpdateListener(v -> {
				progress = (float) v.getAnimatedValue();
				invalidate();
			});
			run.start();
		}

		private void stop() {
			if (run != null) run.cancel();
			run = null;
			progress = 0f;
			invalidate();
		}

		@Override
		protected void onDetachedFromWindow() {
			stop();
			super.onDetachedFromWindow();
		}

		@Override
		protected void dispatchDraw(Canvas canvas) {
			super.dispatchDraw(canvas);
			if (progress <= 0f) return;
			float in = paint.getStrokeWidth() / 2f;
			r.set(in, in, getWidth() - in, getHeight() - in);
			canvas.drawArc(r, -90f, 360f * progress, false, paint);
		}
	}

	/** The app drawer's icon: nine dots, the middle one Gemini's star (the button held starts it). */
	static final class Grid extends Drawable {
		private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final RectF r = new RectF();

		private final android.graphics.Path star = androidx.core.graphics.PathParser.createPathFromPathData(SPARK);
		private final int color, starColor;

		Grid(int color, int starColor) {
			this.color = color;
			this.starColor = starColor;
		}

		@Override
		public void draw(Canvas canvas) {
			Rect b = getBounds();
			if (b.isEmpty()) return;
			float s = Math.min(b.width(), b.height()), d = s * .2f, step = (s - d) / 2f;
			float x = b.exactCenterX() - s / 2, y = b.exactCenterY() - s / 2;
			for (int i = 0; i < 9; i++) {
				float l = x + (i % 3) * step, t = y + (i / 3) * step;
				if (i == 4) {
					// The star: a little larger than a dot, around the same centre.
					float k = d * 3.2f / 24f;
					int save = canvas.save();
					canvas.translate(l + d / 2f - 12 * k, t + d / 2f - 12 * k);
					canvas.scale(k, k);
					paint.setColor(starColor);
					canvas.drawPath(star, paint);
					canvas.restoreToCount(save);
					continue;
				}
				paint.setColor(color);
				r.set(l, t, l + d, t + d);
				canvas.drawOval(r, paint);
			}
		}

		@Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
		@Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
		@Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
	}

	/** Clips a view to a circle. */
	static void circle(View v) {
		v.setOutlineProvider(new ViewOutlineProvider() {
			@Override
			public void getOutline(View view, Outline o) {
				o.setOval(0, 0, view.getWidth(), view.getHeight());
			}
		});
		v.setClipToOutline(true);
	}
}
