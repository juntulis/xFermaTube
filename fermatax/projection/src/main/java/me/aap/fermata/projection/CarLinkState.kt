package me.aap.fermata.projection

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArraySet

/**
 * The car link as the car screen's UI shows it: how the phone is connected (cable or Wi-Fi) and
 * whether the car says it is night. Set by [ProjectionService] (the session's start and end) and
 * [ProjectionSession] (the car's night-mode sensor); read on any thread, listeners run on the main one.
 */
object CarLinkState {
    const val USB = "usb"
    const val WIFI = "wifi"

    @Volatile private var owner: Any? = null
    @Volatile private var transport: String? = null
    @Volatile private var night: Boolean? = null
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

    /** Runs on the main thread after the transport or the night mode changed. */
    @JvmStatic
    fun addListener(l: Runnable) {
        listeners.add(l)
    }

    @JvmStatic
    fun removeListener(l: Runnable) {
        listeners.remove(l)
    }

    /** A session ([session]) to a head unit started over [kind] ([USB] or [WIFI]); the car hasn't said night or day yet. */
    @Synchronized
    internal fun connected(session: Any, kind: String) {
        val changed = transport != kind || night != null
        owner = session
        transport = kind
        night = null
        if (changed) changed()
    }

    /** [session] ended; a newer session's state is kept. */
    @Synchronized
    internal fun disconnected(session: Any?) {
        if (session != null && session !== owner) return
        owner = null
        val changed = transport != null || night != null
        transport = null
        night = null
        if (changed) changed()
    }

    /** The car's night-mode sensor, from [session] (any thread); a stale session's is ignored. */
    @Synchronized
    internal fun nightMode(session: Any, on: Boolean) {
        if (session !== owner || night == on) return
        night = on
        changed()
    }

    private fun changed() {
        post(Runnable { for (l in listeners) l.run() })
    }
}
