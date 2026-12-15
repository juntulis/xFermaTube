package me.aap.fermata.projection.transport.wireless

import android.content.Context
import me.aap.fermata.projection.ProjLog
import net.prototux.aare.aap.AapLog
import net.prototux.aare.aap.wireless.JoinResult
import net.prototux.aare.aap.wireless.WifiCredentials
import net.prototux.aare.aap.wireless.WifiSecurity
import kotlin.concurrent.thread

/**
 * The car's own Wi-Fi during a cable session. The session itself stays on the cable: the network is
 * only for what on the phone needs some Wi-Fi to be connected (wireless debugging, which starts the
 * helper that brings the phone's sound to the car). The car tells its network's name and passphrase
 * over the session's Wi-Fi channel ([askCar], answered through [onCredentials]); they are used for
 * the join and never stored or logged. Like a wireless session's network it is app-private and
 * local-only, and it goes when [leave] or [close] drops the request.
 */
internal class CableWifi(
    /** Sends the credentials request to the car; false when the channel isn't open. */
    private val askCar: () -> Boolean,
    private val newNetwork: () -> Net,
    /** The permissions still missing for a Wi-Fi join. */
    private val permitted: () -> List<String>,
) {
    constructor(context: Context, askCar: () -> Boolean) : this(
        askCar,
        { AndroidNet(context.applicationContext) },
        { WirelessPermissions.missingRequired(context.applicationContext) },
    )

    /** One network request. */
    internal interface Net {
        /** Blocking; false when the phone is not on the network (the reason is in the log). */
        fun join(credentials: WifiCredentials): Boolean

        /** Leaves the network, or ends a [join] still running. Idempotent, any thread. */
        fun release()
    }

    private val lock = Any()
    private var waiting = ArrayList<(Boolean) -> Unit>()
    /** Names the attempt in progress: a late timer or join of an earlier one changes nothing. */
    private var attempt = 0
    /** Asked the car, or joining: one attempt at a time. */
    private var busy = false
    private var answered = false
    /** The network being joined, or joined ([joined]). */
    private var net: Net? = null
    private var joined = false
    private var closed = false

    /**
     * Joins the car's Wi-Fi unless it is joined already; [onResult] runs once, on any thread. False
     * (and no callback) when the car cannot be asked.
     */
    fun join(onResult: (Boolean) -> Unit): Boolean {
        val mine: Int
        synchronized(lock) {
            if (closed) return false
            if (joined) {
                thread(name = THREAD, isDaemon = true) { onResult(true) }
                return true
            }
            if (busy) {
                waiting += onResult
                return true
            }
            val missing = permitted()
            if (missing.isNotEmpty()) {
                ProjLog.w(TAG, "car Wi-Fi for the helper: missing permission(s) ${missing.joinToString { it.substringAfterLast('.') }}")
                return false
            }
            busy = true
            answered = false
            mine = ++attempt
            waiting += onResult
        }
        val asked = runCatching { askCar() }.getOrDefault(false)
        if (!asked) {
            finish(mine, "the car's Wi-Fi channel is not open (yet)")
            return true
        }
        ProjLog.i(TAG, "car Wi-Fi for the helper: asked the car for its network")
        thread(name = THREAD, isDaemon = true) {
            try { Thread.sleep(ANSWER_TIMEOUT_MS) } catch (_: InterruptedException) {}
            finish(mine, "the car did not answer in ${ANSWER_TIMEOUT_MS / 1000} s", unansweredOnly = true)
        }
        return true
    }

    /** The car's answer (the session's reader thread): the join runs on its own thread. */
    fun onCredentials(credentials: WifiCredentials) {
        val mine: Int
        synchronized(lock) {
            if (closed || !busy || answered) return
            answered = true
            mine = attempt
        }
        val invalid = when {
            credentials.ssid.isEmpty() -> "the car sent an empty network name"
            credentials.security == WifiSecurity.UNSUPPORTED -> "unsupported Wi-Fi security mode ${credentials.securityMode}"
            // As in the Bluetooth bootstrap: anyone in range could pose as an open network.
            credentials.security == WifiSecurity.OPEN -> "refusing an open Wi-Fi network"
            credentials.password.isEmpty() -> "the car sent no Wi-Fi passphrase"
            else -> null
        }
        if (invalid != null) {
            finish(mine, invalid)
            return
        }
        if (credentials.bssid == null) ProjLog.i(TAG, "car Wi-Fi for the helper: the car lists no access point address, joining by name")
        thread(name = THREAD, isDaemon = true) {
            // Only the kind of failure: an exception's text could carry what the car sent.
            val n = runCatching { newNetwork() }
                .onFailure { ProjLog.w(TAG, "car Wi-Fi for the helper: no network request (${it.javaClass.simpleName})") }.getOrNull()
            // Known to leave() before the join blocks, so a session that ends meanwhile ends the join too.
            val mineStill = n != null && synchronized(lock) {
                if (!closed && busy && attempt == mine) { net = n; true } else false
            }
            val ok = mineStill && runCatching { n!!.join(credentials) }
                .onFailure { ProjLog.w(TAG, "car Wi-Fi for the helper: join failed (${it.javaClass.simpleName})") }.getOrDefault(false)
            // Who holds the network and what the callers hear is decided in one step.
            var keep = false
            var callbacks: List<(Boolean) -> Unit>? = null
            synchronized(lock) {
                if (busy && attempt == mine) {
                    keep = ok && !closed
                    joined = keep
                    if (!keep) net = null
                    callbacks = take()
                }
            }
            if (!keep) runCatching { n?.release() }
            callbacks?.let { report(it, keep, "could not join the car's network") }
        }
    }

    /** Ends attempt [mine] as failed, if it is still the one in progress. */
    private fun finish(mine: Int, why: String, unansweredOnly: Boolean = false) {
        val callbacks = synchronized(lock) {
            if (!busy || attempt != mine || (unansweredOnly && answered)) return
            take()
        }
        report(callbacks, false, why)
    }

    /** Under [lock]: the attempt is over, its callers are the returned ones. */
    private fun take(): List<(Boolean) -> Unit> {
        busy = false
        answered = false
        val callbacks = waiting
        waiting = ArrayList()
        return callbacks
    }

    /** Outside [lock]. */
    private fun report(callbacks: List<(Boolean) -> Unit>, ok: Boolean, why: String) {
        if (ok) ProjLog.i(TAG, "car Wi-Fi for the helper: joined") else ProjLog.w(TAG, "car Wi-Fi for the helper: failed: $why")
        callbacks.forEach { cb -> runCatching { cb(ok) } }
    }

    /** Leaves the car's Wi-Fi (the helper runs, or will not): a pending join fails. Idempotent. */
    fun leave() {
        val n: Net?
        val was: Boolean
        val callbacks: List<(Boolean) -> Unit>?
        synchronized(lock) {
            n = net
            net = null
            was = joined
            joined = false
            callbacks = if (busy) take() else null
        }
        if (n != null) {
            if (was) ProjLog.i(TAG, "car Wi-Fi for the helper: leaving it")
            runCatching { n.release() }
        }
        callbacks?.let { report(it, false, "left meanwhile") }
    }

    /** The session ended. */
    fun close() {
        synchronized(lock) { closed = true }
        leave()
    }

    /** The app-private, local-only network request a wireless session uses too. */
    private class AndroidNet(context: Context) : Net {
        private val net = HeadUnitNetwork(context, LOG, JOIN_TIMEOUT_MS)

        override fun join(credentials: WifiCredentials): Boolean = when (val r = net.join(credentials)) {
            is JoinResult.Joined -> true
            // The code only: the message names the network.
            is JoinResult.Failed -> {
                ProjLog.w(TAG, "car Wi-Fi for the helper: not joined (status ${r.status}): not in range, Wi-Fi off, or the request was declined")
                false
            }
        }

        override fun release() = net.release()
    }

    companion object {
        private const val TAG = "XfCableWifi"
        private const val THREAD = "xf-cable-wifi"
        private const val ANSWER_TIMEOUT_MS = 5_000L
        /** The join, Android's approval dialog for a network it has not seen included. */
        private const val JOIN_TIMEOUT_MS = 30_000L

        private val LOG = object : AapLog {
            override fun i(msg: String) { ProjLog.i(TAG, msg) }
            override fun w(msg: String, t: Throwable?) { ProjLog.w(TAG, msg, t) }
            override fun e(msg: String, t: Throwable?) { ProjLog.e(TAG, msg, t) }
        }
    }
}
