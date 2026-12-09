package me.app.fermatax.auto.projui;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.*;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewOutlineProvider;
import android.view.ViewPropertyAnimator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import me.aap.fermata.xf.XfLog;

/** Screen-edge controls owned by the Presentation, independent of the split position. */
public final class XfProjMenu {
	private static final String TAG = "XfProjMenu";
	private static final int WIDTH = 330;
	// Motion (docs/review/animations.claude.md §4.4): entry slower than exit, the rows follow the panel.
	private static final long PANEL_IN_MS = 260, PANEL_OUT_MS = 180, SCRIM_IN_MS = 200, SCRIM_OUT_MS = 160;
	private static final long RAIL_TUCK_MS = 120, RAIL_BACK_MS = 200, ROW_MS = 200, ROW_DELAY_MS = 70, ROW_STAGGER_MS = 18;
	private static final int ROW_SHIFT = 18, RAIL_SHIFT = 28, STAGGER_CAP = 8;
	/** The auto-close countdown moves in this many steps: a frame each, not a frame per vsync. */
	private static final int STEPS = 10;
	// The rail at 100 %: buttons this big (dp, the whole button is its touch target), this far apart, icons this
	// big; the size setting scales them all. Always there and live on the first tap; idle it fades to the rest
	// opacity setting, a touch makes it opaque at once.
	private static final int RAIL_W = 64, RAIL_H = 80, RAIL_GAP = 8, RAIL_ICON = 26;
	private static final int RAIL_HOLD_MS = 1000, RAIL_IDLE_MS = 4000, RAIL_FADE_MS = 300;
	private int railW = RAIL_W, railH = RAIL_H, railGap = RAIL_GAP, railIcon = RAIL_ICON;
	private float railRest = XfProjHost.DEFAULT_MENU_RAIL_ALPHA / 100f;
	private static final String PREF_RAIL_Y = XfProjHost.PREF_MENU_RAIL_Y;
	// The Motion lab's menu (docs/proto/animations-claude.html, .menu / .mrow / .msec).
	private static final int SUB = 0xffa3abb8, ON_OURS = 0xffff9f43, ON_PHONE = 0xff6ea8ff;
	private static final int LABEL_OURS = 0xffffb36b, LABEL_PHONE = 0xff91baff;
	private static final int ROW_BG = 0x0affffff, ROW_ON = 0x14ffffff, HAIR = 0x1affffff;
	private static final int[] WARM = {0xffff9f43, 0xff9a3412}, COOL = {0xff4f8dff, 0xff5934a2};
	private static final int[] CALL = {0xff3ee6a0, 0xff127a55};
	private static final int RADIUS = 18, PANEL_RADIUS = 24, ROW_H = 64, SEGMENT_W = 76;
	private final Context ctx;
	private final XfProjHost host;
	private final Handler handler = new Handler(Looper.getMainLooper());
	private final Runnable autoClose = this::timeUp;
	private final Runnable tick = this::tick;
	private final Runnable rest = this::restRail;
	/** What enters one after another when the menu opens: rows, section titles, the footer. */
	private final List<View> stagger = new ArrayList<>();
	private FrameLayout root, overlay;
	private Dock rail;
	private LinearLayout tab;
	private View scrim, progress;
	private Panel panel;
	private boolean right, closing;
	private long timeout, deadline;
	private Runnable afterClose;

	public XfProjMenu(Context ctx, XfProjHost host) {
		this.ctx = ctx;
		this.host = host;
	}

	public void attach() {
		if (root != null) return;
		root = host.overlayRoot();
		rail = new Dock();
		addRailButton("menu", "Open control menu", this::open);
		// The same Back as the menu's footer: the pane touched last (XfProjHost.backActive).
		addRailButton("arrow", "Back", host::backActive);
		root.addView(rail);
		applySettings();
	}

	public void detach() {
		if (root == null) return;
		afterClose = null;
		removePanel();
		tab.animate().cancel();
		rail.animate().cancel();
		root.removeView(rail);
		handler.removeCallbacksAndMessages(null);
		root = null;
		rail = null;
		tab = null;
	}

	public void applySettings() {
		if (root == null) return;
		if (isOpen()) {
			removePanel();
			XfLog.i(TAG, "Closed menu to apply settings");
		}
		right = "right".equals(host.prefs().getString(XfProjHost.PREF_MENU_EDGE, "driver"));
		timeout = Math.max(1000L, host.prefs().getInt(XfProjHost.PREF_MENU_TIMEOUT_S, 6) * 1000L);
		float scale = XfProjHost.railScale(host.prefs()) / 100f;
		railW = Math.round(RAIL_W * scale);
		railH = Math.round(RAIL_H * scale);
		railGap = Math.round(RAIL_GAP * scale);
		railIcon = Math.round(RAIL_ICON * scale);
		railRest = XfProjHost.railAlpha(host.prefs()) / 100f;
		sizeRailButtons();
		int gravity = edge() | Gravity.CENTER_VERTICAL;
		rail.setLayoutParams(new FrameLayout.LayoutParams(dp(railW), WRAP_CONTENT, gravity));
		rail.shape();
		rail.restAlphaChanged();
		placeRail();
		// The press dip follows the reduce-motion setting as it is now (XfMotion.press reads it once).
		for (int i = 0; i < tab.getChildCount(); i++) {
			View button = tab.getChildAt(i);
			if (!(button instanceof ImageView)) continue;
			XfMotion.press(button);
			button.setScaleX(1f);
			button.setScaleY(1f);
		}
		// Mid-close the rail comes back when the panel is gone (and the chosen action still runs).
		if (!isShowing()) showRail(false);
	}

	public void open() {
		if (root == null) return;
		if (overlay != null) {
			// Closing: turn round from where it is (no new rows, no stagger); the action it was closing for is dropped.
			if (closing) {
				closing = false;
				afterClose = null;
				slide(true);
				armTimer();
				XfLog.i(TAG, "Menu reopened while closing");
			}
			return;
		}
		handler.removeCallbacks(rest);
		overlay = new FrameLayout(ctx);
		overlay.setOnClickListener(v -> close());
		scrim = new View(ctx);
		scrim.setBackgroundColor(0x94000000);
		scrim.setAlpha(0f);
		overlay.addView(scrim, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
		panel = new Panel();
		panel.setClickable(true);
		float r = dp(PANEL_RADIUS);
		GradientDrawable glass = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
				new int[]{0xf7181b21, 0xfb0b0d11});
		// Round inside, square on the screen edge; the stroke on the edge side lies just off the screen.
		glass.setCornerRadii(right ? new float[]{r, r, 0, 0, 0, 0, r, r} : new float[]{0, 0, r, r, r, r, 0, 0});
		glass.setStroke(dp(1), 0x1fffffff);
		panel.setBackground(glass);
		panel.setOutlineProvider(new ViewOutlineProvider() {
			@Override
			public void getOutline(View v, Outline o) {
				// A round rect reaching past the screen edge: only the inner corners round (clips on every API).
				int w = v.getWidth(), h = v.getHeight(), c = Math.round(r);
				if (right) o.setRoundRect(0, 0, w + c, h, r);
				else o.setRoundRect(-c, 0, w, h, r);
			}
		});
		panel.setClipToOutline(true);
		panel.setElevation(dp(12));
		buildRows();
		progress = new View(ctx);
		progress.setBackgroundColor(0x73ffffff);
		progress.setPivotX(right ? dp(WIDTH) : 0);
		FrameLayout.LayoutParams line = new FrameLayout.LayoutParams(MATCH_PARENT, dp(3), Gravity.TOP);
		line.topMargin = dp(1); // below the stroke, which lies just off the screen (see the panel's margins)
		panel.addView(progress, line);
		FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(dp(WIDTH), MATCH_PARENT, edge());
		pp.topMargin = pp.bottomMargin = -dp(1);
		if (right) pp.rightMargin = -dp(1);
		else pp.leftMargin = -dp(1);
		overlay.addView(panel, pp);
		root.addView(overlay, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
		tuckRail();
		// Where it comes from: off the edge, or (reduce motion) in place but transparent.
		if (XfMotion.reduced(ctx)) panel.setAlpha(0f);
		else panel.setTranslationX(offset());
		slide(true);
		staggerRows();
		armTimer();
	}

	public void close() {
		if (!isOpen()) return;
		closing = true;
		stopTimer();
		slide(false);
	}

	public boolean isOpen() {
		return overlay != null && !closing;
	}

	public boolean isShowing() {
		return overlay != null;
	}

	public boolean onBackKey() {
		if (overlay == null) return false;
		close();
		return true;
	}

	/**
	 * The panel and the scrim in (260 / 200 ms, decelerating) or out (180 / 160 ms, accelerating), each
	 * from wherever it is now, so a close mid-open or an open mid-close turns round smoothly. With
	 * reduce motion the panel doesn't move: it fades (120 ms). Out, the panel is removed at the end, the
	 * rail comes back and the action chosen in the menu runs.
	 */
	private void slide(boolean in) {
		boolean reduced = XfMotion.reduced(ctx);
		scrim.animate().cancel();
		scrim.animate().alpha(in ? 1f : 0f).setDuration(XfMotion.dur(ctx, in ? SCRIM_IN_MS : SCRIM_OUT_MS))
				.setInterpolator(in ? XfMotion.DECEL : XfMotion.EMPHASIZED_ACCEL).setStartDelay(0);
		panel.animate().cancel();
		ViewPropertyAnimator a;
		if (reduced) {
			panel.setTranslationX(0);
			a = panel.animate().alpha(in ? 1f : 0f).setDuration(XfMotion.REDUCED_MS)
					.setInterpolator(XfMotion.STANDARD).withLayer();
		} else {
			panel.setAlpha(1f);
			a = panel.animate().translationX(in ? 0 : offset()).setDuration(in ? PANEL_IN_MS : PANEL_OUT_MS)
					.setInterpolator(in ? XfMotion.EMPHASIZED_DECEL : XfMotion.EMPHASIZED_ACCEL);
		}
		a.setStartDelay(0);
		if (!in) {
			Panel closed = panel;
			// Not run when cancelled (a reopen turned it round); the check covers a panel replaced meanwhile.
			a.withEndAction(() -> {
				if ((panel != closed) || !closing) return;
				removePanel();
				showRail(true);
				if (afterClose != null) {
					handler.post(afterClose);
					afterClose = null;
				}
			});
		}
	}

	/** Rows slide in from the edge one after another: 18 ms apart, at most 8 steps (≤ 200 ms in all). */
	private void staggerRows() {
		if (XfMotion.reduced(ctx)) return;
		float from = right ? dp(ROW_SHIFT) : -dp(ROW_SHIFT);
		for (int i = 0; i < stagger.size(); i++) {
			View v = stagger.get(i);
			v.setAlpha(0f);
			v.setTranslationX(from);
			v.animate().alpha(1f).translationX(0).setStartDelay(ROW_DELAY_MS + Math.min(i, STAGGER_CAP) * ROW_STAGGER_MS)
					.setDuration(ROW_MS).setInterpolator(XfMotion.EMPHASIZED_DECEL).withLayer();
		}
	}

	private void removePanel() {
		if (overlay == null) return;
		closing = true;
		stopTimer();
		for (View v : stagger) v.animate().cancel();
		stagger.clear();
		scrim.animate().cancel();
		panel.animate().cancel();
		root.removeView(overlay);
		overlay = null;
		scrim = null;
		panel = null;
		progress = null;
		closing = false;
	}

	/** Out of the way while the menu is open: fades and slides toward its edge (120 ms), then GONE. */
	private void tuckRail() {
		Dock d = rail;
		d.animate().cancel();
		boolean reduced = XfMotion.reduced(ctx);
		d.animate().alpha(0f).translationX(reduced ? 0 : right ? dp(RAIL_SHIFT) : -dp(RAIL_SHIFT))
				.setDuration(XfMotion.dur(ctx, RAIL_TUCK_MS)).setInterpolator(XfMotion.EMPHASIZED_ACCEL).setStartDelay(0)
				.withLayer().withEndAction(() -> {
					if (isShowing()) d.setVisibility(View.GONE);
				});
	}

	/** Back after the menu: slides out of its edge (200 ms), or at once (applying settings). */
	private void showRail(boolean animate) {
		Dock d = rail;
		d.animate().cancel();
		d.setVisibility(View.VISIBLE);
		if (animate) {
			boolean reduced = XfMotion.reduced(ctx);
			if (d.getAlpha() == 1f) d.setAlpha(0f);
			if (!reduced && (d.getTranslationX() == 0)) d.setTranslationX(right ? dp(RAIL_SHIFT) : -dp(RAIL_SHIFT));
			if (reduced) d.setTranslationX(0);
			d.animate().alpha(1f).translationX(0).setDuration(XfMotion.dur(ctx, RAIL_BACK_MS))
					.setInterpolator(XfMotion.EMPHASIZED_DECEL).setStartDelay(0).withLayer();
		} else {
			d.setAlpha(1f);
			d.setTranslationX(0);
		}
		wakeRail();
		restartRest();
	}

	/** Touched: fully opaque at once, and no fade pending. */
	private void wakeRail() {
		handler.removeCallbacks(rest);
		rail.wake();
	}

	/** Fades back to RAIL_REST after RAIL_IDLE_MS without a touch. */
	private void restartRest() {
		handler.removeCallbacks(rest);
		handler.postDelayed(rest, RAIL_IDLE_MS);
	}

	private void restRail() {
		if ((rail != null) && !isShowing()) rail.rest();
	}

	/**
	 * The auto-close countdown: the bar shrinks in STEPS jumps (perf audit #10: a continuous scaleX drew
	 * a frame on every vsync for the whole timeout, and each one was encoded for the car).
	 */
	private void armTimer() {
		stopTimer();
		if (progress == null) return;
		progress.setScaleX(1f);
		deadline = SystemClock.uptimeMillis() + timeout;
		handler.postDelayed(tick, timeout / STEPS);
		handler.postDelayed(autoClose, timeout);
	}

	/** Stops the countdown; the bar stays where it is (a close keeps it, a touch refills it: armTimer). */
	private void stopTimer() {
		handler.removeCallbacks(autoClose);
		handler.removeCallbacks(tick);
	}

	/** Time is up: the bar empties and stays empty while the panel slides out. */
	private void timeUp() {
		if (progress != null) progress.setScaleX(0f);
		close();
	}

	private void tick() {
		if ((progress == null) || closing) return;
		long step = timeout / STEPS, left = deadline - SystemClock.uptimeMillis();
		// Rounded to a whole step, so a late tick doesn't leave the bar between steps.
		long steps = Math.max(0, Math.round(left / (double) step));
		progress.setScaleX(steps / (float) STEPS);
		if (steps > 1) handler.postDelayed(tick, step);
	}

	private int dp(int value) {
		return Math.round(ctx.getResources().getDisplayMetrics().density * value);
	}

	private int edge() {
		return right ? Gravity.RIGHT : Gravity.LEFT;
	}

	/** What is opened from the menu opens on the side of its rail. */
	private int side() {
		return right ? XfProjHost.SIDE_RIGHT : XfProjHost.SIDE_LEFT;
	}

	/**
	 * Our sync apps (YouTube, Web) share one place, our side: only one can play with the sync, so
	 * each opens in place of the other wherever our side is now (Justas 2026-12-09). Other browsers
	 * open from the app drawer as phone apps.
	 */
	private Runnable here(Runnable open) {
		return open;
	}

	private int offset() {
		return right ? dp(WIDTH) : -dp(WIDTH);
	}

	/**
	 * One glass tab: big icon buttons (RAIL_W × RAIL_H, all of it the touch target) RAIL_GAP apart, a
	 * hairline in the middle of the gap. Vector icons, so they sit exactly in the middle.
	 */
	private void addRailButton(String icon, String description, Runnable action) {
		if (tab.getChildCount() != 0) {
			View line = new View(ctx);
			line.setBackgroundColor(0x2effffff);
			LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(1));
			lp.gravity = Gravity.CENTER_HORIZONTAL;
			tab.addView(line, lp);
		}
		ImageView button = new ImageView(ctx);
		button.setImageDrawable(new XfProjMenuIcon(icon, 0xffffffff));
		button.setScaleType(ImageView.ScaleType.FIT_CENTER);
		// The press shows as a soft rounded square inside the tab, not a bubble swelling past its edge.
		GradientDrawable mask = new GradientDrawable();
		mask.setColor(0xffffffff);
		mask.setCornerRadius(dp(14));
		button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x26ffffff), null,
				new InsetDrawable(mask, dp(6), dp(4), dp(6), dp(4))));
		button.setContentDescription(description);
		button.setFocusable(true);
		button.setOnClickListener(v -> action.run());
		// Its size and press dip (XfMotion.press) are set in applySettings, which attach() runs next.
		tab.addView(button, new LinearLayout.LayoutParams(0, 0));
	}

	/** Buttons, icons and the hairlines between them at the size setting (railW × railH, railGap apart). */
	private void sizeRailButtons() {
		for (int i = 0; i < tab.getChildCount(); i++) {
			View v = tab.getChildAt(i);
			LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
			if (v instanceof ImageView) {
				lp.width = dp(railW);
				lp.height = dp(railH);
				int padX = (railW - railIcon) / 2, padY = (railH - railIcon) / 2;
				v.setPadding(dp(padX), dp(padY), dp(padX), dp(padY));
			} else {
				lp.width = dp(Math.max(16, railW - 32));
				lp.height = dp(1);
				lp.topMargin = dp(railGap / 2);
				lp.bottomMargin = dp(railGap - railGap / 2) - lp.height;
			}
			v.setLayoutParams(lp);
		}
	}

	/** The rail's place along its edge, from -1 (top) through 0 (middle) to 1 (bottom). */
	private void placeRail() {
		Dock d = rail;
		if ((d == null) || (root == null) || d.dragging) return;
		float f = Math.max(-1f, Math.min(1f, host.prefs().getFloat(PREF_RAIL_Y, 0f)));
		d.setTranslationY(f * d.range());
	}

	/**
	 * A tab grown out of the screen edge: square on the edge side, round inside. Always there, its
	 * buttons work on the first tap; idle it fades to RAIL_REST, a touch anywhere on it makes it opaque
	 * at once. Held for a second it lifts and slides along the edge; where it is let go is remembered.
	 */
	private final class Dock extends FrameLayout {
		private final Runnable lift = this::lift;
		private float x, y, rawY, startY;
		private boolean swallow, resting;
		boolean dragging;

		Dock() {
			super(ctx);
			setClipChildren(false);
			setClipToPadding(false);
			tab = new LinearLayout(ctx);
			tab.setOrientation(LinearLayout.VERTICAL);
			tab.setGravity(Gravity.CENTER_HORIZONTAL);
			tab.setPadding(0, dp(4), 0, dp(4));
			tab.setElevation(dp(10));
			addView(tab);
			addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> placeRail());
		}

		/** The shape and place follow the edge it sits on. */
		void shape() {
			float c = dp(20);
			GradientDrawable glass = new GradientDrawable();
			glass.setColor(0xeb181b22);
			glass.setCornerRadii(right ? new float[]{c, c, 0, 0, 0, 0, c, c} : new float[]{0, 0, c, c, c, c, 0, 0});
			// The stroke on the edge side lies just off the screen (see the margin): it melts into the edge.
			glass.setStroke(dp(1), 0x1cffffff);
			tab.setBackground(glass);
			FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(railW), WRAP_CONTENT,
					edge() | Gravity.CENTER_VERTICAL);
			lp.leftMargin = lp.rightMargin = -dp(1);
			tab.setLayoutParams(lp);
		}

		/** How far the middle of the rail may move up or down. */
		float range() {
			return (root == null) ? 0 : Math.max(0, (root.getHeight() - getHeight()) / 2f);
		}

		/** Opaque at once (no fade in: the finger is already on it). */
		void wake() {
			if (!resting) return;
			resting = false;
			tab.animate().cancel();
			tab.setAlpha(1f);
			// The cancel may have stopped a drop's shrink half way.
			if (!dragging) {
				tab.setScaleX(1f);
				tab.setScaleY(1f);
			}
			tab.setLayerType(LAYER_TYPE_NONE, null);
		}

		/** Idle: fades to RAIL_REST (300 ms), or (reduce motion) is simply there at once. */
		void rest() {
			if (dragging || resting) return;
			resting = true;
			// Resting translucent, it is drawn from a cached layer, not through an offscreen buffer on every
			// frame of the window (perf audit #13). Dropped again when it wakes.
			tab.setLayerType(LAYER_TYPE_HARDWARE, null);
			tab.animate().cancel();
			if (XfMotion.reduced(ctx)) {
				tab.setAlpha(railRest);
				return;
			}
			tab.animate().alpha(railRest).setDuration(RAIL_FADE_MS).setInterpolator(XfMotion.STANDARD);
		}

		/** The rest opacity setting changed: already resting, it shows the new one at once. */
		void restAlphaChanged() {
			if (resting && !dragging) {
				tab.animate().cancel();
				tab.setAlpha(railRest);
			}
		}

		private boolean onTab(MotionEvent e) {
			float left = tab.getLeft() + tab.getTranslationX();
			return (e.getX() >= left) && (e.getX() < left + tab.getWidth())
					&& (e.getY() >= tab.getTop()) && (e.getY() < tab.getBottom());
		}

		private void lift() {
			dragging = true;
			wakeRail();
			MotionEvent cancel = MotionEvent.obtain(0, 0, MotionEvent.ACTION_CANCEL, 0, 0, 0);
			super.dispatchTouchEvent(cancel);
			cancel.recycle();
			performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
			startY = getTranslationY();
			// Lifted: it grows a little (not with reduce motion; the haptic tick says it).
			if (!XfMotion.reduced(ctx)) tab.animate().scaleX(1.08f).scaleY(1.08f).setDuration(120);
		}

		private void drop() {
			dragging = false;
			if (XfMotion.reduced(ctx)) {
				tab.setScaleX(1f);
				tab.setScaleY(1f);
			} else {
				tab.animate().scaleX(1f).scaleY(1f).setDuration(120);
			}
			float range = range();
			float f = (range > 0) ? getTranslationY() / range : 0f;
			host.prefs().edit().putFloat(PREF_RAIL_Y, Math.max(-1f, Math.min(1f, f))).apply();
			XfLog.i(TAG, "rail moved along the edge");
			restartRest();
		}

		@Override
		public boolean dispatchTouchEvent(MotionEvent e) {
			int action = e.getActionMasked();
			if (dragging) {
				if (action == MotionEvent.ACTION_MOVE) {
					float range = range();
					setTranslationY(Math.max(-range, Math.min(range, startY + e.getRawY() - rawY)));
				} else if ((action == MotionEvent.ACTION_UP) || (action == MotionEvent.ACTION_CANCEL)) {
					drop();
				}
				return true;
			}
			if (action == MotionEvent.ACTION_DOWN) {
				// Only the tab is ours (mid-lift it may be off its place): what is beside it belongs to the app below.
				if (!onTab(e)) return false;
				swallow = false;
				x = e.getX();
				y = e.getY();
				rawY = e.getRawY();
				// Opaque at once (also mid slide-back after the menu); the touch goes on to the button,
				// so it acts on the first tap.
				if (!isShowing() && ((getAlpha() < 1f) || (getTranslationX() != 0))) {
					animate().cancel();
					setAlpha(1f);
					setTranslationX(0);
				}
				wakeRail();
				removeCallbacks(lift);
				postDelayed(lift, RAIL_HOLD_MS);
			}
			if (swallow) {
				if ((action == MotionEvent.ACTION_UP) || (action == MotionEvent.ACTION_CANCEL)) restartRest();
				return true;
			}
			if ((action == MotionEvent.ACTION_UP) || (action == MotionEvent.ACTION_CANCEL)) {
				removeCallbacks(lift);
			} else if ((action == MotionEvent.ACTION_MOVE)
					&& (Math.hypot(e.getX() - x, e.getY() - y) > ViewConfiguration.get(ctx).getScaledTouchSlop())) {
				removeCallbacks(lift);
			}
			if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
				float dx = (e.getX() - x) * (right ? -1 : 1);
				if (dx >= dp(24) && dx > Math.abs(e.getY() - y)) {
					removeCallbacks(lift);
					MotionEvent cancel = MotionEvent.obtain(e);
					cancel.setAction(MotionEvent.ACTION_CANCEL);
					super.dispatchTouchEvent(cancel);
					cancel.recycle();
					// One swipe, one open: the rest of this gesture is swallowed, so a later MOVE or the UP
					// can't open again (e.g. after the menu timed out while the finger was still down).
					swallow = true;
					open();
					return true;
				}
			}
			super.dispatchTouchEvent(e);
			if (!isShowing() && ((action == MotionEvent.ACTION_UP) || (action == MotionEvent.ACTION_CANCEL))) {
				restartRest();
			}
			// A touch on the tab is ours even between or around the buttons (the gap, the padding): it never
			// falls through to the app below, and a hold or a swipe there still works.
			return true;
		}

		@Override
		protected void onDetachedFromWindow() {
			removeCallbacks(lift);
			dragging = false;
			super.onDetachedFromWindow();
		}
	}

	private final class Panel extends FrameLayout {
		private float x, y;

		Panel() {
			super(ctx);
		}

		@Override
		public boolean dispatchTouchEvent(MotionEvent e) {
			if (!isOpen()) return true;
			switch (e.getActionMasked()) {
				case MotionEvent.ACTION_DOWN:
					x = e.getRawX();
					y = e.getRawY();
					// Held: no countdown; the bar shows the full time again.
					stopTimer();
					if (progress != null) progress.setScaleX(1f);
					break;
				case MotionEvent.ACTION_MOVE:
				case MotionEvent.ACTION_UP:
					float dx = (e.getRawX() - x) * (right ? 1 : -1);
					if (dx >= dp(40) && dx > Math.abs(e.getRawY() - y)) {
						// Cancel the pressed row or scroll before it can interpret release as a click.
						MotionEvent cancel = MotionEvent.obtain(e);
						cancel.setAction(MotionEvent.ACTION_CANCEL);
						super.dispatchTouchEvent(cancel);
						cancel.recycle();
						close();
						return true;
					}
					if (e.getActionMasked() == MotionEvent.ACTION_UP) armTimer();
					break;
				case MotionEvent.ACTION_CANCEL:
					armTimer();
					break;
			}
			return super.dispatchTouchEvent(e);
		}
	}

	private void buildRows() {
		stagger.clear();
		LinearLayout column = column();
		column.setPadding(dp(12), dp(16), dp(12), dp(12));
		panel.addView(column, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
		ScrollView scroll = new ScrollView(ctx);
		scroll.setVerticalScrollBarEnabled(false);
		column.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
		LinearLayout top = column();
		scroll.addView(top);
		LinearLayout media = column(), phones = column(), pins = new LinearLayout(ctx);
		boolean settings = false, sync = false;
		String dialer = host.dialerApp();
		String sideApp = host.sideApp();
		String section = host.ourSection();
		String items = host.prefs().getString(XfProjHost.PREF_MENU_ITEMS, null);
		Set<String> ids = distinct(items == null ? XfProjHost.MENU_ITEMS : items.split(","));
		for (String id : ids) {
			switch (id) {
				case "dashboard": {
					App app = sideApp == null ? null : installed(ctx, sideApp);
					String sub = host.isSplitOpen() ? "Beside " + (app == null ? "side app" : app.label) : "Full screen";
					addRow(top, id, "Dashboard", sub, null, host.isDashboardShown() ? ON_OURS : 0, null, host::showDashboard);
					break;
				}
				case "youtube": {
					boolean active = id.equals(section), playing = active && host.isPlaying();
					String title = active ? host.nowPlayingTitle() : null;
					String sub = title != null ? (playing ? "Playing · " : "Paused · ") + title :
							playing ? "Playing" : "Plays here · sound synced";
					int on = active ? ON_OURS : 0;
					String tail = playing ? "equalizer" : null;
					// YouTube with its History: one unit, History a touch target of its own at the end.
					if (ids.contains("history")) {
						addGroup(media, id, "YouTube", sub, on, tail, here(host::openYoutube),
								"history", "History", "YouTube history", here(host::openYoutubeHistory));
					} else {
						addRow(media, id, "YouTube", sub, null, on, tail, here(host::openYoutube));
					}
					break;
				}
				case "web": {
					boolean active = id.equals(section);
					String site = active ? host.webSiteHost() : null;
					String sub = site == null ? "Video sites" : site;
					int on = active ? ON_OURS : 0;
					if (ids.contains("bookmarks")) {
						addGroup(media, id, "Web", sub, on, null, here(host::openWeb),
								"bookmarks", "Bookmarks", "Web bookmarks", here(host::openWebBookmarks));
					} else {
						addRow(media, id, "Web", sub, null, on, null, here(host::openWeb));
					}
					break;
				}
				case "history":
				case "bookmarks":
					// Shown on their app's row; on their own only when that app is hidden from the menu.
					if (ids.contains(id.equals("history") ? "youtube" : "web")) break;
					if (pins.getParent() == null) media.addView(pins, MATCH_PARENT, WRAP_CONTENT);
					boolean history = id.equals("history");
					addRow(pins, id, history ? "History" : "Bookmarks", null, null, 0, null,
							here(history ? host::openYoutubeHistory : host::openWebBookmarks));
					break;
				case "phone":
					if (dialer != null) {
						App app = installed(ctx, dialer);
						addPhone(phones, dialer, "Phone", app == null ? null : app.icon, sideApp);
					}
					break;
				case "recent": addRecent(phones, dialer, sideApp); break;
				case "sync": sync = true; break;
				case "settings": settings = true; break;
			}
		}
		for (int i = 0; i < top.getChildCount(); i++) stagger.add(top.getChildAt(i));
		addSection(top, media, "PLAY HERE · SOUND SYNCED", LABEL_OURS);
		addSection(top, phones, "PHONE APPS · OPEN BESIDE", LABEL_PHONE);
		LinearLayout foot = column();
		column.addView(foot, MATCH_PARENT, WRAP_CONTENT);
		stagger.add(foot);
		View divider = new View(ctx);
		divider.setBackgroundColor(HAIR);
		foot.addView(divider, MATCH_PARENT, dp(1));
		LinearLayout footer = new LinearLayout(ctx);
		footer.setPadding(0, dp(10), 0, 0);
		footer.setGravity(Gravity.CENTER_VERTICAL);
		foot.addView(footer, MATCH_PARENT, WRAP_CONTENT);
		// The rail's Back and this one are the same: the pane touched last, after the menu has closed.
		addRow(footer, "back", "Back", host.backToDashboard() ? "to Dashboard" : null, null, 0, null, host::backActive);
		if (sync || settings) {
			// The one Settings (sync delay, car screen, menu, voice, YouTube, look), beside Back: always in
			// sight, not at the end of the list. The old separate "App settings" button is gone.
			ImageView gear = glyph(ctx, "settings", TEXT, 22);
			String delay = host.syncLabel();
			gear.setContentDescription(delay == null ? "Settings" : "Settings, sound sync " + delay);
			control(gear, ROW_ON, RADIUS, () -> host.showSettings(null));
			LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(72), dp(72));
			lp.leftMargin = dp(8);
			footer.addView(gear, lp);
		}
	}

	private void addSection(LinearLayout parent, LinearLayout rows, String label, int color) {
		if (rows.getChildCount() == 0) return;
		TextView title = text(label, 12, color);
		title.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
		title.setLetterSpacing(.14f);
		title.setPadding(dp(10), dp(12), dp(10), dp(2));
		parent.addView(title);
		parent.addView(rows);
		stagger.add(title);
		for (int i = 0; i < rows.getChildCount(); i++) stagger.add(rows.getChildAt(i));
	}

	private static Set<String> distinct(String[] values) {
		Set<String> result = new LinkedHashSet<>();
		for (String s : values) if (!s.trim().isEmpty()) result.add(s.trim());
		return result;
	}

	private void addRecent(LinearLayout phones, String dialer, String sideApp) {
		String recent = host.prefs().getString(XfProjHost.PREF_RECENT_APPS, "");
		int count = 0;
		for (String pkg : distinct(recent.split(","))) {
			if (pkg.equals(dialer)) continue;
			App app = installed(ctx, pkg);
			if (app != null) {
				addPhone(phones, pkg, app.label, app.icon, sideApp);
				if (++count == 3) break;
			}
		}
	}

	private void addPhone(LinearLayout parent, String pkg, CharSequence label, Drawable icon, String sideApp) {
		boolean active = pkg.equals(sideApp);
		addRow(parent, "phone", label, active ? "Beside now" : "Opens on this side", icon,
				active ? ON_PHONE : 0, "split", () -> host.openSideApp(pkg, side()));
	}

	/** Tappable: ripple over the colour, the .97 press dip, and a click that closes the menu first. */
	private void control(View row, int color, int radius, Runnable action) {
		row.setBackground(new RippleDrawable(ColorStateList.valueOf(0x1fffffff),
				shape(color, radius), shape(0xffffffff, radius)));
		row.setFocusable(true);
		row.setOnClickListener(v -> {
			if (!isOpen()) return;
			afterClose = action;
			close();
		});
		XfMotion.press(row);
	}

	/** Clipped to its rounded shape, so an accent bar or a segment's tint follows the corners. */
	private void clip(View v) {
		v.setOutlineProvider(new ViewOutlineProvider() {
			@Override
			public void getOutline(View view, Outline o) {
				o.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(RADIUS));
			}
		});
		v.setClipToOutline(true);
	}

	/**
	 * An app with a feature of its own (YouTube and its History, Web and its Bookmarks) as one unit
	 * (owner's pick 2026-12-09, between docs/proto/menu-grouping.html A and D): the row opens the app;
	 * inside its end, a rounded button tinted in the app's colour opens the feature: an icon with its
	 * name under it, a touch target of its own (owner 2026-12-09: the edge-to-edge slab looked odd).
	 */
	private void addGroup(LinearLayout parent, String id, CharSequence label, String sub, int accent, String tail,
			Runnable action, String featureId, CharSequence feature, CharSequence featureDescription, Runnable open) {
		LinearLayout group = new LinearLayout(ctx);
		group.setBackground(shape(accent != 0 ? ROW_ON : ROW_BG, RADIUS));
		clip(group);
		LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(MATCH_PARENT, dp(ROW_H));
		gp.topMargin = dp(4);
		parent.addView(group, gp);
		LinearLayout row = new LinearLayout(ctx);
		row.setGravity(Gravity.CENTER_VERTICAL);
		control(row, 0, 0, action);
		group.addView(row, new LinearLayout.LayoutParams(0, MATCH_PARENT, 1));
		fill(row, id, label, sub, null, accent, tail);
		// The feature: a button of its own inside the row's end (same rounded shape as the rest of the
		// menu, tinted with the app's colour), not a slab glued to the row's edge.
		boolean warm = id.equals("youtube");
		int tint = warm ? WARM[0] : COOL[0];
		LinearLayout segment = column();
		segment.setGravity(Gravity.CENTER);
		segment.setContentDescription(featureDescription);
		control(segment, tint & 0x00ffffff | 0x26000000, 12, open);
		ImageView image = new ImageView(ctx);
		image.setImageDrawable(new XfProjMenuIcon(featureId, warm ? LABEL_OURS : LABEL_PHONE));
		image.setScaleType(ImageView.ScaleType.FIT_CENTER);
		segment.addView(image, dp(20), dp(20));
		TextView text = text(feature, 11, TEXT);
		text.setGravity(Gravity.CENTER);
		text.setPadding(dp(2), dp(3), dp(2), 0);
		segment.addView(text, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
		LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(SEGMENT_W), MATCH_PARENT);
		sp.topMargin = sp.bottomMargin = dp(7);
		sp.setMarginEnd(dp(7));
		group.addView(segment, sp);
	}

	private LinearLayout addRow(LinearLayout parent, String id, CharSequence label, String sub, Drawable icon,
						int accent, String tail, Runnable action) {
		boolean back = id.equals("back"), compact = id.equals("history") || id.equals("bookmarks");
		LinearLayout row = new LinearLayout(ctx);
		row.setGravity(Gravity.CENTER_VERTICAL);
		control(row, back ? ROW_ON : accent != 0 ? ROW_ON : ROW_BG, RADIUS, action);
		if (accent != 0) clip(row);
		int height = dp(back ? 72 : ROW_H);
		LinearLayout.LayoutParams rp = compact || back ? new LinearLayout.LayoutParams(0, height, 1)
				: new LinearLayout.LayoutParams(MATCH_PARENT, height);
		if (!back) rp.topMargin = dp(4);
		if (compact && parent.getChildCount() > 0) rp.leftMargin = dp(6);
		parent.addView(row, rp);
		fill(row, id, label, sub, icon, accent, tail);
		return row;
	}

	/** A row's inside: the accent bar (selected), the icon tile, title and subtitle, an optional tail glyph. */
	private void fill(LinearLayout row, String id, CharSequence label, String sub, Drawable icon, int accent,
			String tail) {
		boolean back = id.equals("back"), compact = id.equals("history") || id.equals("bookmarks");
		int inset = back ? 16 : 10;
		row.setPadding(accent == 0 ? dp(inset) : 0, 0, dp(12), 0);
		if (accent != 0) {
			// The selected row's mark: a 3 dp strip on its inner edge, clipped to the row's corners.
			View bar = new View(ctx);
			bar.setBackgroundColor(accent);
			LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(3), MATCH_PARENT);
			bp.rightMargin = dp(inset) - bp.width;
			row.addView(bar, bp);
		}
		ImageView image = new ImageView(ctx);
		image.setImageDrawable(icon != null ? icon : new XfProjMenuIcon(id, TEXT));
		image.setScaleType(ImageView.ScaleType.FIT_CENTER);
		// The Motion lab's colours: warm = YouTube and its History, cool = Web and its Bookmarks.
		if (!back) image.setBackground(icon != null ? shape(0x14ffffff, 12) : switch (id) {
			case "youtube", "history" -> gradient(ctx, 12, WARM);
			case "web", "bookmarks" -> gradient(ctx, 12, COOL);
			case "phone" -> gradient(ctx, 12, CALL);
			default -> shape(0x1affffff, 12);
		});
		int size = dp(back ? 36 : compact ? 34 : 40);
		int pad = back ? 0 : icon != null ? dp(3) : (size - dp(compact ? 20 : 22)) / 2;
		image.setPadding(pad, pad, pad, pad);
		row.addView(image, size, size);
		LinearLayout labels = column();
		labels.setPadding(dp(compact ? 10 : back ? 14 : 12), 0, tail == null ? 0 : dp(8), 0);
		row.addView(labels, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
		TextView title = text(label, back ? 24 : compact ? 15 : 17, TEXT);
		title.setTypeface(back ? Typeface.DEFAULT_BOLD : Typeface.create("sans-serif-medium", Typeface.NORMAL));
		labels.addView(title);
		if (sub != null) {
			TextView subtitle = text(sub, 13, SUB);
			subtitle.setPadding(0, dp(1), 0, 0);
			labels.addView(subtitle);
		}
		if (tail != null) {
			row.addView(glyph(ctx, tail, tail.equals("split") ? ON_PHONE : LABEL_OURS, 0), dp(20), dp(20));
		}
	}

	private TextView text(CharSequence label, int sp, int color) {
		TextView v = new TextView(ctx);
		v.setText(label);
		v.setTextSize(sp);
		v.setTextColor(color);
		v.setSingleLine();
		v.setEllipsize(TextUtils.TruncateAt.END);
		return v;
	}

	private LinearLayout column() {
		LinearLayout v = new LinearLayout(ctx);
		v.setOrientation(LinearLayout.VERTICAL);
		return v;
	}

	private GradientDrawable shape(int color, int radius) {
		GradientDrawable bg = new GradientDrawable();
		bg.setColor(color);
		bg.setCornerRadius(dp(radius));
		return bg;
	}
}
