package me.aap.fermata.projection

/**
 * The phone's own "pull the cable and plug it in again" (see [CableHandover]). Only the shell may do that, so the app
 * gives its helper for it here.
 */
object CableReplug {
    /** What becomes of the link to the car, as far as it concerns the helper ([Helper.link]). */
    enum class Link {
        /** Wi-Fi is being left for the cable: the phone changes its USB mode in a second, and the car once more after it. */
        LEAVING_FOR_CABLE,
        /** The cable's session is on its way by itself: the car ended Wi-Fi for it, or takes the phone again after a break. */
        CABLE_COMING,
        CABLE_UP,
        WIFI_UP,
        /** No session, and none over the cable to come. */
        NO_CABLE,
    }

    interface Helper {
        /** It runs, so [replug] would do something. Quick: main thread. */
        fun ready(): Boolean

        /** Blocks up to some seconds; what came of it, in words for the log. [reset]: see [CableHandover.Host.replug]. */
        fun replug(reset: Boolean): String

        /**
         * Each change of the USB mode ends the helper (2026-12-22, whatever wireless debugging is set to), and one started
         * between two of them ends as well or never comes up: it is started again once a session runs. Quick: main thread.
         */
        fun link(now: Link)

        /** What the phone's own USB code logged between these times ([System.currentTimeMillis]); null: can't be read now. */
        fun trail(from: Long, to: Long): List<String>?
    }

    @JvmStatic
    @Volatile
    var helper: Helper? = null

    internal fun ready(): Boolean = runCatching { helper?.ready() }.getOrNull() == true

    internal fun run(reset: Boolean): String = try {
        helper?.replug(reset) ?: "no helper for it"
    } catch (e: Exception) {
        "failed: ${e.javaClass.simpleName}"
    }

    internal fun link(now: Link) {
        runCatching { helper?.link(now) }
    }

    internal fun trail(from: Long, to: Long): List<String>? = runCatching { helper?.trail(from, to) }.getOrNull()
}
