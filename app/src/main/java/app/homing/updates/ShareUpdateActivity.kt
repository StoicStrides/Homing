package app.homing.updates

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import app.homing.data.HomingDatabase
import app.homing.ui.theme.HomingTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Share" an app file to Homing to pass it to the partner's phone, for an app this phone doesn't have.
 * It shows nothing private, so it doesn't ask for the PIN; the partner's phone checks the file itself.
 */
class ShareUpdateActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) ?: return finish()
        lifecycleScope.launch {
            val (shared, name) = withContext(Dispatchers.IO) {
                val partner = HomingDatabase.get(this@ShareUpdateActivity).dao().partner()?.displayName
                (if (partner == null) null else Updates.readShared(this@ShareUpdateActivity, uri)) to partner
            }
            if (shared == null) {
                say(if (name == null) "Pair a phone first" else "Only for ${Updates.APPS.values.joinToString()}")
                return@launch finish()
            }
            setContent {
                HomingTheme {
                    AlertDialog(
                        onDismissRequest = ::finish,
                        title = { Text("Send ${Updates.label(shared.app)} ${shared.versionName} to $name?") },
                        text = { Text("If it's newer than theirs") },
                        confirmButton = {
                            TextButton({
                                Updates.give(applicationContext, shared)
                                finish()
                            }) { Text("Send") }
                        },
                        dismissButton = { TextButton(::finish) { Text("Cancel") } },
                    )
                }
            }
        }
    }

    /** Sent files have been moved by now, so whatever is still here was cancelled. */
    override fun onDestroy() {
        if (isFinishing) Updates.discardShared(this)
        super.onDestroy()
    }

    private fun say(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
}
