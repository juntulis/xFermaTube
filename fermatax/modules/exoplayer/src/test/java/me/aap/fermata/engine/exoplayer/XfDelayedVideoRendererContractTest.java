package me.aap.fermata.engine.exoplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;

/** xFermaTube: the engine must keep using the renderer that delays the picture for the car. */
public class XfDelayedVideoRendererContractTest {
	private static String source(String name) throws Exception {
		return new String(Files.readAllBytes(
				Path.of("src/main/java/me/aap/fermata/engine/exoplayer/" + name)), StandardCharsets.UTF_8);
	}

	@Test
	public void theEngineBuildsTheDelayedRendererFromTheSharedSyncValue() throws Exception {
		String engine = source("ExoPlayerEngine.java");

		assertTrue(engine.contains("new XfDelayedVideoRenderer("));
		assertTrue(engine.contains("xfSync::pictureMs"));
		// The value follows the screen the picture is on, and is let go with the engine.
		assertTrue(engine.contains("xfSync.setView("));
		assertTrue(engine.contains("xfSync.close()"));
	}

	@Test
	public void theRendererOnlyMovesThePositionItIsGiven() throws Exception {
		String renderer = source("XfDelayedVideoRenderer.java");

		assertTrue(renderer.contains(
				"super.render(XfPictureDelay.position(positionUs, shiftUs), elapsedRealtimeUs)"));
		// One place hands the position on: no second path that could skip the delay.
		assertEquals(2, renderer.split("super\\.render\\(", -1).length);
	}
}
