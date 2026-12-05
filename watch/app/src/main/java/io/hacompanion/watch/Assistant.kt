package io.hacompanion.watch

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The four assistant slots on the watch, each from config.json's "assistants" list: a name, an HA conversation agent,
 * an assist pipeline and optionally a select with the language ("English..." -> en, anything else -> es).
 * The first two share one pair of tiles, the third and fourth (e.g. external AIs) another.
 */
enum class Assistant(private val slot: Int) {
    FIRST(0), SECOND(1), THIRD(2), FOURTH(3);

    /** Each slot's own conversation store. */
    val prefs get() = if (slot == 0) "assistant" else "assistant${slot + 1}"

    private val cfg get() = Config.assistants.getOrNull(slot)
    val label get() = cfg?.name?.ifBlank { null } ?: "Asistente"
    val agent get() = cfg?.agent.orEmpty()
    val pipeline get() = cfg?.pipeline.orEmpty()
    val language get() = cfg?.language.orEmpty()
}

/** What the assistant heard (voice only) and answered; a push-to-talk run adds the spoken answer's [audio] address. */
class AssistantReply(val heard: String?, val text: String, val audio: String? = null)

/** The small protocol pieces, kept pure so they can be unit-tested. */
object AssistantProto {
    const val SAMPLE_RATE = 16000

    /** «Español» → es, «English» → en; anything else (or unknown) → es. */
    fun language(idioma: String?) = if (idioma?.startsWith("English", ignoreCase = true) == true) "en" else "es"

    /** A conversation continues for 10 minutes after the last reply, then a new one starts. */
    fun keep(lastReplyMillis: Long, now: Long) = lastReplyMillis > 0 && now - lastReplyMillis < 10 * 60_000

    /** STT → intent for the tiles (the answer is shown on the watch); push-to-talk runs on to TTS ([tts]) to speak it. */
    fun runRequest(id: Int, pipeline: String, conversationId: String?, tts: Boolean = false): JSONObject =
        JSONObject().put("id", id).put("type", "assist_pipeline/run")
            .put("start_stage", "stt").put("end_stage", if (tts) "tts" else "intent").put("pipeline", pipeline)
            .put("input", JSONObject().put("sample_rate", SAMPLE_RATE))
            .apply { conversationId?.let { put("conversation_id", it) } }

    /** run-start's runner_data.stt_binary_handler_id: the byte every audio frame starts with. */
    fun handlerId(event: JSONObject): Int? =
        event.optJSONObject("data")?.optJSONObject("runner_data")?.takeIf { it.has("stt_binary_handler_id") }?.optInt("stt_binary_handler_id")

    /** One binary frame: the handler byte, then raw PCM (just the byte alone ends the audio). */
    fun frame(handler: Int, pcm: ByteArray = ByteArray(0), length: Int = pcm.size): ByteArray =
        ByteArray(length + 1).also { it[0] = handler.toByte(); System.arraycopy(pcm, 0, it, 1, length) }

    fun replyText(intentOutput: JSONObject?): String =
        intentOutput?.optJSONObject("response")?.optJSONObject("speech")?.optJSONObject("plain")?.optString("speech").orEmpty()

    /** tts-end's audio address, made absolute against the HA address the run used. */
    fun ttsUrl(event: JSONObject, base: String): String? =
        event.optJSONObject("data")?.optJSONObject("tts_output")?.optString("url")?.ifBlank { null }
            ?.let { if (it.startsWith("http")) it else base.trimEnd('/') + "/" + it.trimStart('/') }
}

/**
 * Talks to [who] with the watch's own HA token (files/token, pushed by set-token.ps1): typed text through
 * conversation/process, voice through the assist pipeline. One conversation per watch, dropped after 10 idle minutes.
 */
class AssistantClient(private val ctx: Context, val who: Assistant) {
    private val token = File(ctx.filesDir, "token").takeIf { it.exists() }?.readText()?.trim().orEmpty()
    private val urls = Config.urls(File(ctx.filesDir, "url").takeIf { it.exists() }?.readText()?.trim())
    private val last = File(ctx.filesDir, MainActivity.LAST_URL)
    private val prefs = ctx.getSharedPreferences(who.prefs, Context.MODE_PRIVATE)
    // LLM agents can take 5-20 s: HA's guidance is a 150 s timeout
    private val http = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(150, TimeUnit.SECONDS).pingInterval(20, TimeUnit.SECONDS).build()

    val ready get() = token.isNotEmpty() && who.pipeline.isNotBlank()

    /** Home address first (the one that worked last), then the other. */
    private val ordered: List<String>
        get() {
            val first = last.takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull()?.coerceIn(0, urls.lastIndex) ?: 0
            return urls.indices.map { urls[(first + it) % urls.size] }
        }

    private var conversation: String?
        get() = prefs.getString("conversation", null)?.takeIf { AssistantProto.keep(prefs.getLong("at", 0), System.currentTimeMillis()) }
        set(v) { prefs.edit().putString("conversation", v).putLong("at", System.currentTimeMillis()).apply() }

    private fun rest(path: String, body: JSONObject? = null): JSONObject? {
        for (base in ordered) {
            val text = runCatching {
                val b = Request.Builder().url(base + path).header("Authorization", "Bearer $token")
                if (body != null) b.post(body.toString().toRequestBody("application/json".toMediaType()))
                http.newCall(b.build()).execute().use { if (it.isSuccessful) it.body?.string() else null }
            }.getOrNull() ?: continue
            return runCatching { JSONObject(text) }.getOrNull()
        }
        return null
    }

    /** Typed or dictated text. Returns null when HA can't be reached. */
    suspend fun ask(text: String): AssistantReply? = withContext(Dispatchers.IO) {
        val body = JSONObject().put("text", text)
        if (who.agent.isNotBlank()) body.put("agent_id", who.agent)
        if (who.language.isNotBlank()) body.put("language", AssistantProto.language(rest("/api/states/${who.language}")?.optString("state")))
        conversation?.let { body.put("conversation_id", it) }
        val r = rest("/api/conversation/process", body) ?: return@withContext null
        r.optString("conversation_id").ifBlank { null }?.let { conversation = it }
        AssistantReply(null, AssistantProto.replyText(r).ifBlank { "(sin respuesta)" })
    }

    /** The assistant's language right now (es/en, from its select); es when it has none or HA can't say. */
    suspend fun language(): String = withContext(Dispatchers.IO) {
        if (who.language.isBlank()) "es" else AssistantProto.language(rest("/api/states/${who.language}")?.optString("state"))
    }

    /** Fetches [url] into [to]; false on any failure. */
    fun download(url: String, to: File): Boolean = runCatching {
        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) return false
            r.body!!.byteStream().use { i -> to.outputStream().use { i.copyTo(it) } }
            true
        }
    }.getOrDefault(false)

    /**
     * Starts a voice run: audio is recorded right away and streamed as soon as HA hands out the handler byte.
     * [ptt]: push-to-talk, which runs [pipeline] on to TTS and replies with the answer's audio address.
     */
    fun listen(events: VoiceEvents, ptt: Boolean = false, pipeline: String = who.pipeline) = VoiceRun(events, ptt, pipeline).also { it.start() }

    interface VoiceEvents {
        fun heard(text: String)
        fun replied(reply: AssistantReply)
        fun failed(why: String)
    }

    inner class VoiceRun(private val events: VoiceEvents, private val ptt: Boolean = false, private val pipeline: String = who.pipeline) {
        private val lock = Object()
        private var ws: WebSocket? = null
        private var handler: Int? = null
        private val waiting = ArrayList<ByteArray>() // audio recorded before run-start
        private var ended = false
        private var heard: String? = null
        private var finished = false
        private var answer: String? = null // push-to-talk: the text, held until tts-end brings the audio
        @Volatile private var recording = false
        private var bases = ordered

        fun start() {
            recording = true
            Thread(::record, "assistant-mic").start()
            connect()
        }

        /** Tap to stop (or the 30 s limit): ends the audio, the assistant answers. */
        fun stop() {
            recording = false
        }

        fun cancel() {
            recording = false
            finished = true
            ws?.close(1000, null)
        }

        private fun connect() {
            val base = bases.firstOrNull() ?: return fail("Sin conexión con HA")
            ws = http.newWebSocket(Request.Builder().url(Ha.wsUrl(base)).build(), object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) = onMsg(webSocket, JSONObject(text))

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    // before any audio went out, try the other address; after that the utterance is lost
                    if (handler == null && !finished) { bases = bases.drop(1); connect() } else fail("Se cortó la conexión")
                }
            })
        }

        private fun onMsg(sock: WebSocket, m: JSONObject) {
            when (m.optString("type")) {
                "auth_required" -> sock.send(JSONObject().put("type", "auth").put("access_token", token).toString())
                "auth_invalid" -> fail("Token inválido")
                "auth_ok" -> sock.send(AssistantProto.runRequest(1, pipeline, conversation, ptt).toString())
                "result" -> if (!m.optBoolean("success")) fail(m.optJSONObject("error")?.optString("message") ?: "${who.label} no aceptó la petición")
                "event" -> onEvent(sock, m.optJSONObject("event") ?: return)
            }
        }

        private fun onEvent(sock: WebSocket, e: JSONObject) {
            val data = e.optJSONObject("data")
            when (e.optString("type")) {
                "run-start" -> synchronized(lock) {
                    handler = AssistantProto.handlerId(e) ?: return fail("${who.label} no abrió el micrófono")
                    // audio recorded before run-start carries a placeholder first byte: stamp the real one
                    waiting.forEach { it[0] = handler!!.toByte(); sock.send(it.toByteString()) }
                    waiting.clear()
                    if (ended) sock.send(AssistantProto.frame(handler!!).toByteString())
                }
                "stt-end" -> data?.optJSONObject("stt_output")?.optString("text")?.let { heard = it; events.heard(it) }
                "intent-end" -> {
                    val out = data?.optJSONObject("intent_output")
                    out?.optString("conversation_id")?.ifBlank { null }?.let { conversation = it }
                    if (ptt) { answer = AssistantProto.replyText(out); return } // wait for tts-end
                    finished = true
                    events.replied(AssistantReply(heard, AssistantProto.replyText(out).ifBlank { "(sin respuesta)" }))
                }
                "tts-end" -> if (ptt && !finished) {
                    finished = true
                    events.replied(AssistantReply(heard, answer.orEmpty(), AssistantProto.ttsUrl(e, bases.firstOrNull().orEmpty())))
                }
                "error" -> fail(data?.optString("message")?.ifBlank { null } ?: "${who.label} no te entendió")
                "run-end" -> {
                    // a push-to-talk answer whose TTS never came: show the text anyway
                    if (ptt && !finished && answer != null) { finished = true; events.replied(AssistantReply(heard, answer!!)) }
                    sock.close(1000, null)
                }
            }
        }

        @SuppressLint("MissingPermission") // AssistantActivity only starts a run once RECORD_AUDIO is granted
        private fun record() {
            val min = AudioRecord.getMinBufferSize(AssistantProto.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = runCatching {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, AssistantProto.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, CHUNK * 4))
            }.getOrNull()?.takeIf { it.state == AudioRecord.STATE_INITIALIZED } ?: return fail("No se pudo usar el micrófono")
            val buf = ByteArray(CHUNK)
            val until = System.currentTimeMillis() + 30_000 // HA's limit per utterance
            rec.startRecording()
            try {
                while (recording && System.currentTimeMillis() < until) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n > 0) synchronized(lock) {
                        val h = handler
                        if (h == null) waiting += AssistantProto.frame(PENDING, buf, n) else ws?.send(AssistantProto.frame(h, buf, n).toByteString())
                    }
                }
            } finally {
                rec.stop()
                rec.release()
            }
            synchronized(lock) {
                ended = true
                val h = handler
                if (h != null) ws?.send(AssistantProto.frame(h).toByteString()) // else run-start sends the end frame
            }
            recording = false
        }

        private fun fail(why: String) {
            if (finished) return
            finished = true
            recording = false
            ws?.close(1000, null)
            events.failed(why)
        }
    }

    companion object {
        private const val CHUNK = 3200 // 100 ms of 16 kHz 16-bit mono
        private const val PENDING = 0 // placeholder handler byte for audio recorded before run-start
    }
}
