// Ported from AARE (GPL-3), app/src/main/java/net/prototux/aare/car/calibration/CalibrationController.kt.
// xFermata: no phone-side card and no visible-area step (the car's own margins are kept), no
// driving check (no sensors yet); the state goes to the host, which draws it on the car screen, and
// a run without taps ends by itself, because the car screen has nothing to cancel it with.
package me.aap.fermata.projection.calibration

import aap_protobuf.service.inputsource.message.PointerActionOuterClass.PointerAction
import aap_protobuf.service.inputsource.message.TouchEventOuterClass.TouchEvent
import android.os.Handler
import me.aap.fermata.projection.ProjectionLayout
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.min

/** What the calibration is doing, for the car screen. */
sealed interface CalState {
    /** Nothing on the screen. */
    data object Idle : CalState
    /** Target [index] (0..3) at [point] (fractions of the frame); [retry] after a tap that didn't fit. */
    data class Target(val index: Int, val point: Pair<Double, Double>, val retry: Boolean, val secondsLeft: Int) : CalState
    /** The new map is tried on this one tap; it's dropped after [secondsLeft]. */
    data class Verify(val point: Pair<Double, Double>, val secondsLeft: Int) : CalState
    /** How it ended, shown for a moment. */
    data class Result(val outcome: Outcome) : CalState

    enum class Outcome { SAVED, MISSED, TIMEOUT, CANCELLED, NO_SPREAD, INTERRUPTED }
}

/**
 * The touch calibration of one car session: takes the raw position of a tap on each of 4 targets,
 * fits the touch map, then keeps it only if a tap on a centre target lands on it within
 * [VERIFY_SECONDS]; otherwise the previous mapping stays.
 *
 * Main thread, except [capturing] and [onTouchFromReader] (the session's reader thread). While
 * [capturing] touches go here and not to the car UI: the car UI is hidden under the calibration
 * screen, and with a wrong mapping it would get random taps.
 */
class CalibrationController(private val host: Host, private val main: Scheduler) {
    /** The main thread's queue (a [Handler] in the app, a fake clock in tests). */
    interface Scheduler {
        fun post(r: Runnable)
        fun postDelayed(r: Runnable, ms: Long)
        fun remove(r: Runnable)

        companion object {
            fun of(h: Handler) = object : Scheduler {
                override fun post(r: Runnable) { h.post(r) }
                override fun postDelayed(r: Runnable, ms: Long) { h.postDelayed(r, ms) }
                override fun remove(r: Runnable) { h.removeCallbacks(r) }
            }
        }
    }

    interface Host {
        /** Draws [s] on the car screen; [CalState.Idle] takes the calibration screen away. */
        fun show(s: CalState)
        /** Stores [c] for this head unit and maps the touches with it from now on. */
        fun apply(c: TouchCalibration)
        /** A line for the log; never anything personal. */
        fun log(line: String)
    }

    /** A [width] x [height] frame and the car's own area in it. */
    class Projection(val width: Int, val height: Int, val layout: ProjectionLayout)

    @Volatile var capturing = false
        private set
    var state: CalState = CalState.Idle
        private set
    private var frame: Projection? = null
    private var margins = intArrayOf(0, 0, 0, 0)
    private var targets = emptyList<Pair<Double, Double>>()
    private val taps = arrayOfNulls<Pair<Double, Double>>(4)
    private var retries = 0
    private var candidate: TouchCalibration? = null
    private var secondsLeft = 0

    private val running get() = state is CalState.Target || state is CalState.Verify

    private fun set(s: CalState) { state = s; host.show(s) }

    /** A projection started ([p]) or ended (null): a run in progress was for the old frame. */
    fun onProjection(p: Projection?) {
        if (running) finish(CalState.Outcome.INTERRUPTED, show = false) else if (state is CalState.Result) idle()
        frame = p
    }

    /** The session ended. */
    fun close() = onProjection(null)

    /** Shows the first target; false when nothing is projected. A run in progress goes on. */
    fun start(): Boolean {
        val p = frame ?: return false
        if (running) return true
        main.remove(dismiss)
        margins = p.layout.let { intArrayOf(it.marginLeft, it.marginTop, it.marginRight, it.marginBottom) }
        targets = CalibrationMath.targets(p.width, p.height, margins)
        taps.fill(null); retries = 0; candidate = null
        host.log("started, frame ${p.width}x${p.height}, margins${p.layout.describe().ifBlank { " none" }}")
        // From here, the car's taps would reach the car UI hidden under the calibration screen.
        capturing = true
        ask(0, retry = false)
        return true
    }

    /** Ends a run without saving; [show] tells so on the car screen first. */
    fun cancel(show: Boolean = true) {
        if (running) finish(CalState.Outcome.CANCELLED, show) else if (!show && state is CalState.Result) idle()
    }

    /** Reader thread: the first finger's touch-down position, raw. */
    fun onTouchFromReader(e: TouchEvent) {
        if (e.action != PointerAction.ACTION_DOWN || e.pointerDataCount == 0) return
        val p = e.getPointerData(0)
        // Raw values are uint32 on the wire.
        val x = (p.x.toLong() and 0xffffffffL).toDouble()
        val y = (p.y.toLong() and 0xffffffffL).toDouble()
        main.post { onDown(x, y) }
    }

    private fun ask(index: Int, retry: Boolean) {
        secondsLeft = TARGET_SECONDS
        set(CalState.Target(index, targets[index], retry, secondsLeft))
        main.remove(tick)
        main.postDelayed(tick, 1000)
    }

    private fun onDown(x: Double, y: Double) {
        when (val s = state) {
            is CalState.Target -> {
                taps[s.index] = x to y
                host.log("target ${s.index + 1} at (%.4f, %.4f): raw (%.0f, %.0f)".format(Locale.US, s.point.first, s.point.second, x, y))
                val next = taps.indexOfFirst { it == null }
                if (next >= 0) ask(next, retry = false) else fitTaps()
            }
            is CalState.Verify -> {
                val c = candidate ?: return
                val p = frame ?: return
                val mx = c.x(x, y); val my = c.y(x, y)
                val miss = hypot((mx - s.point.first) * p.width, (my - s.point.second) * p.height)
                val visible = min(p.width - margins[0] - margins[2], p.height - margins[1] - margins[3])
                host.log("check tap: raw (%.0f, %.0f) -> (%.4f, %.4f), %.0f px from the centre target".format(Locale.US, x, y, mx, my, miss))
                if (miss <= visible * HIT_RADIUS) {
                    host.apply(c)
                    finish(CalState.Outcome.SAVED)
                } else {
                    finish(CalState.Outcome.MISSED)
                }
            }
            else -> Unit
        }
    }

    private fun fitTaps() {
        val raw = taps.map { it!! }
        when (val f = CalibrationMath.fit(raw, targets)) {
            is Fit.Ok -> {
                val p = frame ?: return
                val c = TouchCalibration(f.ax, f.bx, f.cx, f.ay, f.by, f.cy)
                host.log("fitted, max error %.4f of the frame: ".format(Locale.US, f.maxError) + c.describe())
                candidate = c
                secondsLeft = VERIFY_SECONDS
                set(CalState.Verify(CalibrationMath.centre(p.width, p.height, margins), secondsLeft))
                main.remove(tick)
                main.postDelayed(tick, 1000)
            }
            is Fit.Inconsistent -> {
                retries++
                host.log("tap ${f.worst + 1} doesn't fit the others (off by %.3f of the frame), retry $retries".format(Locale.US, f.error))
                if (retries > MAX_RETRIES) {
                    // Probably more than one bad tap: start the targets over.
                    taps.fill(null); retries = 0
                    ask(0, retry = true)
                } else {
                    taps[f.worst] = null
                    ask(f.worst, retry = true)
                }
            }
            Fit.Degenerate -> {
                host.log("the 4 taps don't span an area: the car may not report where the screen is touched")
                finish(CalState.Outcome.NO_SPREAD)
            }
        }
    }

    /** Counts a step down: nobody at the car screen means no way to cancel from there. */
    private val tick = object : Runnable {
        override fun run() {
            val s = state
            if (s !is CalState.Target && s !is CalState.Verify) return
            if (--secondsLeft <= 0) { finish(CalState.Outcome.TIMEOUT); return }
            set(if (s is CalState.Target) s.copy(secondsLeft = secondsLeft) else (s as CalState.Verify).copy(secondsLeft = secondsLeft))
            main.postDelayed(this, 1000)
        }
    }

    private val dismiss = Runnable { if (state is CalState.Result) idle() }

    private fun idle() {
        main.remove(dismiss)
        capturing = false
        set(CalState.Idle)
    }

    /**
     * Ends the run; unless [SAVED][CalState.Outcome.SAVED], the mapping in use before stays. The
     * outcome is shown for a moment ([show]), still taking the touches: a second tap would
     * otherwise land on the car UI nobody sees yet.
     */
    private fun finish(o: CalState.Outcome, show: Boolean = true) {
        main.remove(tick)
        candidate = null
        if (o != CalState.Outcome.SAVED) host.log("not saved: ${o.name.lowercase(Locale.US)}")
        if (show && frame != null) {
            set(CalState.Result(o))
            main.postDelayed(dismiss, RESULT_MS)
        } else {
            idle()
        }
    }

    companion object {
        /** Without a tap for this long, a target ends the run. */
        const val TARGET_SECONDS = 30
        const val VERIFY_SECONDS = 15
        /** A check tap counts within this fraction of the visible area's short side from the target. */
        const val HIT_RADIUS = 0.1
        const val MAX_RETRIES = 2
        const val RESULT_MS = 2500L
    }
}
