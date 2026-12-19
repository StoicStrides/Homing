package app.homing.ui.screens

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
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
import app.homing.ui.theme.HomingColors
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

@Composable
fun HomeScreen(
    partner: PartnerEntity?,
    myCode: String?,
    scan: ScanResult?,
    biometricEnabled: Boolean,
    biometricAvailable: Boolean,
    onScan: () -> Unit,
    onConfirmPairing: () -> Unit,
    onDismissScan: () -> Unit,
    onUnpair: () -> Unit,
    onBiometricChange: (Boolean) -> Unit,
) {
    val state = when {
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
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            when (current) {
                "pair" -> PairingContent(myCode, onScan)
                "scan" -> scan?.let { ScanContent(it, onConfirmPairing, onDismissScan) }
                else -> partner?.let { PairedContent(it, biometricEnabled, biometricAvailable, onUnpair, onBiometricChange) }
            }
        }
    }
}

@Composable
private fun PairingContent(myCode: String?, onScan: () -> Unit) {
    ScreenTitle("Pair with your partner", "Hold your phones together. Each of you scans the other's code.")
    Spacer(Modifier.height(32.dp))
    HomingCard(glow = true) {
        val bitmap = remember(myCode) { myCode?.let { qrBitmap(it, 720) } }
        Box(
            Modifier.size(260.dp).clip(RoundedCornerShape(20.dp)).background(Color.White).padding(14.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (bitmap != null) Image(bitmap.asImageBitmap(), contentDescription = "Your pairing code", modifier = Modifier.fillMaxSize())
        }
    }
    Spacer(Modifier.height(32.dp))
    GradientButton("Scan partner's code", onScan, Modifier.fillMaxWidth())
    Spacer(Modifier.height(12.dp))
    Text(
        "Pairing only works in person. Your keys never travel over a network.",
        style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted, textAlign = TextAlign.Center,
    )
}

@Composable
private fun ScanContent(scan: ScanResult, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    when (scan) {
        is ScanResult.Rejected -> {
            ScreenTitle("Couldn't pair", scan.reason)
            Spacer(Modifier.height(32.dp))
            GradientButton("Try again", onDismiss, Modifier.fillMaxWidth())
        }
        is ScanResult.Ready -> {
            ScreenTitle("Compare safety numbers", "Check that ${scan.payload.displayName}'s phone shows exactly the same number.")
            Spacer(Modifier.height(28.dp))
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
private fun SafetyNumberGrid(number: String) {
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
private fun PairedContent(
    partner: PartnerEntity,
    biometricEnabled: Boolean,
    biometricAvailable: Boolean,
    onUnpair: () -> Unit,
    onBiometricChange: (Boolean) -> Unit,
) {
    var confirmUnpair by remember { mutableStateOf(false) }
    Image(painterResource(R.drawable.homing_mark), contentDescription = null, modifier = Modifier.size(96.dp))
    Spacer(Modifier.height(24.dp))
    ScreenTitle("Paired with ${partner.displayName}", "Location sharing arrives in the next update.")
    Spacer(Modifier.height(32.dp))
    HomingCard(modifier = Modifier.fillMaxWidth()) {
        Text("Safety number", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(16.dp))
        SafetyNumberGrid(partner.safetyNumber)
    }
    Spacer(Modifier.height(16.dp))
    if (biometricAvailable) {
        HomingCard(modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Unlock with fingerprint", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Faster, but can't trigger the duress PIN.",
                        style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted,
                    )
                }
                Switch(
                    checked = biometricEnabled,
                    onCheckedChange = onBiometricChange,
                    colors = SwitchDefaults.colors(checkedTrackColor = HomingColors.Pink, checkedThumbColor = Color.White),
                )
            }
        }
        Spacer(Modifier.height(16.dp))
    }
    QuietButton("Unpair", { confirmUnpair = true }, color = HomingColors.Alert)

    if (confirmUnpair) {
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

private fun qrBitmap(text: String, size: Int): Bitmap {
    val matrix = QRCodeWriter().encode(
        text, BarcodeFormat.QR_CODE, size, size,
        mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 0),
    )
    val pixels = IntArray(size * size) { i -> if (matrix[i % size, i / size]) 0xFF07070A.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}
