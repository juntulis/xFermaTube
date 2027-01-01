package me.aap.fermata.projection

/**
 * How much of the phone's sound the car holds unplayed on its media stream (see audio/CarReserve): that much later
 * the sound comes out. Another stream may get another reserve (Taycan 2026-12-21: 939 ms, after a reconnect 853), and
 * a long stream's moves slowly (939 -> 811 ms in 17 minutes). Told to the app, whose video delay belongs to one reserve.
 */
object CarSoundReserve {
    fun interface Listener {
        /**
         * Audio thread: a stream's reserve in ms, known about five seconds into it and told again when it has moved;
         * -1: a new stream began, not known yet.
         */
        fun onReserve(ms: Int)
    }

    @Volatile private var listener: Listener? = null

    @JvmStatic
    fun setListener(l: Listener?) {
        listener = l
    }

    internal fun tell(ms: Int) {
        listener?.onReserve(ms)
    }
}
