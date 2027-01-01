package me.aap.fermata.projection.audio

import kotlin.math.abs

/**
 * Keeps the sound the car holds unplayed (its reserve) the same all stream long, so the sound is
 * always equally late and the video delay found once stays right.
 *
 * The car acks a chunk when it has played it, so the chunks in flight are its reserve. Taycan,
 * 2026-12-11: a new stream held 7 chunks (the sound 509 ms late); a Wi-Fi stall of 230 ms emptied
 * that, the car underflowed, and everything sent meanwhile arrived at once: it then held 21 chunks
 * for the rest of the stream (1055 ms late) and the picture no longer matched the sound.
 *
 * Two parts. The stream starts with [startChunks] of silence ahead of the sound, so the reserve is
 * big enough for a short stall from the first second. And [onChunk] watches the reserve: when the
 * car holds clearly more than it usually does for a few seconds (it fell behind in a longer stall),
 * that much sound is skipped, which brings the sound back to where it was.
 *
 * What is left moves slowly: the car's clock is not the phone's, and after an underflow the car holds less (Taycan,
 * 2026-12-21: 939 ms at the start of a stream, 811 ms 17 minutes later; 2026-12-22: 896 -> 640 ms). [steady] follows
 * that all stream long, and the video delay with it (CarSoundReserve): adding silence or skipping would be heard.
 *
 * Levels are the lowest of each [windowChunks] chunks: a car that acks in bursts shows the same
 * lowest level as one that acks one by one.
 */
internal class CarReserve(
    /** Silence wanted ahead of a new stream, in chunks. */
    private val wanted: Int,
    /** Chunks sent at once when the stream starts (the priming). */
    private val primeChunks: Int,
    /** Chunks in about a second. */
    private val windowChunks: Int,
) {
    /** What the car usually holds, in chunks; -1 until measured. */
    var usual = -1
        private set
    /** The newest level, in chunks; -1 before the first window. */
    @Volatile var level = -1
        private set
    /** What the car holds now, in chunks, without the noise of single windows; -1 until measured. */
    @Volatile var steady = -1
        private set
    private val recent = ArrayDeque<Int>()
    private var win = 0
    private var winMin = Int.MAX_VALUE
    private var windows = 0
    private val first = ArrayList<Int>()
    private var over = 0
    private var sinceFix = FIX_EVERY_WINDOWS
    private var sent = 0

    /**
     * A new stream: how many chunks of silence go ahead of it. Never more than the car's window
     * ([maxUnacked], 0 when the car does not ack) leaves room for.
     */
    fun startChunks(maxUnacked: Int): Int {
        usual = -1; level = -1; win = 0; winMin = Int.MAX_VALUE; windows = 0
        first.clear(); over = 0; sinceFix = FIX_EVERY_WINDOWS; steady = -1; recent.clear()
        sent = if (maxUnacked <= 0) 0 else minOf(wanted, maxUnacked - primeChunks - WINDOW_HEADROOM).coerceAtLeast(0)
        return sent
    }

    /**
     * One captured chunk, with the chunks now in flight or waiting ([held]; negative when the car
     * does not ack). Returns how many chunks to skip now (0 almost always).
     */
    fun onChunk(held: Int): Int {
        if (held < 0) return 0
        if (held < winMin) winMin = held
        if (++win < windowChunks) return 0
        val lvl = winMin
        win = 0; winMin = Int.MAX_VALUE
        level = lvl
        windows++
        sinceFix++
        if (usual < 0) {
            if (windows <= SETTLE_WINDOWS) return 0
            first += lvl
            if (first.size < USUAL_WINDOWS) return 0
            // A stall in the first seconds must not become "usual": no more than what was sent at the start.
            usual = minOf(first.sorted()[first.size / 2], primeChunks + sent + USUAL_SLACK)
            steady = usual
            return 0
        }
        val excess = lvl - usual
        over = if (excess >= OVER_CHUNKS) over + 1 else 0
        if (over < OVER_WINDOWS || sinceFix < FIX_EVERY_WINDOWS) {
            follow(lvl)
            return 0
        }
        over = 0
        sinceFix = 0
        // (the skip brings it back there)
        steady = usual
        recent.clear()
        return excess
    }

    private fun follow(lvl: Int) {
        recent.addLast(lvl)
        if (recent.size < STEADY_WINDOWS) return
        while (recent.size > STEADY_WINDOWS) recent.removeFirst()
        val mid = recent.sorted()[STEADY_WINDOWS / 2]
        if (abs(mid - steady) >= STEADY_STEP) steady = mid
    }

    companion object {
        /** Room left in the car's window after the start, for the chunks of a short stall. */
        const val WINDOW_HEADROOM = 5
        /** Windows skipped after the start, while the reserve settles. */
        const val SETTLE_WINDOWS = 2
        /** Windows whose median is the usual level. */
        const val USUAL_WINDOWS = 3
        /** How far above the chunks sent at the start the usual level may be. */
        const val USUAL_SLACK = 4
        /** This many chunks over the usual level is "behind" (about 170 ms at 48 kHz). */
        const val OVER_CHUNKS = 4
        /** Behind for this many windows in a row before anything is skipped. */
        const val OVER_WINDOWS = 3
        /** At most one skip in this many windows. */
        const val FIX_EVERY_WINDOWS = 10
        /** [steady] is the median of this many windows ... */
        const val STEADY_WINDOWS = 9
        /** ... and moves when that is this many chunks away (about 85 ms at 48 kHz): one chunk is noise. */
        const val STEADY_STEP = 2
    }
}
