package me.app.fermatax.auto.carapps.server;

import android.content.pm.ApplicationInfo;
import android.content.pm.ProviderInfo;
import android.graphics.PixelFormat;
import android.media.ImageReader;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import me.app.fermatax.auto.carapps.ICarDisplayServer;
import me.app.fermatax.auto.carapps.ServerCommand;
import me.app.fermatax.auto.carapps.VirtualDisplayFlags;

/**
 * Entry point for the CarDisplayServer process invoked via app_process.
 */
@SuppressWarnings("deprecation")
public class Main {

	public static void main(String[] args) {
		if (args.length > 0 && "--selftest".equals(args[0])) {
			runSelftest();
			return;
		}

		if (args.length < 3) {
			System.err.println("Usage: app_process / me.app.fermatax.auto.carapps.server.Main <appUid> <versionCode> <appPackage> [persist [respawn]] | --selftest");
			System.exit(1);
			return;
		}

		CarDisplayServerImpl server = null;
		try {
			int appUid = Integer.parseInt(args[0]);
			int versionCode = Integer.parseInt(args[1]);
			String appPackage = args[2];

			if (Looper.myLooper() == null) {
				Looper.prepareMainLooper();
			}

			ServerLifecycle.killStale(Process.myPid());
			Hidden.init();

			Runtime.getRuntime().addShutdownHook(new Thread(Hidden::restorePanelIfForcedOff));

			server = new CarDisplayServerImpl(appUid, versionCode, appPackage, persists(args));
			System.out.println("SERVER_READY uid=" + appUid + " version=" + versionCode + " pkg=" + appPackage);
			// stdout goes to /dev/null when the app starts it: logcat is where a test phone shows who runs it
			android.util.Log.i("CarDisplayServer", "started as uid " + Process.myUid() + " on SDK " + Build.VERSION.SDK_INT
					+ ", version " + versionCode + ", caps 0x" + Integer.toHexString(server.capabilities()));

			// before the handoff: a stop the app writes during it (it is turned off) must be newer than the baseline
			AppPing ping = persists(args) ? new AppPing(AppPing.fileFor(appUid, appPackage)) : null;
			try {
				handoffBinderToApp(appPackage, appUid, server);
			} catch (Throwable t) {
				t.printStackTrace();
				android.util.Log.e("CarDisplayServer", "binder handoff to " + appPackage + " failed", t);
				System.err.println("ERROR: Binder handoff failed via getContentProviderExternal");
				// A respawned server has no app waiting for it and nothing that could start another one without Wi-Fi
				// (the app may still be settling after its update): it stays and hands over at the app's next ping.
				if (!respawned(args)) System.exit(3);
			}
			if (ping != null) watchAppPing(ping, appPackage, appUid, server);
			watchOwnApk(server, appUid, appPackage, persists(args));

			Looper.loop();
		} catch (Throwable t) {
			t.printStackTrace();
			android.util.Log.e("CarDisplayServer", "server failed", t);
			if (server != null) {
				try {
					server.releaseInternal();
				} catch (Throwable ignored) {
				}
			}
			System.exit(2);
		}
	}

	private static final long APK_CHECK_MS = 10_000;

	/**
	 * An app update removes the APK this process was loaded from (a new /data/app/~~… folder), but a debug build
	 * keeps its version code, so the app would adopt this old server and its old code. The server ends instead,
	 * and the app starts one from the new APK (2026-12-09: a server from 16:03 ran all evening's builds).
	 * <p>
	 * An ADB-started ("persist") server first starts its successor from the new APK: the app needs wireless debugging,
	 * so Wi-Fi, to start one, and in a car on a cable there is none (2026-12-10: "helper FAILED (no_wifi)" after an
	 * update). A root-started one just ends: the app starts the next one with su at any time.
	 */
	private static void watchOwnApk(CarDisplayServerImpl server, int appUid, String appPackage, boolean persist) {
		String cp = System.getProperty("java.class.path");
		if (cp == null || cp.isEmpty()) return;
		java.io.File apk = new java.io.File(cp.split(":")[0]);
		if (!apk.exists()) return; // can't see it from here: nothing to compare with
		Thread t = new Thread(() -> {
			while (true) {
				try {
					Thread.sleep(APK_CHECK_MS);
				} catch (InterruptedException e) {
					// a ping of the app asks to look now (watchAppPing)
				}
				if (apk.exists()) continue;
				ServerLifecycle.Installed next = null;
				if (persist) {
					android.util.Log.i("CarDisplayServer", "app updated: this server's APK is gone, waiting for the new one");
					next = awaitInstalled(appPackage, appUid, apk.getPath());
					if (next == null) {
						android.util.Log.w("CarDisplayServer", "respawn failed: " + appPackage + " is not installed again after "
								+ (RESPAWN_WAIT_MS / 1000) + " s (uninstalled?), exiting");
					}
				} else {
					android.util.Log.i("CarDisplayServer", "app updated: this server's APK is gone, exiting");
				}
				ServerLifecycle.Installed successor = next;
				// On the main looper, like every other release; the shutdown hook restores the panel.
				new android.os.Handler(Looper.getMainLooper()).post(() -> {
					// Released first: the successor's killStale ends this process with SIGKILL as soon as it is up (it is
					// a child of init, so this one is no ancestor it spares), and then nothing would free the display.
					try {
						server.releaseInternal();
					} catch (Throwable ignored) {
					}
					if (successor != null) respawn(successor, appPackage);
					// Not waiting for the successor to be up: its killStale would get here first, and a SIGKILL skips the
					// shutdown hook that restores the panel.
					System.exit(0);
				});
				return;
			}
		}, "fermatax-apk-watch");
		t.setDaemon(true);
		ownApk = apk;
		apkWatch = t;
		t.start();
	}

	private static final long RESPAWN_WAIT_MS = 60_000;
	private static final long RESPAWN_POLL_MS = 1000;
	private static volatile java.io.File ownApk;
	private static volatile Thread apkWatch;

	/**
	 * Polls the package manager until the app is installed again at another path: the old folder is removed at the end
	 * of an update, so normally the first look has it. Null when it does not come back (uninstalled).
	 */
	private static ServerLifecycle.Installed awaitInstalled(String pkg, int appUid, String oldApk) {
		String user = String.valueOf(appUid / 100000);
		long end = SystemClock.uptimeMillis() + RESPAWN_WAIT_MS;
		while (true) {
			Thread.interrupted(); // a ping's wake-up must not cut the commands below short
			ServerLifecycle.Installed i = ServerLifecycle.parseInstalled(shell("pm", "path", "--user", user, pkg),
					shell("pm", "list", "packages", "-U", "--show-versioncode", "--user", user, pkg), pkg, appUid);
			if ((i != null) && !i.apkPath.equals(oldApk) && new java.io.File(i.apkPath).exists()) return i;
			if (SystemClock.uptimeMillis() >= end) return null;
			SystemClock.sleep(RESPAWN_POLL_MS);
		}
	}

	/** Output of a short command; empty when it fails or hangs. */
	private static String shell(String... cmd) {
		java.lang.Process p = null;
		try {
			p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
			if (!p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) return "";
			StringBuilder out = new StringBuilder();
			try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()))) {
				for (String line; (line = r.readLine()) != null; ) out.append(line).append('\n');
			}
			return out.toString();
		} catch (Exception e) {
			return "";
		} finally {
			if (p != null) p.destroy();
		}
	}

	/** Starts the server of the new APK; this one exits right after (see watchOwnApk). */
	private static void respawn(ServerLifecycle.Installed next, String appPackage) {
		android.util.Log.i("CarDisplayServer", "apk replaced, respawning " + next.versionCode + " from " + next.apkPath);
		try {
			java.lang.Process p = new ProcessBuilder("sh", "-c",
					ServerCommand.buildForRespawn(next.apkPath, next.uid, next.versionCode, appPackage))
					.redirectErrorStream(true).start();
			// the sh only backgrounds the server and ends
			if (!p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
				android.util.Log.w("CarDisplayServer", "respawn failed: the launching shell did not end");
			} else if (p.exitValue() != 0) {
				android.util.Log.w("CarDisplayServer", "respawn failed: the launching shell exited with " + p.exitValue());
			} else {
				android.util.Log.i("CarDisplayServer", "successor started (version " + next.versionCode + ", uid " + next.uid + ")");
			}
		} catch (Throwable t) {
			android.util.Log.e("CarDisplayServer", "respawn failed", t);
		}
	}

	/** The ADB channel adds "persist": the server must not idle-exit, see CarDisplayServerImpl. */
	static boolean persists(String[] args) {
		return (args.length > 3) && ServerCommand.ARG_PERSIST.equals(args[3]);
	}

	/** Started by the server of the previous APK (ServerCommand.buildForRespawn), not by the app. */
	static boolean respawned(String[] args) {
		return persists(args) && (args.length > 4) && ServerCommand.ARG_RESPAWN.equals(args[4]);
	}

	/**
	 * The app asks again after its process was restarted (AppPing); a failed handoff then is only logged. The stop file
	 * (Phone Apps turned off) frees the display and ends the server; the shutdown hook restores the panel.
	 */
	private static void watchAppPing(AppPing ping, String appPackage, int appUid, CarDisplayServerImpl server) {
		ping.watch(new android.os.Handler(Looper.getMainLooper()), () -> {
			java.io.File apk = ownApk;
			if ((apk != null) && !apk.exists()) {
				// The updated app must not get this old code (it would adopt it, or refuse its version and find no Wi-Fi
				// to start another): the watch is woken to respawn now, and the successor hands its binder over itself.
				Thread w = apkWatch;
				if (w != null) w.interrupt();
				return;
			}
			try {
				handoffBinderToApp(appPackage, appUid, server);
			} catch (StaleAppException e) {
				// not answered: the app's wait for this server ends in one normal start, whose killStale would end it anyway
				android.util.Log.i("CarDisplayServer", "app reinstalled, exiting: " + e.getMessage());
				server.releaseInternal();
				System.exit(0);
			} catch (Throwable t) {
				android.util.Log.e("CarDisplayServer", "binder handoff to " + appPackage + " on its ping failed", t);
			}
		}, () -> {
			android.util.Log.i("CarDisplayServer", "Phone Apps was turned off: exiting");
			try {
				server.releaseInternal();
			} catch (Throwable t) {
				android.util.Log.e("CarDisplayServer", "release before exit failed", t);
			}
			System.exit(0);
		});
	}

	/** Throws on any failure: at the start it ends the server, on a ping it is only logged. */
	private static void handoffBinderToApp(String appPackage, int appUid, IBinder serverBinder) throws Exception {
		String authority = appPackage + ".cardisplay";
		int userId = appUid / 100000;
		IBinder token = new Binder();

		Class<?> amClass = Class.forName("android.app.ActivityManager");
		Method getServiceMethod;
		try {
			getServiceMethod = amClass.getMethod("getService");
		} catch (NoSuchMethodException e) {
			getServiceMethod = Class.forName("android.app.ActivityManagerNative").getMethod("getDefault");
		}
		Object am = getServiceMethod.invoke(null);
		if (am == null) {
			throw new IllegalStateException("ActivityManager service is null");
		}

		Method getContentProviderExternalMethod = null;
		for (Method m : am.getClass().getMethods()) {
			if ("getContentProviderExternal".equals(m.getName())) {
				getContentProviderExternalMethod = m;
				break;
			}
		}

		if (getContentProviderExternalMethod == null) {
			throw new IllegalStateException("getContentProviderExternal method not found");
		}

		Object holder;
		if (getContentProviderExternalMethod.getParameterCount() == 4) {
			holder = getContentProviderExternalMethod.invoke(am, authority, userId, token, null);
		} else {
			holder = getContentProviderExternalMethod.invoke(am, authority, userId, token);
		}

		if (holder == null) {
			throw new IllegalStateException("getContentProviderExternal returned null for authority " + authority);
		}
		if (isOtherApp(appUid, holder)) {
			try {
				am.getClass().getMethod("removeContentProviderExternal", String.class, IBinder.class).invoke(am, authority, token);
			} catch (Throwable ignored) {
			}
			throw new StaleAppException(appPackage + " no longer has uid " + appUid);
		}

		Field providerField = holder.getClass().getDeclaredField("provider");
		providerField.setAccessible(true);
		Object provider = providerField.get(holder);
		if (provider == null) {
			throw new IllegalStateException("provider is null in ContentProviderHolder");
		}

		Bundle extras = new Bundle();
		extras.putBinder("binder", serverBinder);

		Method callMethod = null;
		for (Method m : provider.getClass().getMethods()) {
			if (!"call".equals(m.getName())) continue;
			Class<?>[] types = m.getParameterTypes();
			if (Build.VERSION.SDK_INT >= 31 && types.length > 0 && types[0].getName().contains("AttributionSource")) {
				callMethod = m;
				break;
			}
			if (types.length >= 3) {
				callMethod = m;
			}
		}

		if (callMethod == null) {
			throw new IllegalStateException("call method not found on IContentProvider");
		}

		Class<?>[] pTypes = callMethod.getParameterTypes();
		Bundle result = null;
		if (pTypes.length == 5 && pTypes[0].getName().contains("AttributionSource")) {
			Object attrSource = null;
			if (Build.VERSION.SDK_INT >= 31) {
				attrSource = new android.content.AttributionSource.Builder(Process.myUid()).build();
			}
			result = (Bundle) callMethod.invoke(provider, attrSource, authority, "attach", null, extras);
		} else if (pTypes.length == 6) {
			result = (Bundle) callMethod.invoke(provider, appPackage, null, authority, "attach", null, extras);
		} else if (pTypes.length == 5) {
			result = (Bundle) callMethod.invoke(provider, appPackage, authority, "attach", null, extras);
		} else if (pTypes.length == 4) {
			result = (Bundle) callMethod.invoke(provider, appPackage, "attach", null, extras);
		} else if (pTypes.length == 3) {
			result = (Bundle) callMethod.invoke(provider, "attach", null, extras);
		}

		System.out.println("BINDER_HANDOFF_SUCCESS authority=" + authority + " ok=" + (result != null && result.getBoolean("ok")));

		try {
			Method removeMethod = am.getClass().getMethod("removeContentProviderExternal", String.class, IBinder.class);
			removeMethod.invoke(am, authority, token);
		} catch (Throwable ignored) {
		}
	}

	/** True when the app now has another uid (reinstalled): this server's caller check refuses all of its calls. */
	static boolean isOtherApp(int appUid, Object holder) {
		try {
			Object info = holder.getClass().getField("info").get(holder);
			ApplicationInfo app = (info instanceof ProviderInfo) ? ((ProviderInfo) info).applicationInfo : null;
			return (app != null) && (app.uid != appUid);
		} catch (Throwable t) {
			return false; // unknown: hand over as before
		}
	}

	/** Thrown by the handoff when the app was reinstalled: the server must make way for a new start. */
	static final class StaleAppException extends Exception {
		StaleAppException(String msg) {
			super(msg);
		}
	}

	private static void runSelftest() {
		try {
			if (Looper.myLooper() == null) {
				Looper.prepareMainLooper();
			}

			Hidden.init();
			CarDisplayServerImpl server = new CarDisplayServerImpl(android.os.Process.myUid(), 1, "me.app.fermataX.auto.debug");

			int caps = server.capabilities();
			System.out.println("CAPABILITIES=0x" + Integer.toHexString(caps));

			ImageReader ir = ImageReader.newInstance(1280, 720, PixelFormat.RGBA_8888, 2);
			int id = server.attach(ir.getSurface(), 1280, 720, 160, new Binder());
			System.out.println("ATTACHED displayId=" + id);
			if (id < 0) throw new IllegalStateException("attach failed");

			int sdkFlags = VirtualDisplayFlags.forSdk(Build.VERSION.SDK_INT);
			System.out.println("DISPLAY_FLAGS=0x" + Integer.toHexString(sdkFlags));
			android.view.Display created = Hidden.getDisplayManager().getDisplay(id);
			System.out.println("REPORTED_DISPLAY_FLAGS=0x" + (created == null ? "null" : Integer.toHexString(created.getFlags())));
			int capsAfter = server.capabilities();
			System.out.println("CAPABILITIES_AFTER_ATTACH=0x" + Integer.toHexString(capsAfter));
			System.out.println("HAS_CAP_TASKS=" + ((capsAfter & ICarDisplayServer.CAP_TASKS) != 0));
			System.out.println("HAS_CAP_FOCUS=" + ((capsAfter & ICarDisplayServer.CAP_FOCUS) != 0));
			System.out.println("INJECT_SELFTEST=" + ((capsAfter & ICarDisplayServer.CAP_INJECT) != 0));

			// Verify display in dumpsys
			boolean dumpsysConfirmed = false;
			try {
				java.io.BufferedReader reader = new java.io.BufferedReader(
						new java.io.InputStreamReader(Runtime.getRuntime().exec(new String[]{"dumpsys", "display"}).getInputStream()));
				String line;
				while ((line = reader.readLine()) != null) {
					if (line.contains("fermatax-car") && line.contains("FLAG_TRUSTED")) {
						dumpsysConfirmed = true;
						break;
					}
				}
				reader.close();
			} catch (Throwable t) {
				dumpsysConfirmed = false;
			}
			System.out.println("DUMPSYS_DISPLAY_CONFIRMED=" + dumpsysConfirmed);

			boolean imeOk = Hidden.setDisplayImePolicy(id, 0);
			System.out.println("IME_POLICY_OK=" + imeOk);

			long now = SystemClock.uptimeMillis();
			MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 640f, 360f, 0);
			server.inject(down);
			down.recycle();

			MotionEvent up = MotionEvent.obtain(now, now + 10, MotionEvent.ACTION_UP, 640f, 360f, 0);
			server.inject(up);
			up.recycle();
			System.out.println("INJECT_TOUCH_OK=true");

			server.injectKey(KeyEvent.KEYCODE_BACK);
			System.out.println("INJECT_KEY_OK=true");

			server.release();
			ir.close();
			System.out.println("RELEASE_OK=true");

			System.out.println("SELFTEST_SUCCESS displayId=" + id);
			System.exit(0);
		} catch (Throwable t) {
			t.printStackTrace();
			System.exit(1);
		}
	}
}
