package app.homing.ui.screens

import app.homing.ui.glass.inset
import androidx.compose.foundation.lazy.rememberLazyListState
import app.homing.ui.TickOnScroll
import app.homing.ui.tactile
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.homing.data.HomingDatabase
import app.homing.data.HomingRepository
import app.homing.data.PlaceEntity
import app.homing.data.SafetyStateEntity
import app.homing.safety.SosController
import app.homing.safety.WalkController
import app.homing.security.PinRules
import app.homing.ui.GradientButton
import app.homing.ui.PinPad
import app.homing.ui.QuietButton
import app.homing.ui.theme.HomingColors
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * Walk me home: pick where you're heading and start; while it runs, see its state, answer "Are you OK?"
 * and end it with your PIN (the duress PIN makes it look ended but starts a silent SOS).
 */
@Composable
fun WalkSheet(state: SafetyStateEntity, places: List<PlaceEntity>, partnerName: String, eta: String? = null, onClose: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    var enteringPin by remember { mutableStateOf(false) }
    var arriving by remember { mutableStateOf(false) }
    val destinationName = places.firstOrNull { it.id == state.walkDestinationId }?.name
    MapSheet(if (state.walkActive) WalkController.label(destinationName, state.walkDestinationId) else "Walk me", onClose) {
        Column(Modifier.padding(bottom = 20.dp)) {
            if (!state.walkActive) {
                val home = places.firstOrNull { it.name.equals("home", ignoreCase = true) }
                var destination by remember { mutableStateOf(home?.id ?: places.firstOrNull()?.id) }
                Text(
                    "Every 20 s · checks on you after 5 min still",
                    style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted,
                )
                Spacer(Modifier.height(14.dp))
                Text("Where to?", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
                val destinations = rememberLazyListState()
                TickOnScroll(destinations)
                LazyRow(state = destinations, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(places, key = { it.id }) { place ->
                        SelectChip(place.name, destination == place.id) { destination = place.id }
                    }
                    item { SelectChip("Not a marked place", destination == null) { destination = null } }
                }
                Spacer(Modifier.height(16.dp))
                GradientButton("Start", { scope.launch { SosController.run { WalkController.start(app, destination) } } }, Modifier.fillMaxWidth())
            } else if (enteringPin) {
                WalkPin(
                    onAccepted = { duress ->
                        SosController.run {
                            if (arriving && !duress) WalkController.iveArrived(app) else WalkController.end(app, arrived = arriving)
                            if (duress) SosController.start(app, silent = true, duress = true)
                        }
                        enteringPin = false
                        onClose()
                    },
                    onBack = { enteringPin = false },
                )
            } else {
                val destination = places.firstOrNull { it.id == state.walkDestinationId }?.name
                    ?: if (WalkController.isSpot(state.walkDestinationId)) "the spot you picked" else null
                Text(
                    (destination?.let { "Heading to $it" } ?: "On your way") + " · started ${time(state.walkStartedAt)}",
                    style = MaterialTheme.typography.titleMedium,
                )
                eta?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted) }
                if (state.walkCheckAskedAt != 0L) {
                    Spacer(Modifier.height(12.dp))
                    Text("Are you OK? An SOS goes off soon unless you answer.", style = MaterialTheme.typography.titleSmall, color = HomingColors.Alert)
                    Spacer(Modifier.height(8.dp))
                    GradientButton("I'm OK", { scope.launch { WalkController.imOk(app) } }, Modifier.fillMaxWidth())
                }
                Spacer(Modifier.height(16.dp))
                if (destination != null) GradientButton("I've arrived", { arriving = true; enteringPin = true }, Modifier.fillMaxWidth())
                if (destination != null) QuietButton("I'm safe: end the walk", { arriving = false; enteringPin = true })
                else GradientButton("I'm safe: end the walk", { arriving = false; enteringPin = true }, Modifier.fillMaxWidth())
                QuietButton("Keep it running", onClose)
            }
        }
    }
}

@Composable
private fun WalkPin(onAccepted: suspend (duress: Boolean) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var entry by remember { mutableStateOf("") }
    var shake by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    fun submit() {
        if (entry.length < PinRules.MIN_LENGTH) return
        val pin = entry
        entry = ""
        scope.launch {
            when (HomingRepository(HomingDatabase.get(context.applicationContext).dao()).checkSosPin(pin)) {
                HomingRepository.SosPin.MAIN -> onAccepted(false)
                HomingRepository.SosPin.DURESS -> onAccepted(true)
                HomingRepository.SosPin.WRONG -> { message = "That PIN isn't right."; shake++ }
                HomingRepository.SosPin.LOCKED_OUT -> { message = "Too many attempts. Try again shortly."; shake++ }
            }
        }
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Enter your PIN to end the walk", style = MaterialTheme.typography.titleMedium)
        Text(message ?: " ", style = MaterialTheme.typography.bodyMedium, color = HomingColors.Alert)
        Spacer(Modifier.height(8.dp))
        PinPad(
            length = entry.length,
            maxLength = PinRules.MAX_LENGTH,
            onDigit = { d -> if (entry.length < PinRules.MAX_LENGTH) entry += d; message = null },
            onDelete = { entry = entry.dropLast(1) },
            shakeKey = shake,
            extraKey = { QuietButton("OK", ::submit, color = HomingColors.Blush) },
        )
        QuietButton("Back", onBack)
    }
}

@Composable
private fun SelectChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier.tactile(onClick = onClick)
            .clip(shape)
            .background(
                if (selected) Brush.horizontalGradient(listOf(HomingColors.Pink, HomingColors.Magenta))
                else Brush.linearGradient(listOf(HomingColors.inset, HomingColors.inset)),
            )
            .border(1.dp, HomingColors.Outline, shape)
            
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) { Text(label, style = MaterialTheme.typography.labelLarge, color = HomingColors.Text) }
}

private fun time(at: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))

/**
 * Options for a spot tapped on the map: a marked place or anywhere. Walk me home there, edit or mark
 * the place, and who's there.
 */
@Composable
fun SpotSheet(
    latitude: Double,
    longitude: Double,
    place: PlaceEntity?,
    whoIsHere: List<String>,
    distanceFromMeM: Double?,
    walkActive: Boolean,
    onWalk: () -> Unit,
    onOpenWalk: () -> Unit,
    onEditPlace: (PlaceEntity) -> Unit,
    onMarkPlace: () -> Unit,
    onClose: () -> Unit,
    /** Shuts the street here, or opens it again; null when there's no street. */
    onCloseRoad: (() -> Unit)? = null,
    onReopenRoad: (() -> Unit)? = null,
) {
    MapSheet(place?.name ?: "This spot", onClose) {
        Column(Modifier.padding(bottom = 20.dp)) {
            val details = buildList {
                addAll(whoIsHere)
                distanceFromMeM?.let { add(if (it < 1000) "${it.toInt()} m from you" else String.format(java.util.Locale.UK, "%.1f km from you", it / 1000)) }
            }
            if (details.isNotEmpty()) {
                Text(details.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted)
                Spacer(Modifier.height(12.dp))
            }
            if (walkActive) {
                Text("A walk is already on.", style = MaterialTheme.typography.bodyMedium)
                QuietButton("Open it", onOpenWalk, color = HomingColors.Blush)
            } else {
                GradientButton(WalkController.label(place?.name, if (place == null) WalkController.spotDestination(latitude, longitude) else place.id), onWalk, Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(4.dp))
            if (place != null) {
                QuietButton("Edit place", { onEditPlace(place) }, color = HomingColors.Blush)
            } else {
                QuietButton("Mark as a place", onMarkPlace, color = HomingColors.Blush)
            }
            when {
                onReopenRoad != null -> QuietButton("Reopen road", onReopenRoad, color = HomingColors.Blush)
                onCloseRoad != null -> QuietButton("Mark road closed", onCloseRoad, color = HomingColors.Blush)
            }
        }
    }
}
