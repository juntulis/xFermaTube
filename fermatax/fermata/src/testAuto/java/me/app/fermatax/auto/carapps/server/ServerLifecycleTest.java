package me.app.fermatax.auto.carapps.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

public class ServerLifecycleTest {
	private static final String SERVER = "app_process / me.app.fermatax.auto.carapps.server.Main 10512 331 pkg";

	@Test
	public void killsOnlyOtherServers() {
		List<Integer> res = ServerLifecycle.stalePids(Map.of(
				100, SERVER, 200, SERVER, 300, "com.android.chrome", 400, "sh -c something"), Map.of(), 200);
		assertEquals(List.of(100), res);
	}

	@Test
	public void nothingStaleWhenAlone() {
		assertEquals(List.of(), ServerLifecycle.stalePids(Map.of(7, SERVER), Map.of(), 7));
	}

	/** Measured over wireless ADB: the launching shell's command line holds both markers and the server killed it. */
	@Test
	public void neverKillsTheLaunchingShellOrAnyAncestor() {
		String launcher = "sh -c CLASSPATH=/data/app/base.apk app_process / me.app.fermatax.auto.carapps.server.Main 10512 331 pkg"
				+ " >/dev/null 2>&1";
		Map<Integer, String> cmdlines = new HashMap<>();
		cmdlines.put(1, "init");
		cmdlines.put(900, "/apex/com.android.adbd/bin/adbd");
		cmdlines.put(950, launcher);
		cmdlines.put(960, "/system/bin/sh -c " + launcher); // an outer wrapper holding the markers as well
		cmdlines.put(970, SERVER); // self
		cmdlines.put(500, SERVER); // a real stale server, reparented to init
		cmdlines.put(510, SERVER); // another one, still under a live process that is not an ancestor
		Map<Integer, Integer> parents = Map.of(970, 950, 950, 960, 960, 900, 900, 1, 500, 1, 510, 900);

		List<Integer> res = ServerLifecycle.stalePids(cmdlines, parents, 970);

		assertEquals(List.of(500, 510), res.stream().sorted().collect(java.util.stream.Collectors.toList()));
	}

	private static final String PKG = "me.app.fermataX.auto";

	/** The respawned server's sh has ended, so it is a child of init: the old server is no ancestor and is killed. */
	@Test
	public void aRespawnedServerEndsTheOneThatStartedIt() {
		String respawned = SERVER + " persist respawn";
		assertEquals(List.of(500), ServerLifecycle.stalePids(Map.of(1, "init", 500, SERVER + " persist", 600, respawned),
				Map.of(500, 1, 600, 1), 600));
	}

	@Test
	public void readsTheNewApkVersionAndUidAfterAnUpdate() {
		ServerLifecycle.Installed i = ServerLifecycle.parseInstalled(
				"package:/data/app/~~Zx1==/" + PKG + "-Ab2==/split_config.arm64_v8a.apk\n"
						+ "package:/data/app/~~Zx1==/" + PKG + "-Ab2==/base.apk\r\n",
				"package:" + PKG + ".debug versionCode:7 uid:10600\n"
						+ "package:" + PKG + " versionCode:332 uid:10512\n", PKG, 10512);
		assertEquals("/data/app/~~Zx1==/" + PKG + "-Ab2==/base.apk", i.apkPath);
		assertEquals(332, i.versionCode);
		assertEquals(10512, i.uid);
	}

	@Test
	public void aReinstallGivesTheSuccessorTheNewUid() {
		ServerLifecycle.Installed i = ServerLifecycle.parseInstalled("package:/data/app/a/base.apk\n",
				"package:" + PKG + " versionCode:332 uid:10777,1010777\n", PKG, 10512);
		assertEquals(10777, i.uid);
	}

	@Test
	public void aPmThatTellsNoUidKeepsTheKnownOne() {
		ServerLifecycle.Installed i = ServerLifecycle.parseInstalled("package:/data/app/a/base.apk\n",
				"package:" + PKG + " versionCode:332\n", PKG, 10512);
		assertEquals(10512, i.uid);
		assertEquals(332, i.versionCode);
	}

	@Test
	public void anUninstalledOrHalfReportedPackageIsNotInstalled() {
		String list = "package:" + PKG + " versionCode:332 uid:10512\n";
		assertNull(ServerLifecycle.parseInstalled("", list, PKG, 10512));
		assertNull(ServerLifecycle.parseInstalled(null, null, PKG, 10512));
		assertNull(ServerLifecycle.parseInstalled("Error: package not found\n", list, PKG, 10512));
		assertNull(ServerLifecycle.parseInstalled("package:/data/app/a/base.apk\n", "", PKG, 10512));
		assertNull("only another package matched the filter", ServerLifecycle.parseInstalled(
				"package:/data/app/a/base.apk\n", "package:" + PKG + ".debug versionCode:7 uid:10600\n", PKG, 10512));
		assertNull("no version", ServerLifecycle.parseInstalled("package:/data/app/a/base.apk\n",
				"package:" + PKG + "\n", PKG, 10512));
		assertNull(ServerLifecycle.parseInstalled("package:/data/app/a/base.apk\n",
				"package:" + PKG + " versionCode:x\n", PKG, 10512));
	}

	@Test
	public void withoutABaseApkTheFirstPathIsTaken() {
		assertEquals("/data/app/a/app.apk", ServerLifecycle.parseApkPath("package:/data/app/a/app.apk\npackage:/x/s.apk\n"));
	}

	@Test
	public void aCycleInTheProcessTableDoesNotHang() {
		assertEquals(List.of(), ServerLifecycle.stalePids(Map.of(7, SERVER, 8, SERVER), Map.of(7, 8, 8, 7), 7));
	}
}
