// Ported from AARE (GPL-3), app/src/test/java/net/prototux/aare/car/calibration/CalibrationControllerTest.kt.
package me.aap.fermata.projection.calibration

import aap_protobuf.service.inputsource.message.PointerActionOuterClass.PointerAction
import aap_protobuf.service.inputsource.message.TouchEventOuterClass.TouchEvent
import me.aap.fermata.projection.ProjectionLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationControllerTest {
    /** Runs posted work at once; delayed work when [advance] reaches its time. */
    private class FakeScheduler : CalibrationController.Scheduler {
        private var now = 0L
        private val delayed = mutableListOf<Pair<Long, Runnable>>()
        val pending get() = delayed.size
        override fun post(r: Runnable) = r.run()
        override fun postDelayed(r: Runnable, ms: Long) { delayed += (now + ms) to r }
        override fun remove(r: Runnable) { delayed.removeAll { it.second === r } }
        fun advance(ms: Long) {
            val end = now + ms
            while (true) {
                val next = delayed.filter { it.first <= end }.minByOrNull { it.first } ?: break
                delayed.remove(next)
                now = next.first
                next.second.run()
            }
            now = end
        }
    }

    private class FakeHost : CalibrationController.Host {
        val shown = mutableListOf<CalState>()
        val lines = mutableListOf<String>()
        var applied: TouchCalibration? = null
        var applyCount = 0
        override fun show(s: CalState) { shown += s }
        override fun apply(c: TouchCalibration) { applied = c; applyCount++ }
        override fun log(line: String) { lines += line }
    }

    private val host = FakeHost()
    private val clock = FakeScheduler()
    private val ctl = CalibrationController(host, clock)
    private val state get() = ctl.state

    /** A panel that reports 0..32767 over the whole frame. */
    private fun tap(fx: Double, fy: Double) = ctl.onTouchFromReader(
        TouchEvent.newBuilder().setAction(PointerAction.ACTION_DOWN)
            .addPointerData(TouchEvent.Pointer.newBuilder().setX((fx * 32767).toInt()).setY((fy * 32767).toInt()).setPointerId(0)).build(),
    )

    private fun connect() = ctl.onProjection(CalibrationController.Projection(1280, 720, ProjectionLayout.of(1280, 720, 0, 0, null, null)))

    private fun tapTargets() {
        repeat(4) { (state as CalState.Target).point.let { tap(it.first, it.second) } }
    }

    @Test
    fun fullRunSavesWhenTheCheckTapHits() {
        connect()
        assertEquals(CalState.Idle, state)
        assertTrue(ctl.start())
        assertEquals(0, (state as CalState.Target).index)
        assertTrue(ctl.capturing)
        tapTargets()
        val verify = state as CalState.Verify
        assertEquals(CalibrationController.VERIFY_SECONDS, verify.secondsLeft)
        tap(verify.point.first, verify.point.second)
        assertEquals(CalState.Result(CalState.Outcome.SAVED), state)
        assertEquals(0.5, host.applied!!.x(16383.5, 0.0), 1e-4)
        assertEquals(1, host.applyCount)
        // The outcome stays on the screen for a moment, still taking the touches.
        assertTrue(ctl.capturing)
        clock.advance(CalibrationController.RESULT_MS)
        assertEquals(CalState.Idle, state)
        assertEquals(CalState.Idle, host.shown.last())
        assertFalse(ctl.capturing)
        assertEquals(0, clock.pending)
        assertTrue(host.lines.any { it.startsWith("fitted, max error 0.0000 of the frame: x=") })
        assertTrue(host.lines.none { it.startsWith("not saved") })
    }

    @Test
    fun missedCheckTapKeepsTheOldMapping() {
        connect(); ctl.start(); tapTargets()
        tap(0.05, 0.05)
        assertEquals(CalState.Result(CalState.Outcome.MISSED), state)
        assertEquals(0, host.applyCount)
        assertTrue(host.lines.contains("not saved: missed"))
        // A second tap in frustration doesn't land on the car UI under the message.
        assertTrue(ctl.capturing)
        tap(0.5, 0.5)
        assertEquals(CalState.Result(CalState.Outcome.MISSED), state)
        clock.advance(CalibrationController.RESULT_MS)
        assertFalse(ctl.capturing)
        assertEquals(CalState.Idle, state)
    }

    @Test
    fun noCheckTapRevertsAfterTheCountdown() {
        connect(); ctl.start(); tapTargets()
        clock.advance((CalibrationController.VERIFY_SECONDS - 1) * 1000L)
        assertEquals(1, (state as CalState.Verify).secondsLeft)
        clock.advance(1000)
        assertEquals(CalState.Result(CalState.Outcome.TIMEOUT), state)
        assertEquals(0, host.applyCount)
    }

    @Test
    fun aTargetNobodyTapsEndsTheRunAndATapRestartsItsCountdown() {
        connect(); ctl.start()
        clock.advance(20_000)
        assertEquals(CalibrationController.TARGET_SECONDS - 20, (state as CalState.Target).secondsLeft)
        (state as CalState.Target).point.let { tap(it.first, it.second) }
        val second = state as CalState.Target
        assertEquals(1, second.index)
        assertEquals(CalibrationController.TARGET_SECONDS, second.secondsLeft)
        clock.advance(CalibrationController.TARGET_SECONDS * 1000L)
        assertEquals(CalState.Result(CalState.Outcome.TIMEOUT), state)
        clock.advance(CalibrationController.RESULT_MS)
        assertEquals(CalState.Idle, state)
        assertFalse(ctl.capturing)
        assertEquals(0, host.applyCount)
        assertEquals(0, clock.pending)
    }

    @Test
    fun aStrayTapIsAskedAgain() {
        connect(); ctl.start()
        val t = List(4) { i -> (state as CalState.Target).point.also { if (i == 2) tap(0.1, 0.1) else tap(it.first, it.second) } }
        val retry = state as CalState.Target
        assertEquals(2, retry.index); assertTrue(retry.retry)
        tap(t[2].first, t[2].second)
        assertTrue(state is CalState.Verify)
        ctl.cancel()
        assertEquals(CalState.Result(CalState.Outcome.CANCELLED), state)
        assertEquals(0, host.applyCount)
    }

    @Test
    fun tapsThatSpanNoAreaAreNotFitted() {
        connect(); ctl.start()
        repeat(4) { tap(0.5, 0.5) }
        assertEquals(CalState.Result(CalState.Outcome.NO_SPREAD), state)
        assertEquals(0, host.applyCount)
    }

    @Test
    fun nothingWithoutAProjectionAndNothingSavedWhenTheVideoEnds() {
        assertFalse(ctl.start())
        assertFalse(ctl.capturing)
        connect()
        ctl.start(); tapTargets()
        assertTrue(state is CalState.Verify)
        // The video ended mid-calibration: no result screen, there is no display to show it on.
        ctl.onProjection(null)
        assertEquals(CalState.Idle, state)
        assertFalse(ctl.capturing)
        assertNull(host.applied)
        assertEquals(0, clock.pending)
        assertTrue(host.lines.contains("not saved: interrupted"))
        assertFalse(ctl.start())
    }

    @Test
    fun startingAgainKeepsARunAndStartsOverAfterAResult() {
        connect(); ctl.start()
        (state as CalState.Target).point.let { tap(it.first, it.second) }
        assertTrue(ctl.start())
        assertEquals(1, (state as CalState.Target).index)
        ctl.cancel()
        assertTrue(state is CalState.Result)
        // Asked again while the outcome is still shown: a new run, and the old message's timer is gone.
        assertTrue(ctl.start())
        assertEquals(0, (state as CalState.Target).index)
        clock.advance(CalibrationController.RESULT_MS)
        assertTrue(state is CalState.Target)
        assertTrue(ctl.capturing)
        // Ended by a caller that can't show anything: straight back to the car UI.
        ctl.cancel(show = false)
        assertEquals(CalState.Idle, state)
        assertFalse(ctl.capturing)
        assertEquals(0, clock.pending)
    }

    @Test
    fun onlyTheFirstFingersTouchDownCounts() {
        connect(); ctl.start()
        ctl.onTouchFromReader(TouchEvent.newBuilder().setAction(PointerAction.ACTION_MOVED)
            .addPointerData(TouchEvent.Pointer.newBuilder().setX(5).setY(5).setPointerId(0)).build())
        ctl.onTouchFromReader(TouchEvent.newBuilder().setAction(PointerAction.ACTION_UP)
            .addPointerData(TouchEvent.Pointer.newBuilder().setX(5).setY(5).setPointerId(0)).build())
        assertEquals(0, (state as CalState.Target).index)
    }
}
