package me.aap.fermata.projection.live

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveModelsTest {
    private val newest = LiveProtocol.DEFAULT_MODEL
    private val older = LiveProtocol.SPARE_MODEL

    private fun ms(utc: String) = Instant.parse(utc).toEpochMilli()

    @Test
    fun newestModelUnlessItsLimitIsUsedUp() {
        val now = ms("2026-12-18T14:00:00Z")
        assertEquals(newest, LiveModels.pick(null, null, 0, now))
        assertEquals(older, LiveModels.pick(null, older, now + 60_000, now))
        // The limits started again: the newest one is asked for again.
        assertEquals(newest, LiveModels.pick(null, older, now, now))
        assertEquals(newest, LiveModels.pick(null, older, now - 1, now))
        // Used up, but no model is known to have taken a conversation since.
        assertEquals(newest, LiveModels.pick(null, null, now + 60_000, now))
    }

    @Test
    fun driversChoiceOfTheOlderModelIsKept() {
        val now = ms("2026-12-18T14:00:00Z")
        assertEquals(older, LiveModels.pick(older, null, 0, now))
        assertEquals(older, LiveModels.pick(older, older, now + 60_000, now))
        // What is remembered never leads back to a model before the chosen one.
        assertEquals(older, LiveModels.pick(older, newest, now + 60_000, now))
        // Anything else stored there is the automatic choice.
        assertEquals(newest, LiveModels.pick("", null, 0, now))
        assertEquals(older, LiveModels.pick("", older, now + 60_000, now))
    }

    @Test
    fun onlyKnownNamesGoToTheServer() {
        val now = ms("2026-12-18T14:00:00Z")
        assertEquals(newest, LiveModels.pick("some-other-model", null, 0, now))
        assertEquals(newest, LiveModels.pick(null, "some-other-model", now + 60_000, now))
        // A choice an earlier version of the app stored.
        assertEquals(newest, LiveModels.pick("gemini-4-live", null, 0, now))
    }

    @Test
    fun usedUpForLongerThanADayIsAWrongClock() {
        val now = ms("2026-12-18T14:00:00Z")
        assertEquals(older, LiveModels.pick(null, older, now + 24 * 3_600_000L, now))
        assertEquals(newest, LiveModels.pick(null, older, now + 26 * 3_600_000L, now))
    }

    @Test
    fun limitsStartAgainAtPacificMidnight() {
        // Winter: Pacific time is 8 hours behind UTC.
        assertEquals(ms("2026-12-19T08:00:00Z"), LiveModels.nextReset(ms("2026-12-18T14:00:00Z")))
        // Just before and just after a midnight there.
        assertEquals(ms("2026-12-18T08:00:00Z"), LiveModels.nextReset(ms("2026-12-18T07:59:59Z")))
        assertEquals(ms("2026-12-19T08:00:00Z"), LiveModels.nextReset(ms("2026-12-18T08:00:00Z")))
        // Summer: 7 hours behind.
        assertEquals(ms("2026-07-02T07:00:00Z"), LiveModels.nextReset(ms("2026-07-01T12:00:00Z")))
    }

    @Test
    fun nextModelOnlyAfterARefusalBeforeAnythingWasSaid() {
        assertEquals(older, LiveModels.next(GeminiLiveSession.END_QUOTA, false, newest, false))
        // A model the server does not know (any more) or whose setup it does not take: the next one too.
        assertEquals(older, LiveModels.next(GeminiLiveSession.END_REFUSED, false, newest, false))
        // The limit came in the middle of a conversation: it ends, nothing is started again.
        assertNull(LiveModels.next(GeminiLiveSession.END_QUOTA, true, newest, false))
        assertNull(LiveModels.next(GeminiLiveSession.END_NETWORK, false, newest, false))
        assertNull(LiveModels.next(GeminiLiveSession.END_USER, false, newest, false))
        assertNull(LiveModels.next(GeminiLiveSession.END_QUOTA, false, "some-other-model", false))
        // The last one refused as well: nothing is left to ask.
        assertNull(LiveModels.next(GeminiLiveSession.END_QUOTA, false, older, true))
    }

    @Test
    fun wrongKeyStopsAtOnceButAModelNotForThisKeyDoesNot() {
        // The first model says the key is wrong: it is, nothing else is asked.
        assertFalse(LiveModels.refused(GeminiLiveSession.END_KEY, false, false))
        assertNull(LiveModels.next(GeminiLiveSession.END_KEY, false, newest, false))
        // A later one says so after the first knew the key: that model is not for this key, the walk goes on.
        assertTrue(LiveModels.refused(GeminiLiveSession.END_KEY, false, true))
        assertFalse(LiveModels.refused(GeminiLiveSession.END_NETWORK, false, true))
    }

    @Test
    fun languageCodeOnlyWhereTheModelTakesOne() {
        assertEquals("lt", LiveModels.language(newest, "lt"))
        assertNull(LiveModels.language(newest, null))
        assertNull(LiveModels.language(older, "lt"))
    }

    @Test
    fun onlyTheOlderModelIsToldNotToThink() {
        // The newest one refuses this setting: every conversation would then go to the older one.
        assertNull(LiveModels.thinkingBudget(newest))
        assertEquals(0, LiveModels.thinkingBudget(older))
    }

    @Test
    fun aRefusedSetupIsTriedOnceMoreWithoutTheThinkingLimit() {
        assertTrue(LiveModels.againWithoutBudget(GeminiLiveSession.END_REFUSED, false, 0))
        assertFalse(LiveModels.againWithoutBudget(GeminiLiveSession.END_REFUSED, false, null))
        assertFalse(LiveModels.againWithoutBudget(GeminiLiveSession.END_REFUSED, true, 0))
        assertFalse(LiveModels.againWithoutBudget(GeminiLiveSession.END_QUOTA, false, 0))
        assertFalse(LiveModels.againWithoutBudget(GeminiLiveSession.END_KEY, false, 0))
        assertFalse(LiveModels.againWithoutBudget(GeminiLiveSession.END_NETWORK, false, 0))
    }

    @Test
    fun onlyARefusedSetupIsRemembered() {
        assertTrue(LiveModels.setupRefused("close 1007: Request contains an invalid argument."))
        assertTrue(LiveModels.setupRefused("close 1008"))
        assertFalse(LiveModels.setupRefused("close 1011: Internal error encountered."))
        assertFalse(LiveModels.setupRefused("close 10070"))
        assertFalse(LiveModels.setupRefused("SocketTimeoutException"))
        assertFalse(LiveModels.setupRefused(""))
    }

    @Test
    fun chainIsWalkedOnceToItsEnd() {
        var model: String? = newest
        val seen = ArrayList<String>()
        while (model != null) {
            seen.add(model)
            model = LiveModels.next(GeminiLiveSession.END_QUOTA, false, model, seen.size > 1)
        }
        assertEquals(LiveModels.CHAIN, seen)
        assertTrue(LiveModels.refused(GeminiLiveSession.END_QUOTA, false, false))
        assertFalse(LiveModels.refused(GeminiLiveSession.END_QUOTA, true, false))
        assertFalse(LiveModels.refused(GeminiLiveSession.END_SILENCE, false, true))
    }
}
