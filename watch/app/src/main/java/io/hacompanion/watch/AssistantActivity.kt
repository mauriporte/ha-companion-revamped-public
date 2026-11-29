package io.hacompanion.watch

import android.Manifest
import android.app.RemoteInput
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.Text
import androidx.wear.input.RemoteInputIntentHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val JBg = Color(0xFF050505)
/** The accent; read in onCreate, before anything draws. */
private var AAccent = Accent.ORANGE
private val ASoft = Color(0xFFC9CBD3)
private val JMuted = Color(0xFF9A9DA8)

/** Where an assistant exchange is. */
private sealed interface Step {
    data object Start : Step
    data class Listening(val seconds: Int) : Step
    data class Thinking(val said: String?) : Step
    data class Answer(val said: String?, val reply: String) : Step
    data class Failed(val why: String) : Step
}

/**
 * An assistant on the watch, opened from their Hablar / Escribir tiles or the complication: "voice" listens straight away
 * (tap to stop), "text" opens the keyboard / dictation. The answer is shown as text; the Google Mini speaks it when
 * its switch is on.
 */
open class AssistantActivity : ComponentActivity() {
    protected open val who = Assistant.FIRST

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Config.load(this)
        AAccent = Accent.color(this)
        Thread { Accent.refresh(applicationContext) }.start()
        val client = AssistantClient(this, who)
        val voice = intent.getStringExtra(MODE) != TEXT
        setContent { AssistantScreen(client, voice) }
    }

    companion object {
        const val MODE = "mode"
        const val VOICE = "voice"
        const val TEXT = "text"
    }
}

/** The same screen for the second assistant, in its own task so it never brings back the first one's screen. */
class Assistant2Activity : AssistantActivity() {
    override val who = Assistant.SECOND
}

class Assistant3Activity : AssistantActivity() {
    override val who = Assistant.THIRD
}

class Assistant4Activity : AssistantActivity() {
    override val who = Assistant.FOURTH
}

@Composable
private fun AssistantScreen(client: AssistantClient, startWithVoice: Boolean) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf<Step>(Step.Start) }
    var run by remember { mutableStateOf<AssistantClient.VoiceRun?>(null) }

    val events = remember {
        object : AssistantClient.VoiceEvents {
            override fun heard(text: String) { step = Step.Thinking(text) }
            override fun replied(reply: AssistantReply) { step = Step.Answer(reply.heard, reply.text); run = null }
            override fun failed(why: String) { step = Step.Failed(why); run = null }
        }
    }
    fun listen() {
        step = Step.Listening(0)
        run = client.listen(events)
    }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) listen() else step = Step.Failed("Sin permiso de micrófono")
    }
    fun startVoice() {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) listen()
        else mic.launch(Manifest.permission.RECORD_AUDIO)
    }
    val typed = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val text = r.data?.let { RemoteInput.getResultsFromIntent(it)?.getCharSequence(KEY)?.toString() }?.trim()
        if (text.isNullOrEmpty()) { if (step == Step.Start) (ctx as? ComponentActivity)?.finish(); return@rememberLauncherForActivityResult }
        step = Step.Thinking(text)
        scope.launch { step = client.ask(text)?.let { Step.Answer(text, it.text) } ?: Step.Failed("Sin conexión con HA") }
    }
    fun startText() {
        val intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
        RemoteInputIntentHelper.putRemoteInputsExtra(intent, listOf(RemoteInput.Builder(KEY).setLabel(client.who.label).build()))
        typed.launch(intent)
    }

    LaunchedEffect(Unit) {
        when {
            !client.ready -> step = Step.Failed("Falta el token o el pipeline de ${client.who.label}")
            startWithVoice -> startVoice()
            else -> startText()
        }
    }
    // seconds counter while listening (stops itself at HA's 30 s limit)
    LaunchedEffect(step is Step.Listening) {
        while (step is Step.Listening) {
            delay(1000)
            (step as? Step.Listening)?.let { step = if (it.seconds >= 29) Step.Thinking(null).also { run?.stop() } else it.copy(seconds = it.seconds + 1) }
        }
    }
    // HA's hard limit: give up if the assistant hasn't answered within 150 s (bigger models and Claude take 5-20 s)
    LaunchedEffect(step is Step.Thinking) {
        if (step is Step.Thinking) {
            delay(150_000)
            if (step is Step.Thinking) { run?.cancel(); run = null; step = Step.Failed("${client.who.label} no respondió") }
        }
    }
    DisposableEffect(Unit) { onDispose { run?.cancel() } }

    Box(Modifier.fillMaxSize().background(JBg), contentAlignment = Alignment.Center) {
        when (val s = step) {
            Step.Start -> CircularProgressIndicator(indicatorColor = AAccent)
            is Step.Listening -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Escuchando…", color = ASoft, fontSize = 14.sp)
                Spacer(Modifier.height(10.dp))
                // big stop button: tap when you're done talking
                Box(
                    Modifier.size(84.dp).clip(CircleShape).background(AAccent).clickable { run?.stop(); step = Step.Thinking(null) },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Filled.Stop, "Enviar", tint = JBg, modifier = Modifier.size(44.dp)) }
                Spacer(Modifier.height(8.dp))
                Text("${s.seconds} s · toca para enviar", color = JMuted, fontSize = 12.sp)
            }
            is Step.Thinking -> Column(Modifier.padding(horizontal = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                s.said?.let { Text("«$it»", color = JMuted, fontSize = 13.sp, textAlign = TextAlign.Center, maxLines = 3) }
                Spacer(Modifier.height(10.dp))
                CircularProgressIndicator(indicatorColor = AAccent)
                Spacer(Modifier.height(6.dp))
                Text("${client.who.label} está pensando…", color = ASoft, fontSize = 13.sp)
            }
            is Step.Answer -> Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 26.dp, vertical = 30.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                s.said?.let { Text("«$it»", color = JMuted, fontSize = 12.sp, textAlign = TextAlign.Center) }
                Spacer(Modifier.height(8.dp))
                Text(s.reply, color = Color.White, fontSize = 15.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                Again(::startVoice, ::startText)
            }
            is Step.Failed -> Column(Modifier.padding(horizontal = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(s.why, color = ASoft, fontSize = 14.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                Again(::startVoice, ::startText)
            }
        }
    }
}

/** Keep talking: another voice message or a typed one, in the same conversation. */
@Composable
private fun Again(voice: () -> Unit, text: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Round(Icons.Filled.Mic, "Hablar", voice)
        Round(Icons.Filled.Keyboard, "Escribir", text)
    }
}

@Composable
private fun Round(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).background(Color(0xFF1C1C1E)).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, label, tint = AAccent, modifier = Modifier.size(26.dp))
    }
}

private const val KEY = "assistant_text"
