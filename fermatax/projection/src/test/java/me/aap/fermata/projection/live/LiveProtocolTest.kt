package me.aap.fermata.projection.live

import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveProtocolTest {
    private val tools = listOf(
        LiveProtocol.Tool("navigate_to", "Start a route.", listOf(
            LiveProtocol.Param("destination", "Where to."),
            LiveProtocol.Param("kind", "What it is.", listOf("home", "work", "place")))),
        LiveProtocol.Tool("end_conversation", "End it."))

    @Test
    fun setupNamesTheModelTheVoiceAndTheLanguage() {
        val s = JSONObject(LiveProtocol.setup("gemini-live-1", "lt", "Kore", "Be short.", tools, true)).getJSONObject("setup")
        assertEquals("models/gemini-live-1", s.getString("model"))
        val gen = s.getJSONObject("generationConfig")
        assertEquals("AUDIO", gen.getJSONArray("responseModalities").getString(0))
        val speech = gen.getJSONObject("speechConfig")
        assertEquals("lt", speech.getString("languageCode"))
        assertEquals("Kore", speech.getJSONObject("voiceConfig").getJSONObject("prebuiltVoiceConfig").getString("voiceName"))
        assertEquals("Be short.", s.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text"))
        assertTrue(s.has("inputAudioTranscription"))
    }

    @Test
    fun setupListsTheFunctionsAndTheSearchAsTwoTools() {
        val t = JSONObject(LiveProtocol.setup("m", null, null, "i", tools, true)).getJSONObject("setup").getJSONArray("tools")
        assertEquals(2, t.length())
        val decls = t.getJSONObject(0).getJSONArray("functionDeclarations")
        assertEquals(2, decls.length())
        val nav = decls.getJSONObject(0)
        assertEquals("navigate_to", nav.getString("name"))
        val params = nav.getJSONObject("parameters")
        assertEquals("OBJECT", params.getString("type"))
        assertEquals("STRING", params.getJSONObject("properties").getJSONObject("destination").getString("type"))
        assertEquals(3, params.getJSONObject("properties").getJSONObject("kind").getJSONArray("enum").length())
        assertEquals(2, params.getJSONArray("required").length())
        // A function without arguments has no parameters at all (an empty object is refused).
        assertFalse(decls.getJSONObject(1).has("parameters"))
        assertTrue(t.getJSONObject(1).has("googleSearch"))
    }

    @Test
    fun setupWithoutVoiceLanguageToolsAndSearchLeavesThemOut() {
        val s = JSONObject(LiveProtocol.setup("m", " ", null, "i", emptyList(), false)).getJSONObject("setup")
        assertFalse(s.getJSONObject("generationConfig").has("speechConfig"))
        assertFalse(s.has("tools"))
    }

    @Test
    fun setupLimitsTheThinkingOnlyWhenTold() {
        fun gen(budget: Int?) = JSONObject(LiveProtocol.setup("m", null, null, "i", emptyList(), false, budget))
            .getJSONObject("setup").getJSONObject("generationConfig")
        assertFalse(gen(null).has("thinkingConfig"))
        assertEquals(0, gen(0).getJSONObject("thinkingConfig").getInt("thinkingBudget"))
    }

    @Test
    fun audioIsBase64PcmWithItsRate() {
        val pcm = byteArrayOf(1, 2, 3, 4, 5, 6)
        val a = JSONObject(LiveProtocol.audio(pcm, 4, 16_000)).getJSONObject("realtimeInput").getJSONObject("audio")
        assertEquals("audio/pcm;rate=16000", a.getString("mimeType"))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), Base64.getDecoder().decode(a.getString("data")))
    }

    @Test
    fun toolResponseCarriesTheCallsIdAndTheResult() {
        val r = JSONObject(LiveProtocol.toolResponse("c1", "navigate_to", JSONObject().put("status", "ok")))
            .getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0)
        assertEquals("c1", r.getString("id"))
        assertEquals("navigate_to", r.getString("name"))
        assertEquals("ok", r.getJSONObject("response").getJSONObject("result").getString("status"))
        val noId = JSONObject(LiveProtocol.toolResponse(null, "x", JSONObject()))
            .getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0)
        assertFalse(noId.has("id"))
    }

    @Test
    fun parseReadsTheSetupAnswer() {
        val e = LiveProtocol.parse("{\"setupComplete\":{}}")
        assertEquals(1, e.size)
        assertTrue(e[0] is LiveProtocol.Event.Ready)
    }

    @Test
    fun parseReadsTheVoiceInOrderWithTheEndOfTheTurn() {
        val a = Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4))
        val b = Base64.getEncoder().encodeToString(byteArrayOf(5, 6))
        val e = LiveProtocol.parse("{\"serverContent\":{\"modelTurn\":{\"parts\":[" +
            "{\"inlineData\":{\"data\":\"$a\",\"mimeType\":\"audio/pcm;rate=24000\"}}," +
            "{\"text\":\"ignored\"}," +
            "{\"inlineData\":{\"data\":\"$b\",\"mimeType\":\"audio/pcm;rate=16000\"}}]},\"turnComplete\":true}}")
        assertEquals(3, e.size)
        val first = e[0] as LiveProtocol.Event.Audio
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), first.pcm)
        assertEquals(24_000, first.rate)
        assertEquals(16_000, (e[1] as LiveProtocol.Event.Audio).rate)
        assertTrue(e[2] is LiveProtocol.Event.TurnComplete)
    }

    @Test
    fun parsePutsAnInterruptionBeforeTheNewVoice() {
        val a = Base64.getEncoder().encodeToString(byteArrayOf(1, 2))
        val e = LiveProtocol.parse("{\"serverContent\":{\"modelTurn\":{\"parts\":[" +
            "{\"inlineData\":{\"data\":\"$a\",\"mimeType\":\"audio/pcm\"}}]},\"interrupted\":true}}")
        assertTrue(e[0] is LiveProtocol.Event.Interrupted)
        assertEquals(24_000, (e[1] as LiveProtocol.Event.Audio).rate)
    }

    @Test
    fun parseTellsOnlyThatTheDriverSpoke() {
        val e = LiveProtocol.parse("{\"serverContent\":{\"inputTranscription\":{\"text\":\"vežk namo\"}}}")
        assertEquals(1, e.size)
        assertTrue(e[0] is LiveProtocol.Event.Heard)
        assertTrue(LiveProtocol.parse("{\"serverContent\":{\"inputTranscription\":{\"text\":\"\"}}}").isEmpty())
    }

    @Test
    fun parseReadsFunctionCalls() {
        val e = LiveProtocol.parse("{\"toolCall\":{\"functionCalls\":[" +
            "{\"id\":\"f1\",\"name\":\"navigate_to\",\"args\":{\"destination\":\"x\",\"kind\":\"place\"}}," +
            "{\"name\":\"end_conversation\"},{\"id\":\"f3\"}]}}")
        assertEquals(2, e.size)
        val nav = e[0] as LiveProtocol.Event.ToolCall
        assertEquals("f1", nav.id)
        assertEquals("navigate_to", nav.name)
        assertEquals("place", nav.args.getString("kind"))
        val end = e[1] as LiveProtocol.Event.ToolCall
        assertNull(end.id)
        assertEquals(0, end.args.length())
    }

    @Test
    fun parseGivesNothingForWhatItDoesNotKnow() {
        assertTrue(LiveProtocol.parse("not json").isEmpty())
        assertTrue(LiveProtocol.parse("{\"usageMetadata\":{\"totalTokenCount\":5}}").isEmpty())
        assertTrue(LiveProtocol.parse("{\"serverContent\":{\"modelTurn\":{\"parts\":[{\"inlineData\":{\"data\":\"%%%\"}}]}}}").isEmpty())
        assertTrue(LiveProtocol.parse("{\"goAway\":{\"timeLeft\":\"5s\"}}")[0] is LiveProtocol.Event.GoAway)
    }

    @Test
    fun rateComesFromTheMimeType() {
        assertEquals(16_000, LiveProtocol.rateOf("audio/pcm;rate=16000"))
        assertEquals(24_000, LiveProtocol.rateOf("audio/pcm"))
        assertEquals(24_000, LiveProtocol.rateOf(null))
    }

    @Test
    fun reasonForTheLogIsShortOneLineAndWithoutAKey() {
        assertEquals("", LiveProtocol.safeReason(null))
        assertEquals("API key not valid. Please pass a valid API key.",
            LiveProtocol.safeReason("API key not valid.\n  Please pass a valid API key."))
        val masked = LiveProtocol.safeReason("bad key AIzaSyA1234567890abcdefghijklmnopqrstuvw given")
        assertFalse(masked.contains("AIza"))
        assertTrue(masked.contains("***"))
        assertEquals(120, LiveProtocol.safeReason("word ".repeat(100)).length)
    }
}
