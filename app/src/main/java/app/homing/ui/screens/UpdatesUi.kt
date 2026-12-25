package app.homing.ui.screens

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.homing.ui.GradientButton
import app.homing.ui.HomingCard
import app.homing.ui.QuietButton
import app.homing.ui.theme.HomingColors
import app.homing.updates.Incoming
import app.homing.updates.Updates

/** Newer versions of our apps, going to or coming from the partner's phone. */
@Composable
internal fun UpdatesCard(partnerName: String) {
    val context = LocalContext.current
    val engine = remember { Updates.engine(context) }
    val state by engine.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { engine.tick() }
    HomingCard(modifier = Modifier.fillMaxWidth().animateContentSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("App updates", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            val version = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() }
            version?.let { Muted("Homing $it") }
        }
        if (state.incoming.isEmpty() && state.outgoing.isEmpty()) {
            Spacer(Modifier.height(4.dp))
            Muted("Nothing new")
        }
        state.incoming.forEach { update ->
            Spacer(Modifier.height(10.dp))
            Text("${Updates.label(update.app)} ${update.versionName}", style = MaterialTheme.typography.titleSmall)
            when (update.stage) {
                Incoming.Stage.READY -> {
                    Spacer(Modifier.height(8.dp))
                    GradientButton("Install", {
                        update.file?.let { runCatching { context.startActivity(Updates.install(context, it)) } }
                    }, Modifier.fillMaxWidth())
                }
                Incoming.Stage.GETTING -> {
                    val done by animateFloatAsState(if (update.needed > 0) update.got.toFloat() / update.needed else 1f, label = "update")
                    Muted("From $partnerName · ${if (update.needed > 0) update.got * 100 / update.needed else 100}%")
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(progress = { done }, modifier = Modifier.fillMaxWidth(), color = HomingColors.Pink)
                }
                Incoming.Stage.NEEDS_WIFI -> {
                    Muted("Waiting for Wi-Fi")
                    QuietButton("Get now", { engine.getNow(update.app) }, color = HomingColors.Blush)
                }
                Incoming.Stage.WAITING -> Muted("Waiting for $partnerName's phone")
                Incoming.Stage.FAILED -> {
                    Muted(update.problem ?: "Didn't work")
                    QuietButton("Try again", { engine.getNow(update.app) }, color = HomingColors.Blush)
                }
            }
        }
        state.outgoing.forEach { update ->
            Spacer(Modifier.height(10.dp))
            Text("${Updates.label(update.app)} ${update.versionName} → $partnerName", style = MaterialTheme.typography.titleSmall)
            Muted(if (System.currentTimeMillis() - update.lastAsked < 60_000) "Sending" else "Offered")
        }
    }
}

@Composable
private fun Muted(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted)
