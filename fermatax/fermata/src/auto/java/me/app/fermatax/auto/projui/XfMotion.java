package me.app.fermatax.auto.projui;

import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.StateListAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.view.View;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.dynamicanimation.animation.DynamicAnimation;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * xFermaTube Projection motion: one place for every duration, curve and spring of the car screen
 * (docs/review/animations.claude.md §2, prototype docs/proto/animations-claude.html).
 * <p>
 * Rules: only RenderNode properties are animated (translation, scale, alpha), never layout; the side
 * app's SurfaceView is never resized per frame. With reduce motion (the car-screen setting, or the
 * phone's animator scale at 0) moves jump to their end, fades last at most 120 ms, springs, stagger
 * and press scale are off. Every call on the main thread.
 */
public final class XfMotion {
	private XfMotion() {
	}

	/** Car-screen setting (xf_projection prefs): true = reduce motion. Off by default. */
	public static final String PREF_REDUCE_MOTION = "reduce_motion";
	private static final String PREFS = "xf_projection";

	/** Most moves: cubic-bezier(.2, 0, 0, 1). */
	public static final Interpolator STANDARD = new PathInterpolator(.2f, 0f, 0f, 1f);
	/** Entries: (.05, .7, .1, 1). */
	public static final Interpolator EMPHASIZED_DECEL = new PathInterpolator(.05f, .7f, .1f, 1f);
	/** Exits: (.3, 0, .8, .15). */
	public static final Interpolator EMPHASIZED_ACCEL = new PathInterpolator(.3f, 0f, .8f, .15f);
	/** A fling's continuation: (0, 0, .2, 1). */
	public static final Interpolator DECEL = new PathInterpolator(0f, 0f, .2f, 1f);

	public static final long PRESS_MS = 90, RELEASE_MS = 160;
	public static final long SHORT = 150, MEDIUM = 240, LONG = 320;
	/** The longest fade with reduce motion. */
	public static final long REDUCED_MS = 120;

	/** Springs: {stiffness, damping ratio}. */
	public static final float[] SPRING_SETTLE = {600f, .72f};
	public static final float[] SPRING_POP = {900f, .72f};
	public static final float[] SPRING_SNAPBACK = {700f, .75f};
	public static final float[] SPRING_FOCUS = {1000f, .86f};

	public static final float PRESS_SCALE = .97f;

	private static final Map<View, Map<DynamicAnimation.ViewProperty, SpringAnimation>> springs = new WeakHashMap<>();

	/** True when motion should be reduced: the car-screen setting, or the phone's animations are off. */
	public static boolean reduced(@NonNull Context ctx) {
		if (!ValueAnimator.areAnimatorsEnabled()) return true;
		return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
				.getBoolean(PREF_REDUCE_MOTION, false);
	}

	/** ms, or at most {@link #REDUCED_MS} with reduce motion. */
	public static long dur(@NonNull Context ctx, long ms) {
		return reduced(ctx) ? Math.min(ms, REDUCED_MS) : ms;
	}

	/** A stagger or start delay: none with reduce motion. */
	public static long delay(@NonNull Context ctx, long ms) {
		return reduced(ctx) ? 0 : ms;
	}

	/**
	 * Pressed state: the view dips to .97 in 90 ms and comes back in 160 ms; the ripple stays. With
	 * reduce motion (when installed) nothing scales. Replaces the view's StateListAnimator (our
	 * controls have no elevation animator to lose).
	 */
	public static void press(@NonNull View v) {
		if (reduced(v.getContext())) {
			v.setStateListAnimator(null);
			return;
		}
		StateListAnimator s = new StateListAnimator();
		s.addState(new int[]{android.R.attr.state_pressed}, scaleTo(v, PRESS_SCALE, PRESS_MS));
		s.addState(new int[0], scaleTo(v, 1f, RELEASE_MS));
		v.setStateListAnimator(s);
	}

	private static AnimatorSet scaleTo(View v, float scale, long ms) {
		AnimatorSet set = new AnimatorSet();
		set.playTogether(ObjectAnimator.ofFloat(v, View.SCALE_X, scale), ObjectAnimator.ofFloat(v, View.SCALE_Y, scale));
		set.setDuration(ms);
		set.setInterpolator(STANDARD);
		return set;
	}

	/**
	 * A card's pop-in: from dyPx above (negative = from above) and scale .92 it springs to rest
	 * (SPRING_POP, slight overshoot) while it fades in over 140 ms (alpha never overshoots). The view
	 * is made VISIBLE here.
	 */
	public static void enter(@NonNull View v, float dyPx) {
		Context c = v.getContext();
		v.animate().cancel();
		cancelSprings(v);
		v.setVisibility(View.VISIBLE);
		if (reduced(c)) {
			v.setTranslationY(0);
			v.setScaleX(1f);
			v.setScaleY(1f);
			v.setAlpha(0f);
			v.animate().alpha(1f).setDuration(REDUCED_MS).setInterpolator(STANDARD).setListener(null).start();
			return;
		}
		v.setAlpha(0f);
		v.setTranslationY(dyPx);
		v.setScaleX(.92f);
		v.setScaleY(.92f);
		v.animate().alpha(1f).setDuration(140).setInterpolator(DECEL).setListener(null).start();
		spring(v, DynamicAnimation.TRANSLATION_Y, 0f, 0f, SPRING_POP);
		spring(v, DynamicAnimation.SCALE_X, 1f, 0f, SPRING_POP);
		spring(v, DynamicAnimation.SCALE_Y, 1f, 0f, SPRING_POP);
	}

	/**
	 * A card's pop-out: fades, lifts by dyPx and shrinks to .96 over 160 ms (accelerate), then end runs
	 * (typically setVisibility(GONE) or removeView). Cancelled by a later {@link #enter} on the view
	 * (the end action is then dropped).
	 */
	public static void exit(@NonNull View v, float dyPx, @Nullable Runnable end) {
		Context c = v.getContext();
		cancelSprings(v);
		boolean r = reduced(c);
		v.animate().cancel();
		v.animate().alpha(0f).translationY(r ? v.getTranslationY() : dyPx).scaleX(r ? 1f : .96f).scaleY(r ? 1f : .96f)
				.setDuration(r ? REDUCED_MS : 160).setInterpolator(EMPHASIZED_ACCEL).setListener(null)
				.withEndAction(end).start();
	}

	/**
	 * Springs a view property to {@code to}, starting at velocity v0 (units/s). A running spring on the
	 * same view and property is retargeted, keeping its velocity. With reduce motion the value is set
	 * at once and null is returned.
	 *
	 * @param spring one of SPRING_SETTLE, SPRING_POP, SPRING_SNAPBACK, SPRING_FOCUS
	 */
	@Nullable
	public static SpringAnimation spring(@NonNull View v, @NonNull DynamicAnimation.ViewProperty property, float to,
			float v0, @NonNull float[] spring) {
		Map<DynamicAnimation.ViewProperty, SpringAnimation> forView = springs.get(v);
		SpringAnimation running = (forView == null) ? null : forView.get(property);
		if (reduced(v.getContext())) {
			if (running != null) running.cancel();
			property.setValue(v, to);
			return null;
		}
		if ((running != null) && running.isRunning()) {
			running.getSpring().setStiffness(spring[0]).setDampingRatio(spring[1]);
			running.animateToFinalPosition(to);
			return running;
		}
		SpringAnimation a = new SpringAnimation(v, property)
				.setSpring(new SpringForce(to).setStiffness(spring[0]).setDampingRatio(spring[1]));
		a.setStartVelocity(v0);
		if (forView == null) springs.put(v, forView = new HashMap<>());
		forView.put(property, a);
		a.start();
		return a;
	}

	/** Stops every spring this class runs on v (leaves the values where they are). */
	public static void cancelSprings(@NonNull View v) {
		Map<DynamicAnimation.ViewProperty, SpringAnimation> forView = springs.get(v);
		if (forView == null) return;
		for (SpringAnimation a : forView.values()) a.cancel();
	}
}
