package io.hacompanion.watch

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.Text
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.abs

/** Push-to-talk timings. */
object PttProto {
    /** HA cuts a question at 30 s. */
    const val LIMIT_S = 30
    /** A press longer than this is hold-to-talk (release sends); shorter is a tap (tap again sends). */
    const val HOLD_MS = 300L
    /** Two STEM_1 presses within this are a double press (send). */
    const val DOUBLE_MS = 450L
}

/** Plays a file to the end; a missing or broken file just returns. */
suspend fun playAudio(file: File) = suspendCancellableCoroutine<Unit> { c ->
    val p = runCatching {
        MediaPlayer().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            setDataSource(file.path)
            prepare()
        }
    }.getOrNull()
    if (p == null) { c.resume(Unit); return@suspendCancellableCoroutine }
    fun done() { runCatching { p.release() }; if (c.isActive) c.resume(Unit) }
    p.setOnCompletionListener { done() }
    p.setOnErrorListener { _, _, _ -> done(); true }
    c.invokeOnCancellation { runCatching { p.release() } }
    p.start()
}

/**
 * Push-to-talk with the first assistant: tap to start and tap to send, or hold to talk and release to send (slide
 * sideways while holding cancels). The pipeline (config "pttPipeline", else the assistant's own) runs on to TTS and the
 * answer plays on the watch speaker.
 */
class Ptt(private val ctx: Context, private val scope: CoroutineScope, private val buzz: () -> Unit) {
    sealed interface State {
        data object Idle : State
        data class Listening(val seconds: Int) : State
        data object Thinking : State
        data class Answer(val text: String, val playing: Boolean) : State
        data class Failed(val why: String) : State
    }

    var state by mutableStateOf<State>(State.Idle)
    var lang by mutableStateOf("es")
    var said by mutableStateOf<String?>(null)
    val client = AssistantClient(ctx, Assistant.FIRST)
    private val pipeline = Config.pttPipeline.ifBlank { Assistant.FIRST.pipeline }
    private var run: AssistantClient.VoiceRun? = null
    private var job: Job? = null

    val listening get() = state is State.Listening
    val busy get() = state is State.Thinking

    fun t(es: String, en: String) = if (lang == "en") en else es

    init {
        scope.launch { lang = client.language() }
    }

    private val events = object : AssistantClient.VoiceEvents {
        override fun heard(text: String) { scope.launch { said = text } }
        // kept in [job], so a new press stops an answer that's still playing
        override fun replied(reply: AssistantReply) { job = scope.launch { answer(reply) } }
        override fun failed(why: String) { scope.launch { state = State.Failed(why) } }
    }

    /** Starts listening (the caller has the mic permission). */
    fun start() {
        if (busy || listening) return
        if (pipeline.isBlank() || !client.ready) { state = State.Failed(t("Falta el token o el pipeline", "The token or pipeline is missing")); return }
        job?.cancel()
        said = null
        buzz()
        state = State.Listening(0)
        val r = client.listen(events, ptt = true, pipeline = pipeline)
        run = r
        scope.launch {
            var s = 0
            while (run === r && state is State.Listening) {
                delay(1000)
                if (run !== r || state !is State.Listening) break
                if (++s >= PttProto.LIMIT_S) { send(); break }
                state = State.Listening(s)
            }
        }
    }

    fun send() {
        if (!listening) return
        buzz()
        run?.stop()
        state = State.Thinking
    }

    fun cancel() {
        run?.cancel()
        run = null
        state = State.Idle
    }

    private suspend fun answer(r: AssistantReply) {
        run = null
        if (r.audio == null) { state = if (r.text.isBlank()) State.Idle else State.Answer(r.text, false); return }
        state = State.Answer(r.text, true)
        val file = File(ctx.cacheDir, "answer")
        if (withContext(Dispatchers.IO) { client.download(r.audio, file) }) playAudio(file)
        state = State.Answer(r.text, false)
    }

    fun close() {
        run?.cancel()
        job?.cancel()
    }
}

/**
 * The push-to-talk screen, from the home list's PTT card (waits for a press) or the watch's STEM_1 button once it's
 * mapped to the PTT shortcut (.PttKey: that press starts recording; a double press sends).
 */
class PttActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var ptt: Ptt
    private var lastStem = 0L
    private val mic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) ptt.start() else ptt.state = Ptt.State.Failed(ptt.t("Sin permiso de micrófono", "No microphone permission"))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Config.load(this)
        // Android only lends the mic to a visible screen, so it stays on until HA has answered
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ptt = Ptt(this, scope, ::buzz)
        val accent = Accent.color(this)
        setContent { PttScreen(ptt, accent, ::begin) }
        if (fromKey(intent)) stem()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (fromKey(intent)) stem()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_STEM_1) return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0) stem()
        return true
    }

    /** STEM_1: one press starts, a second press within [PttProto.DOUBLE_MS] sends. */
    private fun stem() {
        val now = SystemClock.uptimeMillis()
        if (ptt.listening && now - lastStem < PttProto.DOUBLE_MS) { ptt.send(); lastStem = 0; return }
        lastStem = now
        if (!ptt.listening) begin()
    }

    private fun begin() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) ptt.start()
        else mic.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun buzz() {
        runCatching { getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(40, VibrationEffect.DEFAULT_AMPLITUDE)) }
    }

    private fun fromKey(i: Intent?) = i?.component?.className?.endsWith(".PttKey") == true

    override fun onStop() {
        super.onStop()
        ptt.close()
        finish() // left mid-question: drop it rather than come back to a stale recording
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

private val PBg = Color(0xFF050505)
private val PSoft = Color(0xFFC9CBD3)
private val PMuted = Color(0xFF9A9DA8)

@Composable
private fun PttScreen(p: Ptt, accent: Color, begin: () -> Unit) {
    val s = p.state
    val who = p.client.who.label
    Box(Modifier.fillMaxSize().background(PBg), contentAlignment = Alignment.Center) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            Text(
                when (s) {
                    Ptt.State.Idle -> p.t("Toca o mantén para hablar con $who", "Tap or hold to talk to $who")
                    is Ptt.State.Listening -> p.t("Escuchando…", "Listening…")
                    Ptt.State.Thinking -> p.t("Pensando…", "Thinking…")
                    is Ptt.State.Answer -> ""
                    is Ptt.State.Failed -> s.why
                },
                color = PSoft, fontSize = 14.sp, textAlign = TextAlign.Center,
            )
            p.said?.takeIf { s !is Ptt.State.Listening }?.let { Text("«$it»", color = PMuted, fontSize = 12.sp, textAlign = TextAlign.Center) }
            if (s is Ptt.State.Answer && s.text.isNotBlank()) Text(s.text, color = Color.White, fontSize = 14.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(10.dp))
            if (p.busy) CircularProgressIndicator(indicatorColor = accent, modifier = Modifier.size(84.dp))
            else PttButton(p, accent, begin)
            if (s is Ptt.State.Listening) {
                Spacer(Modifier.height(6.dp))
                Text("${PttProto.LIMIT_S - s.seconds} s · " + p.t("suelta o toca para enviar", "release or tap to send"), color = PMuted, fontSize = 11.sp, textAlign = TextAlign.Center)
            }
        }
    }
}

/** Tap = start, tap again = send; hold = talk, release = send; slide sideways while holding = cancel. */
@Composable
private fun PttButton(p: Ptt, accent: Color, begin: () -> Unit) {
    val pulse = rememberInfiniteTransition(label = "listening")
    val ring by pulse.animateFloat(1f, 1.25f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "ring")
    Box(contentAlignment = Alignment.Center) {
        if (p.listening) Box(Modifier.size(84.dp).scale(ring).clip(CircleShape).background(accent.copy(alpha = 0.3f)))
        Box(
            Modifier.size(84.dp).clip(CircleShape).background(accent).pointerInput(Unit) {
                // shortcut: 60 dp to cancel (the round face is ~200 dp wide), tune if it triggers by accident
                val cancelPx = 60.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (p.busy) return@awaitEachGesture
                    val wasListening = p.listening
                    if (!wasListening) begin()
                    var held = false
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                        if (!wasListening && abs(c.position.x - down.position.x) > cancelPx) { p.cancel(); return@awaitEachGesture }
                        if (!c.pressed) { held = c.uptimeMillis - down.uptimeMillis > PttProto.HOLD_MS; break }
                    }
                    if (wasListening || held) p.send()
                }
            },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Filled.SmartToy, "PTT", tint = PBg, modifier = Modifier.size(44.dp)) }
    }
}
