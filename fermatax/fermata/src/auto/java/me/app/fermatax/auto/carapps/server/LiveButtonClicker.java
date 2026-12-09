package me.app.fermatax.auto.carapps.server;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.annotation.SuppressLint;
import android.app.UiAutomation;
import android.content.Context;
import android.graphics.Rect;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.SparseArray;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import androidx.annotation.Nullable;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.List;

/**
 * Taps Gemini's Live button on one display through a UiAutomation, as `uiautomator` does. Only one UiAutomation may
 * be connected in the whole system (adb's uiautomator needs it too), so every attempt connects and disconnects.
 * Logs counts and results only, never what the nodes say.
 */
final class LiveButtonClicker {

	private static final String TAG = "CarDisplayServer";
	static final int CLICKED = 1;
	static final int NOT_FOUND = 0;
	static final int UNAVAILABLE = -4;
	private static final int MAX_NODES = 3000;
	private static final int MAX_ANCESTORS = 4;
	private static final int WINDOW_READS = 3;
	private static final long WINDOW_READ_GAP_MS = 150;

	private LiveButtonClicker() {
	}

	/** Tapped on the side display / on another one (the phone's): Gemini reused a task it had there. */
	static final int CLICKED_SIDE = 2;
	static final int CLICKED_OTHER = 3;
	/** Looks (one per LIVE_POLL_MS, ~0.4 s) before Gemini is searched on other displays too. */
	private static final int OTHER_DISPLAY_AFTER_LOOKS = 3;

	/** What the last looks saw, counts only (for the app's log): where Gemini's windows were and what was tried. */
	static final class Trace {
		int looks, hiddenWindows, geminiHidden, geminiSide, geminiOther, nodes, bestScore;
		String result = "none";

		@Override
		public String toString() {
			return "looks " + looks + ", hidden windows " + hiddenWindows + ", gemini on hidden " + geminiHidden
					+ " side " + geminiSide + " other " + geminiOther + ", nodes " + nodes + ", score " + bestScore
					+ ", " + result;
		}
	}

	/**
	 * One look at the windows: Gemini's Live button on the hidden display first; if Gemini came up elsewhere instead
	 * (an older task of it on the side display or the phone), on that display. CLICKED (hidden), CLICKED_SIDE,
	 * CLICKED_OTHER, NOT_FOUND (nothing yet, or no button) or UNAVAILABLE.
	 */
	@SuppressLint("NewApi") // the server only runs on Android 11+ (getWindowsOnAllDisplays is API 30)
	static int tryOnce(int displayId, int sideId, Looper looper, Trace trace) {
		trace.looks++;
		UiAutomation ui;
		try {
			ui = create(looper);
		} catch (Throwable t) {
			Log.w(TAG, "UiAutomation not available: " + t.getClass().getSimpleName());
			return UNAVAILABLE;
		}
		try {
			try {
				connect(ui);
			} catch (Throwable t) {
				Log.w(TAG, "UiAutomation connect failed: " + t.getClass().getSimpleName());
				return UNAVAILABLE;
			}
			AccessibilityServiceInfo info = ui.getServiceInfo();
			if (info != null) {
				info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
						| AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
						| AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
				ui.setServiceInfo(info);
			}
			// A fresh connection may see no windows until the system starts tracking them for it: look a few times.
			for (int i = 0; ; i++) {
				SparseArray<List<AccessibilityWindowInfo>> all = ui.getWindowsOnAllDisplays();
				List<AccessibilityWindowInfo> windows = (all == null) ? null : all.get(displayId);
				trace.hiddenWindows = (windows == null) ? 0 : windows.size();
				trace.geminiHidden = geminiWindows(windows);
				trace.geminiSide = 0;
				trace.geminiOther = 0;
				for (int k = 0; all != null && k < all.size(); k++) {
					int d = all.keyAt(k);
					if (d == displayId) continue;
					int g = geminiWindows(all.valueAt(k));
					if (d == sideId) trace.geminiSide += g;
					else trace.geminiOther += g;
				}
				if (trace.geminiHidden > 0 && clickBest(windows, displayId, trace) == CLICKED) return CLICKED;
				// Gemini reused an older task of its own elsewhere: its Live button there, never another app's. Only
				// once the hidden display has had time to show Gemini and did not: while it loads there, a Google
				// app window on the phone is not ours to tap.
				boolean elsewhere = trace.geminiHidden == 0 && trace.looks >= OTHER_DISPLAY_AFTER_LOOKS;
				for (int k = 0; elsewhere && all != null && k < all.size(); k++) {
					int d = all.keyAt(k);
					if (d == displayId || geminiWindows(all.valueAt(k)) == 0) continue;
					if (clickBest(all.valueAt(k), d, trace) == CLICKED) return (d == sideId) ? CLICKED_SIDE : CLICKED_OTHER;
				}
				if (trace.geminiHidden + trace.geminiSide + trace.geminiOther > 0) return NOT_FOUND;
				if (i >= WINDOW_READS - 1) return NOT_FOUND;
				SystemClock.sleep(WINDOW_READ_GAP_MS);
			}
		} catch (Throwable t) {
			Log.w(TAG, "Live button search failed: " + t.getClass().getSimpleName());
			return NOT_FOUND;
		} finally {
			disconnect(ui);
		}
	}

	/** Windows whose root is Gemini's (the Google app or Gemini's shell app). */
	private static int geminiWindows(@Nullable List<AccessibilityWindowInfo> windows) {
		if (windows == null) return 0;
		int n = 0;
		for (AccessibilityWindowInfo w : windows) {
			AccessibilityNodeInfo root = (w == null) ? null : w.getRoot();
			if (root != null && isGemini(root.getPackageName())) n++;
		}
		return n;
	}

	private static int clickBest(List<AccessibilityWindowInfo> windows, int displayId, Trace trace) {
		AccessibilityNodeInfo best = null;
		int bestScore = 0;
		int seen = 0;
		ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
		for (AccessibilityWindowInfo w : windows) {
			AccessibilityNodeInfo root = (w == null) ? null : w.getRoot();
			if (root != null) queue.add(root);
		}
		while (!queue.isEmpty() && seen < MAX_NODES) {
			AccessibilityNodeInfo n = queue.poll();
			seen++;
			// Only Gemini's own nodes (the Google app hosts its UI): never a keyboard's or another app's "Live".
			// Not isVisibleToUser: nobody looks at this display, it may report nothing visible.
			if (n.isEnabled() && isGemini(n.getPackageName())) {
				int s = LiveButtonMatcher.score(n.getViewIdResourceName(), str(n.getContentDescription()),
						str(n.getText()), n.isClickable());
				// Not laid out (a collapsed or off-screen copy): nothing there to tap. A laid-out one wins a tie.
				if (s > 0 && !hasBounds(n)) s = 0;
				if (s > bestScore) {
					bestScore = s;
					best = n;
				}
			}
			for (int i = 0; i < n.getChildCount(); i++) {
				AccessibilityNodeInfo c = n.getChild(i);
				if (c != null) queue.add(c);
			}
		}
		trace.nodes = seen;
		trace.bestScore = bestScore;
		if (best == null) {
			trace.result = "no button";
			Log.i(TAG, "Live button not found, windows " + windows.size() + ", nodes " + seen);
			return NOT_FOUND;
		}
		// A label inside the button: its nearest clickable ancestor, but not a far one (a whole panel).
		AccessibilityNodeInfo target = best;
		for (int up = 0; target != null && !target.isClickable() && up < MAX_ANCESTORS; up++) target = target.getParent();
		if (target == null || !target.isClickable() || !isGemini(target.getPackageName())) target = best;
		boolean ok = target.performAction(AccessibilityNodeInfo.ACTION_CLICK);
		// Gemini's Live button is a Compose node that is not marked clickable: tap its middle on that display instead.
		String why = ok ? "" : tapMiddle(target, displayId);
		boolean tapped = !ok && why.isEmpty();
		trace.result = (ok || tapped) ? "tapped" : "tap failed";
		Log.i(TAG, "Live button score " + bestScore + ", clicked " + ok + ", tapped " + tapped
				+ (why.isEmpty() ? "" : " (" + why + ")") + ", nodes " + seen);
		return (ok || tapped) ? CLICKED : NOT_FOUND;
	}

	private static boolean hasBounds(AccessibilityNodeInfo n) {
		Rect r = new Rect();
		n.getBoundsInScreen(r);
		return !r.isEmpty();
	}

	/**
	 * A real touch at the node's middle on the given display (the node is Gemini's own, checked by the caller):
	 * "" done, otherwise why not (for the log: sizes and exit codes only).
	 */
	private static String tapMiddle(AccessibilityNodeInfo n, int displayId) {
		Rect r = new Rect();
		n.getBoundsInScreen(r);
		if (r.isEmpty()) return "no bounds " + r.width() + "x" + r.height();
		// The shell's `input tap`: it reaches this display (checked on Android 16, 2026-12-09); a direct injection
		// is only "accepted", which says nothing about the touch arriving.
		try {
			Process p = Runtime.getRuntime().exec(new String[]{"input", "-d", String.valueOf(displayId), "tap",
					String.valueOf(r.centerX()), String.valueOf(r.centerY())});
			if (p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
				return (p.exitValue() == 0) ? "" : "input exit " + p.exitValue() + " at " + r.centerX() + "," + r.centerY();
			}
			p.destroy();
			return "input timeout";
		} catch (Throwable t) {
			return "input " + t.getClass().getSimpleName();
		}
	}

	/** The Google app (Gemini Live's UI) or Gemini's own shell app. */
	static boolean isGemini(@Nullable CharSequence pkg) {
		String p = str(pkg);
		return "com.google.android.googlequicksearchbox".equals(p) || "com.google.android.apps.bard".equals(p);
	}

	@Nullable
	private static String str(@Nullable CharSequence cs) {
		return (cs == null) ? null : cs.toString();
	}

	/**
	 * The hidden constructor: (Looper, IUiAutomationConnection) up to Android 13, still there later next to
	 * (Context, IUiAutomationConnection), which is the fallback with the shell's system context.
	 */
	private static UiAutomation create(Looper looper) throws Exception {
		Object connection = Class.forName("android.app.UiAutomationConnection").getDeclaredConstructor().newInstance();
		Context context = Hidden.getSystemContext();
		Constructor<?> byContext = null;
		for (Constructor<?> c : UiAutomation.class.getDeclaredConstructors()) {
			Class<?>[] p = c.getParameterTypes();
			if (p.length != 2 || !p[1].isInstance(connection)) continue;
			if (p[0] == Looper.class) {
				c.setAccessible(true);
				return (UiAutomation) c.newInstance(looper, connection);
			}
			if (p[0] == Context.class) byContext = c;
		}
		if (byContext == null || context == null) throw new NoSuchMethodException("UiAutomation constructor");
		byContext.setAccessible(true);
		return (UiAutomation) byContext.newInstance(context, connection);
	}

	/** connect(int flags) (hidden), keeping TalkBack and other accessibility services running; connect() before. */
	private static void connect(UiAutomation ui) throws Exception {
		Method m;
		try {
			m = UiAutomation.class.getDeclaredMethod("connect", int.class);
			m.setAccessible(true);
			m.invoke(ui, UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
		} catch (NoSuchMethodException e) {
			m = UiAutomation.class.getDeclaredMethod("connect");
			m.setAccessible(true);
			m.invoke(ui);
		}
	}

	private static void disconnect(UiAutomation ui) {
		try {
			Method m = UiAutomation.class.getDeclaredMethod("disconnect");
			m.setAccessible(true);
			m.invoke(ui);
		} catch (Throwable ignored) {
			// Never connected, or already gone.
		}
	}
}
