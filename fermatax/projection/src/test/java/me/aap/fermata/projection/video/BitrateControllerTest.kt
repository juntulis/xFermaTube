package me.aap.fermata.projection.video

import me.aap.fermata.projection.video.BitrateController.Companion.CEILING_RELAX_MS
import me.aap.fermata.projection.video.BitrateController.Companion.DOWN_COOLDOWN_MS
import me.aap.fermata.projection.video.BitrateController.Companion.RECOVER_AFTER_MS
import me.aap.fermata.projection.video.BitrateController.Companion.REPEAT_WINDOW_MS
import me.aap.fermata.projection.video.BitrateController.Companion.SINGLE_STALL_MS
import me.aap.fermata.projection.video.BitrateController.Companion.SLOW_TICKS
import me.aap.fermata.projection.video.BitrateController.Companion.TICK_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BitrateControllerTest {
    private val start = 8_000_000

    @Test
    fun aSingleCongestionDoesNotLowerTheRate() {
        val c = BitrateController(start, 0)
        assertNull(c.onCongestion(1_000))
        assertNull(c.onTick(3_000, false))
        assertNull(c.onCongestion(1_000 + REPEAT_WINDOW_MS + 1))
        assertEquals(start, c.current)
    }

    @Test
    fun onWifiASingleStallStepsDownOnlyOnceItLasted() {
        // Known at a tick while it lasts.
        val c = BitrateController(3_500_000, 0).apply { stepOnSingle = true }
        assertNull(c.onCongestion(60_000))
        assertNull(c.onCongestion(60_000 + SINGLE_STALL_MS - 1))
        // A small step: one stall says little about the rate.
        assertEquals(2_975_000, c.onCongestion(60_000 + SINGLE_STALL_MS))
        // Its end adds nothing.
        assertNull(c.onStallOver(62_500, 2_500))
        // Known only at its end (no tick fell into it).
        val d = BitrateController(3_500_000, 0).apply { stepOnSingle = true }
        assertNull(d.onCongestion(60_000))
        assertEquals(2_975_000, d.onStallOver(61_400, 1_400))
        // No backlog was dropped (few frames), but a tick found the link standing still.
        val e = BitrateController(3_500_000, 0).apply { stepOnSingle = true }
        assertEquals(2_975_000, e.onCongestion(60_000, 1_200))
    }

    /** The drive of 2026-12-21: stalls of 50 to 430 ms, mostly 13 to 60 s apart, took 8 Mb/s to the floor. */
    @Test
    fun onWifiShortSingleStallsChangeNothing() {
        val c = BitrateController(start, 0, BitrateController.wifiFloorFor(start)).apply { stepOnSingle = true }
        val stalls = listOf(0 to 117, 81 to 133, 189 to 88, 216 to 60, 229 to 169, 243 to 54, 277 to 90, 307 to 51,
            371 to 100, 430 to 131, 529 to 193, 617 to 160, 664 to 263, 813 to 341, 916 to 121, 1172 to 98, 1421 to 141)
        var t = 0L
        for ((sec, ms) in stalls) {
            val at = 10_000L + sec * 1_000L + 700
            while (t + TICK_MS < at) { t += TICK_MS; assertNull(c.onTick(t, false)) }
            assertNull(c.onCongestion(at))
            assertNull(c.onStallOver(at + ms, ms.toLong()))
        }
        assertEquals(start, c.current)
    }

    @Test
    fun shortStallsDoNotHoldUpTheWayBack() {
        val c = BitrateController(start, 0).apply { stepOnSingle = true }
        assertNull(c.onCongestion(1_000))
        assertEquals(6_800_000, c.onStallOver(3_500, 2_500))
        var t = 3_500L
        // A short stall every 30 s: the ceiling still relaxes and the rate comes back.
        repeat(120) {
            t += TICK_MS
            c.onTick(t, false)
            if (it % 15 == 14) { assertNull(c.onCongestion(t + 500)); assertNull(c.onStallOver(t + 700, 200)) }
        }
        assertEquals(start, c.current)
    }

    @Test
    fun onWifiTwoStallsCloseTogetherStepDown() {
        val c = BitrateController(start, 0).apply { stepOnSingle = true }
        assertNull(c.onCongestion(60_000))
        assertNull(c.onStallOver(60_400, 400))
        c.onTick(61_000, false)
        assertEquals(5_600_000, c.onCongestion(63_000))
        assertNull(c.onStallOver(63_300, 300))
    }

    @Test
    fun onWifiTheNextStallIsItsOwnEvenBeforeATick() {
        // Two short ones 1.2 s apart, no tick between: close together, not one long stall.
        val c = BitrateController(start, 0).apply { stepOnSingle = true }
        assertNull(c.onCongestion(60_000))
        assertNull(c.onStallOver(60_100, 100))
        assertEquals(5_600_000, c.onCongestion(61_300))
        assertNull(c.onStallOver(61_400, 100))
        // Far apart: neither changes anything.
        val d = BitrateController(start, 0).apply { stepOnSingle = true }
        assertNull(d.onCongestion(60_000))
        assertNull(d.onStallOver(60_100, 100))
        assertNull(d.onCongestion(73_000))
        assertNull(d.onStallOver(73_100, 100))
        assertEquals(start, d.current)
    }

    @Test
    fun oneStallIsOneCongestionHoweverOftenReported() {
        val c = BitrateController(3_500_000, 0).apply { stepOnSingle = true }
        assertEquals(2_975_000, c.onCongestion(60_000, 1_000))
        assertEquals(2_500_000, BitrateController.wifiFloorFor(3_500_000))
        assertEquals(2_000_000, BitrateController.wifiFloorFor(2_000_000))
        // The full rate (1080p, as on a cable): the floor is its 40 %.
        assertEquals(3_200_000, BitrateController.wifiFloorFor(8_000_000))
        // The same stall: more backlog drops, then "link stalled" every tick for 8 s.
        assertNull(c.onCongestion(60_350))
        var t = 60_000L
        repeat(4) { t += TICK_MS; assertNull(c.onCongestion(t)) }
        assertEquals(2_975_000, c.current)
        // Clean again: back at the start within three minutes, not stuck under a ceiling.
        repeat(90) { t += TICK_MS; c.onTick(t, false) }
        assertEquals(3_500_000, c.current)
    }

    @Test
    fun stallsSecondsApartStepDownToTheFloor() {
        val c = BitrateController(3_500_000, 0).apply { stepOnSingle = true }
        var t = 0L
        // No clean stretch long enough to recover in between.
        repeat(10) { t += 10_000; c.onCongestion(t); c.onTick(t + TICK_MS, false) }
        assertEquals(1_500_000, c.current)
    }

    @Test
    fun aLongStallStepsOnceWithoutStepOnSingle() {
        val c = BitrateController(start, 0)
        assertNull(c.onCongestion(0))
        assertNull(c.onCongestion(2_000))
        assertEquals(5_600_000, c.onCongestion(4_000))
        assertNull(c.onCongestion(8_000))
        assertNull(c.onCongestion(16_000))
        assertEquals(5_600_000, c.current)
    }

    @Test
    fun repeatedCongestionStepsDownWithACooldownAndAFloor() {
        val c = BitrateController(start, 0)
        c.onCongestion(1_000)
        c.onTick(1_500, false)
        assertEquals(5_600_000, c.onCongestion(2_000))
        // Another stall within the cooldown: no further step.
        c.onTick(2_500, false)
        assertNull(c.onCongestion(2_000 + DOWN_COOLDOWN_MS - 1))
        var t = 2_000L + DOWN_COOLDOWN_MS
        repeat(20) { t += DOWN_COOLDOWN_MS; c.onTick(t - 1, false); c.onCongestion(t) }
        assertEquals(c.floor, c.current)
        assertEquals(3_200_000, c.floor)
    }

    @Test
    fun sustainedSlowTicksStepDownButAFewDoNot() {
        val c = BitrateController(start, 0)
        var t = 0L
        repeat(SLOW_TICKS - 1) { t += TICK_MS; assertNull(c.onTick(t, true)) }
        // A clean tick resets the count.
        t += TICK_MS; assertNull(c.onTick(t, false))
        repeat(SLOW_TICKS - 1) { t += TICK_MS; assertNull(c.onTick(t, true)) }
        t += TICK_MS
        assertEquals(5_600_000, c.onTick(t, true))
    }

    @Test
    fun recoversSlowlyAfterACleanStretchUpToTheStart() {
        val c = BitrateController(start, 0)
        c.onCongestion(0)
        c.onTick(500, false)
        c.onCongestion(1_000)
        assertEquals(5_600_000, c.current)
        var t = 1_000L
        // Not before a clean stretch.
        t += TICK_MS; assertNull(c.onTick(t, false))
        t = 1_000 + RECOVER_AFTER_MS
        val up = c.onTick(t, false)
        assertEquals(6_440_000, up)
        // The next step waits another stretch.
        assertNull(c.onTick(t + TICK_MS, false))
        // Up to the ceiling (85 % of the 8 Mb/s the congestion happened at), not higher for now.
        t += RECOVER_AFTER_MS; c.onTick(t, false)
        assertEquals(6_800_000, c.current)
        // A long congestion-free stretch lets it climb back to the start.
        repeat(20) { t += CEILING_RELAX_MS; c.onTick(t, false) }
        assertEquals(start, c.current)
    }

    @Test
    fun aCongestionSetsACeilingBelowItsRate() {
        val c = BitrateController(start, 0)
        // A single congestion at the start rate: the rate stays, but it won't come back after a step down.
        assertNull(c.onCongestion(0))
        assertEquals(start, c.current)
        var t = 0L
        repeat(3) { t += TICK_MS; c.onTick(t, true) }
        assertEquals(5_600_000, c.current)
        repeat(2) { t += RECOVER_AFTER_MS; c.onTick(t, false) }
        assertEquals(6_800_000, c.current)
        // Another congestion at 6.8 Mb/s lowers the ceiling again (a stall that lasts: one step down).
        t += 1; c.onCongestion(t)
        t += DOWN_COOLDOWN_MS; c.onCongestion(t)
        repeat(2) { t += RECOVER_AFTER_MS; c.onTick(t, false) }
        assertEquals(5_780_000, c.current)
    }

    @Test
    fun thermalSevereCapsAtOnceAndCoolingRecoversGradually() {
        val c = BitrateController(start, 0)
        assertNull(c.onThermal(2, 0))
        assertEquals(4_800_000, c.onThermal(3, 1_000))
        // Hot: no recovery above the cap.
        assertNull(c.onTick(1_000 + 2 * RECOVER_AFTER_MS, false))
        assertNull(c.onThermal(0, 50_000))
        val up = c.onTick(50_000 + RECOVER_AFTER_MS, false)
        assertTrue(up != null && up > 4_800_000 && up < start)
    }

    @Test
    fun aRefusedRateChangesNothingAndIsTriedAgain() {
        var accept = false
        val applied = mutableListOf<Int>()
        val c = BitrateController(start, 0) { bps -> if (accept) applied.add(bps); accept }
        c.onCongestion(0)
        c.onTick(500, false)
        assertNull(c.onCongestion(1_000))
        assertEquals(start, c.current)
        // No cooldown started by the refused step: the next congestion retries at once.
        c.onTick(1_000, false)
        accept = true
        assertEquals(5_600_000, c.onCongestion(1_001))
        assertEquals(listOf(5_600_000), applied)
    }

    @Test
    fun aRefusedThermalCapIsRetriedOnTheNextTick() {
        var accept = false
        val c = BitrateController(start, 0) { accept }
        assertNull(c.onThermal(3, 0))
        assertEquals(start, c.current)
        accept = true
        assertEquals(4_800_000, c.onTick(TICK_MS, false))
    }

    @Test
    fun stepsDownNeverGoAboveTheThermalCap() {
        var accept = true
        val c = BitrateController(start, 0) { accept }
        accept = false
        c.onThermal(3, 0)
        accept = true
        c.onCongestion(1_000)
        // 8 Mb/s × 0.7 = 5.6 Mb/s is above the 4.8 Mb/s cap: the step (the stall lasts) goes to the cap.
        assertEquals(4_800_000, c.onCongestion(5_000))
    }

    @Test
    fun floorNeverExceedsALowStart() {
        assertEquals(1_000_000, BitrateController.floorFor(1_000_000))
        assertEquals(1_500_000, BitrateController.floorFor(2_000_000))
        val c = BitrateController(1_000_000, 0)
        c.onCongestion(0)
        assertNull(c.onCongestion(1))
        assertEquals(1_000_000, c.current)
    }
}
