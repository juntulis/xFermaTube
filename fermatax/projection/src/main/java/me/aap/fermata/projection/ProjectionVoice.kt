package me.aap.fermata.projection

/**
 * The car's voice channel (Android Auto's "guidance" stream: where its assistant and navigation speak).
 * While it is on, the phone's sound goes to the car on that channel instead of the media one, so the car
 * treats it as a voice prompt and not as music. The car UI turns it on for a voice assistant session.
 *
 * A voice conversation of our own (Gemini with the car's microphone) is told to the car as a whole
 * ([conversation]): see ProjectionSession.setConversation.
 */
object ProjectionVoice {
    /** Set by the running session (called on any thread), null without one. */
    @Volatile @JvmField var session: ((Boolean) -> Unit)? = null

    /** Whether the car of the running session offers such a channel. */
    @Volatile @JvmField var offered = false

    /** Set by the running session: a conversation starts (and: its voice on the car's voice channel) or ends. */
    @Volatile @JvmField var talk: ((Boolean, Boolean) -> Unit)? = null

    /** Set by the running session: waits for the car's answer to the conversation's request for its sound. */
    @Volatile @JvmField var answered: ((Long) -> Boolean)? = null

    /** On for an assistant session, off after it. Without a session or a voice channel nothing happens. */
    @JvmStatic
    fun set(on: Boolean) {
        try {
            session?.invoke(on)
        } catch (e: RuntimeException) {
            ProjLog.w("XfProjection", "car voice channel: " + e.javaClass.simpleName)
        }
    }

    /**
     * A voice conversation of ours starts, before its microphone opens ([voiceChannel]: its voice goes to the
     * car's voice channel when the car has one), or it is over, after the microphone closed.
     * Without a session nothing happens.
     */
    @JvmStatic
    fun conversation(on: Boolean, voiceChannel: Boolean) {
        try {
            talk?.invoke(on, voiceChannel)
        } catch (e: RuntimeException) {
            ProjLog.w("XfProjection", "car voice conversation: " + e.javaClass.simpleName)
        }
    }

    /**
     * For the thread that opens the car's microphone: up to [maxMs] for the car's answer to the conversation's
     * request for its sound (Android Auto's order). False: the car has not answered yet.
     */
    @JvmStatic
    fun awaitCar(maxMs: Long): Boolean = try {
        answered?.invoke(maxMs) ?: true
    } catch (e: RuntimeException) {
        true
    }
}
