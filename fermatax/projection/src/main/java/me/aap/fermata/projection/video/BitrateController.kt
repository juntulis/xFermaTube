package me.aap.fermata.projection.video

import kotlin.math.roundToInt

/**
 * Adaptive bitrate for one projection: lower on sustained congestion, back up slowly after a clean
 * stretch, never above the start or below a floor. Pure logic (time is passed in), so it is tested
 * without a codec; changes go to the encoder through [apply], and every method returns the rate it
 * applied, or null for no change.
 *
 * Why: under congestion the video channel drops its backlog and asks for a key frame, the largest
 * frame there is. At the same bitrate a weak link can loop (congestion, key frame, congestion), and
 * every dropped frame was encoded and copied for nothing. One overflow is not enough to act (a single
 * Wi-Fi hiccup); a second within [REPEAT_WINDOW_MS], or the link staying slow for [SLOW_TICKS] ticks,
 * steps down. Thermal SEVERE caps the rate too (less to encode and to send over Wi-Fi).
 */
class BitrateController(
    val start: Int,
    nowMs: Long,
    val floor: Int = floorFor(start),
    /**
     * Gives the encoder a new rate; false if it refused (nothing changes then, and it is tried again).
     * Called under this controller's lock, so decisions from different threads (congestion on the
     * encoder's, ticks and thermal on the main one) are applied in the order they were made.
     */
    private val apply: (Int) -> Boolean = { true },
) {
    @Volatile var current = start
        private set
    /** The highest rate allowed now: [start], or less while the phone is hot. */
    private var cap = start
    private var lastCongestionMs = NEVER
    private var lastChangeMs = NEVER
    private var cleanSinceMs = nowMs
    private var slowTicks = 0

    /** The channel dropped its backlog (and asks for a key frame): call before requesting it. */
    @Synchronized
    fun onCongestion(nowMs: Long): Int? {
        val repeated = nowMs - lastCongestionMs <= REPEAT_WINDOW_MS
        lastCongestionMs = nowMs
        cleanSinceMs = nowMs
        return if (repeated) stepDown(nowMs) else null
    }

    /**
     * Every [TICK_MS] while the car shows our picture. [slow]: frames wait for acks and the link's
     * latency is high (not used without acks, where nothing waits).
     */
    @Synchronized
    fun onTick(nowMs: Long, slow: Boolean): Int? {
        // A thermal cap the encoder refused: try again.
        if (current > cap) return change(cap, nowMs)
        if (slow) {
            cleanSinceMs = nowMs
            if (++slowTicks < SLOW_TICKS) return null
            slowTicks = 0
            return stepDown(nowMs)
        }
        slowTicks = 0
        if (current >= cap) return null
        if (nowMs - cleanSinceMs < RECOVER_AFTER_MS || nowMs - lastChangeMs < RECOVER_AFTER_MS) return null
        return change(minOf(cap, (current * UP).roundToInt()), nowMs)
    }

    /** Thermal status (PowerManager.THERMAL_STATUS_*): from SEVERE on, the rate is capped. */
    @Synchronized
    fun onThermal(status: Int, nowMs: Long): Int? {
        val hot = status >= THERMAL_SEVERE
        cap = if (hot) maxOf(floor, (start * HOT_CAP).roundToInt()) else start
        // Cooled down: back up by the usual clean-stretch steps, not at once.
        return if (current > cap) change(cap, nowMs) else null
    }

    private fun stepDown(nowMs: Long): Int? {
        if (nowMs - lastChangeMs < DOWN_COOLDOWN_MS) return null
        return change(minOf(cap, maxOf(floor, (current * DOWN).roundToInt())), nowMs)
    }

    /** The applied rate, or null: no change, or the encoder refused it (state unchanged). */
    private fun change(to: Int, nowMs: Long): Int? {
        if (to == current || !apply(to)) return null
        current = to
        lastChangeMs = nowMs
        return to
    }

    companion object {
        /** How often [onTick] is called. */
        const val TICK_MS = 2_000L
        /** Two backlog overflows this close mean the link can't carry the rate. */
        const val REPEAT_WINDOW_MS = 10_000L
        /** Consecutive slow ticks before stepping down (6 s). */
        const val SLOW_TICKS = 3
        /** Ack latency (send to ack) above which a tick with frames waiting counts as slow. */
        const val SLOW_ACK_MS = 300L
        /** A step's effect (and the drained backlog) is waited for before another step down. */
        const val DOWN_COOLDOWN_MS = 4_000L
        /** Clean time before each step back up. */
        const val RECOVER_AFTER_MS = 20_000L
        const val DOWN = 0.7
        const val UP = 1.15
        /** Share of the start rate allowed while the phone is hot. */
        const val HOT_CAP = 0.6
        /** PowerManager.THERMAL_STATUS_SEVERE. */
        const val THERMAL_SEVERE = 3
        private const val NEVER = Long.MIN_VALUE / 4

        /** 40 % of the start, at least 1.5 Mb/s (UI text stays readable), never above the start. */
        fun floorFor(start: Int) = minOf(start, maxOf(1_500_000, (start * 0.4).roundToInt()))
    }
}
