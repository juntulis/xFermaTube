package me.app.fermatax.auto.carapps.server;

import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.app.TaskInfo;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.Nullable;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

import me.app.fermatax.auto.carapps.IAssistantAppListener;
import me.app.fermatax.auto.carapps.INavRedirectListener;

/**
 * Looks at the running tasks once a second for what the voice assistant opened, while either part is on:
 * <ul>
 * <li>Navigation redirect: the assistant's Google Maps navigation goes to Waze on the side display instead
 * (NavRedirect). Each Maps task is looked at once per link it was started with: one open before enabling, or one the
 * user opened, is not touched later, unless it is started again with another link (Maps was already open when the
 * assistant sent its navigation there).</li>
 * <li>Assistant apps: an app the assistant opened on the hidden assistant display or the phone's screen moves to the
 * side display (AssistantLaunch), at most one per assistant start ({@link #armApps()}).</li>
 * </ul>
 * Logs only results and counts, never places, links or packages.
 */
final class NavRedirectPoller {

	private static final String TAG = "CarDisplayServer";
	static final long POLL_MS = 1000;
	/** An am that hangs is given up on after this. */
	private static final long CMD_TIMEOUT_S = 5;
	/** Task ids seen; a session never comes near it, the cap only keeps a leak bounded. */
	private static final int MAX_SEEN = 500;

	private final IntSupplier sideDisplay;
	private final BooleanSupplier assistantRecent;
	private final IntSupplier hiddenDisplay;
	@Nullable private final String ownPackage;
	private final Object lock = new Object();
	/** The polling thread's run, null while both parts are off; guarded by lock. */
	private Run run;
	private volatile INavRedirectListener listener;
	private volatile boolean navOn;
	private volatile IAssistantAppListener appListener;
	private volatile boolean appsOn;
	private volatile int redirects;
	/** For trace(): Maps tasks (or new links in one) looked at, and why they stayed in Maps. The poller thread writes. */
	private volatile int navLooked, navFailed, navNotNavigation, navNotAssistant;

	/** Assistant apps, guarded by appLock: the poller thread and stopHiddenAssistant's binder thread look. */
	private final Object appLock = new Object();
	/** The tasks at the assistant's start; null: not armed (off, nothing started, or its one move done). */
	@Nullable private Set<Integer> armedTasks;
	private int phoneTopAtStart = -1;
	/** When the assistant was last seen running (elapsedRealtime), -1 never. */
	private long assistantSeenMs = -1;
	private int appMoves;

	/** One polling thread's state: a late tick of a stopped run cannot touch a new one. */
	private static final class Run {
		final HandlerThread thread;
		final Handler handler;
		/** Maps tasks looked at, each with its link's hash then (poller thread only); null while the redirect is off. */
		Map<Integer, Integer> navSeen;

		Run(HandlerThread thread) {
			this.thread = thread;
			this.handler = new Handler(thread.getLooper());
		}
	}

	NavRedirectPoller(IntSupplier sideDisplay, BooleanSupplier assistantRecent, IntSupplier hiddenDisplay,
			@Nullable String ownPackage) {
		this.sideDisplay = sideDisplay;
		this.assistantRecent = assistantRecent;
		this.hiddenDisplay = hiddenDisplay;
		this.ownPackage = ownPackage;
	}

	boolean isRunning() {
		synchronized (lock) {
			return run != null;
		}
	}

	/** Navigation redirect on, with this listener; already on, only the listener changes (seen tasks stay seen). */
	void start(@Nullable INavRedirectListener l) {
		listener = l;
		Run r;
		synchronized (lock) {
			navOn = true;
			r = ensureRun();
		}
		// What runs now was opened before: seen, never redirected.
		r.handler.post(() -> seedNav(r));
	}

	/** Navigation redirect off; the thread stays while the assistant apps part is on. */
	void stopNav() {
		navOn = false;
		listener = null;
		Run r;
		synchronized (lock) {
			r = run;
		}
		if (r != null) r.handler.post(() -> {
			if (!navOn) r.navSeen = null;
		});
		stopIfIdle();
	}

	/** Assistant apps on, with this listener; already on, only the listener changes. */
	void startApps(@Nullable IAssistantAppListener l) {
		appListener = l;
		// One lock with stop(): a stop in between can't leave a thread polling for a session that is gone.
		synchronized (lock) {
			appsOn = true;
			ensureRun();
		}
	}

	void stopApps() {
		appsOn = false;
		appListener = null;
		synchronized (appLock) {
			armedTasks = null;
		}
		stopIfIdle();
	}

	/** Everything off (the car display is gone). */
	void stop() {
		listener = null;
		appListener = null;
		synchronized (appLock) {
			armedTasks = null;
		}
		synchronized (lock) {
			navOn = false;
			appsOn = false;
			quitLocked();
		}
	}

	/**
	 * The assistant is about to start (before its am start): the tasks there now are not its doing. Arms the one move
	 * of this start. Not armed when the tasks can't be read: everything would look new.
	 */
	void armApps() {
		if (!appsOn) return;
		List<ActivityManager.RunningTaskInfo> tasks = Hidden.getAllTasks();
		if (tasks.isEmpty()) return;
		ActivityManager.RunningTaskInfo top = Hidden.getTopTask(AssistantLaunch.PHONE_DISPLAY);
		Set<Integer> ids = new HashSet<>();
		for (ActivityManager.RunningTaskInfo t : tasks) ids.add(t.taskId);
		synchronized (appLock) {
			armedTasks = ids;
			phoneTopAtStart = (top == null) ? -1 : top.taskId;
			assistantSeenMs = SystemClock.elapsedRealtime();
		}
	}

	/** The hidden assistant display is about to go with what runs on it: an app the assistant opened there moves first. */
	void beforeHiddenRelease(int hiddenId) {
		if (!appsOn || hiddenId < 0) return;
		try {
			scanApps(hiddenId);
		} catch (RuntimeException e) {
			Log.w(TAG, "assistant apps scan failed: " + e.getClass().getSimpleName());
		}
	}

	private Run ensureRun() {
		synchronized (lock) {
			if (run != null) return run;
			HandlerThread t = new HandlerThread("fermatax-nav-redirect");
			t.start();
			Run r = run = new Run(t);
			r.handler.postDelayed(() -> tick(r), POLL_MS);
			return r;
		}
	}

	private void stopIfIdle() {
		synchronized (lock) {
			if (!navOn && !appsOn) quitLocked();
		}
	}

	private void quitLocked() {
		Run r = run;
		if (r == null) return;
		run = null;
		r.handler.removeCallbacksAndMessages(null);
		r.thread.quitSafely();
	}

	private void seedNav(Run r) {
		if (!navOn || r.navSeen != null) return;
		Map<Integer, Integer> seen = new HashMap<>();
		for (ActivityManager.RunningTaskInfo t : Hidden.getAllTasks()) {
			if (isMaps(t)) seen.put(t.taskId, linkHash(dataOf(t)));
		}
		r.navSeen = seen;
	}

	private void tick(Run r) {
		try {
			if (sideDisplay.getAsInt() >= 0) {
				if (navOn && r.navSeen != null) scanNav(r.navSeen);
				if (appsOn) scanApps(hiddenDisplay.getAsInt());
			}
		} catch (RuntimeException e) {
			Log.w(TAG, "assistant task scan failed: " + e.getClass().getSimpleName());
		}
		synchronized (lock) {
			if (run == r) r.handler.postDelayed(() -> tick(r), POLL_MS);
		}
	}

	// ------------------------------------------------------------ navigation redirect

	private void scanNav(Map<Integer, Integer> seen) {
		List<ActivityManager.RunningTaskInfo> tasks = Hidden.getAllTasks();
		for (ActivityManager.RunningTaskInfo t : tasks) {
			if (!isMaps(t)) continue;
			String data = dataOf(t);
			if (!isNewLink(seen.get(t.taskId), data)) continue;
			if (seen.size() >= MAX_SEEN) seen.clear();
			seen.put(t.taskId, linkHash(data));
			navLooked++;
			if (NavRedirect.parse(data) == null) {
				navNotNavigation++;
			} else if (!NavRedirect.shouldRedirect(data, assistantRecent.getAsBoolean())) {
				navNotAssistant++;
				Log.i(TAG, "nav redirect: Maps navigation not the assistant's, left in Maps");
			} else {
				redirect(NavRedirect.parse(data));
			}
		}
	}

	/** The link a task was started with (its base intent's data), null if none. */
	@Nullable
	private static String dataOf(ActivityManager.RunningTaskInfo t) {
		return (t.baseIntent == null) ? null : t.baseIntent.getDataString();
	}

	static int linkHash(@Nullable String data) {
		return (data == null) ? 0 : data.hashCode();
	}

	/**
	 * A Maps task is looked at when it is new (seenHash null), and again only when it was started anew with
	 * another link: Maps open in the background takes the assistant's navigation in its old task.
	 */
	static boolean isNewLink(@Nullable Integer seenHash, @Nullable String data) {
		return (seenHash == null) || (seenHash != linkHash(data));
	}

	/**
	 * What the redirect saw since the server started, for the app's log; "" before any Maps task. Counts only,
	 * never a place or a link.
	 */
	String trace() {
		int looked = navLooked;
		if (looked == 0) return "";
		return "maps opened " + looked + ", to waze " + redirects + ", failed " + navFailed + ", not navigation "
				+ navNotNavigation + ", not the assistant's " + navNotAssistant;
	}

	private void redirect(NavRedirect.Target target) {
		int display = sideDisplay.getAsInt();
		String url = NavRedirect.wazeUrl(target);
		boolean ok = false;
		if (display >= 0 && url != null) {
			// Waze first: Maps (navigating already) is stopped only once Waze has taken over.
			ok = run(new String[]{"am", "start", "--display", String.valueOf(display),
					"-a", Intent.ACTION_VIEW, "-d", url, "-p", NavRedirect.WAZE_PACKAGE}) == 0;
			if (ok) run(new String[]{"am", "force-stop", NavRedirect.MAPS_PACKAGE});
		}
		if (ok) redirects++;
		else navFailed++;
		Log.i(TAG, (ok ? "nav redirect ok" : "nav redirect failed") + ", count " + redirects);
		INavRedirectListener l = listener;
		if (l != null) {
			try {
				l.onRedirected(ok);
			} catch (RemoteException | RuntimeException ignored) {
			}
		}
	}

	private static boolean isMaps(ActivityManager.RunningTaskInfo t) {
		return (t != null) && (isMaps(t.baseActivity) || isMaps(t.topActivity)
				|| ((t.baseIntent != null) && isMaps(t.baseIntent.getComponent())));
	}

	private static boolean isMaps(@Nullable ComponentName c) {
		return (c != null) && NavRedirect.MAPS_PACKAGE.equals(c.getPackageName());
	}

	// ------------------------------------------------------------ assistant apps

	/** The armed start's app, if one showed up: moved to the side display. hidden: the assistant display, -1 gone. */
	private void scanApps(int hidden) {
		int taskId, side;
		String pkg = null;
		synchronized (appLock) {
			Set<Integer> start = armedTasks;
			if (start == null || !appsOn) return;
			long now = SystemClock.elapsedRealtime();
			if (hidden >= 0) assistantSeenMs = now;
			if (!AssistantLaunch.inWindow(hidden >= 0, assistantSeenMs, now)) {
				armedTasks = null;
				Log.i(TAG, "assistant apps: nothing opened");
				return;
			}
			side = sideDisplay.getAsInt();
			if (side < 0) return;
			// The phone's screen is the passenger's too: there only while the assistant runs and just after.
			boolean phone = AssistantLaunch.phoneInWindow(hidden >= 0, assistantSeenMs, now);
			ActivityManager.RunningTaskInfo phoneTop = Hidden.getTopTask(AssistantLaunch.PHONE_DISPLAY);
			int phoneTopId = (phoneTop == null) ? -1 : phoneTop.taskId;
			taskId = -1;
			// Most recent first: the newest such task is the one the assistant just opened.
			for (ActivityManager.RunningTaskInfo t : Hidden.getAllTasks()) {
				int d = displayOf(t);
				if (d < 0 || d == side || (d == AssistantLaunch.PHONE_DISPLAY && !phone)) continue;
				if (!AssistantLaunch.openedSinceStart(d, hidden, t.taskId, !start.contains(t.taskId),
						t.taskId == phoneTopId, phoneTopAtStart)) continue;
				pkg = AssistantLaunch.appToMove(pkg(t.topActivity), cls(t.topActivity), basePkg(t),
						isHome(t), ownPackage);
				if (pkg == null) continue;
				armedTasks = null; // at most one move per assistant start
				taskId = t.taskId;
				break;
			}
		}
		// Outside the lock: a slow am must not hold up stop() or the client's death.
		if (pkg != null) moveApp(taskId, pkg, side);
	}

	private void moveApp(int taskId, String pkg, int side) {
		int exit = run(new String[]{"am", "display", "move-stack", String.valueOf(taskId), String.valueOf(side)});
		boolean ok = false;
		if (exit == 0) {
			for (int i = 0; i < 3 && !ok; i++) {
				if (i > 0) SystemClock.sleep(150);
				ok = isOnDisplay(taskId, side);
			}
		}
		if (ok) appMoves++;
		Log.i(TAG, (ok ? "assistant app moved to the side" : "assistant app not moved, exit " + exit)
				+ ", count " + appMoves);
		if (!appsOn) return; // turned off meanwhile
		IAssistantAppListener l = appListener;
		if (ok && l != null) {
			try {
				l.onAppMoved(pkg);
			} catch (RemoteException | RuntimeException ignored) {
			}
		}
	}

	private static boolean isOnDisplay(int taskId, int display) {
		for (ActivityManager.RunningTaskInfo t : Hidden.getAllTasks()) {
			if (t.taskId == taskId) return displayOf(t) == display;
		}
		return false;
	}

	@Nullable private static Field displayIdField;

	/** TaskInfo.displayId (hidden), -1 if unknown. */
	@SuppressLint("NewApi") // the server only runs on Android 11+ (CarAppsFeature.visible)
	private static int displayOf(ActivityManager.RunningTaskInfo t) {
		try {
			Field f = displayIdField;
			if (f == null) f = displayIdField = TaskInfo.class.getField("displayId");
			return f.getInt(t);
		} catch (Throwable e) {
			return -1;
		}
	}

	private static boolean isHome(ActivityManager.RunningTaskInfo t) {
		return (t.baseIntent != null) && t.baseIntent.hasCategory(Intent.CATEGORY_HOME);
	}

	@Nullable
	private static String basePkg(ActivityManager.RunningTaskInfo t) {
		String p = pkg(t.baseActivity);
		if (p == null && t.baseIntent != null) p = pkg(t.baseIntent.getComponent());
		return p;
	}

	@Nullable
	private static String pkg(@Nullable ComponentName c) {
		return (c == null) ? null : c.getPackageName();
	}

	@Nullable
	private static String cls(@Nullable ComponentName c) {
		return (c == null) ? null : c.getClassName();
	}

	/** The exit code, -1 if it could not run or took over CMD_TIMEOUT_S; never a shell string. */
	private static int run(String[] cmd) {
		try {
			Process p = Runtime.getRuntime().exec(cmd);
			if (p.waitFor(CMD_TIMEOUT_S, java.util.concurrent.TimeUnit.SECONDS)) return p.exitValue();
			p.destroy();
			return -1;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return -1;
		} catch (Throwable t) {
			return -1;
		}
	}
}
