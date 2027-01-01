package me.aap.fermata.projection.live

import java.util.Base64
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The Gemini Live API's messages (JSON over a WebSocket): what the phone sends and what comes back.
 * Nothing Android here, so it is unit tested on the JVM.
 */
object LiveProtocol {
    const val ENDPOINT =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    /** The newest Live model, asked for first. A free key gets a few conversations a day with it. */
    const val DEFAULT_MODEL = "gemini-live-1"
    /**
     * An older model that speaks the same protocol and has a limit of its own: see [LiveModels]. (The ones in
     * between, gemini-4-live, gemini-3.8-live and gemini-3.1-flash-live-preview, refuse together with the newest:
     * seen with a free key on 2026-12-18, whatever limits their own pages show.)
     */
    const val SPARE_MODEL = "gemini-2.5-flash-native-audio-preview-12-2025"

    /** A text argument of a function; [values]: the only values allowed, null for any text. */
    class Param(@JvmField val name: String, @JvmField val description: String, @JvmField val values: List<String>? = null)

    /** A function the model may call instead of talking. */
    class Tool(@JvmField val name: String, @JvmField val description: String, @JvmField val params: List<Param> = emptyList())

    /**
     * The first message of a session; the server answers it with [Event.Ready]. [thinkingBudget]: how many tokens
     * the model may think for before it answers (0: none), null to leave it to the model ([LiveModels.thinkingBudget]).
     */
    @JvmStatic
    @JvmOverloads
    fun setup(
        model: String, language: String?, voice: String?, instruction: String, tools: List<Tool>, search: Boolean,
        thinkingBudget: Int? = null,
    ): String {
        val gen = JSONObject().put("responseModalities", JSONArray().put("AUDIO"))
        if (!language.isNullOrBlank() || !voice.isNullOrBlank()) {
            val speech = JSONObject()
            if (!voice.isNullOrBlank()) {
                speech.put("voiceConfig", JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voice)))
            }
            if (!language.isNullOrBlank()) speech.put("languageCode", language)
            gen.put("speechConfig", speech)
        }
        if (thinkingBudget != null) gen.put("thinkingConfig", JSONObject().put("thinkingBudget", thinkingBudget))
        val toolList = JSONArray()
        if (tools.isNotEmpty()) {
            val decls = JSONArray()
            for (t in tools) {
                val d = JSONObject().put("name", t.name).put("description", t.description)
                if (t.params.isNotEmpty()) {
                    val props = JSONObject()
                    val required = JSONArray()
                    for (p in t.params) {
                        val o = JSONObject().put("type", "STRING").put("description", p.description)
                        p.values?.let { v -> o.put("enum", JSONArray(v)) }
                        props.put(p.name, o)
                        required.put(p.name)
                    }
                    d.put("parameters", JSONObject().put("type", "OBJECT").put("properties", props).put("required", required))
                }
                decls.put(d)
            }
            toolList.put(JSONObject().put("functionDeclarations", decls))
        }
        if (search) toolList.put(JSONObject().put("googleSearch", JSONObject()))
        val setup = JSONObject()
            .put("model", "models/$model")
            .put("generationConfig", gen)
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", instruction))))
            // Only as a sign that the driver spoke: the text itself is dropped (see parse).
            .put("inputAudioTranscription", JSONObject())
            .put("realtimeInputConfig", JSONObject().put("automaticActivityDetection", JSONObject().put("silenceDurationMs", 600)))
        if (toolList.length() > 0) setup.put("tools", toolList)
        return JSONObject().put("setup", setup).toString()
    }

    /** Microphone sound: 16-bit little endian mono, [length] bytes of [pcm]. */
    @JvmStatic
    fun audio(pcm: ByteArray, length: Int, rate: Int): String {
        val data = Base64.getEncoder().encodeToString(if (length == pcm.size) pcm else pcm.copyOf(length))
        return "{\"realtimeInput\":{\"audio\":{\"data\":\"$data\",\"mimeType\":\"audio/pcm;rate=$rate\"}}}"
    }

    /** The answer to a [Event.ToolCall]. */
    @JvmStatic
    fun toolResponse(id: String?, name: String, result: JSONObject): String {
        val r = JSONObject().put("name", name).put("response", JSONObject().put("result", result))
        if (id != null) r.put("id", id)
        return JSONObject().put("toolResponse", JSONObject().put("functionResponses", JSONArray().put(r))).toString()
    }

    sealed class Event {
        /** The session is set up: the microphone may start. */
        object Ready : Event()
        /** A piece of the model's voice: 16-bit little endian mono. */
        class Audio(@JvmField val pcm: ByteArray, @JvmField val rate: Int) : Event()
        /** The driver spoke over the model: what was not played yet is dropped. */
        object Interrupted : Event()
        object TurnComplete : Event()
        class ToolCall(@JvmField val id: String?, @JvmField val name: String, @JvmField val args: JSONObject) : Event()
        /** The driver said something (its text is not kept). */
        object Heard : Event()
        /** The server will close the connection soon. */
        object GoAway : Event()
    }

    /** What a server message holds, in the order to act on it; nothing for a message we don't know. */
    @JvmStatic
    fun parse(text: String): List<Event> {
        val out = ArrayList<Event>()
        val msg = try {
            JSONObject(text)
        } catch (e: JSONException) {
            return out
        }
        if (msg.has("setupComplete")) out += Event.Ready
        msg.optJSONObject("serverContent")?.let { sc ->
            if (sc.optBoolean("interrupted")) out += Event.Interrupted
            if (!sc.optJSONObject("inputTranscription")?.optString("text").isNullOrEmpty()) out += Event.Heard
            val parts = sc.optJSONObject("modelTurn")?.optJSONArray("parts")
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                    val data = inline.optString("data")
                    if (data.isEmpty()) continue
                    val pcm = try {
                        Base64.getDecoder().decode(data)
                    } catch (e: IllegalArgumentException) {
                        continue
                    }
                    if (pcm.size >= 2) out += Event.Audio(pcm, rateOf(inline.optString("mimeType")))
                }
            }
            if (sc.optBoolean("turnComplete")) out += Event.TurnComplete
        }
        msg.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { calls ->
            for (i in 0 until calls.length()) {
                val c = calls.optJSONObject(i) ?: continue
                val name = c.optString("name")
                if (name.isEmpty()) continue
                out += Event.ToolCall(if (c.has("id")) c.optString("id") else null, name, c.optJSONObject("args") ?: JSONObject())
            }
        }
        if (msg.has("goAway")) out += Event.GoAway
        return out
    }

    private val RATE = Regex("rate=(\\d{4,6})")

    /** The sample rate a mime type names ("audio/pcm;rate=24000"); the model's 24 kHz without one. */
    @JvmStatic
    fun rateOf(mime: String?): Int = mime?.let { RATE.find(it)?.groupValues?.get(1)?.toIntOrNull() } ?: 24_000

    private val KEY_LIKE = Regex("AIza[0-9A-Za-z_\\-]{8,}|[0-9A-Za-z_\\-]{30,}")

    /** A server's reason for the log: short, on one line, and nothing in it that could be a key. */
    @JvmStatic
    fun safeReason(reason: String?): String {
        if (reason.isNullOrBlank()) return ""
        return KEY_LIKE.replace(reason.replace(Regex("\\s+"), " ").trim(), "***").take(120)
    }
}
