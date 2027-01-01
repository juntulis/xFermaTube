package me.aap.fermata.projection

import android.os.SystemClock
import android.util.Log

/**
 * The projection's log: every line goes to the system log as before, and info and above also to
 * the app's own log file ([sink]), so what happened in the car can be read after the drive.
 *
 * The same calls as android.util.Log, so a file switches over with one import
 * (`import me.aap.fermata.projection.ProjLog as Log`).
 *
 * People paste the app's log into public bug reports, so what the file gets is cleaned first
 * ([scrub]): no device names, addresses, network names or certificate subjects. A value that is
 * private is wrapped with [p] where it is logged; addresses are also caught by their shape.
 */
object ProjLog {
    /** The app's log file. */
    fun interface Sink {
        fun log(warn: Boolean, tag: String, msg: String)
    }

    @Volatile
    @JvmStatic
    var sink: Sink? = null

    private const val REPEAT_MS = 60_000L   // The same line again (a retry every 2 s) is kept once a minute
    private const val RECENT = 48
    /**
     * Kept every time: each is one step of the car's sound changing hands, and a hidden step reads as one that
     * never happened (a second conversation within a minute had no start, request or end in the log, 2026-12-18).
     * And each step of the change to the cable and of the helper's start (hidden for 90 s of a cable session, 2026-12-22).
     */
    private val ALWAYS = arrayOf(" audio focus", " voice conversation ", " car sound on the ",
        "XfCarApps helper ", " cable: ", " usb: ")
    /** The file is a small ring: a burst must not push the drive out of it. Twice as many for [ALWAYS]. */
    private const val LINES_PER_MIN = 90
    private val recent = object : LinkedHashMap<String, Long>(RECENT, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > RECENT
    }
    private var windowStart = 0L
    private var windowLines = 0

    /** Marks a private value: shown in the system log, replaced in the app's log file. */
    @JvmStatic
    fun p(value: Any?): String = "‹$value›"

    @JvmStatic
    fun d(tag: String, msg: String): Int = Log.d(tag, msg)

    @JvmStatic
    fun i(tag: String, msg: String): Int {
        keep(false, tag, msg, null)
        return Log.i(tag, msg)
    }

    @JvmStatic
    @JvmOverloads
    fun w(tag: String, msg: String, t: Throwable? = null): Int {
        keep(true, tag, msg, t)
        return if (t == null) Log.w(tag, msg) else Log.w(tag, msg, t)
    }

    @JvmStatic
    @JvmOverloads
    fun e(tag: String, msg: String, t: Throwable? = null): Int {
        keep(true, tag, msg, t)
        return if (t == null) Log.e(tag, msg) else Log.e(tag, msg, t)
    }

    private fun keep(warn: Boolean, tag: String, msg: String, t: Throwable?) {
        val s = sink ?: return
        try {
            val line = scrub(if (t == null) msg else "$msg: ${t.javaClass.simpleName}: ${t.message}")
            if (!admit("$tag $line", SystemClock.elapsedRealtime())) return
            s.log(warn, tag, line)
        } catch (_: Throwable) {
            // Logging must never break the projection
        }
    }

    /** Not the same line within a minute, and not more than [LINES_PER_MIN] lines a minute. */
    @Synchronized
    internal fun admit(key: String, now: Long): Boolean {
        val last = recent[key]
        // The car's focus answers come once per stream: a hidden GAIN read as "the car never let us play" (2026-12-10).
        val always = ALWAYS.any { key.contains(it) }
        if (last != null && now - last < REPEAT_MS && !always) return false
        if (now - windowStart > 60_000L) {
            windowStart = now
            windowLines = 0
        }
        if (windowLines >= if (always) 2 * LINES_PER_MIN else LINES_PER_MIN) return false
        windowLines++
        recent[key] = now
        return true
    }

    private val MARKED = Regex("‹[^›]*›")
    private val MAC = Regex("\\b(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}\\b")
    private val IPV4 = Regex("\\b\\d{1,3}(?:\\.\\d{1,3}){3}\\b")
    private val QUOTED = Regex("\"[^\"]*\"")
    private val BRACKETED = Regex("\\[[^\\]]*]")

    /** The line as the app's log file gets it: without what tells who or where the user is. */
    @JvmStatic
    fun scrub(msg: String): String {
        var s = msg
        // The car's Wi-Fi name and password
        val cred = s.indexOf("credentials ")
        if (cred >= 0 && s.startsWith("wireless:")) s = s.substring(0, cred) + "credentials received"
        // The head unit certificate's subject can carry a serial number
        val cert = s.indexOf("head unit cert:")
        if (cert >= 0) s = s.substring(0, cert) + "head unit cert: " + (if (s.endsWith("none")) "none" else "present")
        // "make model [the name the car shows]": the name can be the owner's
        if (s.startsWith("head unit: ")) s = BRACKETED.replaceFirst(s, "[…]")
        s = MARKED.replace(s, "‹…›")
        s = MAC.replace(s, "[mac]")
        s = IPV4.replace(s, "[ip]")
        s = QUOTED.replace(s, "\"…\"")
        return s
    }
}
