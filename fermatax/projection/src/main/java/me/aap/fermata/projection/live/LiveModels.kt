package me.aap.fermata.projection.live

import java.util.Calendar
import java.util.TimeZone

/**
 * Which Gemini model a conversation asks for. The newest one ([LiveProtocol.DEFAULT_MODEL]) first; a free
 * key has a daily limit of conversations with it, and once the server refuses one before anything was said,
 * the same conversation is opened with the next model of [CHAIN]. The one that then took it is used until
 * the limits start again. Nothing Android here, so it is unit tested on the JVM.
 */
object LiveModels {
    /**
     * The models asked in turn, newest first. Only ones whose limits are counted apart: a model that refuses
     * together with the one before it would only make the wait longer. What a free key may use is not written
     * anywhere for the older ones: the server's answer decides, each time.
     */
    @JvmField
    val CHAIN: List<String> = listOf(LiveProtocol.DEFAULT_MODEL, LiveProtocol.SPARE_MODEL)

    /**
     * Models that choose the language themselves and refuse a conversation whose setup names one (the server,
     * 2026-12-18: "Unsupported language code 'lt'"). Their language goes by the instruction alone.
     */
    private val NO_LANGUAGE_CODE = setOf(LiveProtocol.SPARE_MODEL)

    /** The language code [model]'s setup gets: [code], or null where the model takes none. */
    @JvmStatic
    fun language(model: String, code: String?): String? = if (model in NO_LANGUAGE_CODE) null else code

    /**
     * Models that think before each answer unless told not to: 10 s and more of silence in the car (2026-12-19).
     * The newer ones have another setting (a level, the lowest by default) and refuse this one.
     */
    private val THINKING_BUDGET = setOf(LiveProtocol.SPARE_MODEL)

    /** [model]'s thinking for a voice conversation: none (0), or null where it is not ours to say. */
    @JvmStatic
    fun thinkingBudget(model: String): Int? = if (model in THINKING_BUDGET) 0 else null

    /**
     * [model] refused a conversation whose setup had [budget]: it may be that setting, so the same model is asked
     * once more without it. Not after a limit or a wrong key: those say no to the model whatever the setup is.
     */
    @JvmStatic
    fun againWithoutBudget(reason: Int, ran: Boolean, budget: Int?): Boolean =
        budget != null && !ran && reason == GeminiLiveSession.END_REFUSED

    /** The server closed for what the setup said (1007, 1008), not for trouble of its own (1011 and the like). */
    @JvmStatic
    fun setupRefused(detail: String): Boolean = SETUP_REFUSED.containsMatchIn(detail)

    private val SETUP_REFUSED = Regex("^close 100[78]\\b")

    /** A remembered "used up until" further away than this is not a day's limit: a clock that was wrong. */
    private const val LONGEST_MS = 25 * 3_600_000L

    /**
     * The model to ask for at [nowMs]. [choice] is the driver's setting: the name of an older model to start
     * with that one, anything else for the newest. [spare] is the model that took a conversation after the
     * ones before it had refused, remembered until [usedUpUntilMs]: it is asked for at once when it comes
     * after the one to start with. Only a name of [CHAIN] ever goes to the server.
     */
    @JvmStatic
    fun pick(choice: String?, spare: String?, usedUpUntilMs: Long, nowMs: Long): String {
        val first = if (choice != null && choice in CHAIN) choice else LiveProtocol.DEFAULT_MODEL
        val remembered = nowMs < usedUpUntilMs && usedUpUntilMs - nowMs <= LONGEST_MS
        return if (remembered && spare != null && CHAIN.indexOf(spare) > CHAIN.indexOf(first)) spare else first
    }

    /**
     * The server said no to a conversation before it began: for the key's limit, or to the model or its setup.
     * [walked]: a model before this one has already refused this conversation. Then "not for this key" is a
     * no to the model as well: the key itself was known to the server a moment ago.
     */
    @JvmStatic
    fun refused(reason: Int, ran: Boolean, walked: Boolean): Boolean = !ran &&
        (reason == GeminiLiveSession.END_QUOTA || reason == GeminiLiveSession.END_REFUSED ||
            (walked && reason == GeminiLiveSession.END_KEY))

    /**
     * The conversation with [model] ended for [reason]: the model tried next, null for none. Only after a
     * refusal before anything was said ([ran] false): a limit met in the middle of a conversation is the one
     * a minute has, and the same conversation cannot go on elsewhere.
     */
    @JvmStatic
    fun next(reason: Int, ran: Boolean, model: String, walked: Boolean): String? {
        if (!refused(reason, ran, walked)) return null
        val i = CHAIN.indexOf(model)
        return if (i < 0 || i + 1 >= CHAIN.size) null else CHAIN[i + 1]
    }

    /** When the daily limits start again after [nowMs]: the next midnight of Google's Pacific time. */
    @JvmStatic
    fun nextReset(nowMs: Long): Long {
        val c = Calendar.getInstance(TimeZone.getTimeZone("America/Los_Angeles"))
        c.timeInMillis = nowMs
        c.add(Calendar.DAY_OF_MONTH, 1)
        c.set(Calendar.HOUR_OF_DAY, 0)
        c.set(Calendar.MINUTE, 0)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }
}
