package me.aap.fermata.projection

/**
 * From Wi-Fi to the cable, started by the phone. A car whose Wi-Fi session runs does not look at a cable: the Taycan
 * took it for a charger and went on over Wi-Fi (2026-12-22), while without a Wi-Fi session it starts one over the
 * cable by itself. So once a cable to a computer (the car, not a charger) is in, the phone says goodbye over Wi-Fi,
 * its car screen kept, and lets the car find the phone on the cable anew. When the car does not take it, Wi-Fi is
 * gone back to, and that cable is left alone until it is pulled: a laptop on it costs the picture once, not for ever.
 *
 * Only decides: [Host] does it. Main thread.
 */
internal class CableHandover(private val host: Host) {
    interface Host {
        fun now(): Long
        fun post(r: Runnable, delayMs: Long)
        fun cancel(r: Runnable)
        /** Null: the Wi-Fi session may be left now. Else what it waits for: a call to end, the helper to run. */
        fun whyNotYet(): String?
        /** Ends the Wi-Fi session, for the cable: the car screen and the car's Bluetooth link stay. */
        fun leaveWifi()
        /**
         * Makes the phone vanish from the cable and appear again, by way of another USB mode; [reset]: by resetting
         * its USB controller, the mode's change did nothing. (That way round: on Samsung the reset does nothing and
         * took 5 s of the change, 2026-12-22.) [done]: later, on the main thread, once that was tried, whatever came
         * of it.
         */
        fun replug(reset: Boolean, done: () -> Unit)
        /** A cable gives the phone power. Known sooner than [usb] when it is pulled, and true while only USB restarts. */
        fun plugged(): Boolean
        /** The Bluetooth link kept from the Wi-Fi session goes; false when there was none. */
        fun dropBluetoothLink(): Boolean
        fun backToWifi()
        fun log(what: String)
    }

    private enum class Step { NONE, SETTLING, LEFT, REPLUGGED, BROKEN }

    private var step = Step.NONE
    private var timer: Runnable? = null
    /** Counts the cable's absences, so that a short one (the phone changing its USB mode) is told from a pulled cable. */
    private var gone: Runnable? = null
    /** Looks for the power's end after a short cable session: see [cableDown]. */
    private var watch: Runnable? = null

    private var cable = false
    private var cableSince = 0L
    private var wifi = false
    private var wifiSince = 0L
    private var cableSessionSince = 0L
    /** The car did not take this cable: not tried again before it is pulled. */
    private var refused = false
    /** How often a cable in that state was pulled and in again within [GONE_MS], one after another. */
    private var quickPulls = 0
    /** Why the cable is left alone, as last logged. */
    private var said: String? = null
    /** Tries that came to nothing in this drive. */
    private var strikes = 0
    /** When a cable session that was cut short counted as one; a cable pulled right then was no failure. */
    private var shortAt = 0L
    private var linkDropped = false
    private var accessorySeen = false
    /** The phone was seen vanishing from the cable since [replug]. */
    private var vanished = false
    private var reset = false
    /** Until when [retake] waits for the next session, and how many such waits this cable had. */
    private var retakeUntil = 0L
    private var retakes = 0
    /** Counts what the host was asked for: an answer that comes too late is told from the one waited for. */
    private var order = 0
    /** What [leave] waits for, as last logged. */
    private var waiting: String? = null

    /** Wi-Fi is left and the cable's session has not come (back) yet: nobody else starts or ends anything meanwhile. */
    val busy: Boolean get() = step == Step.LEFT || step == Step.REPLUGGED || step == Step.BROKEN

    /** A computer (the car) is on the cable, or not any more; [accessory]: it has the phone as an Android Auto phone. */
    fun usb(connected: Boolean, accessory: Boolean) {
        val was = cable
        cable = connected
        if (connected) {
            gone?.let { host.cancel(it) }
            gone = null
            if (!was) cableSince = host.now()
            if (accessory && busy && !accessorySeen) {
                accessorySeen = true
                order++
                host.log("the car asks for the phone over the cable")
                // ([stillIn] goes on: the cable may be pulled meanwhile, and what is in after that is a new one)
                if (step == Step.BROKEN) retakeUntil = host.now() + OPEN_MS else timer(OPEN_MS, ::notTaken)
            }
            consider()
            return
        }
        if (step == Step.SETTLING) idle()
        if (step == Step.REPLUGGED) vanished = true
        if (!was && gone != null) return
        gone?.let { host.cancel(it) }
        away(host.now())
    }

    /** The cable is away since [since]: looked at until it is back, or known to be pulled. */
    private fun away(since: Long) {
        gone = null
        val out = !host.plugged()
        if (out) pulled()
        // Under power the phone's USB restarts, which may take longer: [stillIn] ends that wait.
        val left = GONE_MS - (host.now() - since)
        if (left > 0 || step == Step.BROKEN && !out) {
            gone = Runnable { away(since) }.also { host.post(it, if (left > 0) minOf(left, LOOK_MS) else LOOK_MS) }
            return
        }
        refused = false
        quickPulls = 0
        retakes = 0
        shortAt = 0L
        said = null
        // (before the phone is made to reappear, and while it does, it is away for a moment only)
        if (busy) {
            host.log("the cable was pulled: back to Wi-Fi")
            idle()
            host.backToWifi()
        }
    }

    /**
     * The cable gives no power (any more): out of the phone, not just its USB restarting. However soon it is in again, it
     * is a new one: pulled and in again within 2-3 s after a session of 12 s, the same cable was left alone four
     * times over, with nothing in the log (Taycan, 2026-12-22). A port that drops its power by itself would do the same
     * without end: hence [MAX_QUICK_PULLS], unless it is out for longer.
     */
    private fun pulled() {
        if (refused && quickPulls < MAX_QUICK_PULLS) {
            quickPulls++
            refused = false
            said = null
        }
        retakes = 0
        // The pulled cable ended that session, not the car.
        if (shortAt != 0L && host.now() - shortAt <= PULLED_MS) strikes--
        shortAt = 0L
    }

    /** A Wi-Fi session runs from now on. */
    fun wifiUp() {
        idle()
        wifi = true
        wifiSince = host.now()
        consider()
    }

    fun wifiDown() {
        wifi = false
        if (step == Step.SETTLING) idle()
    }

    /** The cable's session runs. */
    fun cableUp() {
        if (busy) host.log("the car took the phone over the cable")
        idle()
        unwatch()
        wifi = false
        shortAt = 0L
        cableSessionSince = host.now()
    }

    /** It ended. One that lasted only seconds was no use: not asked for again on this cable. */
    fun cableDown() {
        if (host.now() - cableSessionSince < SHORT_MS) {
            refused = true
            strikes++
            shortAt = host.now()
            // Pulled, that is known by the power within a second, and by [usb] only 3 s later: it may be in again by then.
            watchPower()
        } else {
            strikes = 0
            retakes = 0
            quickPulls = 0
        }
    }

    private fun watchPower() {
        unwatch()
        if (!host.plugged()) pulled()
        else if (host.now() - shortAt < PULLED_MS) watch = Runnable(::watchPower).also { host.post(it, LOOK_MS) }
    }

    private fun unwatch() {
        watch?.let { host.cancel(it) }
        watch = null
    }

    /**
     * After [cableDown]: the session broke off without a goodbye. With the cable still in, the phone's USB restarted
     * and the car takes the phone again within 2-3 s (2026-12-22), sooner than Wi-Fi comes back: true, it is waited
     * for, and [Host.backToWifi] follows if it does not. False: pulled, or it broke too often: Wi-Fi at once.
     */
    fun retake(): Boolean {
        if (retakes >= MAX_RETAKES || !host.plugged()) return false
        retakes++
        idle()
        step = Step.BROKEN
        retakeUntil = host.now() + RETAKE_MS
        timer(LOOK_MS, ::stillIn)
        return true
    }

    private fun stillIn() {
        when {
            !host.plugged() -> {
                pulled()
                host.log("the cable was pulled: back to Wi-Fi")
                idle()
                host.backToWifi()
            }
            host.now() >= retakeUntil -> notTaken()
            else -> timer(LOOK_MS, ::stillIn)
        }
    }

    /** The projection stops, or something else took over. */
    fun stop() {
        idle()
        unwatch()
        wifi = false
        gone?.let { host.cancel(it) }
        gone = null
    }

    private fun idle() {
        timer?.let { host.cancel(it) }
        timer = null
        step = Step.NONE
        linkDropped = false
        accessorySeen = false
        vanished = false
        reset = false
        order++
        waiting = null
    }

    private fun timer(delayMs: Long, then: () -> Unit) {
        timer?.let { host.cancel(it) }
        timer = Runnable {
            timer = null
            then()
        }.also { host.post(it, delayMs) }
    }

    private fun consider() {
        if (step != Step.NONE || !cable || !wifi) return
        val alone = when {
            strikes >= MAX_STRIKES -> "the car did not take the last cables: this one is left alone too"
            refused -> LEFT_ALONE
            else -> null
        }
        if (alone != null) {
            if (alone != said) host.log(alone)
            said = alone
            return
        }
        step = Step.SETTLING
        val now = host.now()
        // A car that does come over the cable by itself gets the time to; and a session just started is let to settle.
        timer(maxOf(cableSince + CABLE_SETTLE_MS, wifiSince + WIFI_SETTLE_MS, now) - now, ::leave)
    }

    private fun leave() {
        host.whyNotYet()?.let { why ->
            if (why != waiting) host.log("a cable to the car is in, but $why: staying on Wi-Fi for now")
            waiting = why
            timer(LATER_MS, ::leave)
            return
        }
        host.log("a cable to the car is in and the car stays on Wi-Fi: leaving Wi-Fi for the cable")
        step = Step.LEFT
        wifi = false
        host.leaveWifi()
        timer(BYE_MS, ::replug)
    }

    private fun replug() {
        step = Step.REPLUGGED
        // Off the cable already: when it comes back, the car sees it anew as well. (Else [gone] ends this.)
        vanished = !cable
        if (cable) askHost() else timer(TAKE_MS, ::notTaken)
    }

    /** The times below count from when the phone really was taken off the cable, which takes the helper a while. */
    private fun askHost() {
        val n = ++order
        timer(ANSWER_MS, ::asked)
        host.replug(reset) { if (n == order) asked() }
    }

    private fun asked() {
        order++
        timer(VANISH_MS) {
            if (!vanished && !reset) {
                host.log("the phone did not leave the cable: trying the other way")
                reset = true
                askHost()
            } else {
                timer(TAKE_MS - VANISH_MS, ::notTaken)
            }
        }
    }

    private fun notTaken() {
        val broken = step == Step.BROKEN
        if (!cable && !broken) {
            timer(GONE_MS, ::notTaken) // (pulled, or away for a moment: known by then)
            return
        }
        // The car may take the open Bluetooth link for a Wi-Fi session that still runs.
        if (!broken && !linkDropped && !accessorySeen && host.dropBluetoothLink()) {
            linkDropped = true
            host.log("the car did not take the cable: once more without the Bluetooth link of Wi-Fi")
            replug()
            return
        }
        host.log("the car did not take the phone over the cable: back to Wi-Fi, this cable is left alone")
        said = LEFT_ALONE
        refused = true
        if (!broken) strikes++ // (that one counted when its session ended)
        idle()
        host.backToWifi()
    }

    companion object {
        /** A car that starts the cable by itself does so within this of it going in. */
        const val CABLE_SETTLE_MS = 3_000L
        const val WIFI_SETTLE_MS = 8_000L
        /** While a call or a voice assistant keeps the Wi-Fi session: asked again this often. */
        const val LATER_MS = 5_000L
        /** From our goodbye to the phone's reappearing: the car ends its side of the session (1 s at most). */
        const val BYE_MS = 1_500L
        /** The helper's answer is waited for this long. */
        const val ANSWER_MS = 6_000L
        /** The car finds the phone, and asks for it, within this (the Taycan took 2 s, and once 7 s, 2026-12-22). */
        const val TAKE_MS = 12_000L
        /** Android tells that the phone left the cable within this of being asked to. */
        const val VANISH_MS = 3_000L
        /** ...and once it asked, Android opens it to us within this. */
        const val OPEN_MS = 6_000L
        /** A cable away for longer than this is a pulled one. */
        const val GONE_MS = 4_000L
        /** The end of a session and the end of the cable's power are one event when this close together. */
        const val PULLED_MS = 3_000L
        /** After a session that broke off with the cable in, the car takes the phone again within this. */
        const val RETAKE_MS = 7_000L
        /** A cable that may be pulled is looked at this often. */
        const val LOOK_MS = 300L
        /** So often on one cable, unless a session on it lasted. */
        const val MAX_RETAKES = 2
        /** A cable session shorter than this did not work. */
        const val SHORT_MS = 20_000L
        const val MAX_STRIKES = 2
        const val MAX_QUICK_PULLS = 3
        private const val LEFT_ALONE = "the last try over this cable came to nothing: left alone until it is out for a few seconds"
    }
}
