// A minimal phone-side Android Auto session for xFermata, modelled on AARE's CarSession (GPL-3):
// video (virtual display -> hardware encoder -> head unit), touch, the phone's sound on the
// car's media channel, and the car's sensors (night mode for the car UI). No Bluetooth or navigation yet.
package me.aap.fermata.projection

import aap_protobuf.service.ServiceOuterClass.Service
import aap_protobuf.service.control.message.AudioFocusNotificationOuterClass.AudioFocusNotification
import aap_protobuf.service.control.message.AudioFocusRequestTypeOuterClass.AudioFocusRequestType
import aap_protobuf.service.control.message.AudioFocusStateTypeOuterClass.AudioFocusStateType
import aap_protobuf.service.control.message.ServiceDiscoveryResponseOuterClass.ServiceDiscoveryResponse
import aap_protobuf.service.media.shared.message.AudioConfigurationOuterClass.AudioConfiguration
import aap_protobuf.service.media.sink.message.AudioStreamTypeOuterClass.AudioStreamType
import aap_protobuf.service.inputsource.message.InputReportOuterClass.InputReport
import aap_protobuf.service.inputsource.message.PointerActionOuterClass.PointerAction
import aap_protobuf.service.media.shared.message.InsetsOuterClass.Insets
import aap_protobuf.service.media.shared.message.MediaCodecTypeOuterClass.MediaCodecType
import aap_protobuf.service.media.sink.message.VideoCodecResolutionTypeOuterClass.VideoCodecResolutionType
import aap_protobuf.service.media.sink.message.VideoConfigurationOuterClass.VideoConfiguration
import aap_protobuf.service.media.sink.message.VideoFrameRateTypeOuterClass.VideoFrameRateType
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import me.aap.fermata.projection.ProjLog as Log
import android.view.View
import me.aap.fermata.projection.audio.CarAudioOut
import me.aap.fermata.projection.audio.CarFocus
import me.aap.fermata.projection.audio.PcmSource
import me.aap.fermata.projection.calibration.CalState
import me.aap.fermata.projection.calibration.CalibrationController
import me.aap.fermata.projection.calibration.CalibrationOverlayView
import me.aap.fermata.projection.calibration.TouchCalibration
import me.aap.fermata.projection.calibration.TouchCalibrationStore
import me.aap.fermata.projection.video.BitrateController
import me.aap.fermata.projection.video.KeptScreen
import me.aap.fermata.projection.video.ProjectionDisplay
import me.aap.fermata.projection.video.VideoEncoder
import net.prototux.aare.aap.AapLog
import net.prototux.aare.aap.AapSession
import net.prototux.aare.aap.PhoneDescription
import net.prototux.aare.aap.PhoneIdentity
import net.prototux.aare.aap.Priority
import net.prototux.aare.aap.ServiceChannel
import net.prototux.aare.aap.SessionOptions
import net.prototux.aare.aap.Transport
import net.prototux.aare.aap.channels.AudioChannel
import net.prototux.aare.aap.channels.InputChannel
import net.prototux.aare.aap.channels.MicrophoneChannel
import net.prototux.aare.aap.channels.SensorChannel
import aap_protobuf.service.sensorsource.message.SensorBatchOuterClass.SensorBatch
import aap_protobuf.service.sensorsource.message.SensorTypeOuterClass.SensorType
import net.prototux.aare.aap.channels.VideoChannel
import net.prototux.aare.aap.channels.WifiProjectionChannel
import me.aap.fermata.projection.transport.wireless.CableWifi

/** What the car screen shows: a view made for the projected display, sized to [ProjectionLayout]. */
fun interface ProjectionContent {
    fun createView(context: Context, info: ProjectionInfo): View
}

/** The running projection, for the content. */
data class ProjectionInfo(
    val headUnitName: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val densityDpi: Int,
    val layout: ProjectionLayout,
    /** The virtual display the content is on. */
    val displayId: Int,
)

class ProjectionSession(
    private val context: Context,
    transport: Transport,
    identity: PhoneIdentity,
    private val content: ProjectionContent,
    private val listener: Listener,
    /** Makes the app's car UI for each projected display; null shows [content] instead. */
    private val ui: (() -> ProjectionUi?)? = null,
    /** The largest short side we encode (720 keeps the phone cool; the car scales it up). */
    private val maxVideoHeight: Int = 1080,
    /** The phone's sound for the car's media channel; null leaves the sound on the phone. */
    private val audioSource: PcmSource.Factory? = null,
    /** The Bluetooth address of the car on a wireless link; null on a cable. */
    val car: String? = null,
    instanceId: String? = null,
    /** The most frames a second the car screen is sent with: the setting ([ProjectionPrefs.fps]), 60 or 30. */
    private val maxFps: Int = 60,
    /** Main thread. Hands over the screen kept from the last session, once; it is this session's from then on. */
    private val kept: (() -> KeptScreen?)? = null,
) : AapSession.Callbacks {

    /** Wireless links: the phone sends pings and tells its stable id, as Android Auto does. */
    val wireless: Boolean get() = car != null

    /** Set by [ProjectionService] when a cable takes over: this session's Bluetooth link outlives it. */
    var linkStays = false

    interface Listener {
        fun onStatus(session: ProjectionSession, status: String)
        fun onEnded(session: ProjectionSession, reason: String)
    }

    private val main = Handler(Looper.getMainLooper())
    private val aap = AapSession(
        transport, identity,
        PhoneDescription(deviceName = Build.MODEL ?: "Android", label = "xFermaTube", instanceId = instanceId),
        this, Logger,
        SessionOptions(sendPings = car != null, clockNanos = SystemClock::elapsedRealtimeNanos),
    )

    @Volatile private var video: VideoChannel? = null
    @Volatile private var mediaAudio: AudioChannel? = null
    /** The car's voice channel (guidance), when it has one: see [ProjectionVoice]. */
    @Volatile private var voiceAudio: AudioChannel? = null
    /** Main thread: a voice assistant session wants the sound on the voice channel. */
    private var voiceOn = false
    @Volatile private var sensors: SensorChannel? = null
    @Volatile private var mic: MicrophoneChannel? = null
    /** Cable sessions only: the car's Wi-Fi for the helper's start (see [CarWifiAccess]). */
    @Volatile private var cableWifi: CableWifi? = null
    @Volatile private var audioOut: CarAudioOut? = null
    @Volatile private var audioRetries = 0
    @Volatile private var encoder: VideoEncoder? = null
    @Volatile private var display: ProjectionDisplay? = null
    @Volatile private var touch: TouchMapper? = null
    @Volatile private var touchSize: Pair<Int, Int>? = null
    /** What the running projection's [touch] is built from (main thread): its layout, the car's largest visible size. */
    private var touchLayout: ProjectionLayout? = null
    private var nativeVisible: Pair<Int, Int>? = null
    @Volatile private var offeredVideo: List<VideoConfiguration> = emptyList()
    @Volatile private var closed = false
    /** The session ended by a failure (the link dropped, a timeout), not by a bye-bye from either side. */
    @Volatile var failed = false
        private set
    @Volatile private var lastFrameMs = 0L
    @Volatile var headUnitName: String = ""
        private set

    /** Set when the head unit refused the phone certificate (see [AapSession.certificateRefusal]). */
    val certificateRefusal get() = aap.certificateRefusal

    fun start() {
        aap.start()
        listener.onStatus(this, "Connecting to the car")
    }

    /** Main thread. */
    fun stop() {
        // Over for the UI from here on, though the car's answer to the bye-bye takes up to a second.
        stopping = true
        linkBack?.let { main.removeCallbacks(it) }
        aap.stop()
    }

    /** Main thread. */
    private var stopping = false

    // ------------------------------------------------------------------ session callbacks

    override fun onServiceDiscovery(session: AapSession, response: ServiceDiscoveryResponse): List<ServiceChannel> {
        headUnitName = AapSession.describe(response).substringBefore(" [").ifBlank { response.displayName }
        Log.i(TAG, "head unit: ${AapSession.describe(response)}")
        val channels = ArrayList<ServiceChannel>()
        val inputs = ArrayList<Service>()
        var mainDisplayId = 0
        for (s in response.channelsList) {
            when {
                s.hasMediaSinkService() && s.mediaSinkService.videoConfigsCount > 0 &&
                    s.mediaSinkService.displayType.number == 0 && video == null -> {
                    mainDisplayId = s.mediaSinkService.displayId
                    video = VideoChannel(s, videoListener, MediaCodecType.MEDIA_CODEC_VIDEO_H264_BP).also { channels += it }
                }
                s.hasMediaSinkService() && s.mediaSinkService.audioConfigsCount > 0 && audioSource != null &&
                    s.mediaSinkService.audioType == AudioStreamType.AUDIO_STREAM_MEDIA && mediaAudio == null -> {
                    mediaAudio = AudioChannel(s, audioListener).also { channels += it }
                }
                // The first of the car's voice channels (the Taycan lists two): used only while an assistant speaks.
                s.hasMediaSinkService() && s.mediaSinkService.audioConfigsCount > 0 && audioSource != null &&
                    s.mediaSinkService.audioType == AudioStreamType.AUDIO_STREAM_GUIDANCE && voiceAudio == null -> {
                    voiceAudio = AudioChannel(s, audioListener).also { channels += it }
                }
                s.hasInputSourceService() -> inputs += s
                // The car's sensors: only its night mode (the UI follows it) and the driving status Android
                // Auto always asks for; no positions or speeds are asked for.
                s.hasSensorSourceService() && sensors == null -> {
                    // The car's position too, only when the user asked for the car's GPS (ProjectionLocation).
                    val gps = ProjectionLocation.wanted(context)
                    gpsAsked = gps
                    sensors = SensorChannel(s, sensorListener, if (gps) SENSORS + SensorType.SENSOR_LOCATION else SENSORS)
                        .also { channels += it }
                    val has = SensorType.SENSOR_LOCATION in sensors!!.available
                    ProjectionLocation.offered = has
                    Log.i(TAG, "car sensors: ${sensors!!.available.size} kinds, position " +
                        (if (!has) "not offered" else if (gps) "offered, asked for" else "offered, not asked for (setting off)"))
                }
                // The car's microphone, as Android Auto opens it on every head unit. It stays closed until a
                // sync measurement asks for it (CarMic), for the seconds the measurement takes.
                // (Only a plain one: PCM, mono, 16-bit. Anything else is left alone.)
                s.hasMediaSourceService() && mic == null && s.mediaSourceService.let { ms ->
                    (!ms.hasAvailableType() || ms.availableType == aap_protobuf.service.media.shared.message
                        .MediaCodecTypeOuterClass.MediaCodecType.MEDIA_CODEC_AUDIO_PCM) && ms.hasAudioConfig() &&
                        ms.audioConfig.numberOfChannels == 1 && ms.audioConfig.samplingRate > 0 &&
                        (!ms.audioConfig.hasNumberOfBits() || ms.audioConfig.numberOfBits == 16)
                } -> {
                    mic = MicrophoneChannel(s, me.aap.fermata.projection.audio.CarMic.listener).also {
                        channels += it
                        me.aap.fermata.projection.audio.CarMic.attach(it)
                    }
                }
                // Android Auto opens this on every head unit that lists it. On a cable the car tells its Wi-Fi
                // here when asked: the helper cannot start without some Wi-Fi (no sound in the car, Taycan
                // 2026-12-10). A wireless session is on that network already.
                s.hasWifiProjectionService() && !wireless && cableWifi == null -> {
                    val ch = WifiProjectionChannel(s) { cableWifi?.onCredentials(it) }
                    channels += ch
                    cableWifi = CableWifi(context) { ch.requestCredentials() }.also { CarWifiAccess.attach(it) }
                }
            }
        }
        fun realTouch(s: Service) = s.inputSourceService.touchscreenList.any { (it.width > 0 || it.height > 0) && !it.isSecondary }
        val mainInput = inputs.firstOrNull { it.inputSourceService.displayId == mainDisplayId && realTouch(it) }
            ?: inputs.firstOrNull(::realTouch) ?: inputs.firstOrNull()
        mainInput?.let { s ->
            InputChannel(s, inputListener).also { ch ->
                ch.touchScreen?.let { touchSize = it.width to it.height }
                // How many keys the car binds and whether a voice key is among them: not which ones.
                val keys = s.inputSourceService.keycodesSupportedList
                Log.i(TAG, "car keys: ${keys.size}, voice key ${if (CarKeys.voiceKeysBound(keys)) "yes" else "no"}, " +
                    "rotary ${if (keys.contains(CarKeys.ROTARY)) "yes" else "no"}")
                channels += ch
            }
        }
        // The calibration the user measured for this kind of head unit, if any.
        calibrationKey = TouchCalibrationStore.keyOf(response, touchSize?.first ?: 0, touchSize?.second ?: 0)
        touchCalibration = runCatching {
            TouchCalibrationStore(context).run { lastKey = calibrationKey; get(calibrationKey) }
        }.onFailure { Log.w(TAG, "can't read the touch calibration", it) }.getOrNull()
        val unopened = response.channelsList.filter { s -> channels.none { it.id == s.id } }
        if (unopened.isNotEmpty()) Log.i(TAG, "not opening: " + unopened.joinToString { AapSession.serviceKind(it) + "#" + it.id })
        ProjectionVoice.offered = voiceAudio != null
        ProjectionVoice.session = voiceHook
        ProjectionVoice.talk = talkHook
        ProjectionVoice.answered = talkAnswered
        main.post { listener.onStatus(this, "Connected to $headUnitName") }
        return channels
    }

    override fun onRunning(session: AapSession) {
        main.post { if (!closed) listener.onStatus(this, "Projecting to $headUnitName") }
    }

    override fun onClosed(session: AapSession, reason: String, error: Throwable?) {
        if (error != null) Log.w(TAG, "session closed: $reason", error) else Log.i(TAG, "session closed: $reason")
        failed = error != null
        ProjectionLocation.offered = false
        if (carFixes > 0) Log.i(TAG, "car GPS: $carFixes positions in ${(android.os.SystemClock.elapsedRealtime() - sessionStartMs) / 1000} s")
        cableWifi?.let { CarWifiAccess.detach(it); it.close() }
        mic?.let { me.aap.fermata.projection.audio.CarMic.detach(it) }
        main.post {
            closed = true
            // First: the service may keep the car screen for the next link, and what plays there is paused
            // before its sound comes back to the phone (stopAudio()).
            listener.onEnded(this, reason)
            stopAudio()
            teardownVideo()
        }
    }

    /**
     * Main thread. This session is over, or another replaces it: the car screen, for the next one to go on with
     * ([kept]). Null when it has none, or not the app's own; it shows nothing more either way.
     */
    fun giveScreen(): KeptScreen? {
        gaveScreen = true
        val pd = display?.takeIf { it.hasUi } ?: return null
        val l = touchLayout ?: return null
        // A calibration's screen goes while this session still has the display.
        calibration.onProjection(null)
        if (!pd.park()) return null
        display = null
        teardownVideo()
        Log.i(TAG, "the car screen stays for the next link")
        return KeptScreen(pd, headUnitName, l)
    }

    /** Main thread. [giveScreen] was called: a video start still on its way makes no new screen. */
    private var gaveScreen = false

    /** Main thread. Tells the UI of a screen taken from [kept] that a car is back, once ([tellLinkBack]). */
    private var linkBack: Runnable? = null

    private fun tellLinkBack(delayMs: Long) {
        val r = linkBack ?: return
        main.removeCallbacks(r)
        if (stopping) return
        main.postDelayed(r, delayMs)
    }

    override fun onAudioFocus(session: AapSession, notification: AudioFocusNotification) =
        focus.onCar(notification.focusState, notification.unsolicited)

    // ------------------------------------------------------------------ sensors

    private val sensorListener = object : SensorChannel.Listener {
        /** Reader thread. */
        override fun onSensors(batch: SensorBatch) {
            if (closed) return
            if (batch.locationDataCount > 0) onCarFix(batch.getLocationData(batch.locationDataCount - 1))
            if (batch.drivingStatusDataCount > 0) {
                // A set of restrictions (no video, no keyboard…): none while parked. A car may leave a 0 out.
                val status = batch.getDrivingStatusData(batch.drivingStatusDataCount - 1).status
                if (CarLinkState.driving(this@ProjectionSession, status != 0)) Log.i(TAG, "car driving status: $status")
            }
            if (batch.nightModeDataCount == 0) return
            val last = batch.getNightModeData(batch.nightModeDataCount - 1)
            if (last.hasNightMode()) CarLinkState.nightMode(this@ProjectionSession, last.nightMode)
        }
    }

    /** Reader thread. Positions from the car this session; the log gets their number, never a position. */
    @Volatile private var carFixes = 0
    @Volatile private var gpsAsked = false
    private val sessionStartMs = android.os.SystemClock.elapsedRealtime()

    private fun onCarFix(d: aap_protobuf.service.sensorsource.message.LocationDataOuterClass.LocationData) {
        // Only positions we asked for: a car that sends them unasked is not listened to.
        if (!gpsAsked || !d.hasLatitudeE7() || !d.hasLongitudeE7()) return
        if (carFixes++ == 0) {
            Log.i(TAG, "car GPS: first position ${(android.os.SystemClock.elapsedRealtime() - sessionStartMs) / 1000} s into the session, " +
                "accuracy ${if (d.hasAccuracyE3()) "${d.accuracyE3 / 1000} m" else "not told"}, " +
                "speed ${if (d.hasSpeedE3()) "yes" else "no"}, bearing ${if (d.hasBearingE6()) "yes" else "no"}")
        }
        ProjectionLocation.sink?.onFix(
            d.latitudeE7 / 1e7, d.longitudeE7 / 1e7,
            if (d.hasAccuracyE3()) d.accuracyE3 / 1000f else Float.NaN,
            if (d.hasAltitudeE2()) d.altitudeE2 / 100.0 else Double.NaN,
            if (d.hasSpeedE3()) d.speedE3 / 1000f else Float.NaN,
            if (d.hasBearingE6()) d.bearingE6 / 1e6f else Float.NaN,
        )
    }

    // ------------------------------------------------------------------ audio

    private val audioListener = object : AudioChannel.Listener {
        override fun onAudioReady(channel: AudioChannel, config: AudioConfiguration) {
            main.post {
                if (closed) return@post
                if (channel === voiceAudio) {
                    Log.i(TAG, "car voice channel ${config.samplingRate} Hz x${config.numberOfChannels}")
                    // Asked for before the channel was ready: the sound moves to it now.
                    if (voiceOn) setVoice(true)
                } else if (audioOut == null && !(voiceOn && voiceAudio?.config != null)) {
                    startAudio(channel)
                }
            }
        }

        override fun onUnderflow(channel: AudioChannel) {
            if (channel === audioOutChannel) audioOut?.onUnderflow()
        }
    }

    /** The channel [audioOut] plays on. Written on the main thread. */
    @Volatile private var audioOutChannel: AudioChannel? = null

    /**
     * Main thread. A voice assistant session starts or ends: the phone's sound moves to the car's voice
     * channel (in that channel's own format, so the capture starts over) and back to the media one.
     */
    private fun setVoice(on: Boolean) {
        if (closed) return
        voiceOn = on
        val ch = (if (on) voiceAudio?.takeIf { it.config != null } else null) ?: mediaAudio ?: return
        if (ch.config == null || audioOutChannel === ch) return
        Log.i(TAG, "car sound on the ${if (ch === voiceAudio) "voice" else "media"} channel")
        // No RELEASE between the two streams, as Android Auto does around its assistant: the Taycan
        // answers a RELEASE by going back to its own source about a second later, over the GAIN that
        // followed at once (2026-12-15: a second of sound after Gemini, then silence, still acking).
        // The old stream no longer speaks for the focus from here on (CarFocus.forStream): its thread may
        // end late (a blocked read) and would release the focus under the new stream.
        focus.hold()
        audioOut?.stop(); audioOut = null
        audioOutChannel = null
        focus.voice = ch === voiceAudio
        startAudio(ch)
    }

    /** For [ProjectionVoice]; kept so that an older session's end does not take a newer session's hooks away. */
    private val voiceHook: (Boolean) -> Unit = { on -> main.post { setVoice(on) } }
    private val talkHook: (Boolean, Boolean) -> Unit = { on, voiceChannel ->
        // At once when the assistant calls from the main thread (it does): the microphone's thread, which
        // waits for the car's answer, must find the conversation begun.
        if (Looper.myLooper() == Looper.getMainLooper()) setConversation(on, voiceChannel)
        else main.post { setConversation(on, voiceChannel) }
    }
    private val talkAnswered: (Long) -> Boolean = { maxMs -> focus.awaitTalkAnswer(maxMs) }

    /** Main thread. A voice conversation of ours runs ([setConversation]). */
    private var talking = false

    /**
     * Main thread. A voice conversation of ours (Gemini) starts or ends. The car gets what Android Auto's
     * assistant gives it, in the same order: at the start the voice session notice and the request for the
     * car's sound, both before the microphone opens; at the end (the microphone is closed by then) the
     * notice, and the sound goes straight back to what played before, with no RELEASE in between.
     * Until 2026-12-18 the microphone opened under our media focus, the focus was given back after every
     * answer and asked for again at the next, and the Taycan left our player silent after the conversation.
     */
    private fun setConversation(on: Boolean, voiceChannel: Boolean) {
        if (closed || talking == on) return
        talking = on
        Log.i(TAG, "voice conversation " + if (on) "starts" else "ends")
        if (on) {
            aap.voiceSession(true)
            focus.talkStart()
            if (voiceChannel) setVoice(true)
            focus.talkAsk()
        } else {
            // Off always: the voice channel may have come up, or the setting changed, while it ran.
            setVoice(false)
            // In the queue of the sound's own messages: behind the voice stream's last data and its STOP,
            // ahead of the request that follows (a CONTROL-priority notice could overtake them on a busy link).
            aap.voiceSession(false, Priority.AUDIO)
            focus.talkEnd()
        }
    }

    /** Main thread. Captures the phone's sound (the phone goes quiet meanwhile) and plays it in the car. */
    private fun startAudio(ch: AudioChannel) {
        val cfg = ch.config ?: return
        val src = try {
            audioSource?.create(context, cfg.samplingRate, cfg.numberOfChannels)
        } catch (e: Exception) {
            Log.w(TAG, "no sound source", e); null
        }
        if (src == null) {
            Log.i(TAG, "the sound stays on the phone (no capture)")
            return
        }
        Log.i(TAG, "car audio ${cfg.samplingRate} Hz x${cfg.numberOfChannels}")
        var mine: CarAudioOut? = null
        // The focus through this stream's own handle: once the sound moved on, the stream asks for nothing more.
        val handle = focus.forStream()
        val out = CarAudioOut(src, ch, handle, onCapturing = {
            // The capture has the phone's sound in a moment: what the last link paused goes on in the car.
            main.post { if (!closed && audioOut != null && audioOut === mine) tellLinkBack(SOUND_UP_MS) }
        }) {
            // No capture helper (yet): it may be restarting, or come up later in the drive (the user
            // sets it up, Wi-Fi returns). Keep asking, less often after the first half minute; until
            // then the sound stays on the phone.
            val slow = audioRetries >= AUDIO_RETRIES
            if (audioRetries == AUDIO_RETRIES) Log.w(TAG, "still no car audio: asking every ${AUDIO_RETRY_SLOW_MS / 1000} s from now")
            main.postDelayed({
                // Only while this stream is still the one in use (the sound may have moved to the other channel).
                if (closed || audioOut == null || audioOut !== mine) return@postDelayed
                audioOut = null
                audioRetries++
                startAudio(ch)
            }, if (slow) AUDIO_RETRY_SLOW_MS else AUDIO_RETRY_MS)
        }
        mine = out
        audioOut = out
        audioOutChannel = ch
        ProjectionDiag.audio = audioDiag
        out.start()
    }

    private fun stopAudio() {
        focus.close()
        audioOut?.stop(); audioOut = null
        audioOutChannel = null
        if (ProjectionVoice.session === voiceHook) {
            ProjectionVoice.session = null
            ProjectionVoice.offered = false
        }
        if (ProjectionVoice.talk === talkHook) ProjectionVoice.talk = null
        if (ProjectionVoice.answered === talkAnswered) ProjectionVoice.answered = null
        if (ProjectionDiag.audio === audioDiag) ProjectionDiag.audio = null
    }

    /** For [ProjectionDiag]: the focus and the stream, in a line. */
    private val audioDiag: () -> String = { focus.trace() + ", " + (audioOut?.trace() ?: "no stream") }

    /**
     * The car's audio focus for the sound we send it ([CarFocus] has the rules).
     * The requests go at the stream's own priority: a CONTROL-priority GAIN could overtake a RELEASE still
     * waiting behind a big video frame (and behind the stream's STOP), and the car would answer the late
     * RELEASE with LOSS, leaving the sound silent until the next pause.
     */
    private val focus = CarFocus(
        { type -> aap.requestAudioFocus(type, Priority.AUDIO) },
        object : CarFocus.Timer {
            override fun post(r: Runnable, delayMs: Long) { main.postDelayed(r, delayMs) }
            override fun cancel(r: Runnable) = main.removeCallbacks(r)
        },
        SystemClock::elapsedRealtime,
        { Log.i(TAG, it) },
    )


    // ------------------------------------------------------------------ video

    /** Main thread: the car shows our picture (the last video focus was projected). */
    private var videoProjected = true

    private val videoListener = object : VideoChannel.Listener {
        override fun chooseConfiguration(configs: List<VideoConfiguration>, preferred: List<Int>): Int {
            offeredVideo = configs
            Log.i(TAG, "video offered: " + configs.joinToString { c ->
                val (w, h) = resolution(c.codecResolution)
                "${w}x$h@${fps(c)} ${c.density}dpi m${c.widthMargin}x${c.heightMargin}"
            } + " preferred $preferred")
            return chooseVideo(configs, preferred, maxVideoHeight, prefer60 = maxFps >= 60)
        }

        override fun onVideoStart(index: Int, config: VideoConfiguration) {
            main.post {
                if (closed || gaveScreen) return@post
                try {
                    startProjection(config)
                } catch (e: Exception) {
                    Log.e(TAG, "can't start the projection", e)
                    listener.onStatus(this@ProjectionSession, "Can't start the video: ${e.message}")
                    aap.stop()
                }
            }
        }

        override fun onVideoFocus(projected: Boolean) {
            Log.i(TAG, "video focus: ${if (projected) "projected" else "native"}")
            main.post {
                encoder?.setSuspended(!projected)
                lastFrameMs = SystemClock.elapsedRealtime()
                val back = projected && !videoProjected
                videoProjected = projected
                if (projected) {
                    // Only coming back from the car's own screen, not on a repeated "projected".
                    if (back) focus.regain()
                    encoder?.requestKeyFrame()
                    display?.invalidate()
                    // The stall check sleeps while the car shows its own screen.
                    main.removeCallbacks(stallCheck)
                    if (display != null) main.postDelayed(stallCheck, STALL_CHECK_MS)
                } else {
                    // The car shows its own screen: nobody sees the calibration screen, and it must
                    // not be waiting there with the car's touches when our picture is back.
                    calibration.cancel(show = false)
                }
            }
        }

        override fun onKeyFrameNeeded() {
            // The backlog was dropped: a lower rate first, so the resync key frame is smaller too.
            rate?.onCongestion(SystemClock.elapsedRealtime())?.let { logBitrate(it, "congestion") }
            Log.i(TAG, "video backlog dropped: ${video?.report()}")
            encoder?.requestKeyFrame()
            display?.invalidate()
        }

        override fun onVideoResumed(stalledMs: Long, dropped: Long, keyFrameNeeded: Boolean) {
            // A long stall lowers the rate first, so the key frame is smaller too.
            rate?.onStallOver(SystemClock.elapsedRealtime(), stalledMs)?.let { logBitrate(it, "stalled $stalledMs ms") }
            // The one key frame of this stall, now that the car takes frames again.
            if (keyFrameNeeded) { encoder?.requestKeyFrame(); display?.invalidate() }
            val report = video?.report()
            // Off the channel's thread: the Wi-Fi state is a system call.
            main.post { Log.i(TAG, "video stall over after $stalledMs ms, $dropped frames dropped${wifiLinks()}; $report") }
        }
    }

    /**
     * The phone's Wi-Fi links in numbers (band, signal, link speed), for a stall's log line: they tell a weak
     * or busy radio from a head unit that holds its acks back. No names: the car's network is the one
     * without internet.
     */
    private fun wifiLinks(): String {
        if (!wireless) return ""
        return runCatching {
            val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return ""
            @Suppress("DEPRECATION")
            cm.allNetworks.mapNotNull { n ->
                val caps = cm.getNetworkCapabilities(n) ?: return@mapNotNull null
                val info = caps.transportInfo as? android.net.wifi.WifiInfo ?: return@mapNotNull null
                val who = if (caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)) "other Wi-Fi" else "car Wi-Fi"
                "$who ${info.frequency} MHz, ${info.rssi} dBm, tx ${info.txLinkSpeedMbps} Mb/s, rx ${info.rxLinkSpeedMbps} Mb/s"
            }.joinToString(prefix = "; ", separator = "; ").takeIf { it.length > 2 } ?: ""
        }.getOrDefault("")
    }

    private fun startProjection(config: VideoConfiguration) {
        teardownVideo()
        val (w, h) = resolution(config.codecResolution)
        // At most [maxFps] frames a second (the setting: 60, or 30), on a cable and on Wi-Fi alike; 30 also holds
        // when the car offers only 60 fps configs (Taycan). Until 2026-12-11 Wi-Fi was always held at 30.
        // Station experiments: `adb shell setprop debug.xf.fps 60` before the session overrides the setting
        // (never above what the car's config says).
        val tryFps = me.aap.fermata.projection.video.debugProp("debug.xf.fps").toIntOrNull()
        val fps = if (tryFps != null) minOf(tryFps, fps(config)).coerceAtLeast(1) else minOf(maxFps, fps(config))
        if (tryFps != null) Log.i(TAG, "video frame rate try-out: $fps fps")
        val dpi =if (config.density > 0) config.density else defaultDensity(minOf(w, h))
        val layout = ProjectionLayout.of(config, w, h)
        Log.i(TAG, "projection ${w}x$h@$fps ${dpi}dpi${layout.describe()}")
        val ch = video ?: return

        // The full rate on Wi-Fi too, as on a cable (2026-12-11). Before, Wi-Fi started at 3.5 Mb/s: on 2026-12-10
        // the Taycan's link stalled up to 17 s at 7.5 Mb/s and 2.5 s every minute or two at 5. But at low rates the
        // constant-bitrate encoder keeps its budget by skipping frames, and the picture stuttered all the time. Now
        // the rate is lowered only while the link really stalls ([BitrateController]) and climbs back after it.
        // Constant bitrate stays on Wi-Fi and goes in at configure time: lowered later through setParameters, the
        // variable-bitrate encoder (c2.qti.avc) kept sending ~7.2 Mb/s of moving video while set to 5.
        val start = VideoEncoder.defaultBitrate(w, h, fps)
        lateinit var enc: VideoEncoder
        enc = VideoEncoder(w, h, fps, bitrate = start, constantBitrate = wireless, sink = object : VideoEncoder.Sink {
            private var frames = 0
            // Every 5 min the frames really encoded and their bytes, to see what the car picture costs.
            private var windowStart = 0L
            private var windowFrames = 0
            private var windowBytes = 0L
            private var windowMaxGap = 0L
            private var windowLongGaps = 0
            override fun onCodecConfig(data: ByteArray, offset: Int, length: Int) = ch.sendCodecConfig(data, offset, length)
            override fun onFrame(data: ByteArray, offset: Int, length: Int, ptsUs: Long, keyFrame: Boolean) {
                val now = SystemClock.elapsedRealtime()
                if (frames > 0) {
                    val gap = now - lastFrameMs
                    if (gap > windowMaxGap) windowMaxGap = gap
                    if (gap > 100) windowLongGaps++
                }
                lastFrameMs = now
                if (++frames == 1) {
                    Log.i(TAG, "first video frame ($length bytes), focused=${ch.focused}")
                    windowStart = now
                }
                windowFrames++
                windowBytes += length
                val span = now - windowStart
                if (span >= FRAME_STATS_MS) {
                    Log.i(TAG, "video: %.1f fps, %d kB/s over %d min; %s".format(java.util.Locale.ROOT,
                        windowFrames * 1000.0 / span, windowBytes / span, span / 60_000, ch.report()))
                    // Who is slow: the encoder's own pauses (a still screen repeats a frame every 200 ms)
                    // against the car's time to confirm a frame.
                    Log.i(TAG, "video: encoder paused over 100 ms $windowLongGaps times, $windowMaxGap ms at most; " +
                        ch.windowReport())
                    windowStart = now
                    windowFrames = 0
                    windowBytes = 0
                    windowMaxGap = 0
                    windowLongGaps = 0
                }
                ch.sendFrame(data, offset, length, ptsUs, keyFrame) { encoder?.recycle(it) }
            }
            override fun onError(e: Exception) {
                Log.e(TAG, "video encoder failed", e)
                main.post { if (!closed && encoder === enc) aap.stop() }
            }
        })
        enc.start()
        encoder = enc
        if (wireless) Log.i(TAG, "video bitrate ${start / 1000} kb/s (Wi-Fi start)")
        // The thermal cap stays at SEVERE on Wi-Fi too: "moderate" is reported almost always while projecting (35 °C
        // battery), and 60 % of the rate is a poorer picture for no measured gain.
        val floor = if (wireless) BitrateController.wifiFloorFor(start) else BitrateController.floorFor(start)
        rate = BitrateController(start, SystemClock.elapsedRealtime(), floor, enc::setBitrate).apply {
            stepOnSingle = wireless
        }
        watchThermal()

        // Touches are mapped against the car's largest resolution (its panel belongs to its screen).
        touchLayout = layout
        nativeVisible = offeredVideo.map(::visibleSize).maxByOrNull { it.first.toLong() * it.second }
        rebuildTouch()
        logTouchSetup(config)

        val last = kept?.invoke()
        val other = last?.mismatch(headUnitName, w, h, dpi, layout)
        if (last != null && other == null) {
            val pd = last.display
            Log.i(TAG, "the car screen of the last link goes on")
            display = pd
            pd.goOn(enc.inputSurface)
            linkBack = Runnable {
                linkBack = null
                if (!closed && display === pd) pd.linkBack(ProjectionInfo(headUnitName, w, h, fps, dpi, layout, pd.displayId))
            }
            // Together with the car's sound (startAudio()); without any (no helper) it goes on all the same.
            tellLinkBack(if (audioOut?.capturing == true) SOUND_UP_MS else SOUND_WAIT_MS)
        } else {
            if (last != null) {
                Log.i(TAG, "the car screen of the last link does not fit ($other): a new one")
                last.display.releaseNow()
            }
            lateinit var pd: ProjectionDisplay
            pd = ProjectionDisplay(context, w, h, dpi, enc.inputSurface, ui?.invoke(), fps) { ctx ->
                val info = ProjectionInfo(headUnitName, w, h, fps, dpi, layout, pd.displayId)
                ProjectionFrame(ctx, layout, content.createView(ctx, info))
            }
            display = pd
            pd.show { u, d, onExit ->
                u.start(context, d, ProjectionInfo(headUnitName, w, h, fps, dpi, layout, pd.displayId), onExit)
            }
        }
        calibration.onProjection(CalibrationController.Projection(w, h, layout))
        lastFrameMs = SystemClock.elapsedRealtime()
        main.removeCallbacks(stallCheck)
        main.postDelayed(stallCheck, STALL_CHECK_MS)
    }

    /**
     * Some encoders stop on a still picture and the car then shows black: redraw to feed them. Every
     * [BitrateController.TICK_MS] it also tells the bitrate how the link keeps up. Only while the car
     * shows our picture: [videoListener]'s onVideoFocus(true) starts it again.
     */
    private val stallCheck = object : Runnable {
        private var runs = 0
        private var forcedRate = 0
        override fun run() {
            if (closed || display == null) return
            val ch = video ?: return
            if (!ch.focused) return
            val now = SystemClock.elapsedRealtime()
            if (now - lastFrameMs > STALL_MS) display?.invalidate()
            if (++runs % RATE_EVERY == 0) {
                // Station experiments: `adb shell setprop debug.xf.vrate 6000` forces the rate (kb/s), "" gives it back.
                val forced = me.aap.fermata.projection.video.debugProp("debug.xf.vrate").toIntOrNull()
                if (forced != null) {
                    if (forced != forcedRate) { forcedRate = forced; Log.i(TAG, "video bitrate $forced kb/s (forced): ${encoder?.setBitrate(forced * 1000)}") }
                    main.postDelayed(this, STALL_CHECK_MS)
                    return
                }
                forcedRate = 0
                // Frames wait for acks and the acks come late; without acks nothing waits. The oldest frame in flight
                // shows a stall while it lasts: the last ack's latency stays at its old value until the link recovers
                // (Taycan 2026-12-10: 2.5 s freezes, no "slow link" ever logged, the rate never stepped down).
                val waited = if (ch.ackless) 0L else ch.oldestUnackedMs
                if (waited >= STALL_CONGESTION_MS) {
                    rate?.onCongestion(now, waited)?.let { logBitrate(it, "link stalled $waited ms") }
                } else {
                    val slow = waited > BitrateController.SLOW_ACK_MS
                    rate?.onTick(now, slow)?.let { logBitrate(it, if (slow) "slow link" else "link clean") }
                }
            }
            main.postDelayed(this, STALL_CHECK_MS)
        }
    }

    /** The running projection's adaptive bitrate; null without one. */
    @Volatile private var rate: BitrateController? = null
    private var thermalListener: Any? = null

    /**
     * A rate [rate] has already given the encoder (it applies under its own lock, so a congestion step
     * on the encoder's thread and a thermal cap on the main one can't overwrite each other).
     */
    private fun logBitrate(bps: Int, why: String) {
        Log.i(TAG, "video bitrate ${bps / 1000} kb/s ($why)")
    }

    /** From thermal SEVERE on, a lower bitrate cap (less to encode and send); lifted when it cools down. */
    private fun watchThermal() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || thermalListener != null) return
        val pm = context.getSystemService(android.os.PowerManager::class.java) ?: return
        val l = android.os.PowerManager.OnThermalStatusChangedListener { status ->
            rate?.onThermal(status, SystemClock.elapsedRealtime())?.let { logBitrate(it, "thermal status $status") }
        }
        runCatching { pm.addThermalStatusListener(context.mainExecutor, l) }
            .onSuccess { thermalListener = l }
            .onFailure { Log.w(TAG, "no thermal status: ${it.message}") }
    }

    private fun unwatchThermal() {
        val l = thermalListener ?: return
        thermalListener = null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        runCatching {
            context.getSystemService(android.os.PowerManager::class.java)
                ?.removeThermalStatusListener(l as android.os.PowerManager.OnThermalStatusChangedListener)
        }
    }

    private fun teardownVideo() {
        main.removeCallbacks(stallCheck)
        linkBack?.let { main.removeCallbacks(it) }
        linkBack = null
        unwatchThermal()
        rate = null
        // A calibration in progress was for this frame; its screen goes while the display is there.
        calibration.onProjection(null)
        touchLayout = null
        display?.release(); display = null
        encoder?.stop(); encoder = null
    }

    // ------------------------------------------------------------------ input

    private val inputListener = object : InputChannel.Listener {
        private var downs = 0

        override fun onInput(report: InputReport) {
            if (report.hasKeyEvent()) onKeys(report)
            if (report.hasRelativeEvent()) {
                val steps = CarKeys.rotarySteps(report.relativeEvent.dataList.map { it.keycode to it.delta })
                if (steps != 0 && !calibration.capturing) display?.dispatchRotary(steps)
            }
            if (!report.hasTouchEvent()) return
            val e = report.touchEvent
            if (calibration.capturing) {
                // The calibration screen takes the raw touches; the car UI under it gets none.
                calibration.onTouchFromReader(e)
                return
            }
            val m = touch ?: return
            val pw = m.panelWidth
            val ph = m.panelHeight
            val ev = m.map(e) ?: return
            if (m.panelWidth != pw || m.panelHeight != ph) {
                Log.i(TAG, "touch past the declared panel: mapping from ${m.panelWidth}x${m.panelHeight} now")
            }
            // The first touches, the mapping's shift (frame pixels): what a report of touches landing off
            // needs. Not the positions: on a dialer they would tell the digits typed.
            if (e.action == PointerAction.ACTION_DOWN && downs < TOUCH_LOG) {
                val i = e.actionIndex.coerceIn(0, e.pointerDataCount - 1)
                val p = e.getPointerData(i)
                Log.i(TAG, "touch #${++downs} shift ${ev.getX(i).toInt() - p.x},${ev.getY(i).toInt() - p.y}")
            }
            display?.dispatchTouch(ev)
        }

        /** The car's hard keys (Back, Home, D-pad, media, voice): the car UI, as Android key events. */
        private fun onKeys(report: InputReport) {
            val d = if (calibration.capturing) null else display
            if (d == null) {
                // A voice key press that goes nowhere must not be invisible in the log.
                if (report.keyEvent.keysList.any { CarKeys.isVoiceKey(it.keycode) }) {
                    Log.i(TAG, "car voice key not used: " +
                        if (calibration.capturing) "the touch calibration takes the keys" else "no car screen yet")
                }
                return
            }
            val now = SystemClock.uptimeMillis()
            for (k in report.keyEvent.keysList) {
                val m = CarKeys.map(k.keycode, k.down, k.longpress, k.metastate)
                d.dispatchKey(android.view.KeyEvent(now, now, m.action, m.keyCode, m.repeat, m.metaState,
                    android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, m.flags, android.view.InputDevice.SOURCE_KEYBOARD))
            }
        }
    }

    /** Main thread. The running projection's mapper, with the head unit's calibration when it has one. */
    private fun rebuildTouch() {
        val l = touchLayout ?: return
        val n = nativeVisible
        touch = TouchMapper(touchSize?.first ?: 0, touchSize?.second ?: 0, l,
            n?.first ?: l.visibleWidth, n?.second ?: l.visibleHeight, touchCalibration)
    }

    /** The car's own numbers behind the layout and the touch mapping: the layout's log line has only the merged result. */
    private fun logTouchSetup(config: VideoConfiguration) {
        fun sides(i: Insets) = "l${i.left} t${i.top} r${i.right} b${i.bottom}"
        val ui = config.uiConfig.takeIf { config.hasUiConfig() }
        val raw = listOfNotNull(
            ui?.takeIf { it.hasMargins() }?.let { "margins " + sides(it.margins) },
            ui?.takeIf { it.hasContentInsets() }?.let { "content insets " + sides(it.contentInsets) },
            ui?.takeIf { it.hasStableContentInsets() }?.let { "stable insets " + sides(it.stableContentInsets) },
            if (config.hasPixelAspectRatioE4()) "pixel aspect ${config.pixelAspectRatioE4}/10000" else null,
        )
        if (raw.isNotEmpty()) Log.i(TAG, "ui_config " + raw.joinToString(", "))
        val m = touch ?: return
        val l = touchLayout ?: return
        val n = nativeVisible
        Log.i(TAG, "touch: panel ${touchSize?.let { "${it.first}x${it.second}" } ?: "none"}, " +
            "native visible ${n?.first ?: l.visibleWidth}x${n?.second ?: l.visibleHeight}, " +
            "mapping from ${m.panelWidth}x${m.panelHeight}, calibration ${touchCalibration?.describe() ?: "none"}")
    }

    // ------------------------------------------------------------------ touch calibration

    /** What the saved calibration belongs to (see [TouchCalibrationStore.keyOf]); set at discovery. */
    @Volatile private var calibrationKey = ""
    /** The touch calibration saved for this head unit, or null for the built-in mapping. */
    @Volatile private var touchCalibration: TouchCalibration? = null
    /** The calibration screen on the car display while a calibration runs (main thread). */
    private var overlay: CalibrationOverlayView? = null
    private var calState: CalState = CalState.Idle

    private val calibration = CalibrationController(object : CalibrationController.Host {
        override fun show(s: CalState) {
            calState = s
            if (s == CalState.Idle) {
                overlay = null
                display?.hideOverlay()
                return
            }
            overlay?.let { it.state = s; return }
            val l = touchLayout ?: return
            // The display makes the view again when it has to put it on a new window.
            val shown = display?.showOverlay { ctx -> CalibrationOverlayView(ctx, l).also { it.state = calState; overlay = it } }
            if (shown != true) {
                overlay = null
                Log.w(TAG, "touch calibration: can't draw on the car screen")
            }
        }

        override fun apply(c: TouchCalibration) {
            runCatching { TouchCalibrationStore(context).set(calibrationKey, c) }
                .onFailure { Log.w(TAG, "can't save the touch calibration", it) }
            touchCalibration = c
            rebuildTouch()
            Log.i(TAG, "touch calibration saved: ${c.describe()}")
        }

        override fun log(line: String) {
            Log.i(TAG, "touch calibration: $line")
        }
    }, CalibrationController.Scheduler.of(main))

    /** True while the car shows our video (not its own screen). */
    val projecting: Boolean get() = !closed && display != null && video?.focused == true

    /** Ends a calibration in progress without saving. */
    fun cancelTouchCalibration() {
        main.post { calibration.cancel() }
    }

    /** Shows the calibration screen on the car display; false when nothing is projected or it can't be drawn. */
    fun calibrateTouch(): Boolean {
        if (!projecting) return false
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { calibrateTouch() }
            return true
        }
        // The car UI goes under the calibration screen and gets no more of a gesture it is in.
        display?.cancelTouch()
        if (!calibration.start()) return false
        if (overlay == null) {
            // Not shown: don't keep the car's touches for a screen nobody sees.
            calibration.cancel(show = false)
            return false
        }
        return true
    }

    /** The saved calibration was removed: the built-in mapping is used again at once. */
    fun clearTouchCalibration() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { clearTouchCalibration() }
            return
        }
        if (touchCalibration == null) return
        touchCalibration = null
        rebuildTouch()
        Log.i(TAG, "touch calibration cleared: the built-in mapping is used again")
    }

    private object Logger : AapLog {
        override fun d(msg: String) { Log.d(TAG, msg) }
        override fun i(msg: String) { Log.i(TAG, msg) }
        override fun w(msg: String, t: Throwable?) { Log.w(TAG, msg, t) }
        override fun e(msg: String, t: Throwable?) { Log.e(TAG, msg, t) }
    }

    companion object {
        private const val TAG = "XfProjection"
        private val SENSORS = setOf(SensorType.SENSOR_NIGHT_MODE, SensorType.SENSOR_DRIVING_STATUS_DATA)
        private const val STALL_MS = 1_000L
        // Every minute, like the page's own "perf" line: a stutter is then seen beside what the page drew
        // (over 5 min a still screen's 5 fps hid in the average, Taycan 2026-12-11).
        private const val FRAME_STATS_MS = 60_000L
        private const val STALL_CHECK_MS = 500L
        /** Stall checks per bitrate tick. */
        private const val RATE_EVERY = (BitrateController.TICK_MS / STALL_CHECK_MS).toInt()
        /** A frame unacked this long is a stall: the rate steps down as on a backlog drop. */
        private const val STALL_CONGESTION_MS = 1_000L
        private const val AUDIO_RETRIES = 15
        private const val AUDIO_RETRY_MS = 2_000L
        private const val AUDIO_RETRY_SLOW_MS = 10_000L
        /** A capture that runs has the phone's sound this much later. */
        private const val SOUND_UP_MS = 300L
        /**
         * The car's sound usually comes with its video; no longer waited for than this. Long enough for a second
         * try of the capture ([AUDIO_RETRY_MS]): the last link's may not have let the phone's sound go yet.
         */
        private const val SOUND_WAIT_MS = 3_500L
        /** How many of a session's first touches are logged. */
        private const val TOUCH_LOG = 12

        fun fps(c: VideoConfiguration) = if (c.frameRate == VideoFrameRateType.VIDEO_FPS_60) 60 else 30

        /** The part of [c]'s resolution the car shows: the resolution less its declared margins. */
        fun visibleSize(c: VideoConfiguration): Pair<Int, Int> {
            val (w, h) = resolution(c.codecResolution)
            return (w - c.widthMargin.coerceIn(0, w)).coerceAtLeast(1) to (h - c.heightMargin.coerceIn(0, h)).coerceAtLeast(1)
        }

        fun resolution(r: VideoCodecResolutionType): Pair<Int, Int> = when (r) {
            VideoCodecResolutionType.VIDEO_800x480 -> 800 to 480
            VideoCodecResolutionType.VIDEO_1280x720 -> 1280 to 720
            VideoCodecResolutionType.VIDEO_1920x1080 -> 1920 to 1080
            VideoCodecResolutionType.VIDEO_2560x1440 -> 2560 to 1440
            VideoCodecResolutionType.VIDEO_3840x2160 -> 3840 to 2160
            VideoCodecResolutionType.VIDEO_720x1280 -> 720 to 1280
            VideoCodecResolutionType.VIDEO_1080x1920 -> 1080 to 1920
            VideoCodecResolutionType.VIDEO_1440x2560 -> 1440 to 2560
            VideoCodecResolutionType.VIDEO_2160x3840 -> 2160 to 3840
        }

        fun defaultDensity(shortSide: Int) = when {
            shortSide >= 1440 -> 320
            shortSide >= 1080 -> 240
            shortSide >= 720 -> 160
            else -> 140
        }

        /**
         * The largest H.264 configuration whose visible short side fits [maxHeight], among the head
         * unit's preferred ones when it gave any; the wider visible picture wins a tie (the car's
         * real shape), then 60 fps, or 30 when not [prefer60] (the frame rate setting).
         */
        fun chooseVideo(configs: List<VideoConfiguration>, preferred: List<Int>, maxHeight: Int, prefer60: Boolean = true): Int {
            fun h264(i: Int) = !configs[i].hasVideoCodecType() || configs[i].videoCodecType == MediaCodecType.MEDIA_CODEC_VIDEO_H264_BP
            val all = configs.indices.filter { preferred.isEmpty() || it in preferred }.ifEmpty { configs.indices.toList() }
            val candidates = all.filter(::h264).ifEmpty { configs.indices.filter(::h264) }.ifEmpty { all }
            fun portrait(i: Int) = resolution(configs[i].codecResolution).let { it.second > it.first }
            val shape = portrait(preferred.firstOrNull { it in candidates } ?: candidates.firstOrNull() ?: return 0)
            fun score(i: Int): Long {
                val (vw, vh) = visibleSize(configs[i])
                val s = minOf(vw, vh)
                val fits = s <= maxHeight
                return (if (fits) 1_000_000_000L else 0L) + (if (fits) s else -s) * 100_000L + maxOf(vw, vh) * 10L +
                    (if ((configs[i].frameRate == VideoFrameRateType.VIDEO_FPS_60) == prefer60) 1 else 0)
            }
            return candidates.filter { portrait(it) == shape }.maxByOrNull(::score) ?: 0
        }
    }
}
