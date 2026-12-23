package app.homing.ui.screens

import app.homing.ui.buzzed
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.homing.data.PartnerEntity
import app.homing.location.DiagnosticsSummary
import app.homing.location.SharingStatus
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.homing.security.PinRules
import app.homing.ui.HomingCard
import app.homing.ui.PinPad
import app.homing.ui.QuietButton
import app.homing.ui.ScreenTitle
import app.homing.ui.SecurityUi
import app.homing.ui.theme.HomingColors

private enum class DuressMode { SET, OFF }

@Composable
fun SettingsScreen(
    partner: PartnerEntity?,
    myCode: String?,
    security: SecurityUi,
    biometricAvailable: Boolean,
    onBiometricChange: (Boolean) -> Unit,
    onScreenshotsChange: (Boolean) -> Unit,
    onSetDuress: (mainPin: String, duressPin: String, onResult: (String?) -> Unit) -> Unit,
    onTurnOffDuress: (mainPin: String, onResult: (String?) -> Unit) -> Unit,
    onUnpair: () -> Unit,
    onBack: () -> Unit,
    diagnostics: DiagnosticsSummary?,
    status: SharingStatus,
    onLoadDiagnostics: () -> Unit,
    safetyCard: @Composable () -> Unit = {},
) {
    var duressMode by remember { mutableStateOf<DuressMode?>(null) }
    var confirmUnpair by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }

    duressMode?.let { mode ->
        DuressPinFlow(
            mode = mode,
            onSetDuress = onSetDuress,
            onTurnOffDuress = onTurnOffDuress,
            onDone = { message -> duressMode = null; notice = message },
            onCancel = { duressMode = null },
        )
        return
    }
    BackHandler(onBack = onBack)

    Column(
        Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        Text("Settings", style = MaterialTheme.typography.displaySmall)
        notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = HomingColors.Blush) }

        if (biometricAvailable) {
            HomingCard(modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Unlock with fingerprint or face", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(4.dp))
                        Text("Faster, but can't trigger the duress PIN.", style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted)
                    }
                    Switch(
                        checked = security.biometricEnabled,
                        onCheckedChange = buzzed(onBiometricChange),
                        colors = SwitchDefaults.colors(checkedTrackColor = HomingColors.Pink, checkedThumbColor = Color.White),
                    )
                }
            }
        }

        HomingCard(modifier = Modifier.fillMaxWidth()) {
            Text("Duress PIN", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                if (security.duressEnabled) {
                    "On. Entering it opens Homing normally and silently alerts your partner."
                } else {
                    "Off. A second PIN that opens Homing normally while silently alerting your partner."
                },
                style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted,
            )
            Spacer(Modifier.height(8.dp))
            Row {
                QuietButton(if (security.duressEnabled) "Change" else "Set up", { notice = null; duressMode = DuressMode.SET }, color = HomingColors.Blush)
                if (security.duressEnabled) QuietButton("Turn off", { notice = null; duressMode = DuressMode.OFF })
            }
        }

        HomingCard(modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Allow screenshots", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (security.screenshotsAllowed) {
                            "On. Screenshots and screen recordings can capture what Homing shows, and it appears in your recent apps."
                        } else {
                            "Off. Homing's screens can't be captured or seen in your recent apps."
                        },
                        style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted,
                    )
                }
                Switch(
                    checked = security.screenshotsAllowed,
                    onCheckedChange = buzzed(onScreenshotsChange),
                    colors = SwitchDefaults.colors(checkedTrackColor = HomingColors.Pink, checkedThumbColor = Color.White),
                )
            }
        }

        safetyCard()

        DiagnosticsCard(diagnostics, status, onLoadDiagnostics)

        HomingCard(modifier = Modifier.fillMaxWidth()) {
            Text("Privacy", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "Homing never sends your data to any company or server, including the makers of the tools used to build it. " +
                    "It talks only to your partner's phone, end-to-end encrypted, through the Tor network, so neither phone learns " +
                    "the other's IP address and no one in between can read or link your messages.",
                style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted,
            )
        }

        HomingCard(modifier = Modifier.fillMaxWidth()) {
            Text("Map data", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "© OpenStreetMap contributors, available under the Open Database Licence. Map tiles built with Protomaps.",
                style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted,
            )
        }

        if (partner != null) {
            var showCode by remember { mutableStateOf(false) }
            HomingCard(modifier = Modifier.fillMaxWidth()) {
                Text("Paired with ${partner.displayName}", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Safety number. ${partner.displayName}'s phone should show exactly the same.",
                    style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted,
                )
                Spacer(Modifier.height(12.dp))
                SafetyNumberGrid(partner.safetyNumber)
                Spacer(Modifier.height(8.dp))
                Row {
                    QuietButton(if (showCode) "Hide my code" else "Show my code", { showCode = !showCode }, color = HomingColors.Blush)
                    QuietButton("Unpair", { confirmUnpair = true }, color = HomingColors.Alert)
                }
                LostPhoneControls(partner)
            }
            if (showCode) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    MyQrCode(myCode, 240)
                }
            }
        }

        QuietButton("Back", onBack, modifier = Modifier.align(Alignment.CenterHorizontally))
    }

    if (confirmUnpair && partner != null) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            title = { Text("Unpair from ${partner.displayName}?") },
            text = { Text("You'll need to pair again in person to share locations.") },
            confirmButton = { TextButton({ confirmUnpair = false; onUnpair() }) { Text("Unpair", color = HomingColors.Alert) } },
            dismissButton = { TextButton({ confirmUnpair = false }) { Text("Cancel") } },
            containerColor = HomingColors.SurfaceRaised,
        )
    }
}

private enum class FlowStep { MAIN, NEW, CONFIRM, WORKING }

/** Asks for the main PIN, then (when setting) the new duress PIN twice. */
@Composable
private fun DuressPinFlow(
    mode: DuressMode,
    onSetDuress: (String, String, (String?) -> Unit) -> Unit,
    onTurnOffDuress: (String, (String?) -> Unit) -> Unit,
    onDone: (String) -> Unit,
    onCancel: () -> Unit,
) {
    var step by remember { mutableStateOf(FlowStep.MAIN) }
    var mainPin by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var entry by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var shake by remember { mutableIntStateOf(0) }
    BackHandler(onBack = onCancel)

    fun fail(message: String, back: FlowStep) {
        error = message
        entry = ""
        shake++
        step = back
    }

    fun handleResult(message: String?, success: String) {
        if (message == null) onDone(success) else { mainPin = ""; newPin = ""; fail(message, FlowStep.MAIN) }
    }

    fun next() {
        when (step) {
            FlowStep.MAIN -> {
                if (entry.length < PinRules.MIN_LENGTH) return
                mainPin = entry
                entry = ""
                error = null
                if (mode == DuressMode.OFF) {
                    step = FlowStep.WORKING
                    onTurnOffDuress(mainPin) { handleResult(it, "Duress PIN turned off.") }
                } else {
                    step = FlowStep.NEW
                }
            }
            FlowStep.NEW -> PinRules.validateDuress(entry, mainPin)?.let { fail(it, FlowStep.NEW) } ?: run {
                newPin = entry; entry = ""; error = null; step = FlowStep.CONFIRM
            }
            FlowStep.CONFIRM -> if (entry == newPin) {
                entry = ""
                step = FlowStep.WORKING
                onSetDuress(mainPin, newPin) { handleResult(it, "Duress PIN saved.") }
            } else {
                newPin = ""
                fail("PINs didn't match. Try again.", FlowStep.NEW)
            }
            FlowStep.WORKING -> Unit
        }
    }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        val (title, subtitle) = when (step) {
            FlowStep.MAIN -> "Enter your main PIN" to "To confirm it's you."
            FlowStep.NEW -> "Choose a duress PIN" to "Different from your main PIN."
            FlowStep.CONFIRM -> "Confirm your duress PIN" to "Enter it once more."
            FlowStep.WORKING -> "Saving" to " "
        }
        ScreenTitle(title, error ?: subtitle)
        Spacer(Modifier.height(36.dp))
        PinPad(
            length = entry.length,
            maxLength = PinRules.MAX_LENGTH,
            onDigit = { if (step != FlowStep.WORKING && entry.length < PinRules.MAX_LENGTH) entry += it },
            onDelete = { entry = entry.dropLast(1) },
            shakeKey = shake,
            extraKey = { QuietButton("Next", ::next, color = HomingColors.Blush) },
        )
        Spacer(Modifier.height(16.dp))
        QuietButton("Cancel", onCancel)
    }
}

/** How sharing has been working over the last day. Counts and timings only, never positions. */
@Composable
private fun DiagnosticsCard(summary: DiagnosticsSummary?, status: SharingStatus, onLoad: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(open) { if (open) onLoad() }
    val link by app.homing.location.LocationService.link.collectAsStateWithLifecycle()
    val torDetail by app.homing.location.LocationService.torDetail.collectAsStateWithLifecycle()
    val addresses by app.homing.location.LocationService.addresses.collectAsStateWithLifecycle()
    val selfTest by app.homing.location.LocationService.selfTest.collectAsStateWithLifecycle()
    var refresh by remember { mutableStateOf(0) }
    val torLog = remember(open, refresh, selfTest, link) { app.homing.location.LocationService.torLog() }
    val context = androidx.compose.ui.platform.LocalContext.current
    val connection = connectionText(link, torDetail, addresses, selfTest, torLog) + "\n\n" +
        remember(open, refresh) { app.homing.safety.Reliability.summary(context) }
    HomingCard(modifier = Modifier.fillMaxWidth()) {
        Text("Diagnostics", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(
            "How location sharing has worked over the last 24 hours. Stays on this phone, and never includes where you were.",
            style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted,
        )
        if (open) {
            Spacer(Modifier.height(12.dp))
            val gps = when {
                !status.running -> "Sharing isn't running"
                status.paused -> "Sharing is paused"
                !status.gpsEnabled -> "Location is off in phone settings"
                else -> "GPS now: ${status.satellitesUsed} of ${status.satellitesInView} satellites locked"
            }
            val text = (summary?.asText() ?: "Loading…") + "\n" + gps + "\n\n" + connection
            Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
        }
        Row {
            QuietButton(if (open) "Refresh" else "Show", { if (open) onLoad() else open = true; copied = false }, color = HomingColors.Blush)
            if (open && summary != null) {
                QuietButton(if (copied) "Copied" else "Copy", {
                    clipboard.setText(AnnotatedString(summary.asText() + "\n\n" + connection))
                    copied = true
                })
                QuietButton("Test connection", { app.homing.location.LocationService.checkConnection(); refresh++ })
            }
        }
    }
}

/** The connection to the partner's phone, for diagnostics. No locations; onion addresses shortened. */
private fun connectionText(
    link: app.homing.transport.LinkStatus,
    torDetail: String,
    addresses: Pair<String, String>?,
    selfTest: String,
    torLog: List<String>,
): String {
    val now = System.currentTimeMillis()
    fun ago(t: Long?) = t?.let { "${((now - it) / 60_000).coerceAtLeast(0)} min ago" } ?: "never"
    return buildString {
        appendLine("Connection to partner")
        appendLine("Tor: $torDetail")
        appendLine("Link: ${link.state.name.lowercase()}, last contact ${ago(link.lastContact)}")
        appendLine("Attempts out: ${link.attempts} (last ${ago(link.lastAttemptAt)}); incoming: ${link.incoming}; handshake failures: ${link.handshakeFailures}")
        appendLine("Last problem: ${link.lastError ?: "none"}")
        append(
            addresses?.let { (mine, partner) -> "Onion: mine ${mine}…, partner's ${partner}… (should be the other way round on their phone)" }
                ?: "Onion: not set up",
        )
        appendLine()
        append("Self-test (own onion through Tor): $selfTest")
        if (torLog.isNotEmpty()) {
            appendLine()
            appendLine()
            appendLine("Tor log (latest):")
            append(torLog.joinToString("\n"))
        }
    }
}
