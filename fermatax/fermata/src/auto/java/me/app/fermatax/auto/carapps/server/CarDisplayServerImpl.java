package me.app.fermatax.auto.carapps.server;

import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.RemoteException;
import android.os.SystemClock;
import android.view.Display;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import me.app.fermatax.auto.carapps.CallerPolicy;
import me.app.fermatax.auto.carapps.IAssistantAppListener;
import me.app.fermatax.auto.carapps.ICarDisplayServer;
import me.app.fermatax.auto.carapps.INavRedirectListener;
import me.app.fermatax.auto.carapps.IdleExitPolicy;
import me.app.fermatax.auto.carapps.VirtualDisplayFlags;

/**
 * Concrete implementation of ICarDisplayServer running as shell, or root if su cannot switch (app_process).
 */
@SuppressWarnings("deprecation")
public class CarDisplayServerImpl extends ICarDisplayServer.Stub {

	private static final String DISPLAY_NAME = "fermatax-car";

	private final int appUid;
	private final int versionCode;
	private final String appPackage;
	/** Started over ADB: nothing can start it again without Wi-Fi, so it never leaves on its own. */
	private final boolean persist;

	private volatile VirtualDisplay virtualDisplay;
	private volatile CarVirtualDevice carDevice;
	private volatile PowerManager.WakeLock displayWakeLock;
	private volatile int displayId = -1;
	/** Put to sleep by setDisplayAwake(false): the side pane is hidden. */
	private volatile boolean displayAsleep;
	private IBinder clientBinder;
	private final Runnable idleExit = this::onIdleTimer;
	private final ShellAudioCapture audio = new ShellAudioCapture();
	private final HiddenAssistantDisplay assistant = new HiddenAssistantDisplay();
	/** One startGeminiLive at a time: one hidden display and one UiAutomation. */
	private final Object liveLock = new Object();
	/** When startGeminiLive last ran (elapsedRealtime), -1 never: its google.navigation:/geo: count as its own. */
	private volatile long lastGeminiLiveMs = -1;
	/** The last startGeminiLive's counts (LiveButtonClicker.Trace), for the app's log; no text from the screen. */
	private volatile String lastGeminiTrace = "";
	/** The navigation redirect and the assistant's apps to the side display (both poll the tasks). */
	private final NavRedirectPoller navRedirect;
	private volatile long lastDetachMs = SystemClock.elapsedRealtime();

	private final IBinder.DeathRecipient deathRecipient = new IBinder.DeathRecipient() {
		@Override
		public void binderDied() {
			releaseInternal();
		}
	};

	public CarDisplayServerImpl(int appUid, int versionCode, String appPackage) {
		this(appUid, versionCode, appPackage, false);
	}

	public CarDisplayServerImpl(int appUid, int versionCode, String appPackage, boolean persist) {
		this.appUid = appUid;
		this.versionCode = versionCode;
		this.appPackage = appPackage;
		this.persist = persist;
		navRedirect = new NavRedirectPoller(() -> displayId, () -> assistantRecent(SystemClock.elapsedRealtime()),
				assistant::displayId, appPackage);
		scheduleIdleExit();
	}

	@Override
	public int capabilities() {
		boolean own = (carDevice != null) || (displayWakeLock != null);
		return Hidden.getCapabilities() | (own ? ICarDisplayServer.CAP_OWN_POWER_GROUP : 0);
	}

	@Override
	public synchronized int attach(Surface s, int w, int h, int dpi, IBinder client) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) {
			return -1;
		}
		cancelIdleExit();

		if (virtualDisplay != null && virtualDisplay.getDisplay() != null && virtualDisplay.getDisplay().isValid()) {
			setSurfaceInternal(s, w, h, dpi);
			bindClient(client);
			return displayId;
		}

		releaseDisplay();

		int flags = VirtualDisplayFlags.forVirtualDevice(Build.VERSION.SDK_INT);
		carDevice = CarVirtualDevice.create(DISPLAY_NAME, w, h, dpi, s, flags);
		if (carDevice != null) {
			virtualDisplay = carDevice.display();
		} else {
			DisplayManager dm = Hidden.getDisplayManager();
			if (dm == null) {
				return -1;
			}

			flags = VirtualDisplayFlags.forSdk(Build.VERSION.SDK_INT);
			if (!Hidden.hasCapability(ICarDisplayServer.CAP_TRUSTED)) {
				flags = VirtualDisplayFlags.untrusted(flags);
			}

			try {
				virtualDisplay = VirtualDisplays.create(dm, DISPLAY_NAME, w, h, dpi, s, flags);
			} catch (SecurityException se) {
				android.util.Log.w("CarDisplayServer", "createVirtualDisplay refused, retrying untrusted", se);
				Hidden.clearCapability(ICarDisplayServer.CAP_TRUSTED);
				flags = VirtualDisplayFlags.untrusted(flags);
				try {
					virtualDisplay = VirtualDisplays.create(dm, DISPLAY_NAME, w, h, dpi, s, flags);
				} catch (Throwable t) {
					android.util.Log.w("CarDisplayServer", "createVirtualDisplay failed", t);
					virtualDisplay = null;
				}
			} catch (Throwable t) {
				android.util.Log.w("CarDisplayServer", "createVirtualDisplay failed", t);
				virtualDisplay = null;
			}
		}

		if (virtualDisplay == null || virtualDisplay.getDisplay() == null) {
			releaseDisplay();
			displayId = -1;
			return -1;
		}

		if ((carDevice == null) && VirtualDisplayFlags.trustedDropped(flags, virtualDisplay.getDisplay().getFlags())) {
			Hidden.clearCapability(ICarDisplayServer.CAP_TRUSTED);
		}
		if (VirtualDisplayFlags.focusDropped(flags, virtualDisplay.getDisplay().getFlags())) {
			Hidden.clearCapability(ICarDisplayServer.CAP_FOCUS);
		}

		displayId = virtualDisplay.getDisplay().getDisplayId();
		Hidden.setDisplayImePolicy(displayId, 0); // 0 = LOCAL
		if ((carDevice == null) && VirtualDisplayFlags.needsDisplayWakeLock(Build.VERSION.SDK_INT, Hidden.getDisplayGroupId(displayId))) {
			displayWakeLock = Hidden.acquireDisplayWakeLock(displayId, "fermatax:cardisplay");
		}
		verifyInputInjection(displayId);
		bindClient(client);

		return displayId;
	}

	private void verifyInputInjection(int displayId) {
		if (Hidden.hasCapability(ICarDisplayServer.CAP_INJECT)
				&& !injectionAccepted(displayId, e -> Hidden.injectInputEvent(e, 0))) {
			Hidden.clearCapability(ICarDisplayServer.CAP_INJECT);
		}
	}

	/**
	 * A harmless key press, with its release so the display keeps no key held down. Mode 0 does not wait for the app
	 * (InputManagerService.injectInputEventToTarget, android16-release): accepted says nothing about a touch arriving.
	 */
	static boolean injectionAccepted(int displayId, Predicate<KeyEvent> inject) {
		long now = SystemClock.uptimeMillis();
		boolean accepted = true;
		for (int action : new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
			KeyEvent event = new KeyEvent(now, now, action, KeyEvent.KEYCODE_UNKNOWN, 0);
			Hidden.setDisplayId(event, displayId);
			accepted &= inject.test(event);
		}
		return accepted;
	}

	private void releaseDisplay() {
		displayAsleep = false; // a new display starts awake
		if (displayWakeLock != null) {
			displayWakeLock.release();
			displayWakeLock = null;
		}
		if (carDevice != null) {
			carDevice.close();
			carDevice = null;
		} else if (virtualDisplay != null) {
			try {
				virtualDisplay.release();
			} catch (Throwable ignored) {
			}
		}
		virtualDisplay = null;
	}

	private void bindClient(IBinder client) {
		if (client != null && client != this.clientBinder) {
			if (this.clientBinder != null) {
				try {
					this.clientBinder.unlinkToDeath(deathRecipient, 0);
				} catch (Throwable ignored) {
				}
			}
			this.clientBinder = client;
			try {
				client.linkToDeath(deathRecipient, 0);
			} catch (RemoteException ignored) {
			}
		}
	}

	@Override
	public void setSurface(@Nullable Surface s, int w, int h, int dpi) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) {
			return;
		}
		setSurfaceInternal(s, w, h, dpi);
	}

	public synchronized void setSurfaceInternal(@Nullable Surface s, int w, int h, int dpi) {
		// Someone shows the display again: never let it show a sleeping app, whatever the order of the calls.
		if (s != null) setDisplayAwakeInternal(true);
		if (virtualDisplay != null) {
			try {
				virtualDisplay.setSurface(s);
				if (canResize(w, h, dpi)) virtualDisplay.resize(w, h, dpi);
			} catch (Throwable ignored) {
			}
		}
	}

	@Override
	public void setDisplayAwake(boolean awake) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) {
			return;
		}
		long id = Binder.clearCallingIdentity();
		try {
			setDisplayAwakeInternal(awake);
		} finally {
			Binder.restoreCallingIdentity(id);
		}
	}

	/**
	 * Asleep, the display is off and its app sleeps as on a phone with its screen off: no drawing, its sound goes on.
	 * The display's power group and wake lock stay as they are, so waking never depends on a group that slept.
	 * Android 16 VirtualDevice: goToSleep/wakeUp; a plain display: its hidden on/off state. Only a change is applied.
	 */
	synchronized void setDisplayAwakeInternal(boolean awake) {
		if (!needsAwakeChange(virtualDisplay != null, displayAsleep, awake)) return;
		CarVirtualDevice device = carDevice;
		boolean ok = ((device != null) && device.setAwake(awake)) || Hidden.setVirtualDisplayState(virtualDisplay, awake);
		if (ok) {
			displayAsleep = !awake;
			android.util.Log.i("CarDisplayServer", "Side display " + (awake ? "awake" : "asleep"));
		}
	}

	static boolean needsAwakeChange(boolean hasDisplay, boolean asleep, boolean awake) {
		return hasDisplay && (asleep == awake);
	}

	/** Android 10: a display resized to 0 kills system_server, divide by zero in configureDisplayPolicy. */
	static boolean canResize(int w, int h, int dpi) {
		return (w > 0) && (h > 0) && (dpi > 0);
	}

	@Override
	public void inject(MotionEvent e) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) {
			return;
		}

		if (displayId >= 0 && e != null) {
			Hidden.setDisplayId(e, displayId);
			boolean ok = Hidden.injectInputEvent(e, 0);
			if (!ok && e.getAction() == MotionEvent.ACTION_UP) {
				try {
					int x = Math.round(e.getX());
					int y = Math.round(e.getY());
					Runtime.getRuntime().exec(new String[]{"input", "-d", String.valueOf(displayId), "tap", String.valueOf(x), String.valueOf(y)}).waitFor();
				} catch (Throwable ignored) {
				}
			}
		}
	}

	@Override
	public void injectKey(int keyCode) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) {
			return;
		}

		if (displayId >= 0) {
			boolean ok = false;
			try {
				long now = SystemClock.uptimeMillis();
				KeyEvent down = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0);
				Hidden.setDisplayId(down, displayId);
				boolean downOk = Hidden.injectInputEvent(down, 0);

				KeyEvent up = new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0);
				Hidden.setDisplayId(up, displayId);
				boolean upOk = Hidden.injectInputEvent(up, 0);
				ok = downOk && upOk;
			} catch (Throwable ignored) {
			}

			if (!ok) {
				try {
					Runtime.getRuntime().exec(new String[]{"input", "-d", String.valueOf(displayId), "keyevent", String.valueOf(keyCode)}).waitFor();
				} catch (Throwable ignored) {
				}
			}
		}
	}

	@Override
	public int launch(ComponentName c, int intentFlags) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) {
			return -1;
		}

		if (displayId < 0 || c == null) {
			return -1;
		}

		try {
			List<String> cmd = new ArrayList<>();
			cmd.add("am");
			cmd.add("start");
			cmd.add("--display");
			cmd.add(String.valueOf(displayId));
			cmd.add("-n");
			cmd.add(c.flattenToShortString());
			boolean isLauncher = c.getClassName() != null && c.getClassName().contains("LauncherActivity");
			if (!isLauncher) {
				cmd.add("--activity-multiple-task");
			}
			if (intentFlags != 0) {
				cmd.add("-f");
				cmd.add(String.valueOf(intentFlags));
			}
			Process p = Runtime.getRuntime().exec(cmd.toArray(new String[0]));
			return p.waitFor();
		} catch (Throwable t) {
			return -1;
		}
	}

	@Override
	public void launchOnPhone(ComponentName c, int intentFlags) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid) || c == null) {
			return;
		}

		try {
			Runtime.getRuntime().exec(new String[]{"am", "start", "--display", "0",
					"-n", c.flattenToShortString(), "-f", String.valueOf(intentFlags)}).waitFor();
		} catch (Throwable ignored) {
		}
	}

	@Override
	@SuppressLint("NewApi") // the server only runs on Android 11+ (CarAppsFeature.visible)
	public String closeTopApp(boolean force) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) {
			return "";
		}

		if (displayId < 0) {
			return "";
		}

		ActivityManager.RunningTaskInfo topTask = Hidden.getTopTask(displayId);
		if (topTask == null || topTask.topActivity == null) {
			return "";
		}

		if (topTask.topActivity.getClassName() != null &&
				topTask.topActivity.getClassName().contains("LauncherActivity")) {
			return "";
		}

		String pkg = topTask.topActivity.getPackageName();
		if (appPackage != null && appPackage.equals(pkg)) {
			return "";
		}

		if (!force) {
			boolean removed = Hidden.removeTask(topTask.taskId);
			if (!removed) {
				if (pkg != null && !pkg.isEmpty()) {
					try {
						Runtime.getRuntime().exec(new String[]{"am", "force-stop", pkg}).waitFor();
					} catch (Throwable ignored) {
					}
				}
			}
		} else {
			if (pkg != null && !pkg.isEmpty()) {
				try {
					Runtime.getRuntime().exec(new String[]{"am", "force-stop", pkg}).waitFor();
				} catch (Throwable ignored) {
				}
			}
		}

		return pkg != null ? pkg : "";
	}

	@Override
	@SuppressLint("NewApi") // the server only runs on Android 11+ (CarAppsFeature.visible)
	public int moveTaskHere(String pkg) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return -1;
		int target = displayId;
		if (target < 0 || pkg == null || pkg.isEmpty()) return -1;
		// The phone's main screen, then a foldable's cover screen.
		for (int d : new int[]{0, 1}) {
			ActivityManager.RunningTaskInfo t = Hidden.getTopTask(d);
			if (t == null || t.topActivity == null || !pkg.equals(t.topActivity.getPackageName())) continue;
			// Only the call screen (Samsung's and Google's are InCallActivity): not the dialer's list of the same app.
			String cls = t.topActivity.getClassName();
			if (cls == null || !cls.contains("InCall")) return -1;
			try {
				Runtime.getRuntime().exec(new String[]{"am", "display", "move-stack",
						String.valueOf(t.taskId), String.valueOf(target)}).waitFor();
			} catch (Throwable ignored) {
				return -1;
			}
			ActivityManager.RunningTaskInfo moved = Hidden.getTopTask(target);
			return (moved != null && moved.taskId == t.taskId) ? t.taskId : -1;
		}
		return -1;
	}

	@Override
	@SuppressLint("NewApi") // the server only runs on Android 11+ (CarAppsFeature.visible)
	public int openHere(PendingIntent content, String pkg) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return -1;
		int target = displayId;
		if (target < 0 || pkg == null || pkg.isEmpty() || pkg.equals(appPackage) || content == null) return -1;
		// Only the app's own screen: its PendingIntent, for an activity (not a broadcast or service).
		if (!pkg.equals(content.getCreatorPackage())) return -1;
		if (Build.VERSION.SDK_INT >= 31 && !content.isActivity()) return -1;
		try {
			ActivityOptions o = ActivityOptions.makeBasic().setLaunchDisplayId(target);
			if (Build.VERSION.SDK_INT >= 34) {
				o.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
			}
			content.send(null, 0, null, null, null, null, o.toBundle());
		} catch (Throwable cancelled) {
			return -1;
		}
		// An app whose task already lives on the phone's screen comes up there: bring that task over.
		for (int i = 0; i < 10; i++) {
			ActivityManager.RunningTaskInfo here = Hidden.getTopTask(target);
			if (here != null && here.topActivity != null && pkg.equals(here.topActivity.getPackageName())) {
				return here.taskId;
			}
			for (int d : new int[]{0, 1}) {
				ActivityManager.RunningTaskInfo t = Hidden.getTopTask(d);
				if (t == null || t.topActivity == null || !pkg.equals(t.topActivity.getPackageName())) continue;
				try {
					Runtime.getRuntime().exec(new String[]{"am", "display", "move-stack",
							String.valueOf(t.taskId), String.valueOf(target)}).waitFor();
				} catch (Throwable ignored) {
				}
			}
			SystemClock.sleep(150);
		}
		return -1;
	}

	static final int START_OK = 0;
	static final int START_NO_DISPLAY = -1;
	static final int START_REFUSED = -2;
	static final int START_AM_FAILED = -3;
	/** Polling for Gemini's Live button after starting it. */
	static final long LIVE_SEARCH_MS = 8000;
	static final long LIVE_POLL_MS = 400;
	static final String GEMINI_ENTRY = "com.google.android.apps.bard/.shellapp.BardEntryPointActivity";

	/** Waze navigation or the voice assistant on the side display, see IntentPolicy; no shell string anywhere. */
	@Override
	public int startIntentHere(String action, @Nullable String data, @Nullable String pkg) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return START_REFUSED;
		try {
			int target = displayId;
			if (target < 0) return START_NO_DISPLAY;
			if (!IntentPolicy.allows(action, data, pkg)) {
				android.util.Log.w("CarDisplayServer", "startIntentHere refused");
				return START_REFUSED;
			}
			List<String> cmd = new ArrayList<>();
			cmd.add("am");
			cmd.add("start");
			cmd.add("--display");
			cmd.add(String.valueOf(target));
			cmd.add("-a");
			cmd.add(action);
			if (data != null) {
				cmd.add("-d");
				cmd.add(data);
			}
			if (pkg != null && !pkg.isEmpty()) {
				cmd.add("-p");
				cmd.add(pkg);
			}
			int exit = runAm(cmd);
			if (exit != 0) android.util.Log.w("CarDisplayServer", "startIntentHere am exit " + exit);
			return (exit == 0) ? START_OK : START_AM_FAILED;
		} catch (RuntimeException e) {
			android.util.Log.w("CarDisplayServer", "startIntentHere failed: " + e.getClass().getSimpleName());
			return START_AM_FAILED;
		}
	}

	/**
	 * Gemini on the hidden assistant display, then a tap on its Live button found through accessibility: 1 tapped,
	 * 0 Gemini started but no Live button, -1 no display, -2 refused, -3 am failed, -4 no UiAutomation.
	 */
	@Override
	public int startGeminiLive() {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return START_REFUSED;
		lastGeminiLiveMs = SystemClock.elapsedRealtime();
		synchronized (liveLock) {
			// As the shell itself: UiAutomationConnection is a local binder and checks the calling uid.
			long token = Binder.clearCallingIdentity();
			try {
				return startGeminiLiveInternal();
			} catch (RuntimeException e) {
				android.util.Log.w("CarDisplayServer", "startGeminiLive failed: " + e.getClass().getSimpleName());
				return START_NO_DISPLAY;
			} finally {
				Binder.restoreCallingIdentity(token);
			}
		}
	}

	private int startGeminiLiveInternal() {
		int id = assistant.ensure();
		if (id < 0) return START_NO_DISPLAY;
		List<String> cmd = new ArrayList<>();
		cmd.add("am");
		cmd.add("start");
		cmd.add("--display");
		cmd.add(String.valueOf(id));
		// A task of its own there: without it Android brings back an older Gemini task where it was (the side
		// display, the phone) and the hidden display stays empty.
		cmd.add("--activity-multiple-task");
		cmd.add("-n");
		cmd.add(GEMINI_ENTRY);
		LiveButtonClicker.Trace trace = new LiveButtonClicker.Trace();
		lastGeminiTrace = "am";
		navRedirect.armApps(); // what runs now is not this start's doing
		int exit = runAm(cmd);
		if (exit != 0) {
			android.util.Log.w("CarDisplayServer", "startGeminiLive am exit " + exit);
			lastGeminiTrace = "am exit " + exit;
			return START_AM_FAILED;
		}

		android.os.HandlerThread uiThread = new android.os.HandlerThread("fermatax-uiautomation");
		uiThread.start();
		try {
			boolean connected = false;
			long end = SystemClock.elapsedRealtime() + LIVE_SEARCH_MS;
			while (SystemClock.elapsedRealtime() < end) {
				SystemClock.sleep(LIVE_POLL_MS);
				if (assistant.displayId() != id) break; // stopHiddenAssistant meanwhile
				int r = LiveButtonClicker.tryOnce(id, displayId, uiThread.getLooper(), trace);
				lastGeminiTrace = trace.toString();
				if (r >= LiveButtonClicker.CLICKED) {
					android.util.Log.i("CarDisplayServer", "Gemini Live started, code " + r + ", " + trace);
					return r;
				}
				if (r == LiveButtonClicker.NOT_FOUND) connected = true;
			}
			android.util.Log.i("CarDisplayServer", "Gemini Live button not tapped, connected " + connected + ", "
					+ trace);
			return connected ? LiveButtonClicker.NOT_FOUND : LiveButtonClicker.UNAVAILABLE;
		} finally {
			uiThread.quitSafely();
		}
	}

	@Override
	public boolean stopWaze() {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return false;
		try {
			Process p = Runtime.getRuntime().exec(new String[]{"am", "force-stop", IntentPolicy.WAZE_PACKAGE});
			boolean ok = p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() == 0;
			if (!ok) p.destroy();
			android.util.Log.i("CarDisplayServer", "Waze closed (car gone): " + ok);
			return ok;
		} catch (Throwable t) {
			android.util.Log.w("CarDisplayServer", "Waze not closed: " + t.getClass().getSimpleName());
			return false;
		}
	}

	@Override
	public int sideTasksShown() {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return 0;
		int id = displayId;
		if (id < 0) return 0;
		long token = Binder.clearCallingIdentity();
		try {
			return countShown(Hidden.getTasksOnDisplay(id));
		} finally {
			Binder.restoreCallingIdentity(token);
		}
	}

	/** 1 + the tasks that show something, 0 for an unknown list (see ICarDisplayServer.sideTasksShown). */
	static int countShown(@Nullable List<ActivityManager.RunningTaskInfo> tasks) {
		if (tasks == null) return 0;
		int n = 0;
		for (ActivityManager.RunningTaskInfo t : tasks) {
			if (Hidden.taskShown(t)) n++;
		}
		return n + 1;
	}

	@Override
	public String lastGeminiTrace() {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return "";
		return lastGeminiTrace;
	}

	@Override
	public void stopHiddenAssistant() {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return;
		long token = Binder.clearCallingIdentity();
		try {
			// An app Gemini opened on the hidden display goes to the car first, not away with the display.
			navRedirect.beforeHiddenRelease(assistant.displayId());
			assistant.release();
			// Without a car client the idle timer may already have run while the assistant kept the server.
			if (virtualDisplay == null) scheduleIdleExit();
		} catch (RuntimeException e) {
			android.util.Log.w("CarDisplayServer", "stopHiddenAssistant failed: " + e.getClass().getSimpleName());
		} finally {
			Binder.restoreCallingIdentity(token);
		}
	}

	/** The assistant's Google Maps navigation goes to Waze on the side display while enabled, see NavRedirectPoller. */
	@Override
	public void setNavRedirect(boolean enabled, @Nullable INavRedirectListener listener) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return;
		try {
			if (enabled) navRedirect.start(listener);
			else navRedirect.stopNav();
		} catch (RuntimeException e) {
			android.util.Log.w("CarDisplayServer", "setNavRedirect failed: " + e.getClass().getSimpleName());
		}
	}

	/** An app the assistant opens goes to the side display while enabled, see NavRedirectPoller and AssistantLaunch. */
	@Override
	public void setAssistantApps(boolean enabled, @Nullable IAssistantAppListener listener) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return;
		try {
			if (enabled) navRedirect.startApps(listener);
			else navRedirect.stopApps();
		} catch (RuntimeException e) {
			android.util.Log.w("CarDisplayServer", "setAssistantApps failed: " + e.getClass().getSimpleName());
		}
	}

	/**
	 * Unmarked google.navigation:/geo: links count as the assistant's only while its session runs (the hidden
	 * display exists): a minutes-long window would also take another app's links. Gemini's own Maps links are
	 * marked (entry=gemini) and need no window.
	 */
	boolean assistantRecent(long nowMs) {
		return assistant.isActive();
	}

	/** How long a hidden assistant keeps a server without a car client alive (the app may have died). */
	static final long ASSISTANT_MAX_MS = 15 * 60_000L;

	static final long NAV_ASSISTANT_WINDOW_MS = 180_000L;

	static boolean assistantRanRecently(long lastMs, long nowMs) {
		return (lastMs >= 0) && (nowMs - lastMs < NAV_ASSISTANT_WINDOW_MS);
	}

	/** am's exit code, -1 if it could not run. Arguments go straight to the process, never through a shell. */
	private static int runAm(List<String> cmd) {
		try {
			return Runtime.getRuntime().exec(cmd.toArray(new String[0])).waitFor();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return -1;
		} catch (Throwable t) {
			return -1;
		}
	}

	@Override
	public void release() {
		int callingUid = Binder.getCallingUid();
		if (callingUid != android.os.Process.myUid() && !CallerPolicy.serverAccepts(callingUid, appUid)) {
			return;
		}
		releaseInternal();
	}

	@Override
	public void setPanelPower(boolean on) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) {
			return;
		}
		Hidden.setPhysicalDisplayPowerMode(on ? 2 : 0); // 2 = NORMAL, 0 = OFF
	}

	@Override
	public void sleepPhone() {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return;
		sendPowerIfScreenOn();
	}

	void sendPowerIfScreenOn() {
		sleepIfScreenOn(Hidden.isPhoneScreenOn(), () -> {
			try {
				Runtime.getRuntime().exec(new String[]{"input", "keyevent", "26"}).waitFor();
			} catch (Throwable ignored) {
			}
		});
	}

	static void sleepIfScreenOn(boolean screenOn, Runnable powerKey) {
		if (screenOn) powerKey.run();
	}

	public synchronized void releaseInternal() {
		Hidden.restorePanelIfForcedOff();
		if (clientBinder != null) {
			try {
				clientBinder.unlinkToDeath(deathRecipient, 0);
			} catch (Throwable ignored) {
			}
			clientBinder = null;
		}
		releaseDisplay();
		displayId = -1;
		navRedirect.stop();
		assistant.release();
		lastDetachMs = SystemClock.elapsedRealtime();
		scheduleIdleExit();
	}

	/** One timer from the last detach (or process start): exit only if still without a client. */
	private void scheduleIdleExit() {
		if (persist) return;
		Looper l = Looper.getMainLooper();
		if (l == null) return;
		Handler h = new Handler(l);
		h.removeCallbacks(idleExit);
		h.postDelayed(idleExit, IdleExitPolicy.IDLE_LIMIT_MS);
	}

	private synchronized void onIdleTimer() {
		long now = SystemClock.elapsedRealtime();
		// The hidden assistant has no client death link of its own: without a car client it keeps the server
		// only for a while after its start, then goes (an app that died can't stop it).
		boolean assistantHeld = assistant.isActive()
				&& ((virtualDisplay != null) || (lastGeminiLiveMs >= 0 && now - lastGeminiLiveMs < ASSISTANT_MAX_MS));
		if (assistant.isActive() && !assistantHeld) assistant.release();
		if (IdleExitPolicy.shouldExit(now, lastDetachMs,
				(virtualDisplay != null) || audio.isCapturing() || assistantHeld)) {
			System.exit(0); // the shutdown hook restores the panel
		} else if (assistantHeld && (virtualDisplay == null)) {
			scheduleIdleExit(); // looks again later: the assistant's hold runs out
		}
	}

	private void cancelIdleExit() {
		Looper l = Looper.getMainLooper();
		if (l != null) new Handler(l).removeCallbacks(idleExit);
	}

	@Override
	public int serverVersion() {
		return versionCode;
	}

	@Override
	@Nullable
	public ParcelFileDescriptor startAudioCapture(int sampleRate, int channels) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return null;
		// As the shell itself: the recording's permission check must not see the app's uid.
		long id = Binder.clearCallingIdentity();
		try {
			return audio.start(sampleRate, channels);
		} finally {
			Binder.restoreCallingIdentity(id);
		}
	}

	@Override
	public void stopAudioCapture() {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return;
		audio.stop();
	}

	public Display getDisplay() {
		return virtualDisplay != null ? virtualDisplay.getDisplay() : null;
	}

	public int getDisplayId() {
		return displayId;
	}
}
