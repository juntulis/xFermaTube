package me.app.fermatax.auto.projui;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The rules of the car screen's 2026-12 layout (the prototype is docs/design/m3-expressive.html), kept apart
 * from the views so that they can be tested: which apps the side menu shows, which ones the app drawer starts
 * with, where a touched notification's app opens, and what "full screen" goes back to.
 */
public final class XfProjPlan {
	/** The side menu holds this many pinned apps beside Gemini and the drawer button, at full button size. */
	public static final int MAX_PINS = 4;
	/** The app drawer starts with this many apps used last. */
	public static final int MAX_RECENT = 5;

	/** What a window shows, by how much the driver needs it left alone: the higher, the less it is covered. */
	public static final int HOME = 0, OTHER = 1, VIDEO = 2, NAV = 3;
	public static final int LEFT = 0, RIGHT = 1;
	/** Layouts: one window alone (the left or the right one), or two side by side ({@code TWO} + a ratio's index). */
	public static final int ONE_LEFT = 0, ONE_RIGHT = 1, TWO = 2;

	private XfProjPlan() {
	}

	public static boolean isFull(int layout) {
		return layout == ONE_LEFT || layout == ONE_RIGHT;
	}

	/** Where a touched notification's app opens. */
	public static final class Place {
		/** The window it opens in. */
		public final int side;
		/** It opens as a narrow window beside the one that was alone on the screen. */
		public final boolean narrow;
		/** It takes the whole screen. */
		public final boolean full;

		Place(int side, boolean narrow, boolean full) {
			this.side = side;
			this.narrow = narrow;
			this.full = full;
		}
	}

	/**
	 * A notification was touched: its app never takes the screen from the navigation or a video. Alone on the
	 * screen, those keep most of it and the app opens narrow beside them; of two windows the less needed one is
	 * replaced (the right one when they are equal); the home screen or another app alone gives way entirely.
	 */
	@NonNull
	public static Place forNotification(int layout, int leftKind, int rightKind) {
		if (layout == ONE_LEFT) return (leftKind >= VIDEO) ? new Place(RIGHT, true, false) : new Place(LEFT, false, true);
		if (layout == ONE_RIGHT) return (rightKind >= VIDEO) ? new Place(LEFT, true, false) : new Place(RIGHT, false, true);
		return new Place((leftKind < rightKind) ? LEFT : RIGHT, false, false);
	}

	/** The "full screen" button of a window: a second press goes back to the layout there was before. */
	public static final class FullScreen {
		private int before = -1;

		/** @return the layout to show after the button of the window that {@code full} shows alone was pressed */
		public int toggle(int current, int full) {
			if (current == full) {
				int back = (before < 0) ? TWO : before;
				before = -1;
				return back;
			}
			if (!isFull(current)) before = current;
			return full;
		}

		/** A window was closed, or an app was opened another way: nothing to go back to. */
		public void forget() {
			before = -1;
		}
	}

	/** A pin was touched in the drawer: pinned apps lose it, others get it while there is room (else the same list). */
	@NonNull
	public static List<String> togglePin(@NonNull List<String> pins, @NonNull String pkg) {
		List<String> l = new ArrayList<>(pins);
		if (!l.remove(pkg)) {
			if (l.size() >= MAX_PINS) return pins;
			l.add(pkg);
		}
		return l;
	}

	/** A pinned app moves one place up the menu (dir < 0) or down; at the end, or not pinned: the same list. */
	@NonNull
	public static List<String> movePin(@NonNull List<String> pins, @NonNull String pkg, int dir) {
		int i = pins.indexOf(pkg);
		int to = i + Integer.signum(dir);
		if ((i < 0) || (dir == 0) || (to < 0) || (to >= pins.size())) return pins;
		List<String> l = new ArrayList<>(pins);
		l.set(i, l.get(to));
		l.set(to, pkg);
		return l;
	}

	/** The app search: the name holds what was typed, whatever the case and the accents ("zin" finds "Žinutės"). */
	public static boolean matches(@NonNull CharSequence label, @NonNull String query) {
		String q = fold(query);
		return q.isEmpty() || fold(label).contains(q);
	}

	private static String fold(CharSequence s) {
		return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "")
				.toLowerCase(java.util.Locale.ROOT).trim();
	}

	/** An app window's widths to choose from, % of the screen (our side keeps 30 %). */
	static final int[] SHARES = {30, 40, 50, 60, 70};

	/**
	 * An app's remembered window share (0.2 to 0.8 of the width) as the nearest of {@link #SHARES}, or 0: none.
	 * Before 1.4.0 a dragged edge was remembered as it was (38 %): the settings then showed another width than
	 * the window had.
	 */
	public static float share(float saved) {
		return ((saved >= .2f) && (saved <= .8f)) ? SHARES[nearest(SHARES, saved * 100)] / 100f : 0f;
	}

	/** The index of the value in {@code values} closest to {@code v}. */
	static int nearest(int[] values, float v) {
		int best = 0;
		for (int i = 1; i < values.length; i++) {
			if (Math.abs(values[i] - v) < Math.abs(values[best] - v)) best = i;
		}
		return best;
	}

	/** An app was opened: it leads the last used ones. */
	@NonNull
	public static List<String> used(@NonNull List<String> recent, @NonNull String pkg) {
		List<String> l = new ArrayList<>(MAX_RECENT);
		l.add(pkg);
		for (String p : recent) {
			if (l.size() >= MAX_RECENT) break;
			if (!p.equals(pkg)) l.add(p);
		}
		return l;
	}

	/** A list kept in the preferences as "a,b,c": no blanks, nothing twice. */
	@NonNull
	public static List<String> parse(@Nullable String pref) {
		if (pref == null || pref.isEmpty()) return Collections.emptyList();
		List<String> l = new ArrayList<>();
		for (String s : pref.split(",")) {
			s = s.trim();
			if (!s.isEmpty() && !l.contains(s)) l.add(s);
		}
		return l;
	}

	@NonNull
	public static String format(@NonNull List<String> list) {
		return String.join(",", list);
	}
}
