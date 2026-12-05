package io.hacompanion.watch

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantTest {
    @Test
    fun runRequestEndsAtIntentWithSampleRate() {
        val r = AssistantProto.runRequest(1, "pipe", "conv-1")
        assertEquals("assist_pipeline/run", r.getString("type"))
        assertEquals("stt", r.getString("start_stage"))
        assertEquals("intent", r.getString("end_stage")) // the watch shows the answer; no tts stage
        assertEquals(16000, r.getJSONObject("input").getInt("sample_rate"))
        assertEquals("conv-1", r.getString("conversation_id"))
        assertFalse(AssistantProto.runRequest(2, "pipe", null).has("conversation_id"))
    }

    @Test
    fun pushToTalkRunsToTtsAndFindsTheAudio() {
        assertEquals("tts", AssistantProto.runRequest(1, "pipe", null, tts = true).getString("end_stage"))
        val e = JSONObject("""{"data":{"tts_output":{"url":"/api/tts_proxy/a.mp3"}}}""")
        assertEquals("http://h:8123/api/tts_proxy/a.mp3", AssistantProto.ttsUrl(e, "http://h:8123/"))
        assertEquals("https://x/a.mp3", AssistantProto.ttsUrl(JSONObject("""{"data":{"tts_output":{"url":"https://x/a.mp3"}}}"""), "http://h"))
        assertNull(AssistantProto.ttsUrl(JSONObject("{}"), "http://h"))
    }

    @Test
    fun handlerByteAndFrames() {
        val start = JSONObject("""{"type":"run-start","data":{"runner_data":{"stt_binary_handler_id":7,"timeout":300}}}""")
        assertEquals(7, AssistantProto.handlerId(start))
        assertNull(AssistantProto.handlerId(JSONObject("""{"type":"run-start","data":{}}""")))
        assertArrayEquals(byteArrayOf(7, 1, 2), AssistantProto.frame(7, byteArrayOf(1, 2, 3), 2)) // only the bytes read
        assertArrayEquals(byteArrayOf(7), AssistantProto.frame(7)) // end of audio
    }

    @Test
    fun replyLanguageAndConversationAge() {
        val out = JSONObject("""{"response":{"speech":{"plain":{"speech":"Hecho"}}},"conversation_id":"c"}""")
        assertEquals("Hecho", AssistantProto.replyText(out))
        assertEquals("", AssistantProto.replyText(null))
        assertEquals("en", AssistantProto.language("English"))
        assertEquals("es", AssistantProto.language("Español"))
        assertEquals("es", AssistantProto.language(null))
        assertTrue(AssistantProto.keep(1_000, 1_000 + 9 * 60_000))
        assertFalse(AssistantProto.keep(1_000, 1_000 + 11 * 60_000))
        assertFalse(AssistantProto.keep(0, 5))
    }

    @Test
    fun assistantsComeFromConfig() {
        Config.apply(JSONObject("""{"assistants":[{"name":"Nabu","agent":"conversation.nabu","pipeline":"p1","language":"select.nabu_language"},{"pipeline":"p2"}]}"""))
        assertEquals("Nabu", Assistant.FIRST.label)
        assertEquals("conversation.nabu", Assistant.FIRST.agent)
        assertEquals("p1", Assistant.FIRST.pipeline)
        assertEquals("select.nabu_language", Assistant.FIRST.language)
        assertEquals("Asistente", Assistant.SECOND.label) // no name
        assertEquals("", Assistant.SECOND.agent) // HA's default agent
        assertEquals("p2", Assistant.SECOND.pipeline)
        Config.apply(JSONObject("{}"))
        assertEquals("", Assistant.FIRST.pipeline) // not set up
    }

    @Test
    fun secondPairIsSlotsThreeAndFourWithTheirOwnConversations() {
        Config.apply(JSONObject("""{"assistants":[{},{},{"name":"Claude","pipeline":"p3"},{"name":"Gemini","pipeline":"p4"}]}"""))
        assertEquals("Claude", Assistant.THIRD.label)
        assertEquals("p4", Assistant.FOURTH.pipeline)
        assertEquals(listOf("assistant", "assistant2", "assistant3", "assistant4"), Assistant.values().map { it.prefs })
        Config.apply(JSONObject("{}"))
    }
}
