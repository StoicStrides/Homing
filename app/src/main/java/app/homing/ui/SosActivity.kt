package app.homing.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.homing.data.DatabaseHealth
import app.homing.data.HomingDatabase
import app.homing.data.HomingRepository
import app.homing.data.PartnerEntity
import app.homing.data.SafetyStateEntity
import app.homing.data.SafetyStore
import app.homing.location.LocationService
import app.homing.safety.PartnerAlerts
import app.homing.safety.SosController
import app.homing.security.PinRules
import app.homing.transport.SmsLink
import app.homing.ui.theme.HomingColors
import androidx.compose.animation.core.spring
import app.homing.ui.theme.HomingTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/**
 * The SOS screen: hold to start, then a calm status view showing what was sent and whether it arrived.
 * Opens over the lock screen (from the quick-settings tile), so an SOS never waits for the app PIN.
 * Ending it always needs the PIN; the duress PIN appears to end it but it carries on silently.
 */
class SosActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preferTopRefreshRate()
        setShowWhenLocked(true)
        enableEdgeToEdge()
        val showSilent = intent.getBooleanExtra(EXTRA_SHOW_SILENT, false)
        val context = applicationContext
        setContent {
            HomingTheme {
                val health by produceState<DatabaseHealth.State?>(null) { value = withContext(Dispatchers.IO) { DatabaseHealth.check(context) } }
                val opened = health ?: return@HomingTheme
                if (opened != DatabaseHealth.State.FINE) {
                    BrokenView(full = opened == DatabaseHealth.State.NO_SPACE, onClose = ::finish)
                    return@HomingTheme
                }
                // The database opens off the main thread: this screen can be the first thing to start the app.
                val safety by remember { flow { emitAll(SafetyStore.flow(context)) }.flowOn(Dispatchers.IO) }.collectAsState(initial = null)
                val partner by remember { flow { emitAll(HomingDatabase.get(context).dao().partnerFlow()) }.flowOn(Dispatchers.IO) }
                    .collectAsState(initial = null)
                val state = safety ?: return@HomingTheme
                SosScreen(
                    state = state,
                    partner = partner,
                    showSilent = showSilent,
                    onStart = { SosController.run { SosController.start(context, silent = false) } },
                    checkPin = { pin -> HomingRepository(HomingDatabase.get(context).dao()).checkSosPin(pin) },
                    onEnd = { duress -> SosController.run { if (duress) SosController.endUnderDuress(context) else SosController.end(context) } },
                    onClose = ::finish,
                )
            }
        }
    }

    companion object {
        const val EXTRA_SHOW_SILENT = "show_silent"

        fun open(context: Context, showSilent: Boolean = false) {
            context.startActivity(
                Intent(context, SosActivity::class.java)
                    .putExtra(EXTRA_SHOW_SILENT, showSilent)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}

/** Homing can't open its data, so it can't send anything. Says so plainly: every second counts. */
@Composable
private fun BrokenView(full: Boolean, onClose: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(HomingColors.Midnight).systemBarsPadding().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Text("Homing can't send an SOS", style = MaterialTheme.typography.headlineMedium, color = HomingColors.Alert, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        Text(
            if (full) "Storage is full. Call or text instead." else "Its data can't be read. Call or text instead.",
            style = MaterialTheme.typography.bodyLarge, color = HomingColors.Text, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(32.dp))
        QuietButton("Close", onClose)
    }
}

private enum class SosView { IDLE, ACTIVE, ENTER_PIN, ENDED }

@Composable
private fun SosScreen(
    state: SafetyStateEntity,
    partner: PartnerEntity?,
    showSilent: Boolean,
    onStart: suspend () -> Unit,
    checkPin: suspend (String) -> HomingRepository.SosPin,
    onEnd: suspend (duress: Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val name = partner?.displayName ?: "your partner"
    val visibleSos = state.sosActive && (!state.sosSilent || showSilent)
    var view by remember { mutableStateOf(if (visibleSos) SosView.ACTIVE else SosView.IDLE) }
    LaunchedEffect(visibleSos) {
        if (visibleSos && view == SosView.IDLE) view = SosView.ACTIVE
        if (!visibleSos && (view == SosView.ACTIVE || view == SosView.ENTER_PIN)) view = SosView.IDLE
    }
    val glow by rememberInfiniteTransition(label = "glow").animateFloat(
        0.10f, 0.22f, infiniteRepeatable(tween(1600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "glowAlpha",
    )
    Box(
        Modifier
            .fillMaxSize()
            .background(HomingColors.Midnight)
            .background(
                Brush.radialGradient(
                    listOf(HomingColors.Alert.copy(alpha = if (view == SosView.ACTIVE) glow else 0.08f), Color.Transparent),
                ),
            )
            .systemBarsPadding()
            .padding(24.dp),
    ) {
        AnimatedContent(view, transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(200)) }, label = "sos") { current ->
            when (current) {
                SosView.IDLE -> IdleView(name, partner != null, onStart = { onStart(); view = SosView.ACTIVE }, onClose = onClose)
                SosView.ACTIVE -> ActiveView(state, name, onImSafe = { view = SosView.ENTER_PIN }, onClose = onClose)
                SosView.ENTER_PIN -> PinView(
                    checkPin = checkPin,
                    onAccepted = { duress -> onEnd(duress); view = SosView.ENDED },
                    onBack = { view = SosView.ACTIVE },
                )
                SosView.ENDED -> EndedView(name, onClose)
            }
        }
    }
}

@Composable
private fun IdleView(name: String, paired: Boolean, onStart: suspend () -> Unit, onClose: () -> Unit) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        Text("SOS", style = MaterialTheme.typography.headlineMedium, color = HomingColors.Text)
        Spacer(Modifier.height(8.dp))
        Text(
            if (paired) {
                "Hold for 2 seconds. $name gets a loud alert and your location every 10 seconds, by text too if the internet isn't working."
            } else {
                "Pair with your partner first, so Homing knows who to alert."
            },
            style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(48.dp))
        if (paired) HoldButton(onStart)
        Spacer(Modifier.weight(1f))
        QuietButton("Close", onClose)
    }
}

/** A round red button that fills a ring while held; letting go early cancels. */
@Composable
private fun HoldButton(onComplete: suspend () -> Unit) {
    // Timed by the clock, not an animation: Android can switch animations off or slow them down.
    var progress by remember { mutableFloatStateOf(0f) }
    var asking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    var release by remember { mutableStateOf<Job?>(null) }
    var started by remember { mutableStateOf(false) }
    val pressScale = remember { Animatable(1f) }
    val burst = remember { Animatable(0f) }
    val view = androidx.compose.ui.platform.LocalView.current
    if (asking) {
        ConfirmSos(
            onSend = {
                asking = false
                started = true
                scope.launch { onComplete() }
            },
            onCancel = { asking = false },
        )
    }
    // A light tick at each quarter as the ring fills, so you can feel it counting.
    LaunchedEffect(Unit) {
        androidx.compose.runtime.snapshotFlow { (progress * 4).toInt() }.collect { step ->
            if (step in 1..3) Haptics.tick(view)
        }
    }
    Box(
        Modifier
            .size(240.dp)
            .semantics {
                contentDescription = "Hold for two seconds to send an SOS"
                role = Role.Button
                // A screen reader can't hold, so it presses and then confirms.
                onClick("Send SOS") { asking = !started; true }
            }
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    if (started) return@detectTapGestures
                    Buzz.tap()
                    release?.cancel()
                    var fill: Job? = null
                    fill = scope.launch {
                        launch { pressScale.animateTo(0.94f, tween(150)) }
                        // From nothing each time, so a few short presses never add up to a hold.
                        val began = SystemClock.uptimeMillis()
                        do {
                            withFrameMillis { progress = ((SystemClock.uptimeMillis() - began).toFloat() / HOLD_MS).coerceAtMost(1f) }
                        } while (progress < 1f)
                        started = true
                        Haptics.confirm(view)
                        launch { burst.animateTo(1f, tween(750, easing = FastOutSlowInEasing)) }
                        launch { pressScale.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = 300f)) }
                        onComplete()
                    }
                    tryAwaitRelease()
                    if (!started) {
                        fill.cancel()
                        scope.launch { pressScale.animateTo(1f, tween(200)) }
                        release = scope.launch { animate(progress, 0f, animationSpec = tween(250)) { value, _ -> progress = value } }
                    }
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 10.dp.toPx()
            val inset = stroke / 2
            drawArc(
                HomingColors.Alert.copy(alpha = 0.18f), 0f, 360f, false,
                topLeft = Offset(inset, inset), size = Size(size.width - stroke, size.height - stroke), style = Stroke(stroke),
            )
            drawArc(
                HomingColors.Alert, -90f, 360f * progress, false,
                topLeft = Offset(inset, inset), size = Size(size.width - stroke, size.height - stroke),
                style = Stroke(stroke, cap = StrokeCap.Round),
            )
            // When it fires: a ring bursts outward and fades.
            if (burst.value > 0f && burst.value < 1f) {
                drawCircle(
                    HomingColors.Alert.copy(alpha = 0.6f * (1f - burst.value)),
                    radius = size.minDimension / 2 * (0.75f + 0.45f * burst.value),
                    style = Stroke(stroke * (1.5f - burst.value)),
                )
            }
        }
        Box(
            Modifier
                .size(190.dp)
                .scale(pressScale.value)
                .shadow(24.dp, CircleShape, ambientColor = HomingColors.Alert, spotColor = HomingColors.Alert)
                .clip(CircleShape)
                .background(Brush.radialGradient(listOf(Color(0xFFFF6B6D), HomingColors.Alert, Color(0xFFB3191B)))),
            contentAlignment = Alignment.Center,
        ) {
            val holding by remember { derivedStateOf { progress > 0f } }
            Text(if (holding) "Keep holding" else "Hold", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** For screen readers, in place of holding. */
@Composable
private fun ConfirmSos(onSend: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Send an SOS?") },
        confirmButton = { TextButton(onSend) { Text("Send SOS", color = HomingColors.Alert) } },
        dismissButton = { TextButton(onCancel) { Text("Cancel") } },
        containerColor = HomingColors.SurfaceRaised,
    )
}

private const val HOLD_MS = 2_000L

@Composable
private fun ActiveView(state: SafetyStateEntity, name: String, onImSafe: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val status by LocationService.status.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(5_000); now = System.currentTimeMillis() } }
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        0.85f, 1.15f, infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulseScale",
    )
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(0.6f))
        Box(Modifier.size(96.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(96.dp).scale(pulse).clip(CircleShape).background(HomingColors.Alert.copy(alpha = 0.25f)))
            Box(Modifier.size(56.dp).clip(CircleShape).background(HomingColors.Alert))
        }
        Spacer(Modifier.height(24.dp))
        Text("SOS active", style = MaterialTheme.typography.headlineMedium, color = HomingColors.Text)
        Spacer(Modifier.height(6.dp))
        Text("Started ${clock(state.sosStartedAt)}", style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted)
        Spacer(Modifier.height(28.dp))
        HomingCard(Modifier.fillMaxWidth()) {
            StatusLine(
                done = state.sosDeliveredAt > 0 && state.sosDeliveredVia != PartnerAlerts.VIA_MUTED,
                text = if (state.sosDeliveredVia == PartnerAlerts.VIA_MUTED) {
                    "$name's phone has it, but its notifications are off"
                } else if (state.sosDeliveredAt > 0) {
                    "$name's phone received it at ${clock(state.sosDeliveredAt)}" +
                        if (state.sosDeliveredVia == PartnerAlerts.VIA_TEXT) " (by text)" else ""
                } else {
                    "Sending to $name's phone…"
                },
            )
            Spacer(Modifier.height(12.dp))
            StatusLine(
                done = status.running && !status.locationOff,
                text = when {
                    status.locationOff -> "Location is off, so $name can't see where you are"
                    status.running -> "Your location goes to $name every 10 seconds"
                    else -> "Location isn't running: open Homing to start it"
                },
            )
            Spacer(Modifier.height(12.dp))
            StatusLine(
                done = state.textsEnabled && SmsLink.canSend(context),
                text = when {
                    !state.textsEnabled -> "Texts off (Settings)"
                    !SmsLink.canSend(context) -> "Texts not allowed (Settings)"
                    state.lastTextResult.isNotEmpty() -> "Text: ${state.lastTextResult.replaceFirstChar { it.lowercase() }} · ${clock(state.lastTextAt)}"
                    else -> "Texts ready if offline"
                },
            )
        }
        Spacer(Modifier.weight(1f))
        GradientButton("I'm safe: end SOS", onImSafe, Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        QuietButton("Leave it running and close", onClose)
    }
}

@Composable
private fun StatusLine(done: Boolean, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Box(
            Modifier.padding(top = 5.dp).size(10.dp).clip(CircleShape)
                .background(if (done) HomingColors.Blush else HomingColors.SurfaceRaised),
        )
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = HomingColors.Text)
    }
}

@Composable
private fun PinView(checkPin: suspend (String) -> HomingRepository.SosPin, onAccepted: suspend (Boolean) -> Unit, onBack: () -> Unit) {
    var entry by remember { mutableStateOf("") }
    var shake by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun submit() {
        if (checking || entry.length < PinRules.MIN_LENGTH) return
        checking = true
        val pin = entry
        scope.launch {
            when (checkPin(pin)) {
                HomingRepository.SosPin.MAIN -> onAccepted(false)
                HomingRepository.SosPin.DURESS -> onAccepted(true)
                HomingRepository.SosPin.WRONG -> { message = "That PIN isn't right."; shake++ }
                HomingRepository.SosPin.LOCKED_OUT -> { message = "Too many attempts. Try again shortly."; shake++ }
            }
            entry = ""
            checking = false
        }
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text("Enter your PIN to end the SOS", style = MaterialTheme.typography.titleLarge, color = HomingColors.Text)
        Spacer(Modifier.height(8.dp))
        Text(message ?: " ", style = MaterialTheme.typography.bodyMedium, color = HomingColors.Alert)
        Spacer(Modifier.height(24.dp))
        PinPad(
            length = entry.length,
            maxLength = PinRules.MAX_LENGTH,
            onDigit = { d -> if (entry.length < PinRules.MAX_LENGTH) entry += d; message = null },
            onDelete = { entry = entry.dropLast(1) },
            shakeKey = shake,
            extraKey = { QuietButton("OK", ::submit, color = HomingColors.Blush) },
        )
        Spacer(Modifier.height(16.dp))
        QuietButton("Back", onBack)
    }
}

@Composable
private fun EndedView(name: String, onClose: () -> Unit) {
    LaunchedEffect(Unit) { delay(2_500); onClose() }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text("SOS ended", style = MaterialTheme.typography.headlineMedium, color = HomingColors.Text)
        Spacer(Modifier.height(8.dp))
        Text("$name has been told you're safe.", style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted)
    }
}

private fun clock(time: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(time))
