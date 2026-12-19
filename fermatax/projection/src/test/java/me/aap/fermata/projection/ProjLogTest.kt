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

    @Test
    fun everyStepOfASecondConversationWithinAMinuteIsKept() {
        val t = 30_000_000L
        val steps = listOf(
            "XfProjection voice conversation starts",
            "XfProjection car sound on the voice channel",
            "XfProjection car audio focus: asking for GAIN_TRANSIENT",
            "XfProjection audio focus: AUDIO_FOCUS_STATE_GAIN_TRANSIENT unsolicited=false",
            "XfProjection voice conversation ends",
            "XfProjection car sound on the media channel",
            "XfProjection car audio focus: giving it back",
        )
        for (s in steps) assertTrue(s, ProjLog.admit(s, t))
        for (s in steps) assertTrue(s, ProjLog.admit(s, t + 6_000))
    }
}
