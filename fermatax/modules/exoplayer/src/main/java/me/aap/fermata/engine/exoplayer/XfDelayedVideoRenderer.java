package me.aap.fermata.engine.exoplayer;

import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer;

import java.util.function.IntSupplier;

import me.aap.fermata.xf.XfPictureDelay;

/**
 * xFermaTube: ExoPlayer's video renderer showing every frame later than the sound by the delay of
 * the car connection (see {@link XfPictureDelay}).
 * <p>
 * How: the renderer is told a playback position that is the delay earlier than the real one. All
 * of its own timing (when a frame is due, which frame is late and dropped, the vsync adjustment)
 * is derived from that position, so a frame simply becomes due the delay later and nothing else
 * of ExoPlayer's logic is touched or copied. Why not otherwise:
 * <ul>
 * <li>moving only the release time of a frame leaves the "is it early or late" decisions on the
 * real position: frames would be scheduled over two seconds ahead into a surface queue of a few
 * buffers, and the decoder would stall;</li>
 * <li>delaying the sound instead is not possible: the car's lateness is already in the sound.</li>
 * </ul>
 * What follows from it:
 * <ul>
 * <li>seek and start: the first frame is shown at once (ExoPlayer forces it), the next ones the
 * delay later, so the picture stands still for the delay and then runs in sync;</li>
 * <li>pause: frames are released only while playing, the delay does not matter;</li>
 * <li>speed: the delay is real time, so the position moves back by delay × speed;</li>
 * <li>end: when the sound has ended the player's clock keeps running until this renderer has
 * shown its last frame, so the last frames are not lost;</li>
 * <li>positions are renderer time (ExoPlayer adds a large offset), so the earlier one is never
 * below zero; it is limited all the same;</li>
 * <li>a delay changed while playing is reached smoothly (the picture a little faster or slower for
 * a moment): a jump would drop frames up to the next key frame or freeze the picture.</li>
 * </ul>
 * With a delay of 0 the position is passed on as it is: stock behaviour.
 */
@UnstableApi
final class XfDelayedVideoRenderer extends MediaCodecVideoRenderer {
	private final IntSupplier pictureMs;
	/** The shift in use, media time in µs; below zero: take the wanted one at once. */
	private long shiftUs = -1;
	private long lastRealtimeUs;

	/** @param pictureMs how long the picture waits now, in ms; read on the playback thread */
	XfDelayedVideoRenderer(Builder builder, IntSupplier pictureMs) {
		super(builder);
		this.pictureMs = pictureMs;
	}

	@Override
	public void render(long positionUs, long elapsedRealtimeUs) throws ExoPlaybackException {
		long target = XfPictureDelay.shiftUs(pictureMs.getAsInt(), getPlaybackSpeed());
		// The step is counted in media time (real time × speed): at a slow speed a step in real time
		// would move the shift faster than the video runs, and the picture would stand still.
		float speed = getPlaybackSpeed();
		long passedUs = (long) ((elapsedRealtimeUs - lastRealtimeUs) * (((speed > 0f) && (speed < 1f)) ? speed : 1f));
		shiftUs = (shiftUs < 0) ? target : XfPictureDelay.slew(shiftUs, target, passedUs);
		lastRealtimeUs = elapsedRealtimeUs;
		super.render(XfPictureDelay.position(positionUs, shiftUs), elapsedRealtimeUs);
	}

	@Override
	protected void onPositionReset(long positionUs, boolean joining,
			boolean sampleStreamIsResetToKeyFrame) throws ExoPlaybackException {
		// A seek or a new video: nothing is on the way to the screen, no reason to go smoothly.
		shiftUs = -1;
		super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame);
	}
}
