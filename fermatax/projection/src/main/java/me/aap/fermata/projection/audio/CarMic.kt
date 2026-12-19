package me.aap.fermata.projection.audio

import android.os.SystemClock
import android.util.Log
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import net.prototux.aare.aap.channels.MicrophoneChannel

/**
 * The car's own microphone (the head unit's media source channel), for one A/V sync measurement
 * when the phone's microphone cannot listen, and for a conversation with our own voice assistant
 * (live/GeminiLiveSession). The session attaches the channel; one reader at a time opens it, reads the
 * chunks as they arrive (each with the monotonic time it came in) and closes it.
 * Never left open: closed by the reader, with the session, when the car refuses it, and by itself
 * after the limit given when opening ([MAX_MS] for a measurement; a watchdog thread, also when the car
 * sends nothing). Nothing is stored.
 */
object CarMic {
    private const val TAG = "XfCarMic"
    private const val MAX_MS = 30_000L
    /** The car answers a close as well: a new opening waits until that answer is surely past. */
    private const val REOPEN_MS = 500L

    class Chunk(@JvmField val nano: Long, @JvmField val pcm: ShortArray)

    /** Wakes a waiting reader: the microphone is closed. */
    private val END = Chunk(0, ShortArray(0))

    private var channel: MicrophoneChannel? = null
    @Volatile private var queue: LinkedBlockingQueue<Chunk>? = null
    private var closedAt = 0L
    /** The thread that closes a microphone left open; stopped when the microphone closes first. */
    private var limit: Thread? = null

    /** The listener the session gives to the channel it makes. */
    @JvmField val listener = object : MicrophoneChannel.Listener {
        override fun onMicOpened(ok: Boolean) {
            if (ok) return
            Log.w(TAG, "the car refused its microphone")
            close()
        }

        /** Reader thread. 16-bit little endian. */
        override fun onMicData(data: ByteArray, offset: Int, length: Int, timestampUs: Long) {
            val q = queue ?: return
            val n = length / 2
            if (n <= 0) return
            val s = ShortArray(n)
            for (i in 0 until n) {
                s[i] = ((data[offset + 2 * i].toInt() and 0xff) or (data[offset + 2 * i + 1].toInt() shl 8)).toShort()
            }
            q.offer(Chunk(System.nanoTime(), s))
        }
    }

    @Synchronized fun attach(ch: MicrophoneChannel) {
        if (channel === ch) return
        close() // a measurement on the session before this one
        channel = ch
    }

    @Synchronized fun detach(ch: MicrophoneChannel) {
        if (channel !== ch) return
        close()
        channel = null
    }

    /** The microphone's sample rate, 0 when there is none (no car, not yet open, or not 16-bit mono). */
    @JvmStatic @Synchronized fun rate(): Int {
        val ch = channel ?: return 0
        if (!ch.opened) return 0
        val c = ch.config ?: return 0
        if (c.numberOfChannels != 1) return 0
        if (c.hasNumberOfBits() && c.numberOfBits != 16) return 0
        return c.samplingRate
    }

    /** A reader has the microphone now. */
    @JvmStatic fun isOpen(): Boolean = queue != null

    /** false: no microphone, or a reader already has it. Closed by itself [maxMs] later at the latest. */
    @JvmStatic @JvmOverloads @Synchronized fun open(maxMs: Long = MAX_MS): Boolean {
        val ch = channel ?: return false
        if (queue != null || rate() == 0) return false
        if (SystemClock.elapsedRealtime() - closedAt < REOPEN_MS) return false
        val q = LinkedBlockingQueue<Chunk>()
        queue = q
        try {
            ch.openMic()
        } catch (e: Exception) {
            queue = null
            Log.w(TAG, "can't open the car's microphone", e)
            return false
        }
        limit = Thread({
            try {
                Thread.sleep(maxMs)
            } catch (e: InterruptedException) {
                return@Thread
            }
            if (closeIf(q)) Log.w(TAG, "the car's microphone was left open: closed")
        }, "xf-car-mic-limit").apply { isDaemon = true; start() }
        return true
    }

    /** The next chunk, null when none came in time or the microphone is closed. */
    @JvmStatic fun read(timeoutMs: Long): Chunk? {
        val q = queue ?: return null
        val c = try {
            q.poll(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        }
        return if (c === END) null else c
    }

    @JvmStatic @Synchronized fun close() {
        val q = queue ?: return
        queue = null
        // The limit's thread has nothing left to wait for (it may be the one closing).
        val t = limit
        limit = null
        if (t != null && t !== Thread.currentThread()) t.interrupt()
        closedAt = SystemClock.elapsedRealtime()
        q.clear()
        q.offer(END)
        try {
            channel?.closeMic()
        } catch (e: Exception) {
            Log.w(TAG, "can't close the car's microphone", e)
        }
    }

    @Synchronized private fun closeIf(q: LinkedBlockingQueue<Chunk>): Boolean {
        if (queue !== q) return false
        close()
        return true
    }
}
