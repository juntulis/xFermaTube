package me.app.fermatax.auto;

import static android.accessibilityservice.GestureDescription.getMaxGestureDuration;
import static android.view.Display.DEFAULT_DISPLAY;
import static android.view.MotionEvent.ACTION_DOWN;
import static android.view.MotionEvent.ACTION_MOVE;
import static android.view.MotionEvent.ACTION_POINTER_DOWN;
import static android.view.MotionEvent.ACTION_POINTER_UP;
import static android.view.MotionEvent.ACTION_UP;
import static android.view.accessibility.AccessibilityEvent.TYPE_WINDOWS_CHANGED;
import static android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;
import static android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
import static android.view.accessibility.AccessibilityEvent.WINDOWS_CHANGE_ADDED;
import static android.view.accessibility.AccessibilityEvent.WINDOWS_CHANGE_REMOVED;
import static android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION;
import static android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.accessibilityservice.GestureDescription.StrokeDescription;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Path;
import android.os.Build.VERSION;
import android.os.Build.VERSION_CODES;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import me.aap.utils.log.Log;
import me.app.fermatax.auto.carapps.adb.AdbPairing;
import me.app.fermatax.auto.carapps.adb.PairingCodeReader;

public class AccessibilityEventDispatcherService extends AccessibilityService {
	private static String clickOnButton;
	private static AccessibilityEventDispatcherService instance;
	private final Set<Integer> windowIds =
			(VERSION.SDK_INT < VERSION_CODES.TIRAMISU) ? Collections.emptySet() : new HashSet<>();
	private final Path path = new Path();
	private GestureDescription.Builder gb;
	private Pointer[] pointers = new Pointer[]{new Pointer()};
	// Reading the Wireless debugging pairing code; all of it on the main thread
	/** Reads of the pairing window are at least this far apart. */
	private static final long CODE_READ_INTERVAL_MS = 500L;
	/** Content changes stay subscribed at most this long after the last pairing step (AdbPairing's reply timeout). */
	private static final long PAIRING_WATCH_MS = 10 * 60 * 1000L;
	private final Handler handler = new Handler(Looper.getMainLooper());
	/** AdbPairing calls its listeners from any thread. */
	private final Runnable pairingListener = () -> handler.post(this::onPairingStateChanged);
	private final Runnable readCode = this::readPairingCode;
	private final Runnable expirePairingWatch = () -> setPairingWatch(false);
	private boolean watchingPairing;
	private boolean readPending;
	private long lastCodeRead = Long.MIN_VALUE / 2;
	/** The hash of the code submitted last, so that one code is submitted once; never the code itself. */
	@Nullable
	private Integer submittedCode;
	/** Package name to "is a system app", for the Settings windows the code is read from. */
	private final Map<String, Boolean> systemApps = new HashMap<>();

	static int getWindowCount() {
		var ds = instance;
		if (ds == null) return -1;
		int cnt =
				(VERSION.SDK_INT >= VERSION_CODES.TIRAMISU) ? ds.windowIds.size() :
						ds.listWindows().size();
		Log.d("Window count: ", cnt);
		return cnt;
	}

	static void autoClickOnButton(@Nullable String text) {
		if (clickOnButton != null) Log.i("Disabled auto click on button with text: ", clickOnButton);
		if (text != null) Log.i("Enabled auto click on button with text: ", text);
		clickOnButton = text;
	}

	static boolean dispatchBack() {
		var ds = instance;
		return (ds != null) && ds.performGlobalAction(GLOBAL_ACTION_BACK);
	}

	static boolean dispatchHome() {
		var ds = instance;
		return (ds != null) && ds.performGlobalAction(GLOBAL_ACTION_HOME);
	}

	static boolean dispatchTap(float x, float y) {
		var ds = instance;
		if (ds == null) return false;
		if ((x < 0f) || (y < 0f)) return true;
		ds.path.reset();
		ds.path.moveTo(x, y);
		var gb = new GestureDescription.Builder().addStroke(new StrokeDescription(ds.path, 0L, 1L));
		return ds.dispatchGesture(gb.build(), null, null);
	}

	static boolean dispatchScale(float x, float y, float diff) {
		var ds = instance;
		if (ds == null) return false;
		if ((x < 0f) || (y < 0f)) return true;
		var path = ds.path;
		var dur = 100L;
		if (diff > 0) {
			path.reset();
			path.moveTo(x, y);
			path.lineTo(x - diff, y);
			ds.addStroke(new StrokeDescription(path, 0L, dur, false));
			path.reset();
			path.moveTo(x + 10, y);
			path.lineTo(x + diff + 10, y);
			ds.addStroke(new StrokeDescription(path, 0L, dur, false));
		} else {
			path.reset();
			path.moveTo(x + diff, y);
			path.lineTo(x, y);
			ds.addStroke(new StrokeDescription(path, 0L, dur, false));
			path.reset();
			path.moveTo(x - diff + 10, y);
			path.lineTo(x + 10, y);
			ds.addStroke(new StrokeDescription(path, 0L, dur, false));
		}
		return ds.dispatch();
	}

	static boolean dispatchMotionEvent(MotionEvent e) {
		var ds = instance;
		if (ds == null) return false;
		var pointers = ds.pointers;
		var cnt = e.getPointerCount();
		var action = e.getActionMasked();
		boolean completePrev;

		if ((cnt > 1) && (action == ACTION_MOVE)) {
			long timeDiff = e.getEventTime() - ds.pointers[0].time;
			if (timeDiff < 30L) {
				if (timeDiff < 0) ds.pointers[0].time = e.getEventTime();
				completePrev = false;
			} else {
				completePrev = true;
			}
		} else {
			completePrev = false;
		}

		if (cnt > pointers.length) {
			ds.pointers = pointers = Arrays.copyOf(pointers, cnt);
			for (int i = 0; i < cnt; i++) {
				if (pointers[i] == null) pointers[i] = new Pointer();
			}
		}

		var downTime = e.getDownTime();
		var eventTime = e.getEventTime();
		int idx;

		if ((action == ACTION_POINTER_DOWN) || (action == ACTION_POINTER_UP)) {
			action = (action == ACTION_POINTER_DOWN) ? ACTION_DOWN : ACTION_UP;
			idx = e.getActionIndex();
			cnt = idx + 1;
		} else {
			idx = 0;
		}
		for (; idx < cnt; idx++) {
			var x = e.getX(idx);
			var y = e.getY(idx);
			if ((x < 0f) || (y < 0f)) continue;
			var p = pointers[idx];
			if (!ds.buildGesture(p, downTime, eventTime, action, x, y, completePrev)) return false;
		}

		return (ds.gb == null) || ds.dispatch();
	}

	static boolean dispatchMotionEvent(long downTime, long eventTime, int action, float x, float y) {
		var ds = instance;
		if (ds == null) return false;
		if ((x < 0f) || (y < 0f)) return true;
		var p = instance.pointers[0];
		return ds.buildGesture(p, downTime, eventTime, action, x, y, false) && ds.dispatch();
	}

	private boolean buildGesture(Pointer p, long downTime, long eventTime, int action, float x,
															 float y, boolean completePrev) {
		switch (action) {
			case ACTION_DOWN -> {
				p.x = x;
				p.y = y;
				p.time = eventTime;
				path.reset();
				path.moveTo(x, y);
				var dur = Math.max(1L, Math.min(eventTime - downTime, getMaxGestureDuration()));
				p.sd = new StrokeDescription(path, 0L, dur, true);
				addStroke(p.sd);
			}
			case ACTION_UP -> {
				if (p.sd == null) return true;
				path.reset();
				path.moveTo(x, y);
				var dur = Math.max(1L, Math.min(eventTime - p.time, getMaxGestureDuration()));
				var sd = p.sd.continueStroke(path, 0L, dur, false);
				p.sd = null;
				addStroke(sd);
			}
			case ACTION_MOVE -> {
				path.reset();
				path.moveTo(p.x, p.y);
				path.lineTo(x, y);
				var dur = Math.max(1L, Math.min(eventTime - p.time, getMaxGestureDuration()));
				p.x = x;
				p.y = y;
				p.time = eventTime;
				StrokeDescription sd;
				if (p.sd == null) {
					p.sd = sd = new StrokeDescription(path, 0L, dur, true);
				} else if (completePrev) {
					sd = p.sd.continueStroke(path, 0L, dur, false);
					p.sd = null;
				} else {
					p.sd = sd = p.sd.continueStroke(path, 0L, dur, true);
				}
				addStroke(sd);
			}
			default -> {
				Log.d("Unable to dispatch event with action ", action);
				return false;
			}
		}
		return true;
	}

	private void addStroke(StrokeDescription sd) {
		if (gb == null) gb = new GestureDescription.Builder();
		gb.addStroke(sd);
	}

	private boolean dispatch() {
		var g = gb.build();
		gb = null;
		return dispatchGesture(g, null, null);
	}

	@Override
	public void onCreate() {
		super.onCreate();
		instance = this;
		if (VERSION.SDK_INT < VERSION_CODES.TIRAMISU) return;
		windowIds.clear();
		windowIds.addAll(listWindows());
	}

	@Override
	protected void onServiceConnected() {
		super.onServiceConnected();
		AdbPairing.addListener(pairingListener);
		onPairingStateChanged();
	}

	@Override
	public void onDestroy() {
		AdbPairing.removeListener(pairingListener);
		handler.removeCallbacksAndMessages(null);
		super.onDestroy();
		instance = null;
	}

	@Override
	public void onAccessibilityEvent(AccessibilityEvent event) {
		var type = event.getEventType();
		if ((VERSION.SDK_INT >= VERSION_CODES.TIRAMISU) && (type == TYPE_WINDOWS_CHANGED)) {
			if (event.getDisplayId() != DEFAULT_DISPLAY) return;
			var change = event.getWindowChanges();
			if (change == WINDOWS_CHANGE_ADDED) windowIds.add(event.getWindowId());
			else if (change == WINDOWS_CHANGE_REMOVED) windowIds.remove(event.getWindowId());
			return;
		}
		if (watchingPairing && ((type == TYPE_WINDOW_STATE_CHANGED) || (type == TYPE_WINDOW_CONTENT_CHANGED))
				&& PairingCodeReader.isSettingsPackage(event.getPackageName())) {
			scheduleCodeRead();
		}
		if (type != TYPE_WINDOW_STATE_CHANGED) return;
		if (clickOnButton == null) return;
		Log.i("Window state event received"); // not the event: its text could carry a pairing code
		var root = getRootInActiveWindow();
		if (root == null) return;
		Log.i("Finding button by text: ", clickOnButton);
		var btn = root.findAccessibilityNodeInfosByText(clickOnButton);
		if (btn.isEmpty()) {
			Log.i("Button not found. Trying to find by id: android:id/button1.");
			btn = root.findAccessibilityNodeInfosByViewId("android:id/button1");
			if (btn.isEmpty()) {
				Log.i("Button not found.");
				return;
			}
		}
		Log.i("Button '", btn.get(0).getText(), "' found. Performing click.");
		btn.get(0).performAction(AccessibilityNodeInfo.ACTION_CLICK);
	}


	@Override
	public void onInterrupt() {
	}

	/** The pairing notification is out: the code is expected (the same states AdbPairing asks the code in). */
	private static boolean pairingWaitsForCode() {
		var s = AdbPairing.state();
		return (s == AdbPairing.State.WAITING) || (s == AdbPairing.State.WRONG_CODE)
				|| (s == AdbPairing.State.FAILED) || (s == AdbPairing.State.NOTIFICATIONS_OFF);
	}

	/** Any pairing step (a new attempt, a wrong code) starts the watch time again. Main thread. */
	private void onPairingStateChanged() {
		var s = AdbPairing.state();
		if ((s == AdbPairing.State.IDLE) || (s == AdbPairing.State.DONE)) submittedCode = null; // a new pairing, any code
		handler.removeCallbacks(expirePairingWatch);
		boolean on = pairingWaitsForCode();
		if (on) handler.postDelayed(expirePairingWatch, PAIRING_WATCH_MS);
		setPairingWatch(on);
	}

	/**
	 * Content changes of every app are subscribed only while a pairing waits for its code (and for at most
	 * PAIRING_WATCH_MS after its last step): the system pairing window fills the code in after it opens, so its window
	 * state change may come before the code. Otherwise the service gets only the window events of accessibility.xml.
	 */
	private void setPairingWatch(boolean on) {
		if (on == watchingPairing) return;
		watchingPairing = on;
		handler.removeCallbacks(readCode);
		readPending = false;
		var info = getServiceInfo();
		if (info != null) {
			info.eventTypes = on ? (info.eventTypes | TYPE_WINDOW_CONTENT_CHANGED)
					: (info.eventTypes & ~TYPE_WINDOW_CONTENT_CHANGED);
			setServiceInfo(info);
		}
		Log.i(on ? "Watching the pairing window for its code" : "Stopped watching the pairing window");
		if (on) scheduleCodeRead(); // the pairing window may be open already
	}

	/** Reads the pairing window at most once per CODE_READ_INTERVAL_MS; a skipped event is read at the end of it. */
	private void scheduleCodeRead() {
		if (readPending) return;
		long at = lastCodeRead + CODE_READ_INTERVAL_MS;
		if (SystemClock.uptimeMillis() >= at) {
			readCode.run();
		} else {
			readPending = true;
			handler.postAtTime(readCode, at);
		}
	}

	private void readPairingCode() {
		readPending = false;
		lastCodeRead = SystemClock.uptimeMillis();
		if (!watchingPairing) return;
		String code = null;
		try {
			for (var root : settingsRoots()) {
				code = PairingCodeReader.find(collectNodes(root));
				if (code != null) break;
			}
		} catch (RuntimeException ex) { // a window that went away while being read
			Log.d(ex, "Cannot read the pairing window");
			return;
		}
		if (code == null) return;
		// Once per code; only its hash stays in memory, the code itself is never logged or kept
		int h = code.hashCode();
		if ((submittedCode != null) && (submittedCode == h)) return;
		submittedCode = h;
		Log.i("Pairing code found in the pairing window, submitting it");
		AdbPairing.submitCode(getApplicationContext(), code);
	}

	/**
	 * The Settings windows of the phone screen, the active one first: the pairing dialog is usually active, but not
	 * beside another app on a split screen. Only the root node of other apps' windows is looked at (for its package).
	 */
	private List<AccessibilityNodeInfo> settingsRoots() {
		var roots = new ArrayList<AccessibilityNodeInfo>(2);
		var active = getRootInActiveWindow();
		if ((active != null) && isSystemSettings(active.getPackageName())) roots.add(active);
		for (var w : getWindows()) {
			if ((w.getType() != TYPE_APPLICATION) || w.isActive()) continue;
			if ((VERSION.SDK_INT >= VERSION_CODES.R) && (w.getDisplayId() != DEFAULT_DISPLAY)) continue;
			var r = w.getRoot();
			if ((r != null) && isSystemSettings(r.getPackageName())) roots.add(r);
		}
		return roots;
	}

	/** One of the Settings package names, installed as a system app (not an app that took the name). */
	private boolean isSystemSettings(@Nullable CharSequence pkg) {
		return PairingCodeReader.isSystemSettingsPackage(pkg, this::isSystemApp);
	}

	/** Cached per package for the life of the service; main thread only. */
	private boolean isSystemApp(String pkg) {
		Boolean cached = systemApps.get(pkg);
		if (cached != null) return cached;
		boolean system;
		try {
			var ai = getPackageManager().getApplicationInfo(pkg, 0);
			system = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
		} catch (PackageManager.NameNotFoundException | RuntimeException ex) {
			system = false;
		}
		systemApps.put(pkg, system);
		if (!system) Log.w("A window of ", pkg, " is not from a system app: its pairing code is ignored");
		return system;
	}

	/**
	 * Texts, descriptions and view ids of the window; an empty list for a window too big to be the dialog. The limit
	 * counts every node taken or queued, checked before the children of a node are read, so a huge window costs at most
	 * MAX_NODES getChild() calls.
	 */
	private static List<PairingCodeReader.Node> collectNodes(AccessibilityNodeInfo root) {
		var nodes = new ArrayList<PairingCodeReader.Node>();
		var queue = new ArrayDeque<AccessibilityNodeInfo>();
		queue.add(root);
		int seen = 1; // visited plus queued
		while (!queue.isEmpty()) {
			var n = queue.poll();
			var id = n.getViewIdResourceName();
			var text = n.getText();
			var desc = n.getContentDescription();
			if ((text != null) || (id != null)) nodes.add(new PairingCodeReader.Node(id, text));
			if (desc != null) nodes.add(new PairingCodeReader.Node(id, desc));
			int cnt = n.getChildCount();
			if ((cnt < 0) || (cnt > PairingCodeReader.MAX_NODES - seen)) return Collections.emptyList();
			seen += cnt;
			for (int i = 0; i < cnt; i++) {
				var c = n.getChild(i);
				if (c != null) queue.add(c);
			}
		}
		return nodes;
	}

	private List<Integer> listWindows() {
		var windows = getWindows();
		var ids = new ArrayList<Integer>(windows.size());
		for (var w : getWindows()) {
			if ((VERSION.SDK_INT >= VERSION_CODES.R) && (w.getDisplayId() != DEFAULT_DISPLAY)) continue;
			var type = w.getType();
			if ((type == TYPE_APPLICATION) || (type == TYPE_INPUT_METHOD)) ids.add(w.getId());
		}
		return ids;
	}

	private static final class Pointer {
		float x;
		float y;
		long time;
		StrokeDescription sd;
	}
}
