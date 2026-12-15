package me.app.fermatax.auto.carapps;

/**
 * Builds the shell command to launch the CarDisplayServer process via su / app_process.
 */
public final class ServerCommand {

	private static final String MAIN_CLASS = "me.app.fermatax.auto.carapps.server.Main";
	/** 4th argument: the server must not idle-exit (nothing can start it again without Wi-Fi). */
	public static final String ARG_PERSIST = "persist";
	/** 5th argument: started by the server of the replaced APK, not by the app (see buildForRespawn). */
	public static final String ARG_RESPAWN = "respawn";

	private ServerCommand() {
	}

	/** The one source of the launch line; {@code tail} is the mode arguments and the redirections. */
	private static String launch(String apkPath, int appUid, int versionCode, String pkg, String tail) {
		String escapedPath = apkPath.replace("'", "'\\''");
		return "CLASSPATH='" + escapedPath + "' nohup app_process / "
				+ MAIN_CLASS + " " + appUid + " " + versionCode + " " + pkg + tail;
	}

	public static String build(String apkPath, int appUid, int versionCode, String pkg) {
		return launch(apkPath, appUid, versionCode, pkg, " >/dev/null 2>&1 &");
	}

	/**
	 * Over wireless ADB a server backgrounded with & dies when the shell command ends, even with nohup or setsid
	 * (measured). In the foreground it is reparented to init and outlives the session, so the session just closes.
	 * That session is a PTY: its hangup sends SIGHUP, which nohup makes the server ignore (measured: it killed it).
	 * "persist": without Wi-Fi nothing can start it again, so it must not idle-exit after a car session.
	 */
	public static String buildForAdb(String apkPath, int appUid, int versionCode, String pkg) {
		return launch(apkPath, appUid, versionCode, pkg, " " + ARG_PERSIST + " >/dev/null 2>&1");
	}

	/**
	 * Run with {@code sh -c} by an ADB-started server whose APK was replaced by an app update: without Wi-Fi the app
	 * cannot start the next one, the server (shell uid) can. No ADB session is involved here, so it is backgrounded:
	 * the sh ends at once and the successor is a child of init, not of the old server. Its stdin is the old server's
	 * pipe otherwise, hence /dev/null.
	 */
	public static String buildForRespawn(String apkPath, int appUid, int versionCode, String pkg) {
		return launch(apkPath, appUid, versionCode, pkg,
				" " + ARG_PERSIST + " " + ARG_RESPAWN + " >/dev/null 2>&1 </dev/null &");
	}

	/**
	 * Runs the server as shell, the only uid that can create a VirtualDevice; plain root if su cannot switch.
	 * Before Android 13 shell has no ADD_TRUSTED_DISPLAY, and apps opened on an untrusted display land on the phone;
	 * root has no package name there, which createVirtualDisplay refuses. So it runs as system.
	 * Why su refused goes to logcat: nothing reads the root shell's output.
	 */
	public static String buildForRoot(String apkPath, int appUid, int versionCode, String pkg, int sdk) {
		String cmd = build(apkPath, appUid, versionCode, pkg);
		int uid = (sdk < 33) ? CallerPolicy.UID_SYSTEM : CallerPolicy.UID_SHELL;
		return "e=$(su " + uid + " -c '" + cmd.replace("'", "'\\''") + "' 2>&1) || { log -t CarDisplayServer \"su "
				+ uid + " failed: $e\"; " + cmd + " }";
	}
}
