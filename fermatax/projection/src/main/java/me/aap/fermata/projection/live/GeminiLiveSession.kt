package me.aap.fermata.projection.live

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.SystemClock
import java.net.URLEncoder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import me.aap.fermata.projection.ProjectionVoice
import me.aap.fermata.projection.audio.CarMic
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject

/**
 * One voice conversation with Gemini through its Live API, with the user's own key: the car's microphone
 * (the phone's when the car has none) goes to Gemini as it is heard, Gemini's voice is played as the
 * phone's sound (which the projection sends to the car), and Gemini may call the [Config.tools].
 * <p>
 * It ends on [stop], when Gemini says goodbye (its end_conversation call), after [SILENCE_MS] with nobody
 * talking, after [MAX_MS] at the latest, and when the connection, the microphone or the sound goes. Every
 * end closes the microphone, the sound and the connection (see [end]); the limits are watched by a thread
 * of their own, so a stuck microphone or speaker cannot hold them up.
 * <p>
 * Privacy: nothing that is said is kept or logged, here or by the listener: the log gets states, counts and
 * close codes (the server's own words only for a session it refused before anything was said). The key is
 * in the connection's address and nowhere else; the connection follows no redirects.
 */
class GeminiLiveSession(private val config: Config, private val listener: Listener) {

    class Config(
        @JvmField val apiKey: String,
        @JvmField val model: String,
        /** A language code for Gemini's voice ("lt"), null: it follows the driver. */
        @JvmField val language: String?,
        @JvmField val voice: String?,
        @JvmField val instruction: String,
        @JvmField val tools: List<LiveProtocol.Tool>,
        @JvmField val search: Boolean,
        /**
         * The driver may talk over Gemini. Off: the microphone sends silence while Gemini's voice plays
         * (and [TAIL_MS] after), so the car's speakers are not heard as the driver.
         */
        @JvmField val bargeIn: Boolean,
        /** The phone's own microphone even when the car has one. */
        @JvmField val phoneMic: Boolean,
        /** See [LiveModels.thinkingBudget]. */
        @JvmField val thinkingBudget: Int?,
    )

    /**
     * Called on the session's own threads (any of them); [onEnded] may come before the last of the session's
     * threads has gone.
     */
    interface Listener {
        /** Ready and listening (false), or Gemini's voice plays (true). */
        fun onState(speaking: Boolean)

        /** Gemini asks for one of the tools; what comes back is told to Gemini. No blocking work here. */
        fun onTool(name: String, args: JSONObject): JSONObject

        /** Once, with an END_ reason; [detail] is for the log. */
        fun onEnded(reason: Int, detail: String)

        fun onLog(line: String)
    }

    private val ended = AtomicBoolean(false)
    private val startMs = SystemClock.elapsedRealtime()
    @Volatile private var client: OkHttpClient? = null
    @Volatile private var socket: WebSocket? = null
    @Volatile private var ready = false
    /** When somebody last talked (the driver heard, Gemini's voice ended, a tool was called). */
    @Volatile private var lastActivityMs = startMs
    @Volatile private var byeAtMs = 0L
    private val out = Player()
    private val micLock = Any()
    /** The open microphone; opened and closed under [micLock] only, never once [ended]. */
    private var mic: Mic? = null
    @Volatile private var micThread: Thread? = null
    @Volatile private var watchThread: Thread? = null
    private val answers = AtomicInteger()
    private val toolCalls = AtomicInteger()

    fun start() {
        val c = OkHttpClient.Builder()
            .connectTimeout(CONNECT_S, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(PING_S, TimeUnit.SECONDS)
            // The key is in the address: it goes to this one host and nowhere a redirect would point.
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        client = c
        val url = LiveProtocol.ENDPOINT + "?key=" + URLEncoder.encode(config.apiKey, "UTF-8")
        socket = c.newWebSocket(Request.Builder().url(url).build(), wsListener)
        watchThread = Thread(::watch, "xf-live-watch").apply { isDaemon = true; start() }
        if (ended.get()) watchThread?.interrupt()
    }

    /** The driver ends it. */
    fun stop() = end(END_USER, "")

    /** The server took the setup: the conversation began (false: it was refused or lost before that). */
    fun ran() = ready

    private fun since() = SystemClock.elapsedRealtime() - startMs

    private val wsListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (ended.get()) {
                webSocket.cancel()
                return
            }
            listener.onLog("live: connected in ${since()} ms, model ${config.model}")
            val tools = config.tools + LiveProtocol.Tool(END_TOOL, "End the voice conversation. Call it after saying goodbye.")
            webSocket.send(LiveProtocol.setup(config.model, config.language, config.voice, config.instruction, tools,
                config.search, config.thinkingBudget))
        }

        override fun onMessage(webSocket: WebSocket, text: String) = onServer(text)

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = onServer(bytes.utf8())

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            // Refused before anything was said: the server's words say why (a wrong model, a bad setup); they
            // cannot hold anything of a conversation then. Later only the code.
            val why = if (ready) "" else LiveProtocol.safeReason(reason)
            end(closeReason(code, reason), "close $code" + if (why.isEmpty()) "" else ": $why")
            try {
                webSocket.close(1000, null)
            } catch (e: RuntimeException) {
                // closed already
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val http = response?.code ?: 0
            val reason = when (http) {
                429 -> END_QUOTA
                401, 403 -> END_KEY
                else -> END_NETWORK
            }
            // The class only: an exception's message may hold the address.
            end(reason, t.javaClass.simpleName + if (http != 0) " http $http" else "")
        }
    }

    private fun onServer(text: String) {
        if (ended.get()) return
        for (e in LiveProtocol.parse(text)) {
            if (ended.get()) return
            val now = SystemClock.elapsedRealtime()
            when (e) {
                is LiveProtocol.Event.Ready -> if (!ready) {
                    ready = true
                    lastActivityMs = now
                    listener.onLog("live: ready in ${since()} ms")
                    out.start()
                    out.chime()
                    micThread = Thread(::micLoop, "xf-live-mic").apply { isDaemon = true; start() }
                    if (ended.get()) {
                        // Ended while these started: they see it too.
                        out.shutdown()
                        micThread?.interrupt()
                        return
                    }
                    listener.onState(false)
                }
                is LiveProtocol.Event.Audio -> {
                    lastActivityMs = now
                    out.play(e.pcm, e.rate)
                }
                is LiveProtocol.Event.Interrupted -> out.flush()
                is LiveProtocol.Event.TurnComplete -> out.turnDone = true
                is LiveProtocol.Event.ToolCall -> {
                    lastActivityMs = now
                    toolCalls.incrementAndGet()
                    val result = if (e.name == END_TOOL) {
                        byeAtMs = now
                        JSONObject().put("status", "ok")
                    } else {
                        try {
                            listener.onTool(e.name, e.args)
                        } catch (x: RuntimeException) {
                            JSONObject().put("error", "failed")
                        }
                    }
                    socket?.send(LiveProtocol.toolResponse(e.id, e.name, result))
                }
                is LiveProtocol.Event.Heard -> lastActivityMs = now
                is LiveProtocol.Event.GoAway -> listener.onLog("live: the server will close the connection soon")
            }
        }
    }

    private fun closeReason(code: Int, reason: String): Int {
        val r = reason.lowercase()
        return when {
            "api key" in r || "api_key" in r || "permission" in r -> END_KEY
            // ("deadline exceeded" is the server being slow, not a limit of the key.)
            "quota" in r || "exhausted" in r || "rate limit" in r || ("exceeded" in r && "deadline" !in r) -> END_QUOTA
            code == 1000 -> END_SERVER
            else -> END_REFUSED
        }
    }

    /** The limits, on a thread that neither the microphone nor the speaker can hold up. */
    private fun watch() {
        try {
            while (!ended.get()) {
                Thread.sleep(200)
                val now = SystemClock.elapsedRealtime()
                val bye = byeAtMs
                if (now - startMs > MAX_MS) {
                    end(END_LIMIT, "")
                } else if (!ready) {
                    if (now - startMs > READY_MS) end(END_NETWORK, "not ready in time")
                } else if (bye != 0L) {
                    // Its goodbye has been said, and has had the time to reach the car's speakers.
                    val said = !out.busy() && (out.turnDone || now - bye > BYE_MAX_MS) &&
                        now - max(bye, out.quietAtMs) > BYE_TAIL_MS
                    if (said || now - bye > BYE_HARD_MS) end(END_BYE, "")
                } else if (!out.busy() && now - lastActivityMs > SILENCE_MS) {
                    end(END_SILENCE, "")
                }
            }
        } catch (e: InterruptedException) {
            // ended
        }
    }

    /** The one way out: everything the session holds is let go here, whoever ends it. */
    private fun end(reason: Int, detail: String) {
        if (!ended.compareAndSet(false, true)) return
        val s = socket
        try {
            // Not connected yet or broken: nothing to say goodbye to.
            if (!ready || reason == END_NETWORK) s?.cancel() else s?.close(1000, null)
        } catch (e: RuntimeException) {
            // closed already
        }
        client?.let {
            it.dispatcher.executorService.shutdown()
            it.connectionPool.evictAll()
        }
        closeMic()
        out.shutdown()
        micThread?.interrupt()
        watchThread?.interrupt()
        listener.onLog("live: ended, reason $reason, ${since() / 1000} s, answers ${answers.get()}, tools ${toolCalls.get()}" +
            if (detail.isEmpty()) "" else " ($detail)")
        listener.onEnded(reason, detail)
    }

    // ------------------------------------------------------------------ Gemini's voice

    private class Chunk(val pcm: ByteArray, val rate: Int, val voice: Boolean)

    private inner class Player : Thread("xf-live-out") {
        private val queue = LinkedBlockingQueue<Chunk>()
        private val voiceQueued = AtomicInteger()
        private val queuedBytes = AtomicInteger()
        @Volatile private var track: AudioTrack? = null
        private var trackRate = 0
        /** Frames given to the track since it was made or flushed. */
        private var written = 0L
        private var lastHead = -1L
        private var lastHeadMs = 0L
        @Volatile private var speaking = false
        @Volatile private var flushAsked = false
        /** The server closed Gemini's turn (or nothing of one came yet). */
        @Volatile var turnDone = true
        private var shownSpeaking = false
        /** When Gemini's voice (or the start sound) last ended. */
        @Volatile var quietAtMs = 0L

        init {
            isDaemon = true
        }

        /** Gemini's voice is playing or about to. */
        fun busy() = speaking || voiceQueued.get() > 0

        fun play(pcm: ByteArray, rate: Int) {
            if (queuedBytes.addAndGet(pcm.size) > MAX_QUEUED_BYTES) {
                end(END_AUDIO, "too much sound waiting")
                return
            }
            turnDone = false
            voiceQueued.incrementAndGet()
            queue.offer(Chunk(pcm, rate, true))
        }

        /** Two short rising notes: the driver may talk now. */
        fun chime() {
            val rate = 24_000
            val n = rate * 220 / 1000
            val pcm = ByteArray(n * 2)
            val fade = rate * 12 / 1000
            val half = n / 2
            for (i in 0 until n) {
                val k = i % half
                val env = min(1.0, min(k, half - k).toDouble() / fade)
                val v = (sin(2 * PI * (if (i < half) 660 else 880) * i / rate) * env * 0.22 * 32767).toInt()
                pcm[2 * i] = v.toByte()
                pcm[2 * i + 1] = (v shr 8).toByte()
            }
            queue.offer(Chunk(pcm, rate, false))
        }

        /** The driver talked over Gemini: what is not played yet goes. */
        fun flush() {
            queue.clear()
            voiceQueued.set(0)
            queuedBytes.set(0)
            turnDone = true
            flushAsked = true
        }

        /** The session ended: a write that waits for the speaker comes back, and the thread goes. */
        fun shutdown() {
            try {
                track?.pause()
            } catch (e: RuntimeException) {
                // gone already
            }
            interrupt()
        }

        override fun run() {
            try {
                while (!ended.get()) {
                    if (flushAsked) {
                        flushAsked = false
                        track?.let { it.pause(); it.flush(); it.play() }
                        written = 0
                        lastHead = -1
                        if (speaking) quiet()
                    }
                    val c = queue.poll(50, TimeUnit.MILLISECONDS)
                    if (c == null) {
                        idle()
                        continue
                    }
                    if (c.voice) {
                        voiceQueued.updateAndGet { max(0, it - 1) }
                        queuedBytes.updateAndGet { max(0, it - c.pcm.size) }
                    }
                    val t = trackFor(c.rate)
                    if (t == null) {
                        end(END_AUDIO, "no audio track")
                        return
                    }
                    if (c.voice && !speaking) {
                        speaking = true
                        answers.incrementAndGet()
                        if (!shownSpeaking) {
                            shownSpeaking = true
                            listener.onState(true)
                        }
                    }
                    var off = 0
                    while (off < c.pcm.size && !ended.get() && !flushAsked) {
                        val n = t.write(c.pcm, off, min(c.pcm.size - off, WRITE_BYTES), AudioTrack.WRITE_BLOCKING)
                        if (n < 0) {
                            end(END_AUDIO, "write $n")
                            return
                        }
                        if (n == 0) break // paused under us: a flush or the end
                        off += n
                        written += n / 2
                    }
                    // The start sound too keeps the microphone resting until the car has played it.
                    if (!c.voice) quietAtMs = SystemClock.elapsedRealtime()
                }
            } catch (e: InterruptedException) {
                // ended
            } catch (e: RuntimeException) {
                end(END_AUDIO, e.javaClass.simpleName)
            } finally {
                val t = track
                track = null
                release(t)
            }
        }

        /** Nothing to write: has the track played all it was given? Then Gemini is quiet. */
        private fun idle() {
            val now = SystemClock.elapsedRealtime()
            if (speaking) {
                val head = track?.let { it.playbackHeadPosition.toLong() and 0xffffffffL } ?: Long.MAX_VALUE
                if (head != lastHead) {
                    lastHead = head
                    lastHeadMs = now
                }
                // Played out, or a speaker that stopped taking sound: quiet either way.
                if (head >= written || now - lastHeadMs > STALL_MS) quiet()
            }
            if (speaking || voiceQueued.get() > 0) return
            if (turnDone && shownSpeaking) {
                shownSpeaking = false
                listener.onState(false)
            }
        }

        private fun quiet() {
            speaking = false
            lastHead = -1
            quietAtMs = SystemClock.elapsedRealtime()
            lastActivityMs = quietAtMs
        }

        private fun release(t: AudioTrack?) {
            if (t == null) return
            try {
                t.pause()
                t.flush()
            } catch (e: RuntimeException) {
                // not playing
            }
            try {
                t.release()
            } catch (e: RuntimeException) {
                // gone already
            }
        }

        private fun trackFor(rate: Int): AudioTrack? {
            track?.let { if (trackRate == rate) return it }
            val old = track
            track = null
            release(old)
            written = 0
            lastHead = -1
            var made: AudioTrack? = null
            return try {
                val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val t = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(max(min, rate * 2 * BUFFER_MS / 1000))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                made = t
                t.play()
                track = t
                trackRate = rate
                t
            } catch (e: RuntimeException) {
                release(made)
                listener.onLog("live: no audio track: " + e.javaClass.simpleName)
                null
            }
        }
    }

    // ------------------------------------------------------------------ the microphone

    private abstract class Mic(val name: String, val rate: Int) {
        private val closed = AtomicBoolean(false)

        /** The next samples; null: none within a few hundred ms. */
        abstract fun read(): ShortArray?
        abstract fun alive(): Boolean
        protected abstract fun release()

        fun close() {
            if (closed.compareAndSet(false, true)) release()
        }
    }

    private fun carMic(): Mic? {
        val r = CarMic.rate()
        if (r < 8_000 || r > 48_000 || !CarMic.open(MAX_MS + 10_000)) return null
        return object : Mic("car", r) {
            override fun read() = CarMic.read(300)?.pcm
            override fun alive() = CarMic.isOpen()
            override fun release() = CarMic.close()
        }
    }

    @SuppressLint("MissingPermission") // refused: a SecurityException, and there is no microphone then
    private fun phoneMic(): Mic? {
        val r = 16_000
        var made: AudioRecord? = null
        try {
            val min = AudioRecord.getMinBufferSize(r, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) return null
            val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, r, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, max(min, r))
            made = rec
            if (rec.state == AudioRecord.STATE_INITIALIZED) {
                rec.startRecording()
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    made = null
                    return object : Mic("phone", r) {
                        private val buf = ShortArray(r / 10)
                        @Volatile private var ok = true
                        override fun read(): ShortArray? {
                            if (!ok) return null
                            val n = rec.read(buf, 0, buf.size)
                            if (n <= 0) ok = false // an error, or stopped under us
                            return if (n > 0) buf.copyOf(n) else null
                        }

                        override fun alive() = ok
                        override fun release() {
                            ok = false
                            try {
                                rec.stop() // a read that waits comes back
                            } catch (e: RuntimeException) {
                                // not recording
                            }
                            try {
                                rec.release()
                            } catch (e: RuntimeException) {
                                // gone already
                            }
                        }
                    }
                }
            }
        } catch (e: RuntimeException) {
            listener.onLog("live: no phone microphone: " + e.javaClass.simpleName)
        } finally {
            try {
                made?.release()
            } catch (e: RuntimeException) {
                // gone already
            }
        }
        return null
    }

    /** Opens a microphone unless the session is over; [end] closes what was opened here. */
    private fun openMic(car: Boolean): Mic? {
        synchronized(micLock) {
            if (ended.get()) return null
            val m = (if (car) carMic() else null) ?: phoneMic()
            mic = m
            return m
        }
    }

    private fun closeMic() {
        synchronized(micLock) {
            val m = mic
            mic = null
            try {
                m?.close()
            } catch (e: RuntimeException) {
                // closed already
            }
        }
    }

    private fun micLoop() {
        // Android Auto's order: the car has answered the request for its sound before its microphone opens
        // (not under the lock: the end of the session must not wait for the car).
        if (!config.phoneMic && !ProjectionVoice.awaitCar(CAR_ANSWER_MS)) {
            listener.onLog("live: the car has not answered for its sound yet")
        }
        var m: Mic = openMic(!config.phoneMic) ?: run {
            end(END_MIC, "no microphone")
            return
        }
        listener.onLog("live: microphone ${m.name} ${m.rate} Hz")
        try {
            var buf = ByteArray(m.rate / 10 * 2) // 100 ms a message
            var n = 0
            var got = false
            val micSince = SystemClock.elapsedRealtime()
            while (!ended.get()) {
                val s = m.read()
                if (ended.get()) break
                val now = SystemClock.elapsedRealtime()
                if (s == null) {
                    val car = !got && m.name == "car"
                    if (m.alive() && !(car && now - micSince > CAR_MIC_WAIT_MS)) continue
                    if (!car) {
                        end(END_MIC, m.name + " microphone closed")
                        break
                    }
                    // The car refused its microphone (or gives nothing): the phone's own instead.
                    closeMic()
                    val phone = openMic(false)
                    if (phone == null) {
                        end(END_MIC, "the car gave no sound and the phone has no microphone for us")
                        break
                    }
                    m = phone
                    buf = ByteArray(m.rate / 10 * 2)
                    n = 0
                    listener.onLog("live: microphone ${m.name} ${m.rate} Hz (the car gave none)")
                    continue
                }
                got = true
                // Gemini's own voice from the car's speakers must not come back to it as the driver's, and
                // after its goodbye nothing more is heard.
                val mute = byeAtMs != 0L || (!config.bargeIn && (out.busy() || now - out.quietAtMs < TAIL_MS))
                for (v in s) {
                    val x = if (mute) 0 else v.toInt()
                    buf[n++] = x.toByte()
                    buf[n++] = (x shr 8).toByte()
                    if (n == buf.size) {
                        socket?.send(LiveProtocol.audio(buf, n, m.rate))
                        n = 0
                    }
                }
            }
        } catch (e: RuntimeException) {
            end(END_MIC, e.javaClass.simpleName)
        } finally {
            closeMic()
        }
    }

    companion object {
        /** The driver ended it. */
        const val END_USER = 0
        /** Gemini said goodbye. */
        const val END_BYE = 1
        const val END_SILENCE = 2
        const val END_LIMIT = 3
        const val END_NETWORK = 4
        /** The key was refused. */
        const val END_KEY = 5
        /** The key's limit is used up. */
        const val END_QUOTA = 6
        const val END_MIC = 7
        /** The server refused the session (its reason is in the detail). */
        const val END_REFUSED = 8
        /** The server closed a session that ran. */
        const val END_SERVER = 9
        const val END_AUDIO = 10

        /** The function Gemini calls to end the conversation; the session answers it itself. */
        const val END_TOOL = "end_conversation"

        const val MAX_MS = 5 * 60_000L
        const val SILENCE_MS = 15_000L
        /** Connected and set up within this, or it is the network's fault. */
        const val READY_MS = 15_000L
        /**
         * How long after Gemini's voice ended on the phone it may still sound in the car (the capture and the
         * car's own buffer, about a second): the microphone stays muted that long.
         */
        const val TAIL_MS = 1_200L
        const val BYE_TAIL_MS = 2_000L
        /** A goodbye whose turn the server never closes ends this long after it (once its voice is over). */
        private const val BYE_MAX_MS = 6_000L
        /** And this long after it whatever the speaker does. */
        private const val BYE_HARD_MS = 20_000L
        /** A car that opened its microphone and sends nothing for this long: the phone's own instead. */
        private const val CAR_MIC_WAIT_MS = 3_000L
        /** The longest the car's microphone waits for the car's answer to the request for its sound. */
        private const val CAR_ANSWER_MS = 1_200L
        /** A speaker that takes no sound for this long has stopped. */
        private const val STALL_MS = 2_000L
        /** About two minutes of Gemini's voice waiting to be played: something is wrong. */
        private const val MAX_QUEUED_BYTES = 6_000_000
        private const val CONNECT_S = 8L
        private const val PING_S = 15L
        private const val BUFFER_MS = 300
        private const val WRITE_BYTES = 4_800
    }
}
