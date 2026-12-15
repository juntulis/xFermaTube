package me.aap.fermata.projection

/**
 * For the car log: the state of the car's audio focus and of our sound stream, asked by the car UI after
 * a voice assistant session (2026-12-14: the sound is sometimes gone after Gemini, and the log could not
 * say whether the car, the focus or the player was the reason). States and numbers only.
 */
object ProjectionDiag {
    /** Set by the running session, null without one. */
    @Volatile @JvmField var audio: (() -> String)? = null

    @JvmStatic
    fun audioTrace(): String = try {
        audio?.invoke() ?: "no session"
    } catch (e: RuntimeException) {
        "failed: " + e.javaClass.simpleName
    }
}
