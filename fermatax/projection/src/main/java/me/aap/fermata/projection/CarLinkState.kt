package me.aap.fermata.projection

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArraySet

/**
 * The car link as the car screen's UI shows it: how the phone is connected (cable or Wi-Fi) and
 * whether the car says it is night and that it is being driven. Set by [ProjectionService] (the session's start
 * and end) and [ProjectionSession] (the car's sensors); read on any thread, listeners run on the main one.
 */
object CarLinkState {
    const val USB = "usb"
    const val WIFI = "wifi"

    @Volatile private var owner: Any? = null
    @Volatile private var transport: String? = null
    @Volatile private var night: Boolean? = null
    @Volatile private var driving: Boolean? = null
    private val listeners = CopyOnWriteArraySet<Runnable>()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** How listeners are run (tests run them in place). */
    internal var post: (Runnable) -> Unit = { r ->
        if (Looper.myLooper() == Looper.getMainLooper()) r.run() else main.post(r)
    }

    /** "usb" (the cable, also the adb desk test) or "wifi" while a head unit is connected, else null. */
    @JvmStatic
    fun transport(): String? = transport

    /** The car's night mode (its lights / dimming); null while connected cars haven't said, or none is. */
    @JvmStatic
    fun nightMode(): Boolean? = night

    /**
     * The car's driving status: true while it restricts what may show (it is moving), false when it is parked;
     * null while connected cars haven't said, or none is.
     */
    @JvmStatic
    fun driving(): Boolean? = driving

    /** Runs on the main thread after the transport, the night mode or the driving status changed. */
    @JvmStatic
    fun addListener(l: Runnable) {
        listeners.add(l)
    }

    @JvmStatic
    fun removeListener(l: Runnable) {
        listeners.remove(l)
    }

    /**
     * A session ([session]) to a head unit started over [kind] ([USB] or [WIFI]); the car hasn't said night or day,
     * parked or driving yet. [goesOn]: the car screen of the last session is shown on, so what that one said holds
     * until then.
     */
    @Synchronized
    internal fun connected(session: Any, kind: String, goesOn: Boolean = false) {
        val said = if (goesOn) night else null
        val moves = if (goesOn) driving else null
        val changed = transport != kind || night != said || driving != moves
        owner = session
        transport = kind
        night = said
        driving = moves
        if (changed) changed()
    }

    /** [session] ended; a newer session's state is kept. */
    @Synchronized
    internal fun disconnected(session: Any?) {
        if (session != null && session !== owner) return
        owner = null
        val changed = transport != null || night != null || driving != null
        transport = null
        night = null
        driving = null
        if (changed) changed()
    }

    /** The car's driving status, from [session] (any thread); a stale session's is ignored. True if it changed. */
    @Synchronized
    internal fun driving(session: Any, on: Boolean): Boolean {
        if (session !== owner || driving == on) return false
        driving = on
        changed()
        return true
    }

    /** The car's night-mode sensor, from [session] (any thread); a stale session's is ignored. */
    @Synchronized
    internal fun nightMode(session: Any, on: Boolean) {
        if (session !== owner || night == on) return
        night = on
        changed()
    }

    /**
     * When the last session in which a car answered ended ([android.os.SystemClock.elapsedRealtime]), or
     * [NO_SESSION]. Kept here, not in the service: the service stops after every drive.
     */
    @Volatile internal var lastSessionEnd = NO_SESSION

    /**
     * Whether a connect that failed at [now] only found that the car had gone (its ignition off, the phone
     * carried away): a session with a car ended less than [LEFT_MS] before. That is leaving the car, not a fault.
     */
    internal fun carJustLeft(now: Long, ended: Long = lastSessionEnd): Boolean =
        ended != NO_SESSION && now - ended in 0 until LEFT_MS

    internal const val NO_SESSION = Long.MIN_VALUE
    /** The Taycan keeps its Bluetooth up for some minutes after it is locked, and the phone tries it again. */
    internal const val LEFT_MS = 10 * 60_000L

    private fun changed() {
        post(Runnable { for (l in listeners) l.run() })
    }
}
