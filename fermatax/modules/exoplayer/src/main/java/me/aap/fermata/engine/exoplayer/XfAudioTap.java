package me.aap.fermata.engine.exoplayer;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.ForwardingAudioSink;

import java.nio.ByteBuffer;

import me.aap.fermata.xf.XfMicSyncRef;

/**
 * xFermaTube: listens to the sound on its way into ExoPlayer's audio sink, for the microphone
 * measurement of the car's lateness (XfMicSync): the loudness of what is played, by media time,
 * and the media position the phone is putting out now (what the sink itself reports, so with the
 * speed and the phone's own output latency in it). Both go to {@link XfMicSyncRef}, which keeps
 * loudness only, in memory.
 * <p>
 * The sound itself is passed on untouched: every call goes to the wrapped sink as it came.
 * Playback thread.
 */
@UnstableApi
final class XfAudioTap extends ForwardingAudioSink {
	private final XfMicSyncRef ref;
	private int encoding = C.ENCODING_INVALID, channels, rate;
	private float speed = 1f;
	/** The buffer in hand was looked at already (the sink takes one in several calls). */
	private boolean seen;
	private static final float[] NONE = new float[0];
	/** Working space for one buffer; wiped after every use, let go when not measuring. */
	private float[] mono = NONE;

	XfAudioTap(AudioSink sink, XfMicSyncRef ref) {
		super(sink);
		this.ref = ref;
	}

	@Override
	public void configure(AudioSinkConfig config) throws ConfigurationException {
		super.configure(config);
		// Another stream. Only plain samples can be measured (an encoded stream is passed to the device as it is).
		Format f = config.format;
		boolean pcm = MimeTypes.AUDIO_RAW.equals(f.sampleMimeType) && (f.channelCount > 0) && (f.sampleRate > 0) &&
				((f.pcmEncoding == C.ENCODING_PCM_16BIT) || (f.pcmEncoding == C.ENCODING_PCM_FLOAT));
		encoding = pcm ? f.pcmEncoding : C.ENCODING_INVALID;
		channels = f.channelCount;
		rate = f.sampleRate;
		seen = false;
		mono = NONE;
		ref.reset();
	}

	@Override
	public boolean handleBuffer(ByteBuffer buffer, long presentationTimeUs, int encodedAccessUnitCount)
			throws InitializationException, WriteException {
		// Not measuring (the picture is not on a car screen): the sound is not looked at at all.
		if (!ref.isActive()) mono = NONE;
		else if (!seen && (encoding != C.ENCODING_INVALID)) look(buffer, presentationTimeUs);
		boolean done = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount);
		seen = !done;
		return done;
	}

	private void look(ByteBuffer buffer, long presentationTimeUs) {
		try {
			ByteBuffer b = buffer.duplicate().order(buffer.order());
			boolean flt = encoding == C.ENCODING_PCM_FLOAT;
			int frames = b.remaining() / ((flt ? 4 : 2) * channels);
			if (frames <= 0) return;
			if (mono.length < frames) mono = new float[frames];
			for (int i = 0; i < frames; i++) {
				float s = 0;
				for (int c = 0; c < channels; c++) s += flt ? b.getFloat() : b.getShort() / 32768f;
				mono[i] = s / channels;
			}
			ref.pcm(presentationTimeUs, rate, mono, frames);
			// Only the loudness is kept (in ref): the samples do not stay here.
			java.util.Arrays.fill(mono, 0, frames, 0f);
		} catch (RuntimeException ignored) {
			// Measuring must never disturb the sound.
			mono = NONE;
		}
	}

	@Override
	public long getCurrentPositionUs(boolean sourceEnded) {
		long pos = super.getCurrentPositionUs(sourceEnded);
		if (pos != CURRENT_POSITION_NOT_SET) ref.position(System.nanoTime(), pos);
		return pos;
	}

	@Override
	public void setPlaybackParameters(PlaybackParameters p) {
		super.setPlaybackParameters(p);
		if (p.speed != speed) {
			speed = p.speed;
			ref.broke();
		}
	}

	@Override
	public void play() {
		super.play();
		ref.broke();
	}

	@Override
	public void pause() {
		super.pause();
		ref.broke();
	}

	@Override
	public void handleDiscontinuity() {
		super.handleDiscontinuity();
		ref.reset();
	}

	@Override
	public void flush() {
		super.flush();
		seen = false;
		mono = NONE;
		ref.reset();
	}

	@Override
	public void reset() {
		super.reset();
		seen = false;
		mono = NONE;
		encoding = C.ENCODING_INVALID;
		ref.reset();
	}
}
