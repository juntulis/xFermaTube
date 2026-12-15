package me.aap.fermata.auto;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public class ProjectionLauncherContractTest {
	@Test
	public void autoLauncherOpensTheMainActivityAndNothingElse() throws Exception {
		Path root = Paths.get("src", "auto");
		String manifest = read(root.resolve("AndroidManifest.xml"));
		String launcher = read(root.resolve(Paths.get("java", "me", "app", "fermatax",
				"auto", "PhoneLauncherActivity.java")));

		assertTrue(manifest.contains("me.app.fermatax.auto.PhoneLauncherActivity"));
		assertTrue(manifest.contains("android.intent.category.LAUNCHER"));
		// The screen mirror's permission flow (ProjectionActivity) is removed with the mirror.
		assertFalse(launcher.contains("ProjectionActivity"));
		assertFalse(manifest.contains("me.app.fermatax.auto.ProjectionActivity"));
		assertTrue(launcher.contains("new Intent(this, MainActivity.class)"));
		assertTrue(launcher.contains("target.setAction(Intent.ACTION_MAIN)"));
		assertTrue(launcher.contains("FLAG_ACTIVITY_CLEAR_TOP | FLAG_ACTIVITY_SINGLE_TOP"));
		assertFalse(launcher.contains("new Intent(getIntent())"));
		assertFalse(launcher.contains("target.addCategory"));
	}

	private static String read(Path path) throws Exception {
		return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
	}
}
