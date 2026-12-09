package me.aap.fermata.projection.audio

import android.content.Context

/**
 * The phone's sound for the car: 16-bit little-endian PCM at the rate and channel count it was
 * opened with. Read on one audio thread.
 */
interface PcmSource {
    /** Starts capturing; false when it can't (no permission, no capture helper). */
    fun start(): Boolean

    /** Reads up to [len] bytes: the count, 0 when none yet, -1 when the source ended. */
    fun read(buf: ByteArray, off: Int, len: Int): Int

    fun release()

    /**
     * Makes the phone's sound source for a projection. The app names its implementation in the
     * ProjectionService manifest entry: `<meta-data android:name="me.aap.fermata.projection.AUDIO"
     * android:value="<class>"/>`, a class with a public no-argument constructor.
     */
    fun interface Factory {
        fun create(context: Context, sampleRate: Int, channels: Int): PcmSource?
    }
}
