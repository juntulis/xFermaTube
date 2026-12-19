// Not derived from AARE: this file is part of the xFermaTube glue (GPL-3.0-or-later).
package me.aap.fermata.projection.audio

import aap_protobuf.service.control.message.AudioFocusRequestTypeOuterClass.AudioFocusRequestType
import aap_protobuf.service.control.message.AudioFocusStateTypeOuterClass.AudioFocusStateType

/**
 * The car's audio focus for the sound we send it: asked for when sound starts, given back after it.
 * A head unit that doesn't answer is asked again a few times, then taken as agreeing.
 *
 * A voice conversation ([talkStart] .. [talkEnd]) is one piece for the car, as Android Auto's assistant is:
 * the focus is asked for once at its start (before the microphone opens), kept between the answers and,
 * at the end, goes straight back to what played before, with no RELEASE on the way. The Taycan showed why
 * (2026-12-18): while its microphone is open it does not answer a RELEASE at all; it answers when the
 * microphone closes, and the GAIN our player sent a moment later then lost to the car's own source: the
 * stream was acked and played nowhere until a Bluetooth call or a new session.
 *
 * No Android classes here (the timer, the clock and the log are given), so the rules are unit tested.
 */
class CarFocus(
    /** Sends a focus request to the car. */
    private val car: (AudioFocusRequestType) -> Unit,
    private val timer: Timer,
    /** Milliseconds that only grow. */
    private val now: () -> Long,
    private val log: (String) -> Unit,
) : CarAudioOut.Focus {

    /** Runs things later on one thread (the main one). */
    interface Timer {
        fun post(r: Runnable, delayMs: Long)
        fun cancel(r: Runnable)
    }

    private val lock = Object()
    @Volatile private var carGranted = false
    private var answered = false
    @Volatile private var wanted = false
    @Volatile private var asks = 0
    private var closed = false

    /** The stream is the voice channel's: the focus is asked for a while only, as Android Auto's assistant does. */
    @Volatile var voice = false

    /** What we last asked the car for; null: nothing, or given back since. */
    private var current: AudioFocusRequestType? = null

    /** The request waits for the car to take in our RELEASE ([askLate]). */
    private var late = false

    /** A voice conversation runs. */
    private var talk = false

    /** Our media sound had the car's focus when the conversation began. */
    private var talkOverMedia = false

    /** The sound is moving to the other channel, or back after a conversation: no RELEASE meanwhile. */
    private var held = false

    /** The car's last answer was a plain LOSS (not transient): it won't hand the focus back by itself. */
    private var lostForGood = false

    /** The car's last answer, for [trace]. */
    @Volatile private var last = "none"

    /** Waits before asking again after a transient loss; grows while the car keeps saying no. */
    private var afterTransientMs = TRANSIENT_REGAIN_MS

    /** When the car last had our RELEASE (sent, or answered: see [onCar]); with [released]. */
    private var lastReleaseMs = 0L
    private var released = false

    /** Our RELEASE has no answer from the car yet. */
    private var releaseOpen = false

    /** The stream that speaks for the focus now ([forStream]); null while the sound moves on ([hold]). */
    @Volatile private var owner: Any? = null

    private fun gain() = if (voice) AudioFocusRequestType.AUDIO_FOCUS_GAIN_TRANSIENT else AudioFocusRequestType.AUDIO_FOCUS_GAIN

    /** Something still needs the focus that was asked for. */
    private fun needed() = wanted || talk || held

    /** We have it from the car, or asked and the answer is on its way. */
    private fun holdsOrAsks(type: AudioFocusRequestType) = current == type && (carGranted || asks > 0)

    private val retry = Runnable { synchronized(lock) { checkAnswer() } }

    private val askLate = Runnable {
        synchronized(lock) {
            late = false
            // (A grant that came meanwhile stays: this may be the second asking after a late answer, see onCar.)
            if (!closed && needed()) sendGain(keepGrant = true)
            lock.notifyAll()
        }
    }

    /**
     * The car took the focus for a while (its call channel, its assistant) and our sound still wants to play.
     * The Taycan never hands it back by itself (2026-12-10: after Gemini opened the car's Bluetooth call channel,
     * the car kept acking our stream and played nothing until a 3 s pause re-asked), so ask again now and then.
     */
    private val regainTransient = Runnable {
        synchronized(lock) {
            if (closed || !wanted || carGranted) return@synchronized
            log("asking the car for the audio focus again after its transient loss")
            ask(true)
        }
    }

    private val holdOver = Runnable {
        synchronized(lock) {
            if (!held) return@synchronized
            held = false
            // Nothing played on the new channel (or after the conversation): the focus goes back to the car after all.
            if (!closed && !wanted && !talk && current != null) release()
        }
    }

    override val granted: Boolean get() = carGranted || (wanted && asks > FOCUS_ASKS)

    /** For the log after an assistant session: what we want, what the car said, how often we asked. */
    fun trace(): String = "wanted $wanted, car granted $carGranted, car's last answer $last, asks $asks"

    override fun request(playing: Boolean) = synchronized(lock) { ask(playing) }

    /**
     * A new stream's own way to the focus. Once the sound moved on ([hold]) or a newer stream took over, the
     * stream asks for nothing more: its thread may end late (a blocked read) and would otherwise ask or
     * release under the next stream. Checked under the same lock as the move, so a request can't slip in
     * between the two.
     */
    fun forStream(): CarAudioOut.Focus {
        val token = Any()
        synchronized(lock) { owner = token }
        return object : CarAudioOut.Focus {
            override fun request(playing: Boolean) = synchronized(lock) { if (owner === token) ask(playing) }
            override val granted: Boolean get() = owner === token && this@CarFocus.granted
        }
    }

    /**
     * The sound is moving to the other channel: the old stream's release is not sent to the car, and the next
     * stream waits for the car's answer to its own request (the old grant was for the other channel).
     */
    fun hold() = synchronized(lock) {
        owner = null
        if (closed) return@synchronized
        held = true
        wanted = false
        carGranted = false
        asks = 0
        cancelAsk()
        timer.cancel(regainTransient)
        timer.cancel(holdOver)
        timer.post(holdOver, HOLD_MS)
    }

    /** A voice conversation begins. Before the sound moves to its channel ([hold]). */
    fun talkStart() = synchronized(lock) {
        if (closed || talk) return@synchronized
        talk = true
        talkOverMedia = holdsOrAsks(AudioFocusRequestType.AUDIO_FOCUS_GAIN)
        log("conversation: the car's sound is asked for once and kept" + if (talkOverMedia) ", over our media" else "")
    }

    /**
     * The conversation's channel is chosen ([voice]): its focus is asked for now, so the car has answered
     * before the microphone opens. Android Auto asks at the start of a voice session, not at the first sound.
     */
    fun talkAsk() = synchronized(lock) {
        if (closed || !talk || holdsOrAsks(gain())) return@synchronized
        cancelAsk()
        timer.cancel(regainTransient)
        sendGain()
    }

    /**
     * The conversation is over: the microphone is closed and the sound is back on its own channel.
     * What played before gets the focus back at once, as Android Auto gives it to the media app under its
     * assistant; when nothing played, the focus goes back to the car.
     */
    fun talkEnd() = synchronized(lock) {
        if (!talk) return@synchronized
        talk = false
        val back = talkOverMedia
        talkOverMedia = false
        lock.notifyAll()
        if (closed) return@synchronized
        if (back) {
            if (!wanted) {
                // The player needs a moment to play again; when it doesn't, the focus goes back after all.
                held = true
                timer.cancel(holdOver)
                timer.post(holdOver, HOLD_MS)
            }
            if (!holdsOrAsks(gain())) {
                cancelAsk()
                timer.cancel(regainTransient)
                sendGain()
            }
        } else if (!wanted) {
            // (A stream that still plays the last words gives it back itself when it ends.)
            held = false
            timer.cancel(holdOver)
            if (current != null) release() else cancelAsk()
        }
    }

    /**
     * For the thread that opens the microphone: waits up to [maxMs] for the car's answer to what the
     * conversation asked for. False: still no answer.
     */
    fun awaitTalkAnswer(maxMs: Long): Boolean {
        val end = System.nanoTime() + maxMs * 1_000_000L
        synchronized(lock) {
            while (!closed && talk && (late || (asks in 1..FOCUS_ASKS && !answered))) {
                val left = (end - System.nanoTime()) / 1_000_000L
                if (left <= 0) return false
                try {
                    lock.wait(left)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
            return true
        }
    }

    private fun ask(playing: Boolean) {
        wanted = playing
        if (closed) return
        if (playing) {
            held = false
            timer.cancel(holdOver)
            // Ours already, or asked for and on its way: a conversation asked at its start, and at its end
            // for what played before.
            if (holdsOrAsks(gain())) return
            cancelAsk()
            timer.cancel(regainTransient)
            sendGain()
        } else {
            afterTransientMs = TRANSIENT_REGAIN_MS
            timer.cancel(regainTransient)
            // Kept between a conversation's answers, and while the sound moves between the channels.
            if (talk || held) return
            // After the stream's STOP and its last data.
            release()
        }
    }

    private fun cancelAsk() {
        timer.cancel(retry)
        timer.cancel(askLate)
        late = false
    }

    /** Asks now, or once the car has had the time to take in our RELEASE. */
    private fun sendGain(keepGrant: Boolean = false) {
        // Not straight after our own RELEASE: the car is still on its way back to its own source and would
        // end up there over this request (2026-12-15: a second of sound, then silence, still acking).
        // The sound waits in the stream meanwhile.
        val wait = if (released) lastReleaseMs + AFTER_RELEASE_MS - now() else 0L
        if (wait > 0) {
            asks = 0
            late = true
            timer.post(askLate, wait)
            return
        }
        val type = gain()
        if (!(keepGrant && carGranted && current == type)) carGranted = false
        current = type
        answered = false
        asks = 1
        log("car audio focus: asking for " + type.name.removePrefix("AUDIO_FOCUS_"))
        car(type)
        timer.post(retry, FOCUS_RETRY_MS)
    }

    private fun release() {
        held = false
        timer.cancel(holdOver)
        cancelAsk()
        current = null
        carGranted = false
        asks = 0
        released = true
        releaseOpen = true
        lastReleaseMs = now()
        log("car audio focus: giving it back")
        car(AudioFocusRequestType.AUDIO_FOCUS_RELEASE)
    }

    private fun checkAnswer() {
        if (closed || !needed() || answered || carGranted) return
        val type = current ?: return
        if (++asks > FOCUS_ASKS) {
            log("the car never answered the audio focus request: playing anyway")
            lock.notifyAll()
            return
        }
        car(type)
        timer.post(retry, FOCUS_RETRY_MS)
    }

    /**
     * The user is back on our screen while our sound still plays but the car took the focus
     * (its radio, a call, the assistant): ask again, as a phone app would when the user presses play.
     */
    fun regain() = synchronized(lock) {
        // Only after a plain LOSS (the user chose the radio, say): a transient one (a call, the car's
        // assistant) the car ends itself, and asking then would cut into it.
        if (closed || !wanted || carGranted || asks > 0 || late || !lostForGood) return@synchronized
        log("back on our screen while our sound plays: asking the car for the audio focus again")
        ask(true)
    }

    /** The car's word on the focus: its answer to us, or its own change ([unsolicited]). */
    fun onCar(state: AudioFocusStateType, unsolicited: Boolean): Unit = synchronized(lock) {
        answered = true
        last = state.name.removePrefix("AUDIO_FOCUS_STATE_")
        lostForGood = state == AudioFocusStateType.AUDIO_FOCUS_STATE_LOSS
        carGranted = when (state) {
            AudioFocusStateType.AUDIO_FOCUS_STATE_GAIN, AudioFocusStateType.AUDIO_FOCUS_STATE_GAIN_MEDIA_ONLY,
            AudioFocusStateType.AUDIO_FOCUS_STATE_GAIN_TRANSIENT,
            AudioFocusStateType.AUDIO_FOCUS_STATE_LOSS_TRANSIENT_CAN_DUCK -> true
            AudioFocusStateType.AUDIO_FOCUS_STATE_GAIN_TRANSIENT_GUIDANCE_ONLY -> voice
            else -> false
        }
        // The car's own LOSS ends our "playing anyway" too.
        if (!carGranted) asks = 0
        // The car has our RELEASE only now (the Taycan answers one sent under its open microphone when the
        // microphone closes): a new request keeps its distance from this moment.
        if (!carGranted && current == null && released) lastReleaseMs = now()
        // The same answer, but after we already asked again: it is not the car's word on the new request, and
        // that request was too close to it. Asked once more at the right distance (else a stream that plays
        // on would never ask again and stay silent).
        val lateAnswer = releaseOpen && !unsolicited && current != null &&
            state == AudioFocusStateType.AUDIO_FOCUS_STATE_LOSS
        if (!unsolicited) releaseOpen = false
        if (lateAnswer && !closed) {
            cancelAsk()
            lastReleaseMs = now()
            if (needed()) {
                log("car audio focus: the car answered our earlier giving back only now, asking again in a moment")
                lostForGood = false
                late = true
                timer.post(askLate, AFTER_RELEASE_MS)
            }
        }
        timer.cancel(regainTransient)
        if (carGranted) {
            afterTransientMs = TRANSIENT_REGAIN_MS
        } else if (wanted && state == AudioFocusStateType.AUDIO_FOCUS_STATE_LOSS_TRANSIENT) {
            timer.post(regainTransient, afterTransientMs)
            afterTransientMs = minOf(afterTransientMs * 2, TRANSIENT_REGAIN_MAX_MS)
        }
        log("car audio focus $last" + if (unsolicited) " (car's own)" else "")
        lock.notifyAll()
    }

    fun close() = synchronized(lock) {
        closed = true
        owner = null
        cancelAsk()
        timer.cancel(regainTransient)
        timer.cancel(holdOver)
        lock.notifyAll()
    }

    companion object {
        const val FOCUS_RETRY_MS = 500L
        /** First wait before asking for the audio focus again after the car's transient loss, and the longest. */
        const val TRANSIENT_REGAIN_MS = 4_000L
        const val TRANSIENT_REGAIN_MAX_MS = 16_000L
        /** How long the focus is kept with no stream while the sound moves between the car's channels. */
        const val HOLD_MS = 5_000L
        /** The soonest a new focus request follows our own RELEASE. */
        const val AFTER_RELEASE_MS = 1_500L
        const val FOCUS_ASKS = 3
    }
}
