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
 *
 * A congestion also sets a ceiling a step below the rate it happened at: climbing back to the same
 * rate only repeats it (on Wi-Fi it looped every few minutes: up to 8 Mb/s, congestion, drop, up
 * again). The ceiling rises a step only after [CEILING_RELAX_MS] without a congestion.
 *
 * One stall is one congestion, however often it is reported while it lasts (the backlog drop, then the
 * stalled link every tick): it ends with the first clean tick. Counted per report, an 8 s stall alone took
 * 3.5 Mb/s to the floor, and the ceiling ended below the rate just applied, which blocked the way back up
 * for ten minutes (station 2026-12-10 and 12-11: 3500, 2450, 1715, 1500 kb/s and no step up).
 *
 * On Wi-Fi ([stepOnSingle]) a single stall counts by its length: see there.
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
    /**
     * Wi-Fi: a single stall steps down too, by the smaller [DOWN_SINGLE], but only once it has lasted
     * [SINGLE_STALL_MS]. Taycan, 2026-12-10: single 2.5 s stalls came every minute or two, never two within
     * [REPEAT_WINDOW_MS], so the rate stayed at the start and kept stalling. Taycan, 2026-12-21: 30 stalls of
     * 50 to 430 ms in half an hour, on a link of 180 Mb/s, at 8 Mb/s and at 3.2 alike: the rate is not their
     * cause, and stepping down for each held the picture at the floor for most of the drive. A short single
     * stall therefore changes nothing: neither the rate, nor the ceiling, nor the way back up.
     */
    var stepOnSingle = false
    /** The thermal status from which the rate is capped: [THERMAL_SEVERE], or [THERMAL_MODERATE] on Wi-Fi. */
    var hotStatus: Int = THERMAL_SEVERE
    @Volatile var current = start
        private set
    /** The highest rate allowed now: [start], or less while the phone is hot. */
    private var cap = start
    private var lastCongestionMs = NEVER
    private var lastChangeMs = NEVER
    private var cleanSinceMs = nowMs
    private var slowTicks = 0
    /** The highest rate the link has carried without a congestion: see the class comment. */
    private var ceiling = start
    private var ceilingSinceMs = nowMs
    /** A stall is going on: further reports of it are not new congestions. */
    private var stalled = false
    private var stallSinceMs = NEVER
    private var steppedInStall = false

    /**
     * The channel dropped its backlog (and asks for a key frame): call before requesting it. Or the link stands
     * still at a tick: [waitedMs] is then how long the oldest frame has waited for its ack.
     */
    @Synchronized
    fun onCongestion(nowMs: Long, waitedMs: Long = 0): Int? {
        if (stalled) {
            if (stepOnSingle) {
                val lasted = maxOf(waitedMs, nowMs - stallSinceMs) >= SINGLE_STALL_MS
                return if (!steppedInStall && lasted) singleStall(nowMs) else null
            }
            blocked(nowMs)
            // A stall that lasts gets its one step, if its beginning gave none.
            if (steppedInStall || nowMs - stallSinceMs < LONG_STALL_MS) return null
            return stepDown(nowMs, DOWN)?.also { steppedInStall = true }
        }
        stalled = true
        steppedInStall = false
        stallSinceMs = nowMs
        val repeated = nowMs - lastCongestionMs <= REPEAT_WINDOW_MS
        lastCongestionMs = nowMs
        if (stepOnSingle && !repeated) return if (waitedMs >= SINGLE_STALL_MS) singleStall(nowMs) else null
        blocked(nowMs)
        lowerCeiling()
        val stepped = if (repeated) stepDown(nowMs, DOWN) else null
        // A step the cooldown refused came right after another: the ceiling stays at the rate just applied,
        // not a step under it, which only blocked the way back up.
        if (repeated && stepped == null) ceiling = maxOf(ceiling, current)
        steppedInStall = stepped != null
        return stepped
    }

    /**
     * The car takes frames again, [stalledMs] after the backlog was dropped: call before requesting the key
     * frame. A stall that ended between two ticks is known to have been long only now; the next one is a stall of
     * its own, also before the next tick.
     */
    @Synchronized
    fun onStallOver(nowMs: Long, stalledMs: Long): Int? {
        stalled = false
        return if (stepOnSingle && !steppedInStall && stalledMs >= SINGLE_STALL_MS) singleStall(nowMs) else null
    }

    /** Wi-Fi: this single stall was long enough to count. */
    private fun singleStall(nowMs: Long): Int? {
        blocked(nowMs)
        lowerCeiling()
        val stepped = stepDown(nowMs, DOWN_SINGLE)
        if (stepped == null) ceiling = maxOf(ceiling, current)
        steppedInStall = true
        return stepped
    }

    /** The link was not clean: the way back up starts anew. */
    private fun blocked(nowMs: Long) {
        cleanSinceMs = nowMs
        ceilingSinceMs = nowMs
    }

    private fun lowerCeiling() {
        ceiling = minOf(ceiling, maxOf(floor, (current * CEILING).roundToInt()))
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
            return stepDown(nowMs, DOWN)
        }
        slowTicks = 0
        stalled = false
        if (ceiling < start && nowMs - ceilingSinceMs >= CEILING_RELAX_MS) {
            ceiling = minOf(start, (ceiling * UP).roundToInt())
            ceilingSinceMs = nowMs
        }
        val top = minOf(cap, ceiling)
        if (current >= top) return null
        if (nowMs - cleanSinceMs < RECOVER_AFTER_MS || nowMs - lastChangeMs < RECOVER_AFTER_MS) return null
        return change(minOf(top, (current * UP).roundToInt()), nowMs)
    }

    /** Thermal status (PowerManager.THERMAL_STATUS_*): from SEVERE on, the rate is capped. */
    @Synchronized
    fun onThermal(status: Int, nowMs: Long): Int? {
        val hot = status >= hotStatus
        cap = if (hot) maxOf(floor, (start * HOT_CAP).roundToInt()) else start
        // Cooled down: back up by the usual clean-stretch steps, not at once.
        return if (current > cap) change(cap, nowMs) else null
    }

    private fun stepDown(nowMs: Long, factor: Double): Int? {
        if (nowMs - lastChangeMs < DOWN_COOLDOWN_MS) return null
        return change(minOf(cap, maxOf(floor, (current * factor).roundToInt())), nowMs)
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
        /** A stall reported for this long steps down once even if its first report did not. */
        const val LONG_STALL_MS = 4_000L
        /** With [stepOnSingle], a single stall this long steps down (measured from the dropped backlog). */
        const val SINGLE_STALL_MS = 1_000L
        const val DOWN = 0.7
        /** The step for a single stall with [stepOnSingle]: one stall says little about the rate. */
        const val DOWN_SINGLE = 0.85
        const val UP = 1.15
        /** The ceiling after a congestion: this share of the rate it happened at. */
        const val CEILING = 0.85
        /** Congestion-free time before the ceiling rises a step. */
        const val CEILING_RELAX_MS = 60_000L
        /** Share of the start rate allowed while the phone is hot. */
        const val HOT_CAP = 0.6
        /** PowerManager.THERMAL_STATUS_SEVERE. */
        const val THERMAL_SEVERE = 3
        /** PowerManager.THERMAL_STATUS_MODERATE. */
        const val THERMAL_MODERATE = 2
        private const val NEVER = Long.MIN_VALUE / 4
        /**
         * The lowest rate on Wi-Fi (constant bitrate, 1080p). Below about 2.5 Mb/s the encoder (c2.qti.avc) keeps
         * its budget by skipping frames: station 2026-12-11, a 30 fps video reached the head unit at 23 fps with
         * 2975 kb/s, 19 at 2149 and 11 to 18 at 1500, a picture that stutters all the time.
         */
        const val WIFI_FLOOR = 2_500_000

        fun wifiFloorFor(start: Int) = minOf(start, maxOf(WIFI_FLOOR, floorFor(start)))

        /** 40 % of the start, at least 1.5 Mb/s (UI text stays readable), never above the start. */
        fun floorFor(start: Int) = minOf(start, maxOf(1_500_000, (start * 0.4).roundToInt()))
    }
}
