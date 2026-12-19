package me.aap.fermata.engine.exoplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;

/** xFermaTube: the microphone measurement of the local player listens to the sink and never touches the sound. */
public class XfAudioTapContractTest {
	private static String source(String name) throws Exception {
		return new String(Files.readAllBytes(
				Path.of("src/main/java/me/aap/fermata/engine/exoplayer/" + name)), StandardCharsets.UTF_8);
	}

	@Test
	public void theEngineListensToItsSinkAndTellsTheMeasurementWhatHappens() throws Exception {
		String engine = source("ExoPlayerEngine.java");

		assertTrue(engine.contains("return new XfAudioTap(new DefaultAudioSink.Builder(ctx)"));
		assertTrue(engine.contains("new XfMicSync(ctx, xfRef,"));
		// Only on the car screen, only while playing, anew for another video, and let go with the engine.
		assertTrue(engine.contains("xfMic.setView("));
		assertTrue(engine.contains("xfMic.setPlaying(isPlaying)"));
		assertTrue(engine.contains("xfMic.newVideo()"));
		assertTrue(engine.contains("xfMic.unsettled()"));
		assertTrue(engine.contains("xfMic.close()"));
	}

	@Test
	public void theTapPassesTheSoundOnAsItCame() throws Exception {
		String tap = source("XfAudioTap.java");

		// The buffer is read through a copy of its position, and handed on once, untouched.
		assertTrue(tap.contains("buffer.duplicate().order(buffer.order())"));
		assertEquals(2, tap.split("super\\.handleBuffer\\(buffer, presentationTimeUs, encodedAccessUnitCount\\)", -1).length);
		// A seek, a pause, another stream or speed throws a running measurement away.
		assertEquals(4, tap.split("ref\\.reset\\(\\)", -1).length - 1);
		assertEquals(3, tap.split("ref\\.broke\\(\\)", -1).length - 1);
		// Loudness only: nothing is written anywhere and no microphone is opened here.
		assertFalse(tap.contains("java.io"));
		assertFalse(tap.contains("AudioRecord"));
	}
}
