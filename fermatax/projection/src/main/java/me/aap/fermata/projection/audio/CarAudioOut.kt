// Adapted from AARE's CarAudioOut (GPL-3): streams the phone's sound to one of the car's audio channels.
package me.aap.fermata.projection.audio

import aap_protobuf.service.media.sink.message.AudioStreamTypeOuterClass.AudioStreamType
import android.os.Process
import android.os.SystemClock
import me.aap.fermata.projection.CarSoundReserve
import me.aap.fermata.projection.ProjLog as Log
import net.prototux.aare.aap.channels.AudioChannel
import kotlin.math.abs

/**
 * Streams the phone's sound from a [PcmSource] to the car's media channel.
 *
 * The car's stream opens when sound starts and closes after [SILENCE_MS] of silence, so the head
 * unit can go back to its own sources, as Android Auto does. [Focus] asks the car for audio focus
 * around it; the sound captured while waiting (up to [MAX_QUEUED_MS]) is kept, then trimmed to a
 * small lead so the sound stays close to real time (lip sync).
 */
class CarAudioOut(
    private val source: PcmSource,
    private val channel: AudioChannel,
    private val focus: Focus,
    /** The source has the phone's sound from now on (the stream's own thread). */
    private val onCapturing: () -> Unit = {},
    /** The source ended by itself (its helper died): the caller may try again. */
    private val onFailed: () -> Unit = {},
) {
    interface Focus {
        /** About to play (true) or done (false). */
        fun request(playing: Boolean)
        /** Whether the car currently lets us play. */
        val granted: Boolean
    }

    @Volatile private var running = false
    /** [onCapturing] was called and the stream still runs. */
    @Volatile var capturing = false
        private set
    private var thread: Thread? = null
    private val chunkMs: Double = channel.config?.let {
        1000.0 * chunkBytes(it.samplingRate, it.numberOfChannels) / (2 * it.numberOfChannels) / it.samplingRate
    } ?: 20.0
    private fun chunksFor(ms: Int) = maxOf(1, Math.ceil(ms / chunkMs).toInt())
    private val queueLimit = chunksFor(MAX_QUEUED_MS)
    private val primeChunks = chunksFor(PRIME_MS)
    private val baseBacklog = chunksFor(LIVE_BACKLOG_MS)
    private val underflowBacklog = chunksFor(UNDERFLOW_BACKLOG_MS)
    private val reserve = CarReserve(chunksFor(RESERVE_MS), primeChunks, chunksFor(1000))
    private fun ms(chunks: Int) = Math.round(chunks * chunkMs)
    /** The video's sound (not the voice assistant's channel, whose reserve is its own). */
    private val onMedia = channel.streamType == AudioStreamType.AUDIO_STREAM_MEDIA
    @Volatile private var underflowUntil = 0L
    @Volatile private var playing = false
    @Volatile private var stoppedAtMs = 0L
    @Volatile private var startedAtMs = 0L
    private val maxBacklog: Int
        get() = if (SystemClock.elapsedRealtime() < underflowUntil) maxOf(baseBacklog, underflowBacklog) else baseBacklog

    /** The car ran out of sound on this stream: keep a bigger backlog for a while. */
    fun onUnderflow() {
        val now = SystemClock.elapsedRealtime()
        if (!playing || now - stoppedAtMs < IGNORE_UNDERFLOW_AFTER_STOP_MS) return
        val quiet = now < underflowUntil
        underflowUntil = now + UNDERFLOW_HOLD_MS
        if (!quiet) Log.i(TAG, "car underflow ${(now - startedAtMs) / 1000.0} s into the stream (${channel.underflows} so far)")
    }

    fun start() {
        val cfg = channel.config ?: return
        running = true
        thread = Thread({ loop(cfg.samplingRate, cfg.numberOfChannels) }, "xf-car-audio").apply { start() }
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
    }

    private fun loop(rate: Int, channels: Int) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        if (!source.start()) {
            val wanted = running
            running = false
            source.release()
            Log.w(TAG, "the sound source did not start")
            if (wanted) onFailed()
            return
        }
        Log.i(TAG, "capturing ${rate} Hz x$channels for the car")
        capturing = true
        onCapturing()
        val chunk = chunkBytes(rate, channels)
        val buf = ByteArray(10 + chunk)
        var lastSound = 0L
        playing = false
        var frames = 0L
        // On the video's clock (elapsedRealtime, see VideoEncoder).
        val clockStartUs = SystemClock.elapsedRealtimeNanos() / 1_000
        val queued = ArrayDeque<Pair<ByteArray, Long>>()
        var died = false
        var priming = true
        var skip = 0
        fun queue(ts: Long) {
            queued.addLast(buf.copyOf() to ts)
            while (queued.size > queueLimit) queued.removeFirst()
        }
        fun drain() {
            while (queued.isNotEmpty() && channel.hasRoom) queued.removeFirst().let { (b, t) -> channel.sendPcm(b, 10, chunk, t) }
        }
        try {
            while (running) {
                var got = 0
                while (got < chunk && running) {
                    val n = source.read(buf, 10 + got, chunk - got)
                    if (n < 0) { died = running; running = false; break }
                    if (n == 0) { Thread.sleep(2); continue }
                    got += n
                }
                if (got < chunk) continue
                val now = SystemClock.elapsedRealtime()
                if (!isSilent(buf, 10, chunk)) lastSound = now
                if (channel.started) {
                    val p = peak(buf, 10, chunk)
                    streamPeak = maxOf(streamPeak, p)
                    recentPeak = maxOf(recentPeak, p)
                }
                val ts = clockStartUs + frames * 1_000_000L / rate
                frames += chunk / (2 * channels)
                if (!playing && lastSound == now) {
                    focus.request(true)
                    playing = true
                } else if (playing && now - lastSound > SILENCE_MS) {
                    logStream(now)
                    channel.stopPlayback()
                    focus.request(false)
                    playing = false
                    stoppedAtMs = now
                    queued.clear()
                }
                if (!playing) continue
                if (!channel.started) {
                    if (!focus.granted) { queue(ts); continue }
                    channel.startPlayback()
                    if (!channel.started) { queue(ts); continue }
                    startedAtMs = now
                    streamPeak = 0
                    // Media keeps only a little of what waited, or it would lag the video all stream long.
                    while (queued.size > baseBacklog) queued.removeFirst()
                    priming = true
                } else if (!focus.granted) {
                    logStream(now)
                    channel.stopPlayback()
                    stoppedAtMs = now
                    queued.clear()
                    continue
                }
                if (priming) {
                    queue(ts)
                    if (queued.size < primeChunks) continue
                    priming = false
                    // Silence ahead of the sound: the car's reserve is the same from the first second
                    // as after a stall, so the sound is always equally late (see CarReserve).
                    val ahead = reserve.startChunks(if (channel.inFlight < 0) 0 else channel.maxUnacked)
                    if (onMedia) CarSoundReserve.tell(-1)
                    val firstTs = queued.first().second
                    for (i in ahead downTo 1) channel.sendPcm(ByteArray(10 + chunk), 10, chunk, firstTs - Math.round(i * chunkMs * 1000))
                    skip = 0
                    drain()
                    continue
                }
                if (skip > 0) { skip--; continue }
                val held = reserve.steady
                val behind = reserve.onChunk(channel.inFlight.let { if (it < 0) it else it + queued.size })
                if (reserve.steady != held) {
                    Log.i(TAG, "the car holds ${ms(reserve.steady)} ms of sound unplayed" +
                        (if (held >= 0) " (${ms(held)} before, ${(now - startedAtMs) / 1000} s into the stream)" else ""))
                    if (onMedia) CarSoundReserve.tell(ms(reserve.steady).toInt())
                }
                if (behind > 0) {
                    skip = behind
                    Log.i(TAG, "the car fell behind: it holds ${ms(reserve.level)} ms of sound, usually ${ms(reserve.usual)}; ${ms(behind)} ms skipped")
                }
                if (queued.isEmpty() && channel.hasRoom) {
                    channel.sendPcm(buf.copyOf(), 10, chunk, ts)
                    continue
                }
                queue(ts)
                drain()
                while (queued.size > maxBacklog) queued.removeFirst().let { (b, t) -> channel.sendPcm(b, 10, chunk, t) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "car audio stopped", e)
            // Not our stop(): the session must start the sound again, as after a source's end.
            died = running
        } finally {
            if (playing) {
                runCatching { logStream(SystemClock.elapsedRealtime()); channel.stopPlayback() }
                focus.request(false)
                stoppedAtMs = SystemClock.elapsedRealtime()
            }
            playing = false
            capturing = false
            queued.clear()
            source.release()
            if (died) { Log.w(TAG, "the sound source ended"); onFailed() }
        }
    }

    private fun logStream(now: Long) {
        if (!channel.started) return
        val delay = channel.mediaStats?.takeIf { it.hasAudioDelayUs() }?.audioDelayUs?.avg
        Log.i(TAG, "stream ${(now - startedAtMs) / 1000.0} s: sent ${channel.streamSent}, ${channel.streamAcks} acks, " +
            "window ${channel.maxUnacked}, longest ack wait ${channel.maxAckGapMs} ms, dropped ${channel.droppedChunks}, " +
            "underflows ${channel.underflows}, peak ${peakDb(streamPeak)} dB" +
            (if (reserve.level >= 0) ", the car held ${ms(reserve.level)} ms" + (if (reserve.usual >= 0) " (usually ${ms(reserve.usual)})" else "") else "") + (delay?.let { ", car audio delay $it us" } ?: ""))
    }

    /** The loudest sample sent on this stream (0..32768): tells "we sent silence" from "the car did not play it". */
    @Volatile private var streamPeak = 0
    /** The loudest sample sent since the last [trace]. */
    @Volatile private var recentPeak = 0

    /** For the log: is the stream to the car open, and how loud was what went since the last call (-99 = silence). */
    fun trace(): String {
        val p = recentPeak
        recentPeak = 0
        val on = channel.started
        return "stream " + (if (on) "on" else "off") + ", peak since the last line " + peakDb(p) + " dB" +
            (if (on && reserve.level >= 0) ", the car holds ${ms(reserve.level)} ms" else "")
    }

    companion object {
        private const val TAG = "XfCarAudio"
        private const val SILENCE_MS = 3_000L
        private const val MAX_QUEUED_MS = 1_000
        private const val LIVE_BACKLOG_MS = 240
        private const val PRIME_MS = 200
        /** Silence ahead of a new stream (Taycan: the reserve it ends up with after a stall anyway). */
        private const val RESERVE_MS = 600
        private const val UNDERFLOW_BACKLOG_MS = 500
        private const val UNDERFLOW_HOLD_MS = 30_000L
        private const val IGNORE_UNDERFLOW_AFTER_STOP_MS = 1_000L

        /** Android Auto's message size: 2048 samples at 44.1/48 kHz, 1024 otherwise. */
        fun chunkBytes(rate: Int, channels: Int): Int = (if (rate == 44_100 || rate == 48_000) 2048 else 1024) * channels * 2

        /** The loudest of every 4th 16-bit sample in [b]. */
        fun peak(b: ByteArray, off: Int, len: Int): Int {
            var p = 0
            var i = off
            val end = off + len - 1
            while (i < end) {
                val s = abs(((b[i].toInt() and 0xff) or (b[i + 1].toInt() shl 8)).toShort().toInt())
                if (s > p) p = s
                i += 8
            }
            return p
        }

        /** [peak] in dB of full scale, rounded; -99 for silence. */
        fun peakDb(peak: Int): Int = if (peak <= 0) -99 else Math.round(20 * Math.log10(peak / 32768.0)).toInt()

        /** Digital silence or noise floor (the capture gives zeros when nothing plays). */
        fun isSilent(b: ByteArray, off: Int, len: Int): Boolean {
            var i = off
            val end = off + len - 1
            while (i < end) {
                val s = (b[i].toInt() and 0xff) or (b[i + 1].toInt() shl 8)
                if (abs(s.toShort().toInt()) > 8) return false
                i += 8
            }
            return true
        }
    }
}
