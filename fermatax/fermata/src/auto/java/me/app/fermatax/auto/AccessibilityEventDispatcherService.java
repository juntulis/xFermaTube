package me.app.fermatax.auto;

import static android.view.Display.DEFAULT_DISPLAY;
import static android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;
import static android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
import static android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION;

import android.accessibilityservice.AccessibilityService;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build.VERSION;
import android.os.Build.VERSION_CODES;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import androidx.annotation.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import me.aap.utils.log.Log;
import me.app.fermatax.auto.carapps.adb.AdbPairing;
import me.app.fermatax.auto.carapps.adb.PairingCodeReader;

/**
 * Reads the Wireless debugging pairing code from the system Settings window while Phone Apps is being paired, and
 * nothing else. FermataX used it to touch the phone's screen in its mirror mode (gestures, Back, Home, a click on a
 * dialog's button): that went with the mirror mode (2026-12-12) and the service no longer asks for the right to
 * perform gestures. The name stays: the phone remembers the enabled service by it.
 */
public class AccessibilityEventDispatcherService extends AccessibilityService {
	// All of it on the main thread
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
	}

	@Override
	public void onAccessibilityEvent(AccessibilityEvent event) {
		if (!watchingPairing) return;
		var type = event.getEventType();
		if (((type == TYPE_WINDOW_STATE_CHANGED) || (type == TYPE_WINDOW_CONTENT_CHANGED))
				&& PairingCodeReader.isSettingsPackage(event.getPackageName())) {
			scheduleCodeRead();
		}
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
	 * state change may come before the code. Otherwise the service gets only the window event of accessibility.xml.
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
}
