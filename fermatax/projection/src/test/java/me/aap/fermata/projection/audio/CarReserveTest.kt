package me.aap.fermata.projection.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class CarReserveTest {
    private val window = 24

    /** Feeds [seconds] windows of a steady level; returns everything asked to be skipped. */
    private fun feed(r: CarReserve, level: Int, seconds: Int): Int {
        var skipped = 0
        repeat(seconds * window) { skipped += r.onChunk(level) }
        return skipped
    }

    @Test fun startFitsTheCarsWindow() {
        assertEquals(14, CarReserve(14, 5, window).startChunks(26))
        assertEquals(3, CarReserve(14, 5, window).startChunks(13))
        assertEquals(0, CarReserve(14, 5, window).startChunks(8))
        assertEquals(0, CarReserve(14, 5, window).startChunks(0))   // the car does not ack
    }

    @Test fun steadyStreamSkipsNothing() {
        val r = CarReserve(14, 5, window)
        r.startChunks(26)
        assertEquals(0, feed(r, 21, 120))
        assertEquals(21, r.usual)
    }

    @Test fun stallIsSkippedOnceAndOnlyAfterItLasts() {
        val r = CarReserve(14, 5, window)
        r.startChunks(26)
        feed(r, 21, 10)
        assertEquals(0, feed(r, 35, 2))    // two seconds over: could still be a burst
        assertEquals(14, feed(r, 35, 1))   // the third: skip what it is over by
        assertEquals(0, feed(r, 21, 30))   // back where it was
    }

    @Test fun shortBurstIsLeftAlone() {
        val r = CarReserve(14, 5, window)
        r.startChunks(26)
        feed(r, 21, 10)
        assertEquals(0, feed(r, 30, 2))
        assertEquals(0, feed(r, 21, 5))
        assertEquals(0, feed(r, 24, 60))   // 3 chunks over is within the noise
    }

    @Test fun lowestOfTheWindowCounts() {
        val r = CarReserve(14, 5, window)
        r.startChunks(26)
        var skipped = 0
        // A car that acks in bursts: the level swings 21..29, the lowest is the reserve.
        repeat(60 * window) { i -> skipped += r.onChunk(21 + i % 9) }
        assertEquals(0, skipped)
        assertEquals(21, r.usual)
    }

    @Test fun stallAtTheStartIsNotTakenForUsual() {
        val r = CarReserve(14, 5, window)
        r.startChunks(26)
        feed(r, 40, 6)                      // behind from the first seconds
        assertEquals(23, r.usual)           // 5 + 14 sent, + 4
        assertEquals(17, feed(r, 40, 3))
    }

    @Test fun notMoreThanOneSkipInTenSeconds() {
        val r = CarReserve(14, 5, window)
        r.startChunks(26)
        feed(r, 21, 10)
        assertEquals(14, feed(r, 35, 3))
        assertEquals(0, feed(r, 35, 6))     // still over, but too soon
        assertEquals(14, feed(r, 35, 4))
    }

    /** 2026-12-21: 939 ms at the start of a stream, 811 ms 17 minutes later (the two clocks differ). */
    @Test fun slowDriftIsFollowed() {
        val r = CarReserve(14, 5, window)
        r.startChunks(26)
        feed(r, 22, 10)
        assertEquals(22, r.steady)
        feed(r, 21, 300)
        assertEquals(22, r.steady)          // one chunk is noise
        feed(r, 20, 4)
        assertEquals(22, r.steady)          // not after a few seconds
        feed(r, 20, 6)
        assertEquals(20, r.steady)
        feed(r, 19, 300)
        assertEquals(20, r.steady)
        assertEquals(0, feed(r, 18, 10))
        assertEquals(18, r.steady)
        assertEquals(22, r.usual)           // what the car is brought back to when it falls behind
    }

    /** 2026-12-22: 896 ms, after an underflow 640 for the rest of the stream. */
    @Test fun lessAfterAnUnderflowIsFollowedAndBack() {
        val r = CarReserve(14, 5, window)
        r.startChunks(26)
        feed(r, 21, 10)
        assertEquals(0, feed(r, 15, 10))
        assertEquals(15, r.steady)
        assertEquals(0, feed(r, 21, 10))
        assertEquals(21, r.steady)
    }

    @Test fun shortDipIsNotFollowed() {
        val r = CarReserve(14, 5, window)
        r.startChunks(26)
        feed(r, 21, 10)
        repeat(10) {
            feed(r, 8, 4)
            assertEquals(21, r.steady)
            feed(r, 21, 9)
            assertEquals(21, r.steady)
        }
    }

    @Test fun aLittleMoreIsFollowedAndASkipBringsItBack() {
        val r = CarReserve(14, 5, window)
        r.startChunks(26)
        feed(r, 21, 10)
        assertEquals(0, feed(r, 24, 10))    // too little to skip
        assertEquals(24, r.steady)
        assertEquals(6, feed(r, 27, 3))
        assertEquals(21, r.steady)
    }

    @Test fun noAcksNoControl() {
        val r = CarReserve(14, 5, window)
        r.startChunks(0)
        var skipped = 0
        repeat(2000) { skipped += r.onChunk(-1) }
        assertEquals(0, skipped)
        assertEquals(-1, r.usual)
    }

    @Test fun newStreamStartsOver() {
        val r = CarReserve(14, 5, window)
        r.startChunks(26)
        feed(r, 21, 10)
        r.startChunks(26)
        assertEquals(-1, r.usual)
        assertEquals(-1, r.steady)
        feed(r, 7, 10)
        assertEquals(7, r.usual)
    }
}
