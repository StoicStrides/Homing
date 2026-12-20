package app.homing.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import app.homing.R
import app.homing.security.PinRules
import app.homing.ui.LockUi
import app.homing.ui.PinPad
import app.homing.ui.QuietButton
import app.homing.ui.theme.HomingColors
import kotlinx.coroutines.delay

@Composable
fun LockScreen(
    state: LockUi,
    biometricEnabled: Boolean,
    onSubmit: (String) -> Unit,
    onBiometric: () -> Unit,
    onLockoutEnded: () -> Unit,
) {
    var entry by remember { mutableStateOf("") }
    var remaining by remember(state.lockoutMs) { mutableLongStateOf(state.lockoutMs) }

    LaunchedEffect(state.wrongCount) { entry = "" }
    LaunchedEffect(state.lockoutMs) {
        while (remaining > 0) {
            delay(1000)
            remaining -= 1000
        }
        if (state.lockoutMs > 0) onLockoutEnded()
    }
    LaunchedEffect(biometricEnabled) { if (biometricEnabled && state.lockoutMs == 0L) onBiometric() }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Image(painterResource(R.drawable.homing_mark), contentDescription = null, modifier = Modifier.size(64.dp))
        Spacer(Modifier.height(20.dp))
        Text("Enter your PIN", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        val message = when {
            remaining > 0 -> "Too many attempts. Try again in ${(remaining + 999) / 1000}s."
            else -> state.message
        }
        Text(message ?: " ", style = MaterialTheme.typography.bodyMedium, color = if (message != null) HomingColors.Alert else HomingColors.TextMuted)
        Spacer(Modifier.height(32.dp))
        PinPad(
            length = entry.length,
            maxLength = PinRules.MAX_LENGTH,
            onDigit = { if (remaining <= 0 && entry.length < PinRules.MAX_LENGTH) entry += it },
            onDelete = { entry = entry.dropLast(1) },
            shakeKey = state.wrongCount,
            extraKey = {
                QuietButton("Enter", { if (entry.length >= PinRules.MIN_LENGTH && remaining <= 0 && !state.checking) onSubmit(entry) }, color = HomingColors.Blush)
            },
        )
        Spacer(Modifier.height(16.dp))
        if (biometricEnabled) QuietButton("Use fingerprint", onBiometric) else Spacer(Modifier.height(48.dp))
    }
}
