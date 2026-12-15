package me.aap.fermata.projection

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjLogTest {
    @Test
    fun sameLineWithinAMinuteIsDropped() {
        val t = 10_000_000L
        assertTrue(ProjLog.admit("XfTest retry 1", t))
        assertFalse(ProjLog.admit("XfTest retry 1", t + 2_000))
        assertTrue(ProjLog.admit("XfTest retry 1", t + 61_000))
    }

    @Test
    fun carFocusAnswersAreAlwaysKept() {
        val t = 20_000_000L
        assertTrue(ProjLog.admit("XfProjection car audio focus GAIN", t))
        assertTrue(ProjLog.admit("XfProjection car audio focus GAIN", t + 13_000))
    }
}
