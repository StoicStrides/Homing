package app.homing.ui.screens

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.homing.R
import app.homing.crypto.SafetyNumber
import app.homing.data.HomingRepository.ScanResult
import app.homing.data.PartnerEntity
import app.homing.ui.GradientButton
import app.homing.ui.HomingCard
import app.homing.ui.QuietButton
import app.homing.ui.ScreenTitle
import app.homing.ui.SecurityUi
import app.homing.ui.theme.HomingColors
import app.homing.pairing.PairingQr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun HomeScreen(
    partner: PartnerEntity?,
    myCode: String?,
    scan: ScanResult?,
    security: SecurityUi,
    biometricAvailable: Boolean,
    crashReport: String?,
    onScan: () -> Unit,
    onConfirmPairing: () -> Unit,
    onDismissScan: () -> Unit,
    onUnpair: () -> Unit,
    onBiometricChange: (Boolean) -> Unit,
    onScreenshotsChange: (Boolean) -> Unit,
    onSetDuress: (mainPin: String, duressPin: String, onResult: (String?) -> Unit) -> Unit,
    onTurnOffDuress: (mainPin: String, onResult: (String?) -> Unit) -> Unit,
    onDismissCrashReport: () -> Unit,
) {
    var showSettings by remember { mutableStateOf(false) }
    val state = when {
        showSettings -> "settings"
        scan != null -> "scan"
        partner != null -> "paired"
        else -> "pair"
    }
    AnimatedContent(
        targetState = state,
        transitionSpec = { (fadeIn() + scaleIn(initialScale = 0.96f, animationSpec = spring(stiffness = Spring.StiffnessMediumLow))) togetherWith fadeOut() },
        label = "home",
        modifier = Modifier.fillMaxSize().systemBarsPadding(),
    ) { current ->
        if (current == "settings") {
            SettingsScreen(
                partner = partner,
                security = security,
                biometricAvailable = biometricAvailable,
                onBiometricChange = onBiometricChange,
                onScreenshotsChange = onScreenshotsChange,
                onSetDuress = onSetDuress,
                onTurnOffDuress = onTurnOffDuress,
                onUnpair = { onUnpair(); showSettings = false },
                onBack = { showSettings = false },
            )
            return@AnimatedContent
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (crashReport != null && current != "scan") {
                CrashReportCard(crashReport, onDismissCrashReport)
                Spacer(Modifier.height(24.dp))
            }
            when (current) {
                "pair" -> PairingContent(myCode, onScan)
                "scan" -> scan?.let { ScanContent(it, myCode, onConfirmPairing, onDismissScan) }
                else -> partner?.let { PairedContent(it, myCode) }
            }
            if (current != "scan") {
                Spacer(Modifier.height(8.dp))
                QuietButton("Settings", { showSettings = true })
            }
        }
    }
}

@Composable
private fun CrashReportCard(report: String, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    HomingCard(modifier = Modifier.fillMaxWidth()) {
        Text("Homing closed unexpectedly last time", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            "The error details are saved only on this phone and contain no location or personal data. Copy them if you'd like to share them for fixing.",
            style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted,
        )
        Spacer(Modifier.height(12.dp))
        Row {
            QuietButton(if (copied) "Copied" else "Copy details", { clipboard.setText(AnnotatedString(report)); copied = true }, color = HomingColors.Blush)
            QuietButton("Dismiss", onDismiss)
        }
    }
}

@Composable
private fun PairingContent(myCode: String?, onScan: () -> Unit) {
    ScreenTitle("Pair with your partner", "Hold your phones together. Each of you scans the other's code.")
    Spacer(Modifier.height(32.dp))
    MyQrCode(myCode, 260)
    Spacer(Modifier.height(32.dp))
    GradientButton("Scan partner's code", onScan, Modifier.fillMaxWidth())
    Spacer(Modifier.height(12.dp))
    Text(
        "Pairing only works in person. Your keys never travel over a network.",
        style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted, textAlign = TextAlign.Center,
    )
}

/** This phone's pairing QR code on a white card, so the partner can scan it. */
@Composable
private fun MyQrCode(myCode: String?, sizeDp: Int) {
    HomingCard(glow = true) {
        val bitmap by produceState<Bitmap?>(null, myCode) {
            value = myCode?.let { withContext(Dispatchers.Default) { qrBitmap(it, 720) } }
        }
        Box(
            Modifier.size(sizeDp.dp).clip(RoundedCornerShape(20.dp)).background(Color.White).padding(14.dp),
            contentAlignment = Alignment.Center,
        ) {
            bitmap?.let { Image(it.asImageBitmap(), contentDescription = "Your pairing code", modifier = Modifier.fillMaxSize()) }
        }
    }
}

@Composable
private fun StepLabel(number: Int, text: String) {
    Text("$number  ·  $text", style = MaterialTheme.typography.titleMedium, color = HomingColors.Blush, textAlign = TextAlign.Center)
}

@Composable
private fun ScanContent(scan: ScanResult, myCode: String?, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    when (scan) {
        is ScanResult.Rejected -> {
            ScreenTitle("Couldn't pair", scan.reason)
            Spacer(Modifier.height(32.dp))
            GradientButton("Try again", onDismiss, Modifier.fillMaxWidth())
        }
        is ScanResult.Ready -> {
            val name = scan.payload.displayName
            ScreenTitle("Almost paired", "You've scanned $name's code.")
            Spacer(Modifier.height(28.dp))
            StepLabel(1, "If $name hasn't yet, let them scan yours")
            Spacer(Modifier.height(16.dp))
            MyQrCode(myCode, 220)
            Spacer(Modifier.height(32.dp))
            StepLabel(2, "Check both phones show this number")
            Spacer(Modifier.height(16.dp))
            HomingCard(glow = true, modifier = Modifier.fillMaxWidth()) {
                SafetyNumberGrid(scan.safetyNumber)
            }
            Spacer(Modifier.height(32.dp))
            GradientButton("The numbers match", onConfirm, Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            QuietButton("They don't match", onDismiss, color = HomingColors.Alert)
        }
    }
}

@Composable
internal fun SafetyNumberGrid(number: String) {
    val groups = SafetyNumber.format(number).split(" ")
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        groups.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                row.forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = 22.sp, color = HomingColors.Text) }
            }
        }
    }
}

@Composable
private fun PairedContent(partner: PartnerEntity, myCode: String?) {
    var showCode by remember { mutableStateOf(false) }
    Image(painterResource(R.drawable.homing_mark), contentDescription = null, modifier = Modifier.size(96.dp))
    Spacer(Modifier.height(24.dp))
    ScreenTitle("Paired with ${partner.displayName}", "Location sharing arrives in the next update.")
    Spacer(Modifier.height(32.dp))
    HomingCard(modifier = Modifier.fillMaxWidth()) {
        Text("Safety number", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(
            "${partner.displayName}'s phone should show exactly the same number.",
            style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted,
        )
        Spacer(Modifier.height(16.dp))
        SafetyNumberGrid(partner.safetyNumber)
    }
    Spacer(Modifier.height(16.dp))
    AnimatedVisibility(showCode) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                "Let ${partner.displayName} scan this to finish pairing on their phone.",
                style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            MyQrCode(myCode, 240)
            Spacer(Modifier.height(8.dp))
        }
    }
    QuietButton(if (showCode) "Hide my code" else "Show my code", { showCode = !showCode }, color = HomingColors.Blush)
}

private fun qrBitmap(text: String, size: Int): Bitmap {
    val matrix = PairingQr.render(text, size)
    val pixels = IntArray(size * size) { i -> if (matrix[i % size, i / size]) 0xFF07070A.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}
