package app.homing.ui.screens

import app.homing.ui.glass.Depth
import app.homing.ui.glass.insetRaised
import app.homing.ui.glass.pane
import app.homing.ui.Buzz
import app.homing.ui.buzzed
import app.homing.ui.tactile
import android.Manifest
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.homing.R
import app.homing.data.PartnerEntity
import app.homing.data.SafetyStateEntity
import app.homing.data.SafetyStore
import app.homing.safety.LostPhone
import app.homing.safety.Reliability
import app.homing.safety.SosAlarm
import app.homing.safety.SosController
import app.homing.safety.WalkController
import app.homing.safety.SosTileService
import app.homing.transport.SmsLink
import app.homing.ui.GradientButton
import app.homing.ui.HomingCard
import app.homing.ui.QuietButton
import app.homing.ui.SosActivity
import app.homing.ui.theme.HomingColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
private fun safetyState(): SafetyStateEntity? {
    val context = LocalContext.current
    val state by remember { SafetyStore.flow(context.applicationContext) }.collectAsState(initial = null)
    return state
}

/** The red SOS button on the map. Opens the hold-to-confirm screen. */
@Composable
fun SosMapButton() {
    val context = LocalContext.current
    Box(
        Modifier.tactile { SosActivity.open(context) }
            .size(48.dp)
            .shadow(12.dp, CircleShape, ambientColor = HomingColors.Alert, spotColor = HomingColors.Alert)
            .clip(CircleShape)
            .background(Brush.radialGradient(listOf(Color(0xFFFF6B6D), HomingColors.Alert)))
            
            .semantics { contentDescription = "SOS" },
        contentAlignment = Alignment.Center,
    ) {
        Text("SOS", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

/**
 * Banners at the top of the map: the partner's SOS, this phone's SOS, and a silent alert started by
 * the duress PIN (shown only after unlocking with the main PIN).
 */
@Composable
fun SafetyBanners(
    partner: PartnerEntity,
    unlockedWithDuress: Boolean,
    modifier: Modifier = Modifier,
    placeName: (String?) -> String? = { null },
    onOpenWalk: () -> Unit = {},
    partnerEta: String? = null,
    myEta: String? = null,
) {
    val context = LocalContext.current
    val state = safetyState() ?: return
    val name = partner.displayName
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AnimatedVisibility(state.partnerSosActive, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            AlertBanner(
                title = if (state.partnerSosDuress) "$name may need help" else "$name sent an SOS",
                body = "Since ${time(state.partnerSosStartedAt)} · every 10 s" +
                    if (state.partnerSosDuress) "\nDuress PIN used: they may not be able to talk" else "",
            )
        }
        AnimatedVisibility(state.partnerWalkActive && !state.partnerSosActive, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            WalkBanner(
                "$name is ${WalkController.walking(placeName(state.partnerWalkDestinationId), state.partnerWalkDestinationId)}",
                partnerEta ?: "Since ${time(state.partnerWalkStartedAt)} · every 20 s",
            )
        }
        AnimatedVisibility(state.walkActive && !state.sosActive, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            WalkBanner(
                if (state.walkCheckAskedAt != 0L) "Are you OK? Tap to answer" else WalkController.label(placeName(state.walkDestinationId), state.walkDestinationId) + " is on",
                if (state.walkCheckAskedAt != 0L) "SOS soon unless you answer" else "${myEta ?: "Every 20 s"} · tap to end",
                onOpenWalk,
            )
        }
        val ownVisible = state.sosActive && !state.sosSilent
        AnimatedVisibility(ownVisible, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            AlertBanner(
                title = "Your SOS is active",
                body = if (state.sosDeliveredAt > 0) "Received by $name · tap to manage" else "Sending to $name… · tap to manage",
                onClick = { SosActivity.open(context) },
            )
        }
        val silentShown = state.sosActive && state.sosSilent && !unlockedWithDuress
        AnimatedVisibility(silentShown, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            AlertBanner(
                title = "Silent alert is on",
                body = "Duress PIN used · tap to end",
                onClick = { SosActivity.open(context, showSilent = true) },
            )
        }
    }
}

@Composable
private fun WalkBanner(title: String, body: String, onClick: (() -> Unit)? = null) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        Modifier
            .then(if (onClick != null) Modifier.tactile(onClick = onClick) else Modifier)
            .fillMaxWidth()
            .pane(
                22.dp,
                Modifier.shadow(14.dp, shape, ambientColor = HomingColors.Pink, spotColor = HomingColors.Pink)
                    .clip(shape)
                    .background(Brush.verticalGradient(listOf(HomingColors.SurfaceRaised, HomingColors.Surface)))
                    .border(1.dp, HomingColors.Pink.copy(alpha = 0.45f), shape),
                Depth.CARD,
                halo = HomingColors.Pink.copy(alpha = 0.28f),
            )
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(HomingColors.Pink))
            Spacer(Modifier.width(10.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, color = HomingColors.Text)
        }
        Spacer(Modifier.height(4.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted)
    }
}

@Composable
private fun AlertBanner(title: String, body: String, onClick: (() -> Unit)? = null) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        Modifier
            .then(if (onClick != null) Modifier.tactile(onClick = onClick) else Modifier)
            .fillMaxWidth()
            .shadow(18.dp, shape, ambientColor = HomingColors.Alert, spotColor = HomingColors.Alert)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(Color(0xFF3A1416), Color(0xFF240C0E))))
            .border(1.dp, HomingColors.Alert.copy(alpha = 0.5f), shape)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(HomingColors.Alert))
            Spacer(Modifier.width(10.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, color = HomingColors.Text)
        }
        Spacer(Modifier.height(4.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = HomingColors.Text.copy(alpha = 0.85f))
    }
}

/** Settings: lost-contact alert, emergency texts and the quick-settings SOS tile. */
@Composable
fun SafetySettingsCard(partner: PartnerEntity?) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val state = safetyState() ?: return
    val name = partner?.displayName ?: "your partner"
    var permissionsAsked by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val canText = remember(refresh) { SmsLink.canSend(context) && SmsLink.canReceive(context) }
    val askTexts = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionsAsked = true
        refresh++
    }
    LaunchedEffect(state.testTextSentAt) { while (true) { delay(5_000); refresh++ } }

    FeelCard()
    Spacer(Modifier.height(16.dp))
    PhoneSettingsCard()
    Spacer(Modifier.height(16.dp))
    HomingCard(modifier = Modifier.fillMaxWidth()) {
        Text("Safety", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(12.dp))

        Text("Alert if no contact for", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0 to "Off", 15 to "15m", 30 to "30m", 60 to "1h", 120 to "2h").forEach { (minutes, label) ->
                Pill(label, selected = state.lostContactMinutes == minutes) {
                    scope.launch { SafetyStore.update(app) { it.copy(lostContactMinutes = minutes, lostContactAlertedAt = 0) } }
                }
            }
        }

        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Emergency texts", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Alerts by text when offline" + (partner?.phoneNumber?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = state.textsEnabled,
                onCheckedChange = buzzed({ on -> scope.launch { SafetyStore.update(app) { it.copy(textsEnabled = on) } } }),
                colors = SwitchDefaults.colors(checkedTrackColor = HomingColors.Pink, checkedThumbColor = Color.White),
            )
        }
        if (state.textsEnabled) {
            if (!canText) {
                Spacer(Modifier.height(12.dp))
                GradientButton(
                    "Allow texts",
                    { askTexts.launch(arrayOf(Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS)) },
                    Modifier.fillMaxWidth(),
                )
                if (permissionsAsked) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Blocked? App info → ⋮ → Allow restricted settings, then try again.",
                        style = MaterialTheme.typography.bodySmall, color = HomingColors.TextMuted,
                    )
                    QuietButton("Open App info", {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                        )
                    }, color = HomingColors.Blush)
                }
            } else {
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Hidden texts", style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (state.hiddenTexts) "Not shown in messages apps" else "Shown as \"Homing:…\" in messages apps",
                            style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = state.hiddenTexts,
                        onCheckedChange = buzzed({ on -> scope.launch { SafetyStore.update(app) { it.copy(hiddenTexts = on) } } }),
                        colors = SwitchDefaults.colors(checkedTrackColor = HomingColors.Pink, checkedThumbColor = Color.White),
                    )
                }
                Spacer(Modifier.height(12.dp))
                QuietButton("Send a test text", { scope.launch { SosController.sendTestText(app) } }, color = HomingColors.Blush)
                testLine(state, name)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = HomingColors.TextMuted)
                }
            }
        }

        Spacer(Modifier.height(18.dp))
        Text("SOS alarm", style = MaterialTheme.typography.titleSmall)
        Text("Rings at full volume, even on silent", style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted)
        QuietButton("Test the alarm", { SosAlarm.start(app, SosAlarm.TEST_MS, test = true) }, color = HomingColors.Blush)

        if (Build.VERSION.SDK_INT >= 33) {
            Spacer(Modifier.height(18.dp))
            Text("SOS tile", style = MaterialTheme.typography.titleSmall)
            Text("In quick settings, works from the lock screen", style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted)
            QuietButton("Add the SOS tile", {
                context.getSystemService(StatusBarManager::class.java).requestAddTileService(
                    ComponentName(context, SosTileService::class.java), "Homing SOS",
                    Icon.createWithResource(context, R.drawable.ic_tile_sos), context.mainExecutor,
                ) { }
            }, color = HomingColors.Blush)
        }
    }
}

private fun testLine(state: SafetyStateEntity, name: String): String? {
    val parts = mutableListOf<String>()
    if (state.testTextSentAt > 0) {
        parts += if (state.testTextConfirmedAt > 0) {
            "Test ✓ ${time(state.testTextConfirmedAt)}"
        } else {
            "Test sent ${time(state.testTextSentAt)} · waiting"
        }
    }
    if (state.lastTextResult.isNotEmpty()) parts += "Last: ${state.lastTextResult} ${time(state.lastTextAt)}"
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

@Composable
private fun Pill(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier.tactile(onClick = onClick)
            .clip(shape)
            .background(if (selected) Brush.horizontalGradient(listOf(HomingColors.Pink, HomingColors.Magenta)) else Brush.linearGradient(listOf(HomingColors.insetRaised, HomingColors.insetRaised)))
            .border(1.dp, HomingColors.Outline, shape)
            
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = HomingColors.Text)
    }
}

private fun time(at: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))

/** "Lost or stolen?" for the partner's phone: stop sharing with it, and optionally erase Homing on it. */
@Composable
fun LostPhoneControls(partner: PartnerEntity) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val state = safetyState() ?: return
    var asking by remember { mutableStateOf(false) }
    val name = partner.displayName
    if (LostPhone.isLost(partner)) {
        Spacer(Modifier.height(8.dp))
        Text(
            "$name's phone: marked lost" +
                when {
                    state.wipeConfirmedAt > 0 -> " · erased ${time(state.wipeConfirmedAt)}"
                    state.wipeReachedAt > 0 -> " · erase request received"
                    state.wipeRequestedAt > 0 -> " · erase pending"
                    else -> ""
                } + "\nUnpair, then pair in person to share again",
            style = MaterialTheme.typography.bodyMedium, color = HomingColors.Alert,
        )
        return
    }
    // A lost phone that's since been replaced.
    if (System.currentTimeMillis() - state.wipeRequestedAt < 30L * 24 * 60 * 60_000) {
        Text(
            "Old phone · " + when {
                state.wipeConfirmedAt > 0 -> "erased ${time(state.wipeConfirmedAt)}"
                state.wipeReachedAt > 0 -> "erase request received"
                else -> "erase pending"
            },
            style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted,
        )
    }
    QuietButton("$name's phone is lost or stolen", { asking = true }, color = HomingColors.Alert)
    if (asking) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { asking = false },
            containerColor = HomingColors.SurfaceRaised,
            title = { Text("Is $name's phone lost or stolen?") },
            text = {
                Text("Sharing with it stops now. Erasing also wipes Homing on it the next time it's online. This can't be undone.")
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    androidx.compose.material3.TextButton({
                        asking = false
                        scope.launch { LostPhone.markLost(app, erase = true) }
                    }) { Text("Stop sharing and erase it", color = HomingColors.Alert) }
                    androidx.compose.material3.TextButton({
                        asking = false
                        scope.launch { LostPhone.markLost(app, erase = false) }
                    }) { Text("Just stop sharing", color = HomingColors.Blush) }
                    androidx.compose.material3.TextButton({ asking = false }) { Text("Cancel", color = HomingColors.TextMuted) }
                }
            },
        )
    }
}

/** Touch vibrations: Off, Light or Full. Choosing one plays a sample. */
@Composable
fun FeelCard() {
    var level by remember { mutableIntStateOf(Buzz.level) }
    HomingCard(modifier = Modifier.fillMaxWidth()) {
        Text("Vibration", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Buzz.OFF to "Off", Buzz.LIGHT to "Light", Buzz.FULL to "Full").forEach { (value, label) ->
                Pill(label, selected = level == value) {
                    level = value
                    Buzz.level = value
                    Buzz.twice()
                }
            }
        }
    }
}

/**
 * Phone settings that stop Homing in the background (battery optimisation, restricted background use,
 * location and notification permissions), each with a button to fix it, plus a tip for Samsung phones.
 */
@Composable
fun PhoneSettingsCard() {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(3_000); tick++ } }
    val issues = remember(tick) { Reliability.issues(context) }
    HomingCard(modifier = Modifier.fillMaxWidth()) {
        Text("Running in the background", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        if (issues.isEmpty()) {
            Text("All good", style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted)
        }
        issues.forEach { issue ->
            Spacer(Modifier.height(8.dp))
            Text(issue.title, style = MaterialTheme.typography.titleSmall, color = HomingColors.Alert)
            Text(issue.detail, style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted)
            when (issue.fix) {
                Reliability.Fix.BATTERY -> QuietButton("Allow", {
                    @android.annotation.SuppressLint("BatteryLife")
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
                    runCatching { context.startActivity(intent) }
                }, color = HomingColors.Blush)
                Reliability.Fix.APP_INFO -> QuietButton("Open App info", {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                }, color = HomingColors.Blush)
                Reliability.Fix.NONE -> Unit
            }
        }
        if (Reliability.isSamsung) {
            Spacer(Modifier.height(10.dp))
            Text(Reliability.SAMSUNG_TIP, style = MaterialTheme.typography.bodySmall, color = HomingColors.TextMuted)
        }
    }
}
