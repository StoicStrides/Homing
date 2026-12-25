package app.homing.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.homing.ui.GradientButton
import app.homing.ui.QuietButton
import app.homing.ui.theme.HomingColors

/** Homing's data can't be opened: Android lost the key, or the file is damaged. Nothing is deleted without asking. */
@Composable
fun UnreadableScreen(onRetry: () -> Unit, onStartAgain: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    Problem("Homing can't read its data", "Try restarting your phone first") {
        GradientButton("Try again", onRetry, Modifier.fillMaxWidth())
        QuietButton("Start again", { asking = true }, color = HomingColors.Alert)
    }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("Start again?") },
            text = { Text("This deletes your places, items and history on this phone. You'll set up and pair again.") },
            confirmButton = { TextButton({ asking = false; onStartAgain() }) { Text("Start again", color = HomingColors.Alert) } },
            dismissButton = { TextButton({ asking = false }) { Text("Cancel") } },
            containerColor = HomingColors.SurfaceRaised,
        )
    }
}

/** The phone's storage is so full that Homing can't open. */
@Composable
fun NoSpaceScreen(onRetry: () -> Unit) {
    Problem("Storage is full", "Free up some space on this phone, then try again") {
        GradientButton("Try again", onRetry, Modifier.fillMaxWidth())
    }
}

@Composable
private fun Problem(title: String, detail: String, buttons: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall, color = HomingColors.Text, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted, textAlign = TextAlign.Center)
        Spacer(Modifier.height(32.dp))
        buttons()
    }
}
