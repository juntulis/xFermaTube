package me.app.fermatax.auto.projui;

import android.view.FocusFinder;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;

/**
 * Where the car's D-pad and rotary controller may move the focus: inside the topmost open layer (the menu, the
 * app drawer, "where?", the settings sheet, a reply), else in the whole window. Without this the focus went on
 * to the buttons behind the layer, which the driver doesn't see.
 */
public final class XfFocusScope {

	private XfFocusScope() {
	}

	/**
	 * The topmost open layer: a full-screen child of the overlay that takes touches (a tap beside its card closes
	 * it). Our screen, the floating cards, the side menu and the focus ring are not: not full-screen or not clickable.
	 */
	@Nullable
	public static ViewGroup layer(@NonNull ViewGroup overlay) {
		for (int i = overlay.getChildCount() - 1; i >= 0; i--) {
			View v = overlay.getChildAt(i);
			ViewGroup.LayoutParams lp = v.getLayoutParams();
			if ((v instanceof ViewGroup) && v.isClickable() && (v.getVisibility() == View.VISIBLE)
					&& (lp.width == ViewGroup.LayoutParams.MATCH_PARENT)
					&& (lp.height == ViewGroup.LayoutParams.MATCH_PARENT)) return (ViewGroup) v;
		}
		return null;
	}

	/**
	 * A layer is open and the focus isn't on anything in it (the layer itself counts as nothing: a press on it is
	 * a tap beside the card). A key must then first bring the focus in, not press what is behind.
	 */
	public static boolean isBehind(@NonNull ViewGroup window, @NonNull ViewGroup overlay) {
		ViewGroup layer = layer(overlay);
		return (layer != null) && (focusIn(window, layer) == null);
	}

	/**
	 * Moves the focus to the next view in dir. The car's keys come in past the window's input stage, so nothing
	 * else leaves touch mode; most views can't have the focus in it, so then it is left first, and with nothing
	 * focused yet that step only shows where the focus is.
	 */
	public static boolean move(@NonNull ViewGroup window, @NonNull ViewGroup overlay, int dir) {
		ViewGroup layer = layer(overlay);
		ViewGroup scope = (layer != null) ? layer : window;
		passBackgrounds(scope, layer);
		View from = focusIn(window, scope);
		if (window.isInTouchMode()) {
			View at = (from != null) ? from : edge(scope, dir);
			boolean shown = (at != null) && at.requestFocusFromTouch();
			if (from == null) return shown;
		}
		View next = FocusFinder.getInstance().findNextFocus(scope, from, dir);
		if (next == scope) {
			next = isSequential(dir) ? FocusFinder.getInstance().findNextFocus(scope, scope, dir) : edge(scope, dir);
		}
		if ((next == null) || (next == from) || (next == scope)) return false;
		return next.requestFocusFromTouch() || next.requestFocus(dir);
	}

	/**
	 * A card is clickable only so that touches don't fall through it, and a layer so that a tap beside its card
	 * closes it; Android then lets both have the focus by itself (FOCUSABLE_AUTO). A step would stop on a bare
	 * background, and OK there would close the layer: they are told not to take the focus, for good.
	 */
	private static void passBackgrounds(ViewGroup scope, @Nullable ViewGroup layer) {
		ArrayList<View> all = new ArrayList<>();
		scope.addFocusables(all, View.FOCUS_FORWARD, View.FOCUSABLES_ALL);
		for (View v : all) {
			if (!(v instanceof ViewGroup) || (v.getFocusable() != View.FOCUSABLE_AUTO)) continue;
			boolean background = v.isClickable() && !v.hasOnClickListeners() && !v.isLongClickable()
					&& (((ViewGroup) v).getChildCount() > 0);
			if (background || (v == layer)) v.setFocusable(View.NOT_FOCUSABLE);
		}
	}

	/** The focused view if it is inside scope and seen, else null. */
	@Nullable
	private static View focusIn(ViewGroup window, ViewGroup scope) {
		View f = window.findFocus();
		if ((f == null) || (f == scope) || !f.isShown()) return null;
		for (Object p = f.getParent(); p instanceof View; p = ((View) p).getParent()) {
			if (p == scope) return f;
		}
		return null;
	}

	/** The first view of scope that can have the focus, or for a step back or up its last. */
	@Nullable
	private static View edge(ViewGroup scope, int dir) {
		ArrayList<View> all = new ArrayList<>();
		scope.addFocusables(all, dir, View.FOCUSABLES_ALL);
		all.remove(scope);
		if (all.isEmpty()) return null;
		boolean last = (dir == View.FOCUS_BACKWARD) || (dir == View.FOCUS_UP) || (dir == View.FOCUS_LEFT);
		return all.get(last ? all.size() - 1 : 0);
	}

	private static boolean isSequential(int dir) {
		return (dir == View.FOCUS_FORWARD) || (dir == View.FOCUS_BACKWARD);
	}
}
