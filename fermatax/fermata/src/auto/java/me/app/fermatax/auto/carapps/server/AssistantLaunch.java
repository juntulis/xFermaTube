package me.app.fermatax.auto.carapps.server;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Which task the voice assistant opened ("open Spotify"), so that it can go to the car's side display: Gemini starts
 * apps where it runs (the hidden assistant display) or on the phone's screen, where nobody in the car sees them.
 * <p>
 * A task counts while the assistant runs and for {@link #WINDOW_MS} after: on the hidden assistant display or the
 * phone's screen, and either new since the assistant's start or, on the phone's screen, an older task that came to its
 * top since then (an app that was open already comes back in its own task). Never the assistant itself, Maps (the
 * navigation redirect has it), the launcher, our app, calls, system UI or permission dialogs. Plain Java: unit tested.
 */
final class AssistantLaunch {

	/** How long after the assistant ended (its hidden display went) an app it opened still counts as its own. */
	static final long WINDOW_MS = 60_000;
	/** The same for the phone's own screen, shorter: someone else may be using the phone. */
	static final long PHONE_WINDOW_MS = 10_000;
	static final int PHONE_DISPLAY = 0;

	private static final Set<String> EXCLUDED = new HashSet<>(Arrays.asList(
			// The assistant itself.
			"com.google.android.apps.bard",
			"com.google.android.googlequicksearchbox",
			"com.google.android.apps.googleassistant",
			// Its navigation goes to Waze through NavRedirect.
			NavRedirect.MAPS_PACKAGE,
			// Calls: the call screen goes to the side its own way.
			"com.android.dialer",
			"com.google.android.dialer",
			"com.samsung.android.dialer",
			"com.android.incallui",
			"com.samsung.android.incallui",
			"com.android.server.telecom",
			// The system: its UI, choosers, permission and install dialogs, Android Auto.
			"android",
			"com.android.systemui",
			"com.android.intentresolver",
			"com.android.permissioncontroller",
			"com.google.android.permissioncontroller",
			"com.android.packageinstaller",
			"com.google.android.packageinstaller",
			"com.google.android.projection.gearhead"));

	private AssistantLaunch() {
	}

	/** The assistant runs (its hidden display is there) or ended less than {@link #WINDOW_MS} ago. */
	static boolean inWindow(boolean assistantActive, long lastActiveMs, long nowMs) {
		return assistantActive || ((lastActiveMs >= 0) && (nowMs - lastActiveMs < WINDOW_MS));
	}

	/**
	 * The phone's screen is watched only while the assistant runs and {@link #PHONE_WINDOW_MS} after: past that, an app
	 * opened there is more likely the passenger's own than the assistant's.
	 */
	static boolean phoneInWindow(boolean assistantActive, long lastActiveMs, long nowMs) {
		return assistantActive || ((lastActiveMs >= 0) && (nowMs - lastActiveMs < PHONE_WINDOW_MS));
	}

	/**
	 * A task on a display the assistant's apps land on, opened since its start: new, or (on the phone's screen) an
	 * older one that is the screen's top now but was not at the start.
	 *
	 * @param hiddenDisplay the hidden assistant display, -1 if it is gone
	 * @param isNew         the task was not there at the assistant's start
	 * @param phoneTop      the task is the top one of the phone's screen now
	 * @param phoneTopAtStart the phone screen's top task at the start, -1 none
	 */
	static boolean openedSinceStart(int display, int hiddenDisplay, int taskId, boolean isNew, boolean phoneTop,
			int phoneTopAtStart) {
		boolean watched = (display == PHONE_DISPLAY) || ((hiddenDisplay >= 0) && (display == hiddenDisplay));
		if (!watched) return false;
		if (isNew) return true;
		return (display == PHONE_DISPLAY) && phoneTop && (taskId != phoneTopAtStart);
	}

	/**
	 * The package that goes to the car, or null: the task's top and base activity must both be an ordinary app (a
	 * permission dialog over the app is waited out, an app screen inside Gemini's own task is not taken).
	 */
	static String appToMove(String topPkg, String topClass, String basePkg, boolean home, String ownPackage) {
		if (home || excluded(topPkg, topClass, ownPackage)) return null;
		if (basePkg != null && !basePkg.equals(topPkg) && excluded(basePkg, null, ownPackage)) return null;
		return topPkg;
	}

	static boolean excluded(String pkg, String cls, String ownPackage) {
		if (pkg == null || pkg.isEmpty()) return true;
		if (pkg.equals(ownPackage) || EXCLUDED.contains(pkg)) return true;
		if (pkg.toLowerCase(Locale.ROOT).contains("launcher")) return true;
		return (cls != null) && cls.contains("InCall");
	}
}
