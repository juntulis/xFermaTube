package me.aap.fermata.projection.audio

import aap_protobuf.service.control.message.AudioFocusRequestTypeOuterClass.AudioFocusRequestType
import aap_protobuf.service.control.message.AudioFocusRequestTypeOuterClass.AudioFocusRequestType.AUDIO_FOCUS_GAIN
import aap_protobuf.service.control.message.AudioFocusRequestTypeOuterClass.AudioFocusRequestType.AUDIO_FOCUS_GAIN_TRANSIENT
import aap_protobuf.service.control.message.AudioFocusRequestTypeOuterClass.AudioFocusRequestType.AUDIO_FOCUS_RELEASE
import aap_protobuf.service.control.message.AudioFocusStateTypeOuterClass.AudioFocusStateType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the car is asked for around our sound and around a voice conversation (the Taycan, 2026-12-18). */
class CarFocusTest {
    private class FakeTimer : CarFocus.Timer {
        var now = 100_000L
        private val tasks = ArrayList<Pair<Long, Runnable>>()
        override fun post(r: Runnable, delayMs: Long) { tasks += (now + delayMs) to r }
        override fun cancel(r: Runnable) { tasks.removeAll { it.second === r } }

        fun advance(ms: Long) {
            val end = now + ms
            while (true) {
                val next = tasks.filter { it.first <= end }.minByOrNull { it.first } ?: break
                tasks.remove(next)
                now = maxOf(now, next.first)
                next.second.run()
            }
            now = end
        }
    }

    private val timer = FakeTimer()
    private val sent = ArrayList<AudioFocusRequestType>()
    private val focus = CarFocus({ sent += it }, timer, { timer.now }, {})

    private fun car(state: AudioFocusStateType, own: Boolean = false) = focus.onCar(state, own)
    private fun carGain() = car(AudioFocusStateType.AUDIO_FOCUS_STATE_GAIN)
    private fun carTransient() = car(AudioFocusStateType.AUDIO_FOCUS_STATE_GAIN_TRANSIENT)
    private fun carLoss() = car(AudioFocusStateType.AUDIO_FOCUS_STATE_LOSS)

    /** Our player plays in the car and has its focus. */
    private fun mediaPlays() {
        focus.request(true)
        carGain()
        timer.advance(10_000)
        assertEquals(listOf(AUDIO_FOCUS_GAIN), sent)
        assertTrue(focus.granted)
    }

    /** What ProjectionSession does when a conversation starts on the car's voice channel. */
    private fun talkStartsOnVoiceChannel() {
        focus.talkStart()
        focus.hold()
        focus.voice = true
        focus.talkAsk()
    }

    private fun talkEndsOnVoiceChannel() {
        focus.hold()
        focus.voice = false
        focus.talkEnd()
    }

    @Test fun soundAsksAndGivesBack() {
        focus.request(true)
        assertFalse(focus.granted)
        carGain()
        assertTrue(focus.granted)
        focus.request(false)
        assertFalse(focus.granted)
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_RELEASE), sent)
    }

    @Test fun newRequestKeepsItsDistanceFromOurRelease() {
        mediaPlays()
        focus.request(false)
        carLoss()
        timer.advance(400)
        focus.request(true)
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_RELEASE), sent)
        timer.advance(CarFocus.AFTER_RELEASE_MS - 400 - 1)
        assertEquals(2, sent.size)
        timer.advance(1)
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_RELEASE, AUDIO_FOCUS_GAIN), sent)
    }

    /** The Taycan answers a RELEASE sent under its open microphone only when the microphone closes. */
    @Test fun distanceCountsFromTheCarsLateAnswerToo() {
        mediaPlays()
        focus.request(false)
        timer.advance(3_000)
        carLoss() // only now
        timer.advance(200)
        focus.request(true)
        assertEquals(2, sent.size)
        timer.advance(CarFocus.AFTER_RELEASE_MS - 200 - 1)
        assertEquals(2, sent.size)
        timer.advance(1)
        assertEquals(AUDIO_FOCUS_GAIN, sent.last())
        assertEquals(3, sent.size)
    }

    /** The same late answer, but our next request was already out: it is asked once more, at the distance. */
    @Test fun lateAnswerToAReleaseAfterTheNextRequestIsAskedAgain() {
        mediaPlays()
        focus.request(false)
        timer.advance(1_600) // no answer to the RELEASE
        focus.request(true)
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_RELEASE, AUDIO_FOCUS_GAIN), sent)
        timer.advance(200)
        carLoss() // the RELEASE's answer, not the new request's
        assertFalse(focus.granted)
        timer.advance(CarFocus.AFTER_RELEASE_MS - 1)
        assertEquals(3, sent.size)
        timer.advance(1)
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_RELEASE, AUDIO_FOCUS_GAIN, AUDIO_FOCUS_GAIN), sent)
        carGain()
        assertTrue(focus.granted)
        // A plain "no" to that request is the car's word: nothing more is asked.
        carLoss()
        timer.advance(30_000)
        assertEquals(4, sent.size)
    }

    /** The car's answer to the first request came before the second asking: the sound keeps playing through it. */
    @Test fun secondAskingAfterALateAnswerKeepsAGrantThatCameMeanwhile() {
        mediaPlays()
        focus.request(false)
        timer.advance(1_600)
        focus.request(true)
        timer.advance(200)
        carLoss()
        carGain() // to the request that was too close
        assertTrue(focus.granted)
        timer.advance(CarFocus.AFTER_RELEASE_MS)
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_RELEASE, AUDIO_FOCUS_GAIN, AUDIO_FOCUS_GAIN), sent)
        assertTrue(focus.granted)
        // A granted request is not repeated.
        timer.advance(10_000)
        assertEquals(4, sent.size)
    }

    /** The car's own change (a call, its radio) is never taken for the answer to our RELEASE. */
    @Test fun carsOwnLossIsNotTheAnswerToOurRelease() {
        mediaPlays()
        focus.request(false)
        timer.advance(1_600)
        focus.request(true)
        car(AudioFocusStateType.AUDIO_FOCUS_STATE_LOSS, own = true)
        timer.advance(30_000)
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_RELEASE, AUDIO_FOCUS_GAIN), sent)
    }

    /** A stream the sound moved away from asks for nothing more, and a newer stream's handle works. */
    @Test fun streamTheSoundMovedAwayFromAsksForNothing() {
        val old = focus.forStream()
        old.request(true)
        carGain()
        assertTrue(old.granted)
        focus.hold()
        focus.voice = true
        val next = focus.forStream()
        // The old stream's thread ends late.
        old.request(true)
        old.request(false)
        assertFalse(old.granted)
        assertEquals(listOf(AUDIO_FOCUS_GAIN), sent)
        next.request(true)
        carTransient()
        assertTrue(next.granted)
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_GAIN_TRANSIENT), sent)
        next.request(false)
        assertEquals(AUDIO_FOCUS_RELEASE, sent.last())
    }

    /** The case that left the player silent: Gemini over the playing player, several answers, the player again. */
    @Test fun conversationOverThePlayerNeverGivesTheSoundBack() {
        mediaPlays()
        talkStartsOnVoiceChannel()
        // Asked at once, before any sound and before the microphone.
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_GAIN_TRANSIENT), sent)
        assertFalse(focus.granted)
        carTransient()
        // The first answer, three seconds of quiet, the next answer, a long quiet.
        focus.request(true)
        assertTrue(focus.granted)
        timer.advance(4_000)
        focus.request(false)
        timer.advance(2_000)
        focus.request(true)
        assertTrue(focus.granted)
        timer.advance(4_000)
        focus.request(false)
        timer.advance(20_000)
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_GAIN_TRANSIENT), sent)
        // The end: straight back to the player's focus.
        talkEndsOnVoiceChannel()
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_GAIN_TRANSIENT, AUDIO_FOCUS_GAIN), sent)
        assertFalse(focus.granted)
        carGain()
        timer.advance(600)
        focus.request(true) // the player plays again
        assertTrue(focus.granted)
        timer.advance(60_000)
        assertEquals(3, sent.size)
        assertFalse(AUDIO_FOCUS_RELEASE in sent)
    }

    @Test fun playerThatDoesNotPlayAgainGivesTheSoundBackLater() {
        mediaPlays()
        talkStartsOnVoiceChannel()
        carTransient()
        talkEndsOnVoiceChannel()
        carGain()
        timer.advance(CarFocus.HOLD_MS - 1)
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_GAIN_TRANSIENT, AUDIO_FOCUS_GAIN), sent)
        timer.advance(1)
        assertEquals(AUDIO_FOCUS_RELEASE, sent.last())
        timer.advance(60_000)
        assertEquals(4, sent.size)
    }

    @Test fun conversationWithNothingPlayingGivesTheSoundBackOnce() {
        talkStartsOnVoiceChannel()
        assertEquals(listOf(AUDIO_FOCUS_GAIN_TRANSIENT), sent)
        carTransient()
        focus.request(true)
        timer.advance(4_000)
        focus.request(false)
        timer.advance(10_000)
        assertEquals(1, sent.size)
        talkEndsOnVoiceChannel()
        assertEquals(listOf(AUDIO_FOCUS_GAIN_TRANSIENT, AUDIO_FOCUS_RELEASE), sent)
        carLoss()
        timer.advance(60_000)
        assertEquals(2, sent.size)
        // Played later: an ordinary request.
        focus.request(true)
        assertEquals(listOf(AUDIO_FOCUS_GAIN_TRANSIENT, AUDIO_FOCUS_RELEASE, AUDIO_FOCUS_GAIN), sent)
    }

    /** A second conversation right after the first is still "over the player". */
    @Test fun conversationsInARow() {
        mediaPlays()
        talkStartsOnVoiceChannel()
        carTransient()
        talkEndsOnVoiceChannel()
        carGain()
        timer.advance(1_000)
        talkStartsOnVoiceChannel()
        carTransient()
        talkEndsOnVoiceChannel()
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_GAIN_TRANSIENT, AUDIO_FOCUS_GAIN, AUDIO_FOCUS_GAIN_TRANSIENT,
            AUDIO_FOCUS_GAIN), sent)
    }

    /** Gemini's voice on the media channel (the car has no voice channel, or the setting says so). */
    @Test fun conversationOnTheMediaChannelKeepsThePlayersFocus() {
        mediaPlays()
        focus.talkStart()
        focus.talkAsk()
        timer.advance(4_000)
        focus.request(false) // the player went quiet
        timer.advance(1_000)
        focus.request(true)  // an answer
        timer.advance(4_000)
        focus.request(false)
        assertEquals(listOf(AUDIO_FOCUS_GAIN), sent)
        focus.talkEnd()
        focus.request(true)  // the player again
        timer.advance(60_000)
        assertEquals(listOf(AUDIO_FOCUS_GAIN), sent)
        focus.request(false)
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_RELEASE), sent)
    }

    @Test fun conversationOnTheMediaChannelWithNothingPlaying() {
        focus.talkStart()
        focus.talkAsk()
        assertEquals(listOf(AUDIO_FOCUS_GAIN), sent)
        carGain()
        focus.request(true)
        timer.advance(4_000)
        focus.request(false)
        assertEquals(1, sent.size)
        focus.talkEnd()
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_RELEASE), sent)
        timer.advance(60_000)
        assertEquals(2, sent.size)
    }

    /** The last words still play when the conversation ends: their stream gives the sound back itself. */
    @Test fun lastWordsStillPlayingOnTheMediaChannel() {
        focus.talkStart()
        focus.talkAsk()
        carGain()
        focus.request(true)
        focus.talkEnd()
        assertEquals(1, sent.size)
        timer.advance(3_000)
        focus.request(false)
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_RELEASE), sent)
    }

    @Test fun silentCarIsAskedAFewTimesThenTakenAsAgreeing() {
        talkStartsOnVoiceChannel()
        timer.advance(10_000)
        assertEquals(List(CarFocus.FOCUS_ASKS) { AUDIO_FOCUS_GAIN_TRANSIENT }, sent)
        focus.request(true)
        assertTrue(focus.granted)
        assertEquals(CarFocus.FOCUS_ASKS, sent.size)
    }

    @Test fun carTakingTheSoundInAConversationIsAskedAgainAtTheNextAnswer() {
        talkStartsOnVoiceChannel()
        carTransient()
        car(AudioFocusStateType.AUDIO_FOCUS_STATE_LOSS_TRANSIENT, own = true)
        assertFalse(focus.granted)
        focus.request(true)
        assertEquals(listOf(AUDIO_FOCUS_GAIN_TRANSIENT, AUDIO_FOCUS_GAIN_TRANSIENT), sent)
    }

    /** A conversation that begins right after the player's RELEASE: its request waits, and so does the microphone. */
    @Test fun conversationRightAfterARelease() {
        mediaPlays()
        focus.request(false)
        carLoss()
        timer.advance(300)
        talkStartsOnVoiceChannel()
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_RELEASE), sent)
        assertFalse(focus.awaitTalkAnswer(20))
        timer.advance(CarFocus.AFTER_RELEASE_MS)
        assertEquals(AUDIO_FOCUS_GAIN_TRANSIENT, sent.last())
        assertFalse(focus.awaitTalkAnswer(20))
        carTransient()
        assertTrue(focus.awaitTalkAnswer(20))
        // Nothing played before it: the sound goes back to the car at the end.
        talkEndsOnVoiceChannel()
        assertEquals(AUDIO_FOCUS_RELEASE, sent.last())
    }

    @Test fun microphoneWaitsForTheCarsAnswer() {
        assertTrue(focus.awaitTalkAnswer(20)) // no conversation
        talkStartsOnVoiceChannel()
        assertFalse(focus.awaitTalkAnswer(20))
        val t = Thread { Thread.sleep(50); carTransient() }
        t.start()
        assertTrue(focus.awaitTalkAnswer(5_000))
        t.join()
    }

    @Test fun endedConversationFreesTheWaitingMicrophone() {
        talkStartsOnVoiceChannel()
        val t = Thread { Thread.sleep(50); talkEndsOnVoiceChannel() }
        t.start()
        assertTrue(focus.awaitTalkAnswer(5_000))
        t.join()
    }

    /** The old way in (the Gemini app): the sound moves to the voice channel and back with no conversation. */
    @Test fun channelMoveAloneKeepsTheFocusForAWhile() {
        mediaPlays()
        focus.hold()
        focus.voice = true
        timer.advance(CarFocus.HOLD_MS - 1)
        assertEquals(1, sent.size)
        timer.advance(1)
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_RELEASE), sent)
    }

    @Test fun channelMoveAsksForTheNewChannelsFocus() {
        mediaPlays()
        focus.hold()
        focus.voice = true
        focus.request(true)
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_GAIN_TRANSIENT), sent)
        assertFalse(focus.granted)
        carTransient()
        assertTrue(focus.granted)
    }

    @Test fun carsTransientLossIsAskedAboutAgain() {
        mediaPlays()
        car(AudioFocusStateType.AUDIO_FOCUS_STATE_LOSS_TRANSIENT, own = true)
        assertFalse(focus.granted)
        timer.advance(CarFocus.TRANSIENT_REGAIN_MS)
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_GAIN), sent)
        carGain()
        assertTrue(focus.granted)
    }

    /** A call: the car takes the sound, the player stops, the sound is given back, and asked for after the call. */
    @Test fun callInTheCar() {
        mediaPlays()
        car(AudioFocusStateType.AUDIO_FOCUS_STATE_LOSS_TRANSIENT, own = true)
        timer.advance(3_000)
        focus.request(false)
        carLoss()
        timer.advance(60_000)
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_RELEASE), sent)
        focus.request(true)
        assertEquals(listOf(AUDIO_FOCUS_GAIN, AUDIO_FOCUS_RELEASE, AUDIO_FOCUS_GAIN), sent)
    }

    @Test fun closedAsksForNothing() {
        mediaPlays()
        focus.close()
        focus.request(false)
        focus.talkStart()
        focus.talkAsk()
        focus.request(true)
        timer.advance(60_000)
        assertEquals(1, sent.size)
    }
}
