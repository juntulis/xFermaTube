package me.app.fermatax.auto.carapps.server;

import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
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
	/** Two apps side by side: a second display of the same virtual device (attachSecond), -1 without one. */
	private volatile VirtualDisplay secondDisplay;
	private volatile int secondId = -1;
	private IBinder clientBinder;
	private final Runnable idleExit = this::onIdleTimer;
	private final ShellAudioCapture audio = new ShellAudioCapture();
	private final ShellMicCapture mic = new ShellMicCapture();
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
		return Hidden.getCapabilities() | (own ? ICarDisplayServer.CAP_OWN_POWER_GROUP : 0)
				| ((carDevice != null) ? ICarDisplayServer.CAP_SECOND_DISPLAY : 0);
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
		releaseSecondInternal(); // before its device goes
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

		injectTo(displayId, e);
	}

	private static void injectTo(int displayId, MotionEvent e) {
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

	// ------------------------------------------------------------------ the second display (two apps side by side)

	@Override
	public synchronized int attachSecond(Surface s, int w, int h, int dpi) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return -1;
		CarVirtualDevice device = carDevice;
		// Only beside a car display, and only in its virtual device: one power group, asleep and awake together.
		if ((device == null) || (displayId < 0) || !canResize(w, h, dpi)) return -1;
		VirtualDisplay d = secondDisplay;
		if ((d != null) && (d.getDisplay() != null) && d.getDisplay().isValid()) {
			setSecondSurfaceInternal(s, w, h, dpi);
			return secondId;
		}
		releaseSecondInternal();
		long token = Binder.clearCallingIdentity();
		try {
			d = device.addDisplay(DISPLAY_NAME + "-2", w, h, dpi, s, VirtualDisplayFlags.forVirtualDevice(Build.VERSION.SDK_INT));
			if ((d == null) || (d.getDisplay() == null)) {
				if (d != null) {
					try {
						d.release();
					} catch (Throwable ignored) {
					}
				}
				return -1;
			}
			secondDisplay = d;
			secondId = d.getDisplay().getDisplayId();
			Hidden.setDisplayImePolicy(secondId, 0); // 0 = LOCAL, like the first
			android.util.Log.i("CarDisplayServer", "Second display #" + secondId + " " + w + "x" + h);
			return secondId;
		} finally {
			Binder.restoreCallingIdentity(token);
		}
	}

	@Override
	public void setSecondSurface(@Nullable Surface s, int w, int h, int dpi) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return;
		setSecondSurfaceInternal(s, w, h, dpi);
	}

	private synchronized void setSecondSurfaceInternal(@Nullable Surface s, int w, int h, int dpi) {
		VirtualDisplay d = secondDisplay;
		if (d == null) return;
		try {
			d.setSurface(s);
			if (canResize(w, h, dpi)) d.resize(w, h, dpi);
		} catch (Throwable ignored) {
		}
	}

	@Override
	public void injectSecond(MotionEvent e) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return;
		injectTo(secondId, e);
	}

	@Override
	public void injectSecondKey(int keyCode) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return;
		injectKeyTo(secondId, keyCode);
	}

	@Override
	public int launchSecond(ComponentName c, int intentFlags) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return -1;
		// Never our own app: its car screen is the one that shows this display.
		if ((c != null) && (appPackage != null) && appPackage.equals(c.getPackageName())) return -1;
		// Not while the display is being removed: an app started for a display that is gone could land on the phone's.
		synchronized (secondLaunch) {
			return launchOn(secondId, c, intentFlags);
		}
	}

	/** Held while an app starts on the second display and while that display is removed. */
	private final Object secondLaunch = new Object();

	@Override
	public int secondTasksShown() {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return 0;
		int id = secondId;
		if (id < 0) return 0;
		long token = Binder.clearCallingIdentity();
		try {
			return countShown(Hidden.getTasksOnDisplay(id));
		} finally {
			Binder.restoreCallingIdentity(token);
		}
	}

	@Override
	public void releaseSecond() {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return;
		long token = Binder.clearCallingIdentity();
		try {
			releaseSecondInternal();
		} finally {
			Binder.restoreCallingIdentity(token);
		}
	}

	/**
	 * The second display goes. Its tasks are closed first: the tasks of a removed display move to the phone's own
	 * screen, and nobody asked for the app there. Never our own app's task.
	 */
	@SuppressLint("NewApi") // the server only runs on Android 11+ (CarAppsFeature.visible)
	private synchronized void releaseSecondInternal() {
		if (secondDisplay == null) return;
		synchronized (secondLaunch) { // a launch that runs now ends first, and its task is closed below
			removeSecond();
		}
	}

	@SuppressLint("NewApi")
	private void removeSecond() {
		VirtualDisplay d = secondDisplay;
		int id = secondId;
		secondDisplay = null;
		secondId = -1;
		if (d == null) return;
		try {
			for (int i = 0; (i < 8) && (id >= 0); i++) {
				ActivityManager.RunningTaskInfo t = Hidden.getTopTask(id);
				if ((t == null) || (t.topActivity == null)) break;
				if ((appPackage != null) && appPackage.equals(t.topActivity.getPackageName())) break;
				if (!Hidden.removeTask(t.taskId)) break;
			}
		} catch (Throwable ignored) {
		}
		try {
			d.release();
		} catch (Throwable ignored) {
		}
		android.util.Log.i("CarDisplayServer", "Second display removed");
	}

	@Override
	public void injectKey(int keyCode) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) {
			return;
		}

		injectKeyTo(displayId, keyCode);
	}

	private static void injectKeyTo(int displayId, int keyCode) {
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

		return launchOn(displayId, c, intentFlags);
	}

	private static int launchOn(int displayId, ComponentName c, int intentFlags) {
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
	static final long LIVE_SEARCH_MS = 12000;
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
			int taps = 0;
			long end = SystemClock.elapsedRealtime() + LIVE_SEARCH_MS;
			while (SystemClock.elapsedRealtime() < end) {
				SystemClock.sleep(LIVE_POLL_MS);
				if (assistant.displayId() != id) break; // stopHiddenAssistant meanwhile
				int r = LiveButtonClicker.tryOnce(id, displayId, uiThread.getLooper(), trace);
				lastGeminiTrace = trace.toString();
				if (r == LiveButtonClicker.CLICKED) {
					int shown = awaitLive(id, uiThread.getLooper());
					if (shown != LiveButtonClicker.LIVE_SHOWN && shown != LiveButtonClicker.UNAVAILABLE) {
						taps++;
						android.util.Log.i("CarDisplayServer", "Live did not open after tap " + taps
								+ (shown == LiveButtonClicker.LIVE_NOT_SHOWN_KEYBOARD ? ", keyboard up" : ""));
						lastGeminiTrace = trace + ", Live not open after tap " + taps;
						if (shown == LiveButtonClicker.LIVE_NOT_SHOWN_KEYBOARD) LiveButtonClicker.key(id, KEYCODE_BACK);
						if (taps < LIVE_TAPS) continue;
						return LiveButtonClicker.NOT_FOUND;
					}
				}
				if (r >= LiveButtonClicker.CLICKED) {
					android.util.Log.i("CarDisplayServer", "Gemini Live started, code " + r + ", " + trace
							+ (taps > 0 ? ", taps " + (taps + 1) : ""));
					matchAssistantVolume();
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

	/** Taps on the Live button before giving up when Live does not open, and how long each gets to open it. */
	private static final int LIVE_TAPS = 3;
	private static final long LIVE_OPEN_WAIT_MS = 2400;
	private static final long LIVE_OPEN_POLL_MS = 400;
	private static final int KEYCODE_BACK = 4;

	/** Waits for Live's own screen after a tap: LIVE_SHOWN, LIVE_NOT_SHOWN(_KEYBOARD) or UNAVAILABLE. */
	private int awaitLive(int id, android.os.Looper looper) {
		long until = SystemClock.elapsedRealtime() + LIVE_OPEN_WAIT_MS;
		int shown = LiveButtonClicker.LIVE_NOT_SHOWN;
		while (SystemClock.elapsedRealtime() < until && assistant.displayId() == id) {
			SystemClock.sleep(LIVE_OPEN_POLL_MS);
			shown = LiveButtonClicker.liveShown(id, looper);
			if (shown == LiveButtonClicker.LIVE_SHOWN || shown == LiveButtonClicker.UNAVAILABLE) return shown;
		}
		return shown;
	}

	private static final int KEYCODE_ASSIST = 219, KEYCODE_SLEEP = 223, KEYCODE_WAKEUP = 224;
	/** How long the lock screen overlay's microphone is looked for after ASSIST (it goes again untouched). */
	private static final long LOCK_MIC_SEARCH_MS = 4000;
	/** A lock screen Gemini runs (startGeminiOnLockScreen), and whether its start turned the screen on. */
	private volatile boolean lockSession, lockWoke;
	/** When that Gemini last started or ended (elapsedRealtime), -1 never: see overlayRecent. */
	private volatile long lockSeenMs = -1;

	/**
	 * Gemini on a locked phone: Live and the hidden display need the phone unlocked (2026-12-10: on the hidden,
	 * always-unlocked display Gemini ignored Live and its microphone), but ASSIST brings Gemini's own lock screen
	 * overlay, which answers aloud once its microphone is tapped (the user's Gemini setting allows it). 1 tapped,
	 * 0 no overlay or microphone, negative failed.
	 */
	@Override
	public int startGeminiOnLockScreen() {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return START_REFUSED;
		lastGeminiLiveMs = SystemClock.elapsedRealtime();
		synchronized (liveLock) {
			long token = Binder.clearCallingIdentity();
			android.os.HandlerThread t = new android.os.HandlerThread("fermatax-lock-assist");
			t.start();
			try {
				boolean awake = isAwake();
				if (!awake) LiveButtonClicker.key(android.view.Display.DEFAULT_DISPLAY, KEYCODE_WAKEUP);
				navRedirect.armApps();
				if (!LiveButtonClicker.key(android.view.Display.DEFAULT_DISPLAY, KEYCODE_ASSIST)) {
					lastGeminiTrace = "lock: assist key failed";
					return START_AM_FAILED;
				}
				lockSession = true;
				lockSeenMs = -1;
				lockWoke |= !awake;
				int r = LiveButtonClicker.tapLockMic(android.view.Display.DEFAULT_DISPLAY, t.getLooper(), LOCK_MIC_SEARCH_MS);
				// No microphone button, but Gemini is up: it may listen by itself already (unlocked, or a press
				// soon after the last one, 2026-12-10). 2: the app's watch tells whether it really listens.
				boolean upAnyway = (r == 0)
						&& LiveButtonClicker.geminiShown(android.view.Display.DEFAULT_DISPLAY, t.getLooper()) == 1;
				lastGeminiTrace = "lock: " + (awake ? "" : "woke, ") + "mic " + r + (upAnyway ? ", gemini up" : "");
				if (r == LiveButtonClicker.CLICKED || upAnyway) {
					// Only a Gemini that really came up opens the navigation redirect's window (overlayRecent).
					lockSeenMs = SystemClock.elapsedRealtime();
					matchAssistantVolume();
				}
				return upAnyway ? 2 : r;
			} catch (RuntimeException e) {
				android.util.Log.w("CarDisplayServer", "startGeminiOnLockScreen failed: " + e.getClass().getSimpleName());
				return START_NO_DISPLAY;
			} finally {
				Binder.restoreCallingIdentity(token);
				t.quitSafely();
			}
		}
	}

	/** Whether Gemini's lock screen overlay (or Gemini itself) is on the phone's screen: 1, 0, -1 unknown. */
	@Override
	public int geminiOnLockScreen() {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return -1;
		synchronized (liveLock) {
			long token = Binder.clearCallingIdentity();
			android.os.HandlerThread t = new android.os.HandlerThread("fermatax-lock-assist");
			t.start();
			try {
				int r = LiveButtonClicker.geminiShown(android.view.Display.DEFAULT_DISPLAY, t.getLooper());
				return (r == LiveButtonClicker.UNAVAILABLE) ? -1 : r;
			} finally {
				Binder.restoreCallingIdentity(token);
				t.quitSafely();
			}
		}
	}

	/**
	 * Ends a lock screen Gemini: Back closes its overlay if it is still up (only then: unlocked, Back would go to
	 * the driver's app), and a screen this start turned on goes off again while the phone is still locked.
	 */
	private void endLockSession() {
		if (!lockSession) return;
		lockSession = false;
		// The minute after the end counts only for a Gemini that came up and ended within its own window: an end
		// that comes late does not open the window again.
		long seen = lockSeenMs, now = SystemClock.elapsedRealtime();
		lockSeenMs = (seen >= 0 && now - seen < NAV_ASSISTANT_WINDOW_MS) ? now : -1;
		boolean woke = lockWoke;
		lockWoke = false;
		android.os.HandlerThread t = new android.os.HandlerThread("fermatax-lock-end");
		t.start();
		try {
			int shown = LiveButtonClicker.geminiShown(android.view.Display.DEFAULT_DISPLAY, t.getLooper());
			boolean locked = isDeviceLocked();
			// Unlocked too (the car's Bluetooth hands-free uses the overlay): only while Gemini is on the screen.
			if (shown == 1) LiveButtonClicker.key(android.view.Display.DEFAULT_DISPLAY, KEYCODE_BACK);
			if (woke && locked) LiveButtonClicker.key(android.view.Display.DEFAULT_DISPLAY, KEYCODE_SLEEP);
			android.util.Log.i("CarDisplayServer", "lock screen Gemini end: shown " + shown + ", locked " + locked
					+ ", screen off " + (woke && locked));
		} finally {
			t.quitSafely();
		}
	}

	private static boolean isAwake() {
		String out = runShell("dumpsys", "power");
		return out == null || out.contains("mWakefulness=Awake");
	}

	/** Unknown counts as unlocked: nothing is closed or turned off then. */
	private static boolean isDeviceLocked() {
		String out = runShell("dumpsys", "trust");
		return out != null && out.contains("deviceLocked=1");
	}

	private volatile boolean mockLocation;

	@Override
	public boolean setMockLocation(boolean allow, android.os.IBinder client) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return false;
		return mockLocation(allow, client);
	}

	/** Only ever for our own package; taking it back also takes a test GPS off, whoever of us set it. */
	private synchronized boolean mockLocation(boolean allow, IBinder client) {
		if (allow) bindClient(client); // before any display: the car's GPS starts with the session, not with the first app
		// Only for an app the server watches (its death takes the right back, see releaseInternal).
		if (allow && clientBinder == null) return false;
		if (!allow) runShell("cmd", "location", "providers", "remove-test-provider", "gps");
		boolean ok = runShell("appops", "set", appPackage, "android:mock_location", allow ? "allow" : "default") != null;
		mockLocation = allow && ok;
		android.util.Log.i("CarDisplayServer", "mock location " + (allow ? "allowed" : "taken back") + ": " + ok);
		return ok;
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
		// With what the navigation redirect saw (counts only): the app's log then tells why a route did not reach Waze.
		String nav = navRedirect.trace();
		return nav.isEmpty() ? lastGeminiTrace : lastGeminiTrace + "; " + nav;
	}

	private static final int STREAM_MUSIC = 3, STREAM_ASSISTANT = 11;
	private static final java.util.regex.Pattern VOLUME =
			java.util.regex.Pattern.compile("volume is (\\d+) in range \\[(\\d+)\\.\\.(\\d+)\\]");

	/**
	 * Gemini speaks on the assistant stream, which had no volume of its own for the car's capture device and stayed at
	 * Android's default 7 of 15 while media was at 15 (2026-12-10: Gemini ~17 dB quieter in the car). Raised to the
	 * media volume's level while it is routed to the car (that device's volume only; the phone's own is not touched).
	 */
	private static void matchAssistantVolume() {
		int[] music = streamVolume(STREAM_MUSIC), assistant = streamVolume(STREAM_ASSISTANT);
		if (music == null || assistant == null || music[2] <= music[1]) return;
		int want = assistant[1] + Math.round((assistant[2] - assistant[1]) * (music[0] - music[1]) / (float) (music[2] - music[1]));
		if (want <= assistant[0]) return;
		String out = runShell("cmd", "media_session", "volume", "--stream", String.valueOf(STREAM_ASSISTANT), "--set",
				String.valueOf(want));
		android.util.Log.i("CarDisplayServer", "assistant volume " + assistant[0] + " -> " + want + " of " + assistant[2]
				+ " (media " + music[0] + " of " + music[2] + ")" + (out == null ? ", failed" : ""));
	}

	/** {volume, min, max} of an audio stream, null if unknown. */
	@Nullable
	private static int[] streamVolume(int stream) {
		String out = runShell("cmd", "media_session", "volume", "--stream", String.valueOf(stream), "--get");
		if (out == null) return null;
		java.util.regex.Matcher m = VOLUME.matcher(out);
		if (!m.find()) return null;
		return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))};
	}

	/** A fixed shell command's output (exit 0, within 5 s), null otherwise. */
	@Nullable
	private static String runShell(String... cmd) {
		try {
			Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
			byte[] out;
			try (java.io.InputStream in = p.getInputStream()) {
				out = readAll(in);
			}
			if (!p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
				p.destroy();
				return null;
			}
			return (p.exitValue() == 0) ? new String(out, java.nio.charset.StandardCharsets.UTF_8) : null;
		} catch (Throwable t) {
			return null;
		}
	}

	private static byte[] readAll(java.io.InputStream in) throws java.io.IOException {
		java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
		byte[] buf = new byte[4096];
		for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
		return b.toByteArray();
	}

	/** How long Live gets to take its End tap before its task goes. */
	private static final long LIVE_END_SETTLE_MS = 400;

	/**
	 * Taps Live's own End button on the hidden display: only removing Gemini's task left Live recording and holding
	 * the car's audio focus for 33-66 s (2026-12-10), and Live posts no notification with an end action.
	 */
	private void endLive(int id) {
		if (id < 0) return;
		android.os.HandlerThread t = new android.os.HandlerThread("fermatax-live-end");
		t.start();
		// As the shell itself, also when a client's binder call releases (UiAutomationConnection checks the uid).
		long token = Binder.clearCallingIdentity();
		try {
			long t0 = SystemClock.elapsedRealtime();
			int r = LiveButtonClicker.tryEnd(id, t.getLooper());
			android.util.Log.i("CarDisplayServer", "Live end: " + r + " in " + (SystemClock.elapsedRealtime() - t0) + " ms");
			if (r == LiveButtonClicker.CLICKED) SystemClock.sleep(LIVE_END_SETTLE_MS);
		} finally {
			Binder.restoreCallingIdentity(token);
			t.quitSafely();
		}
	}

	@Override
	public void stopHiddenAssistant() {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return;
		long token = Binder.clearCallingIdentity();
		try {
			endLockSession();
			endLive(assistant.displayId());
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
	 * Unmarked google.navigation:/geo: links count as the assistant's only while its session runs: the hidden
	 * display exists, or Gemini's overlay runs (the only way the car starts Gemini since 2026-12-10; until
	 * 2026-12-12 the overlay did not count, so its unmarked links stayed in Maps) and a short while after it.
	 * A minutes-long window after it would also take another app's links. Gemini's own Maps links are marked
	 * (entry=gemini) and need no window.
	 */
	boolean assistantRecent(long nowMs) {
		return assistant.isActive() || overlayRecent(lockSession, lockSeenMs, nowMs);
	}

	/** After the overlay ended, its navigation may still come this long (it opens Maps a moment after its answer). */
	static final long NAV_OVERLAY_TAIL_MS = 60_000L;

	/**
	 * Gemini's overlay counts as running from its start (seenMs) for NAV_ASSISTANT_WINDOW_MS at most (an app that
	 * died never ends it), and for NAV_OVERLAY_TAIL_MS after its end (seenMs).
	 */
	static boolean overlayRecent(boolean running, long seenMs, long nowMs) {
		if (seenMs < 0) return false;
		long age = nowMs - seenMs;
		return (age >= 0) && (age < (running ? NAV_ASSISTANT_WINDOW_MS : NAV_OVERLAY_TAIL_MS));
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
		mic.stop(); // a measurement does not outlive the app
		if (mockLocation) mockLocation(false, null); // nor does the car's GPS as the phone's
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
		// The car went (2026-12-10: the display went without End and Live kept the microphone for ~30 s more).
		endLive(assistant.displayId());
		endLockSession();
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
		if (assistant.isActive() && !assistantHeld) {
			endLive(assistant.displayId());
			assistant.release();
		}
		if (IdleExitPolicy.shouldExit(now, lastDetachMs,
				(virtualDisplay != null) || audio.isCapturing() || mic.isCapturing() || assistantHeld)) {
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
			ParcelFileDescriptor pfd = audio.start(sampleRate, channels);
			if (pfd != null) maxCarMediaVolume();
			return pfd;
		} finally {
			Binder.restoreCallingIdentity(id);
		}
	}

	/** How often and how long the media route is checked for the capture before the volume is raised. */
	private static final int ROUTE_CHECKS = 15;
	private static final long ROUTE_CHECK_MS = 100;

	/**
	 * The car gets the phone's sound at the media volume of the device it goes to while captured (the "remote
	 * submix"): below the maximum the car got a weaker signal and its own knob had to make up for it, with less detail.
	 * The owner 2026-12-19: the phone at max, the car's knob sets the level. Raised to the maximum each time the
	 * capture starts, only once media really goes to the capture: that device's volume only, the phone's own speaker
	 * and headphones keep theirs (as {@link #matchAssistantVolume()}).
	 */
	private void maxCarMediaVolume() {
		Thread t = new Thread(() -> {
			for (int i = 0; ; i++) {
				if (!audio.isCapturing()) return;
				Boolean toCar = mediaGoesToCapture();
				if (Boolean.TRUE.equals(toCar)) break;
				if (toCar == null || i + 1 >= ROUTE_CHECKS) {
					android.util.Log.i("CarDisplayServer", "media volume to the car not raised: media route "
							+ (toCar == null ? "unknown" : "not the capture"));
					return;
				}
				android.os.SystemClock.sleep(ROUTE_CHECK_MS);
			}
			int[] music = streamVolume(STREAM_MUSIC);
			if (music == null || music[0] >= music[2]) return;
			// Looked at again right before: the phone's own speaker must never be the one set to the maximum.
			if (!audio.isCapturing() || !Boolean.TRUE.equals(mediaGoesToCapture())) return;
			String out = runShell("cmd", "media_session", "volume", "--stream", String.valueOf(STREAM_MUSIC), "--set",
					String.valueOf(music[2]));
			android.util.Log.i("CarDisplayServer", "media volume to the car " + music[0] + " -> " + music[2] + " of "
					+ music[2] + (out == null ? ", failed" : ""));
		}, "car-media-volume");
		t.setDaemon(true);
		t.start();
	}

	/**
	 * Whether media plays to the remote submix now (AudioManager.getDevicesForAttributes, a system API the shell
	 * may call: it holds MODIFY_AUDIO_ROUTING); null if that can't be told.
	 */
	@Nullable
	private static Boolean mediaGoesToCapture() {
		if (Build.VERSION.SDK_INT < 33) return null;
		Context sys = Hidden.getSystemContext();
		if (sys == null) return null;
		try {
			android.media.AudioManager am = sys.getSystemService(android.media.AudioManager.class);
			android.media.AudioAttributes media = new android.media.AudioAttributes.Builder()
					.setUsage(android.media.AudioAttributes.USAGE_MEDIA).build();
			Object list = android.media.AudioManager.class
					.getMethod("getDevicesForAttributes", android.media.AudioAttributes.class).invoke(am, media);
			if (!(list instanceof List)) return null;
			List<?> devices = (List<?>) list;
			if (devices.isEmpty()) return false;
			for (Object d : devices) {
				int type = (Integer) d.getClass().getMethod("getType").invoke(d);
				if (type != android.media.AudioDeviceInfo.TYPE_REMOTE_SUBMIX) return false;
			}
			return true;
		} catch (Throwable e) {
			android.util.Log.w("CarDisplayServer", "media route unknown: " + e.getClass().getSimpleName());
			return null;
		}
	}

	/** The player a media key's press went to and that key: its repeats and its release follow it. */
	private final Object mediaKeyLock = new Object();
	@Nullable
	private android.media.session.MediaController mediaKeyTarget;
	private int mediaKeyTargetCode = -1;

	/**
	 * Android gives a media key to the app it thinks played last, which was not always the one playing (the owner
	 * 2026-12-20: the wheel did nothing to YouTube Music until its player on the phone was touched). Here it goes to
	 * that app's session itself. The shell may list the sessions (MEDIA_CONTENT_CONTROL); refused or failed, the app
	 * sends the key the usual way. Never logs which app played.
	 */
	@Override
	public int mediaKeyToPlaying(int keyCode, int action, int repeat, long downTime, long eventTime) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return -2;
		if (!isMediaKey(keyCode) || ((action != KeyEvent.ACTION_DOWN) && (action != KeyEvent.ACTION_UP))) return -2;
		long id = Binder.clearCallingIdentity();
		try {
			synchronized (mediaKeyLock) {
				android.media.session.MediaController to;
				if ((action == KeyEvent.ACTION_DOWN) && (repeat == 0)) {
					to = mediaKeyTarget = otherAppsPlayer();
					mediaKeyTargetCode = (to == null) ? -1 : keyCode;
				} else {
					to = (keyCode == mediaKeyTargetCode) ? mediaKeyTarget : null;
					if ((action == KeyEvent.ACTION_UP) && (keyCode == mediaKeyTargetCode)) {
						mediaKeyTarget = null;
						mediaKeyTargetCode = -1;
					}
				}
				if (to == null) return 0;
				KeyEvent e = new KeyEvent(downTime, eventTime, action, keyCode, repeat);
				return to.dispatchMediaButtonEvent(e) ? 1 : -1;
			}
		} catch (Throwable e) {
			android.util.Log.w("CarDisplayServer", "media key to the playing app failed: " + e.getClass().getSimpleName());
			return -1;
		} finally {
			Binder.restoreCallingIdentity(id);
		}
	}

	private static boolean isMediaKey(int code) {
		switch (code) {
			case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
			case KeyEvent.KEYCODE_MEDIA_PLAY:
			case KeyEvent.KEYCODE_MEDIA_PAUSE:
			case KeyEvent.KEYCODE_MEDIA_STOP:
			case KeyEvent.KEYCODE_MEDIA_NEXT:
			case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
			case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
			case KeyEvent.KEYCODE_MEDIA_REWIND:
				return true;
			default:
				return false;
		}
	}

	/** Another app's player that plays now, else the one paused last (the list comes most recent first); null if none. */
	@Nullable
	private android.media.session.MediaController otherAppsPlayer() {
		Context sys = Hidden.getSystemContext();
		if (sys == null) return null;
		android.media.session.MediaSessionManager m = sys.getSystemService(android.media.session.MediaSessionManager.class);
		if (m == null) return null;
		android.media.session.MediaController paused = null;
		for (android.media.session.MediaController c : m.getActiveSessions(null)) {
			if (appPackage.equals(c.getPackageName())) continue;
			android.media.session.PlaybackState s = c.getPlaybackState();
			int st = (s == null) ? android.media.session.PlaybackState.STATE_NONE : s.getState();
			switch (st) {
				case android.media.session.PlaybackState.STATE_PLAYING:
				case android.media.session.PlaybackState.STATE_BUFFERING:
				case android.media.session.PlaybackState.STATE_FAST_FORWARDING:
				case android.media.session.PlaybackState.STATE_REWINDING:
					return c;
				case android.media.session.PlaybackState.STATE_PAUSED:
					if (paused == null) paused = c;
					break;
				default:
			}
		}
		return paused;
	}

	@Override
	public void stopAudioCapture() {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return;
		audio.stop();
	}

	@Override
	@Nullable
	public ParcelFileDescriptor startMicCapture(int sampleRate) {
		if (!CallerPolicy.serverAccepts(Binder.getCallingUid(), appUid)) return null;
		if (!ShellMicCapture.rateAllowed(sampleRate)) return null;
		// Only for an app the user let use the microphone.
		android.content.Context sys = Hidden.getSystemContext();
		if ((sys == null) || (sys.checkPermission(android.Manifest.permission.RECORD_AUDIO, Binder.getCallingPid(),
				Binder.getCallingUid()) != android.content.pm.PackageManager.PERMISSION_GRANTED)) return null;
		// As the shell itself: the recording's permission check must not see the app's uid.
		long id = Binder.clearCallingIdentity();
		try {
			return mic.start(sampleRate);
		} finally {
			Binder.restoreCallingIdentity(id);
		}
	}

	public Display getDisplay() {
		return virtualDisplay != null ? virtualDisplay.getDisplay() : null;
	}

	public int getDisplayId() {
		return displayId;
	}
}
