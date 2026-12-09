package me.app.fermatax.auto.projui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.dynamicanimation.animation.FloatPropertyCompat;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Rotary / D-pad focus ring drawn over the car screen (docs/review/animations.claude.md §4.9).
 * Contract for XfProjectionUi: {@code new XfFocusRing(ctx).attachTo(frame)} after the other overlay
 * children, {@code detach()} on stop.
 * <p>
 * One drawn round-rect (3 dp blue line, 5 dp halo at 18 %, a soft glow) follows the focused view of
 * our window: it springs between bounds (SPRING_FOCUS) and its corner radius morphs to the target's
 * radius + 5 dp ({@link #setRadius}, 16 dp by default). It appears with the first key event (the
 * window leaves touch mode: alpha and scale 1.06 → 1 in 160 ms) and fades on touch (120 ms). Nothing
 * pulses; only drawn values change (invalidate, never requestLayout). It ignores focus in other
 * windows, on the side app's SurfaceView and on views that fill the screen (a WebView, the player).
 * It never takes touches or focus.
 */
public final class XfFocusRing extends View {
	private static final float PAD_DP = 5, DEFAULT_RADIUS_DP = 16, LINE_DP = 3, HALO_DP = 5, GLOW_DP = 13;
	private static final int COLOR = XfProjDashboardViews.BLUE, HALO = 0x2e4f8dff, GLOW = 0x554f8dff;
	// The ring's own corner radius per view (dp), set where the views are built. Weak: views come and go.
	private static final Map<View, Float> RADII = new WeakHashMap<>();
	private static final int L = 0, T = 1, R = 2, B = 3, RADIUS = 4;

	private final float density;
	private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), halo = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final RectF box = new RectF();
	private final float[] values = new float[5], targets = new float[5];
	private final SpringAnimation[] springs = new SpringAnimation[5];
	private final int[] at = new int[2], own = new int[2];
	@Nullable private WeakReference<View> target;
	@Nullable private ValueAnimator fade;
	/** True while the ring is (or is becoming) visible; false while hidden or fading out. */
	private boolean showing;
	private boolean placed;
	/** Drawn scale (1.06 → 1 on appear). */
	private float scale = 1f;

	private final ViewTreeObserver.OnGlobalFocusChangeListener focusListener = (oldFocus, newFocus) -> onFocus(newFocus);
	private final ViewTreeObserver.OnTouchModeChangeListener touchListener = this::onTouchMode;
	private final ViewTreeObserver.OnGlobalLayoutListener layoutListener = this::follow;
	private final ViewTreeObserver.OnScrollChangedListener scrollListener = this::follow;

	public XfFocusRing(@NonNull Context ctx) {
		super(ctx);
		density = ctx.getResources().getDisplayMetrics().density;
		setClickable(false);
		setFocusable(false);
		setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
		setWillNotDraw(false);
		setAlpha(0f);
		line.setStyle(Paint.Style.STROKE);
		line.setStrokeWidth(LINE_DP * density);
		line.setColor(COLOR);
		line.setShadowLayer(GLOW_DP * density, 0, 0, GLOW);
		halo.setStyle(Paint.Style.STROKE);
		halo.setStrokeWidth(HALO_DP * density);
		halo.setColor(HALO);
		for (int i = 0; i < springs.length; i++) {
			SpringAnimation s = new SpringAnimation(this, new Value(i));
			s.setSpring(new SpringForce().setStiffness(XfMotion.SPRING_FOCUS[0]).setDampingRatio(XfMotion.SPRING_FOCUS[1]));
			s.setMinimumVisibleChange(SpringAnimation.MIN_VISIBLE_CHANGE_PIXELS);
			springs[i] = s;
		}
	}

	/** The corner radius (dp) of a view's own shape, so the ring hugs it (+5 dp). Default 16 dp. */
	public static void setRadius(@NonNull View v, float dp) {
		RADII.put(v, dp);
	}

	/** Adds the ring as overlay's last child (MATCH_PARENT, not clickable). */
	public void attachTo(@NonNull FrameLayout overlay) {
		if (getParent() == overlay) return;
		if (getParent() != null) ((ViewGroup) getParent()).removeView(this);
		overlay.addView(this, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
				FrameLayout.LayoutParams.MATCH_PARENT));
	}

	/** Removes the listeners and the ring itself. */
	public void detach() {
		stopAll();
		target = null;
		showing = false;
		placed = false;
		setAlpha(0f);
		if (getParent() != null) ((ViewGroup) getParent()).removeView(this); // onDetachedFromWindow unregisters
		else unregister();
	}

	@Override
	protected void onAttachedToWindow() {
		super.onAttachedToWindow();
		ViewTreeObserver o = getViewTreeObserver();
		o.addOnGlobalFocusChangeListener(focusListener);
		o.addOnTouchModeChangeListener(touchListener);
		o.addOnGlobalLayoutListener(layoutListener);
		o.addOnScrollChangedListener(scrollListener);
		// Already driven by keys (e.g. re-attached during a rotary session): show at once.
		if (!isInTouchMode()) onTouchMode(false);
	}

	@Override
	protected void onDetachedFromWindow() {
		unregister();
		stopAll();
		super.onDetachedFromWindow();
	}

	private void unregister() {
		ViewTreeObserver o = getViewTreeObserver();
		if (!o.isAlive()) return;
		o.removeOnGlobalFocusChangeListener(focusListener);
		o.removeOnTouchModeChangeListener(touchListener);
		o.removeOnGlobalLayoutListener(layoutListener);
		o.removeOnScrollChangedListener(scrollListener);
	}

	private void stopAll() {
		for (SpringAnimation s : springs) s.cancel();
		if (fade != null) fade.cancel();
		fade = null;
	}

	@Override
	public boolean hasOverlappingRendering() {
		return false; // alpha applies per draw call: no offscreen layer for a full-screen view
	}

	private void onTouchMode(boolean touch) {
		if (touch) {
			hide();
			return;
		}
		View root = getRootView();
		View focused = root == null ? null : root.findFocus();
		if (accepts(focused)) show(focused);
	}

	private void onFocus(@Nullable View focused) {
		if (!accepts(focused)) {
			target = null;
			hide();
			return;
		}
		if (isInTouchMode()) {
			target = new WeakReference<>(focused);
			return; // appears with the first key event
		}
		if (showing && placed) move(focused, true);
		else show(focused);
	}

	/** Our window, not the side app's surface, not a full-screen view (the ring would frame the screen). */
	private boolean accepts(@Nullable View v) {
		if (v == null || v == this || !isAttachedToWindow() || !v.isAttachedToWindow()) return false;
		if (v.getWindowToken() != getWindowToken() || v instanceof SurfaceView) return false;
		if (getWidth() == 0 || getHeight() == 0) return true; // not laid out yet: no size to compare with
		return !(v.getWidth() >= getWidth() * .9f && v.getHeight() >= getHeight() * .9f);
	}

	private void show(View v) {
		boolean appear = !showing;
		move(v, false);
		if (!appear) return;
		showing = true;
		boolean reduced = XfMotion.reduced(getContext());
		animateAlpha(1f, reduced ? XfMotion.REDUCED_MS : 160, XfMotion.EMPHASIZED_DECEL, reduced ? 1f : 1.06f);
	}

	private void hide() {
		if (!showing) return;
		showing = false;
		for (SpringAnimation s : springs) s.cancel();
		animateAlpha(0f, XfMotion.dur(getContext(), 120), XfMotion.STANDARD, 1f);
	}

	private void animateAlpha(float to, long ms, android.view.animation.Interpolator curve, float fromScale) {
		if (fade != null) fade.cancel();
		float from = getAlpha();
		float startScale = fromScale;
		ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
		a.setDuration(ms);
		a.setInterpolator(curve);
		a.addUpdateListener(x -> {
			float p = (float) x.getAnimatedValue();
			setAlpha(from + (to - from) * p);
			scale = startScale + (1f - startScale) * p;
			invalidate();
		});
		a.addListener(new AnimatorListenerAdapter() {
			@Override
			public void onAnimationEnd(Animator animation) {
				if (fade == animation) fade = null;
			}
		});
		fade = a;
		a.start();
	}

	/** Re-reads the target's bounds after a layout or scroll (a reflow, a ScrollView following focus). */
	private void follow() {
		if (!showing || !placed) return;
		View v = target == null ? null : target.get();
		if (v == null || !v.isShown()) {
			hide();
			return;
		}
		move(v, true);
	}

	private void move(View v, boolean animate) {
		target = new WeakReference<>(v);
		v.getLocationInWindow(at);
		getLocationInWindow(own);
		float pad = PAD_DP * density;
		float x = at[0] - own[0], y = at[1] - own[1];
		Float r = RADII.get(v);
		targets[L] = x - pad;
		targets[T] = y - pad;
		targets[R] = x + v.getWidth() * v.getScaleX() + pad;
		targets[B] = y + v.getHeight() * v.getScaleY() + pad;
		targets[RADIUS] = ((r == null) ? DEFAULT_RADIUS_DP : r) * density + pad;
		boolean same = placed;
		for (int i = 0; i < values.length && same; i++) same = Math.abs(values[i] - targets[i]) < .5f;
		if (same) return;
		if (!animate || !placed || XfMotion.reduced(getContext())) {
			for (int i = 0; i < values.length; i++) {
				springs[i].cancel();
				values[i] = targets[i];
			}
			placed = true;
			invalidate();
			return;
		}
		// A running spring is retargeted and keeps its velocity.
		for (int i = 0; i < values.length; i++) springs[i].animateToFinalPosition(targets[i]);
	}

	@Override
	protected void onDraw(@NonNull Canvas canvas) {
		if (!placed || getAlpha() <= 0f) return;
		int save = canvas.save();
		if (scale != 1f) {
			canvas.scale(scale, scale, (values[L] + values[R]) / 2, (values[T] + values[B]) / 2);
		}
		float radius = values[RADIUS];
		// Halo: 5 dp just outside the box (CSS box-shadow 0 0 0 5px).
		float h = halo.getStrokeWidth() / 2;
		box.set(values[L] - h, values[T] - h, values[R] + h, values[B] + h);
		canvas.drawRoundRect(box, radius + h, radius + h, halo);
		// The 3 dp line inside the box, with its glow.
		float l = line.getStrokeWidth() / 2;
		box.set(values[L] + l, values[T] + l, values[R] - l, values[B] - l);
		canvas.drawRoundRect(box, Math.max(0, radius - l), Math.max(0, radius - l), line);
		canvas.restoreToCount(save);
	}

	/** One drawn value (left, top, right, bottom or radius) driven by a spring. */
	private static final class Value extends FloatPropertyCompat<XfFocusRing> {
		private final int index;

		Value(int index) {
			super("ring" + index);
			this.index = index;
		}

		@Override
		public float getValue(XfFocusRing ring) {
			return ring.values[index];
		}

		@Override
		public void setValue(XfFocusRing ring, float value) {
			ring.values[index] = value;
			ring.invalidate();
		}
	}
}
