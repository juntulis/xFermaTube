package me.app.fermatax.auto.carapps.server;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Keeps a single CarDisplayServer alive: stale instances are killed (idle exit: IdleExitPolicy). */
final class ServerLifecycle {
	private static final String MARKER = "carapps.server.Main";

	private ServerLifecycle() {
	}

	/**
	 * PIDs whose command line is a CarDisplayServer, other than {@code self} and its ancestors: over ADB the launching
	 * {@code sh -c "... app_process ... Main"} carries the same markers, and killing it hangs the server up.
	 */
	static List<Integer> stalePids(Map<Integer, String> cmdlines, Map<Integer, Integer> parents, int self) {
		Set<Integer> keep = new HashSet<>();
		for (Integer pid = self; pid != null && pid > 0 && keep.add(pid); pid = parents.get(pid)) {
			// walks self, parent, grandparent...; keep.add stops a cycle in a torn /proc read
		}
		List<Integer> res = new ArrayList<>();
		for (Map.Entry<Integer, String> e : cmdlines.entrySet()) {
			if (!keep.contains(e.getKey()) && e.getValue() != null && e.getValue().contains(MARKER)
					&& e.getValue().contains("app_process")) {
				res.add(e.getKey());
			}
		}
		return res;
	}

	static Map<Integer, String> readCmdlines() {
		Map<Integer, String> res = new HashMap<>();
		File[] dirs = new File("/proc").listFiles();
		if (dirs == null) return res;
		for (File d : dirs) {
			try {
				int pid = Integer.parseInt(d.getName());
				res.put(pid, new String(Files.readAllBytes(new File(d, "cmdline").toPath())).replace('\0', ' '));
			} catch (Exception ignored) {
				// not a pid dir, or the process exited meanwhile
			}
		}
		return res;
	}

	/** PPid of every process, read from /proc/PID/status. */
	static Map<Integer, Integer> readParents() {
		Map<Integer, Integer> res = new HashMap<>();
		File[] dirs = new File("/proc").listFiles();
		if (dirs == null) return res;
		for (File d : dirs) {
			try {
				int pid = Integer.parseInt(d.getName());
				for (String line : Files.readAllLines(new File(d, "status").toPath())) {
					if (line.startsWith("PPid:")) res.put(pid, Integer.parseInt(line.substring(5).trim()));
				}
			} catch (Exception ignored) {
				// not a pid dir, or the process exited meanwhile
			}
		}
		return res;
	}

	static void killStale(int self) {
		for (int pid : stalePids(readCmdlines(), readParents(), self)) android.os.Process.killProcess(pid);
	}

	/** What the package manager reports of the app after an update: where the next server is loaded from. */
	static final class Installed {
		final String apkPath;
		final int versionCode;
		final int uid;

		Installed(String apkPath, int versionCode, int uid) {
			this.apkPath = apkPath;
			this.versionCode = versionCode;
			this.uid = uid;
		}
	}

	/**
	 * From {@code pm path PKG} ("package:/data/app/~~x/PKG-y/base.apk", then its splits) and
	 * {@code pm list packages -U --show-versioncode PKG} ("package:PKG versionCode:331 uid:10512"; the filter is a
	 * substring, so other packages may be listed too). Null while the package is not installed or its version is not
	 * told; a missing uid (an old pm) is the one the server already serves.
	 */
	static Installed parseInstalled(String pmPath, String pmList, String pkg, int knownUid) {
		String apk = parseApkPath(pmPath);
		if (apk == null) return null;
		for (String line : lines(pmList)) {
			String[] words = line.split("\\s+");
			if (!words[0].equals("package:" + pkg)) continue;
			int version = -1;
			int uid = knownUid;
			for (String w : words) {
				if (w.startsWith("versionCode:")) version = number(w.substring(12), -1);
				else if (w.startsWith("uid:")) uid = number(w.substring(4).split(",")[0], knownUid);
			}
			return (version < 0) ? null : new Installed(apk, version, uid);
		}
		return null;
	}

	/** The base APK of the {@code pm path} output: the server's classes are in it, not in a split. */
	static String parseApkPath(String pmPath) {
		String first = null;
		for (String line : lines(pmPath)) {
			if (!line.startsWith("package:/")) continue;
			String path = line.substring(8);
			if (path.endsWith("/base.apk")) return path;
			if (first == null) first = path;
		}
		return first;
	}

	private static String[] lines(String out) {
		if (out == null) return new String[0];
		String[] lines = out.split("\n");
		for (int i = 0; i < lines.length; i++) lines[i] = lines[i].trim();
		return lines;
	}

	private static int number(String s, int fallback) {
		try {
			return Integer.parseInt(s.trim());
		} catch (NumberFormatException e) {
			return fallback;
		}
	}
}
