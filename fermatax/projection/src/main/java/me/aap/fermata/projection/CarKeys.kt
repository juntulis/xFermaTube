package me.aap.fermata.projection

/**
 * The car's keys (AAP InputReport key_event / relative_event) as Android key events.
 *
 * Pure: no Android classes, so it is unit tested on the JVM. The head unit sends a key's down and
 * up; a long press comes as down(longpress) .. up(longpress) - some cars (the Taycan PCM) send the
 * voice key only that way.
 */
object CarKeys {
    /** The rotary controller's relative keycode (openauto SCROLL_WHEEL). */
    const val ROTARY = 65536
    /** The car's own Media, Navigation, Radio and Phone hard keys (openauto). */
    const val MEDIA = 65537
    const val NAVIGATION = 65538
    const val RADIO = 65539
    const val TEL = 65540

    /** Android's KeyEvent values (compile-time constants, copied to keep this class pure). */
    const val ACTION_DOWN = 0
    const val ACTION_UP = 1
    const val FLAG_LONG_PRESS = 0x80

    /** The voice keys: SEARCH (openauto MICROPHONE_1), VOICE_ASSIST (MICROPHONE_2), ASSIST. */
    const val KEYCODE_SEARCH = 84
    const val KEYCODE_ASSIST = 219
    const val KEYCODE_VOICE_ASSIST = 231

    /** One car key as an Android key event's fields. */
    data class Key(val keyCode: Int, val action: Int, val repeat: Int, val flags: Int, val metaState: Int) {
        val down get() = action == ACTION_DOWN
        val longPress get() = flags and FLAG_LONG_PRESS != 0
    }

    /** A car key: [down] or up, [longPress] when the car marks it held. */
    fun map(keycode: Int, down: Boolean, longPress: Boolean, metaState: Int = 0): Key =
        Key(keycode, if (down) ACTION_DOWN else ACTION_UP, if (down && longPress) 1 else 0,
            if (longPress) FLAG_LONG_PRESS else 0, metaState)

    fun isVoiceKey(keyCode: Int) =
        keyCode == KEYCODE_SEARCH || keyCode == KEYCODE_VOICE_ASSIST || keyCode == KEYCODE_ASSIST

    /**
     * What the car's key binding means for the voice keys: whether it lists at least one of them.
     * A count and a yes/no for the log: not the list (the log never has key positions or lists).
     */
    fun voiceKeysBound(keycodes: Collection<Int>) = keycodes.any { isVoiceKey(it) }

    /** The rotary's steps (positive: clockwise) from a relative event's (keycode, delta) pairs. */
    fun rotarySteps(events: List<Pair<Int, Int>>): Int = events.filter { it.first == ROTARY }.sumOf { it.second }
}
