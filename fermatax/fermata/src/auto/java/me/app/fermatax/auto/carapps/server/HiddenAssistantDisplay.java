package me.app.fermatax.auto.carapps.server;

import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.app.TaskInfo;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.util.Log;

import me.app.fermatax.auto.carapps.ICarDisplayServer;
import me.app.fermatax.auto.carapps.VirtualDisplayFlags;

/**
 * A small display nobody sees, for the voice assistant (Gemini Live) to run on without a window on the car or the
 * phone. Not private, so accessibility (UiAutomation) sees its windows and the shell may start activities on it; its
 * frames go to an ImageReader that drops them. Created on demand, removed with what runs on it.
 */
@SuppressWarnings("deprecation")
final class HiddenAssistantDisplay {

	private static final String TAG = "CarDisplayServer";
	static final String NAME = "fermatax-assistant";
	static final int WIDTH = 480;
	static final int HEIGHT = 854;
	static final int DPI = 160;
	private static final int MAX_TASK_REMOVALS = 8;

	private final Object lock = new Object();
	private VirtualDisplay display;
	private ImageReader reader;
	private HandlerThread thread;
	private PowerManager.WakeLock wakeLock;
	private volatile int displayId = -1;

	/** The plain side display's flags without PRESENTATION (no app should put a presentation on it). Public: not private. */
	static int flags(int sdk) {
		return VirtualDisplayFlags.forSdk(sdk) & ~VirtualDisplayFlags.FLAG_PRESENTATION;
	}

	boolean isActive() {
		return displayId >= 0;
	}

	int displayId() {
		return displayId;
	}

	/** The display's id, made now if there is none; -1 if it cannot be made. */
	int ensure() {
		synchronized (lock) {
			if (display != null && display.getDisplay() != null && display.getDisplay().isValid()) return displayId;
			releaseLocked();

			DisplayManager dm = Hidden.getDisplayManager();
			if (dm == null) return -1;
			try {
				thread = new HandlerThread("fermatax-assistant-frames");
				thread.start();
				reader = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 2);
				// Drop every frame at once, so the app drawing on the display never waits for a free buffer.
				reader.setOnImageAvailableListener(r -> {
					try {
						Image img = r.acquireLatestImage();
						if (img != null) img.close();
					} catch (Throwable ignored) {
					}
				}, new Handler(thread.getLooper()));

				int flags = flags(Build.VERSION.SDK_INT);
				if (!Hidden.hasCapability(ICarDisplayServer.CAP_TRUSTED)) flags = VirtualDisplayFlags.untrusted(flags);
				try {
					display = VirtualDisplays.create(dm, NAME, WIDTH, HEIGHT, DPI, reader.getSurface(), flags);
				} catch (SecurityException se) {
					// Without ADD_TRUSTED_DISPLAY, as attach() does for the side display.
					display = VirtualDisplays.create(dm, NAME, WIDTH, HEIGHT, DPI, reader.getSurface(),
							VirtualDisplayFlags.untrusted(flags));
				}
				if (display == null || display.getDisplay() == null) {
					Log.w(TAG, "Assistant display not created");
					releaseLocked();
					return -1;
				}
				int id = display.getDisplay().getDisplayId();
				Hidden.setDisplayImePolicy(id, 0); // a keyboard stays on this display (LOCAL), never on the phone
				// Its own power group must stay on (the phone's screen is off in the car), or the assistant sleeps.
				if (Hidden.getDisplayGroupId(id) != 0) wakeLock = Hidden.acquireDisplayWakeLock(id, "fermatax:assistant");
				displayId = id;
				Log.i(TAG, "Assistant display created");
				return id;
			} catch (Throwable t) {
				Log.w(TAG, "Assistant display failed: " + t.getClass().getSimpleName());
				releaseLocked();
				return -1;
			}
		}
	}

	/** Closes the apps on the display and removes it. Safe to call again or when there is none. */
	void release() {
		synchronized (lock) {
			releaseLocked();
		}
	}

	private void releaseLocked() {
		int id = displayId;
		displayId = -1;
		if (id >= 0) {
			int removed = removeTasks(id);
			Log.i(TAG, "Assistant display removed, tasks closed: " + removed);
		}
		if (wakeLock != null) {
			try {
				wakeLock.release();
			} catch (Throwable ignored) {
			}
			wakeLock = null;
		}
		if (display != null) {
			try {
				display.release(); // DESTROY_CONTENT_ON_REMOVAL: what is left is finished, never moved to the phone
			} catch (Throwable ignored) {
			}
			display = null;
		}
		if (reader != null) {
			try {
				reader.close();
			} catch (Throwable ignored) {
			}
			reader = null;
		}
		if (thread != null) {
			thread.quitSafely();
			thread = null;
		}
	}

	/** Removes the tasks on the display, top first; stops when a task stays or is not surely on this display. */
	@SuppressLint("NewApi") // the server only runs on Android 11+ (CarAppsFeature.visible)
	private static int removeTasks(int id) {
		int removed = 0;
		int last = -1;
		for (int i = 0; i < MAX_TASK_REMOVALS; i++) {
			ActivityManager.RunningTaskInfo t = Hidden.getTopTask(id);
			if (t == null || t.taskId == last || !onDisplay(t, id)) break;
			last = t.taskId;
			if (!Hidden.removeTask(t.taskId)) break;
			removed++;
		}
		return removed;
	}

	/** Never remove a task of the phone's screen: only one that reports this display. */
	private static boolean onDisplay(ActivityManager.RunningTaskInfo t, int id) {
		try {
			return TaskInfo.class.getField("displayId").getInt(t) == id;
		} catch (Throwable e) {
			return false;
		}
	}
}
