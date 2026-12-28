package app.homing.ui.screens

import app.homing.ui.glass.inset
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Image
import app.homing.R
import app.homing.pairing.PairingPayload
import app.homing.security.PinRules
import app.homing.ui.GradientButton
import app.homing.ui.PinPad
import app.homing.ui.QuietButton
import app.homing.ui.ScreenTitle
import app.homing.ui.theme.HomingColors

private enum class Step { WELCOME, PROFILE, PIN, PIN_CONFIRM, DURESS_INTRO, DURESS, DURESS_CONFIRM, BIOMETRIC, SAVING }

@Composable
fun SetupScreen(
    biometricAvailable: Boolean,
    confirmBiometric: (onResult: (Boolean) -> Unit) -> Unit,
    onComplete: (name: String, phone: String, pin: String, duress: String?, biometric: Boolean, onDone: () -> Unit) -> Unit,
) {
    var step by remember { mutableStateOf(Step.WELCOME) }
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var duress by remember { mutableStateOf("") }
    var entry by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var shake by remember { mutableIntStateOf(0) }

    var duressChosen by remember { mutableStateOf(false) }

    fun finish(biometric: Boolean) {
        step = Step.SAVING
        onComplete(name, phone, pin, if (duressChosen) duress else null, biometric) { pin = ""; duress = ""; entry = "" }
    }

    fun afterDuress() {
        if (biometricAvailable) step = Step.BIOMETRIC else finish(false)
    }

    fun fail(message: String) {
        error = message
        entry = ""
        shake++
    }

    AnimatedContent(
        targetState = step,
        transitionSpec = {
            (slideInHorizontally { it / 4 } + fadeIn()) togetherWith (slideOutHorizontally { -it / 4 } + fadeOut())
        },
        label = "setup",
        modifier = Modifier.fillMaxSize().systemBarsPadding().imePadding(),
    ) { current ->
        Column(
            Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            when (current) {
                Step.WELCOME -> {
                    Image(painterResource(R.drawable.homing_mark), contentDescription = null, modifier = Modifier.size(120.dp))
                    Spacer(Modifier.height(32.dp))
                    Text("Homing", style = MaterialTheme.typography.displaySmall)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Private location sharing for the two of you. Everything stays on your phones, encrypted end to end.",
                        style = MaterialTheme.typography.bodyLarge, color = HomingColors.TextMuted, textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(48.dp))
                    GradientButton("Get started", { step = Step.PROFILE }, Modifier.fillMaxWidth())
                }

                Step.PROFILE -> {
                    ScreenTitle("About you", "Your partner sees this name. Your number is used only for emergency texts between your two phones.")
                    Spacer(Modifier.height(32.dp))
                    HomingField(name, { name = it.take(24) }, "Your name")
                    Spacer(Modifier.height(16.dp))
                    HomingField(phone, { phone = it.filter { c -> c.isDigit() || c == '+' || c == ' ' }.take(20) }, "Your mobile number", KeyboardType.Phone)
                    error?.let { Spacer(Modifier.height(12.dp)); Text(it, color = HomingColors.Alert) }
                    Spacer(Modifier.height(32.dp))
                    GradientButton("Continue", {
                        val digits = phone.count { it.isDigit() }
                        when {
                            name.isBlank() -> error = "Enter a name."
                            name.trim().toByteArray().size > PairingPayload.MAX_NAME_BYTES -> error = "That name is too long."
                            digits < 10 -> error = "Enter your full mobile number, including the area code."
                            else -> { error = null; step = Step.PIN }
                        }
                    }, Modifier.fillMaxWidth())
                }

                Step.PIN, Step.PIN_CONFIRM, Step.DURESS, Step.DURESS_CONFIRM -> {
                    val (title, subtitle) = when (current) {
                        Step.PIN -> "Choose your PIN" to "${PinRules.MIN_LENGTH} to ${PinRules.MAX_LENGTH} digits. You'll use it to open Homing."
                        Step.PIN_CONFIRM -> "Confirm your PIN" to "Enter it once more."
                        Step.DURESS -> "Choose a duress PIN" to "Different from your main PIN."
                        else -> "Confirm your duress PIN" to "Enter it once more."
                    }
                    ScreenTitle(title, error ?: subtitle)
                    Spacer(Modifier.height(36.dp))
                    PinPad(
                        length = entry.length,
                        maxLength = PinRules.MAX_LENGTH,
                        onDigit = { if (entry.length < PinRules.MAX_LENGTH) entry += it },
                        onDelete = { entry = entry.dropLast(1) },
                        shakeKey = shake,
                        extraKey = {
                            QuietButton("Next", {
                                when (current) {
                                    Step.PIN -> PinRules.validateNew(entry)?.let(::fail) ?: run { pin = entry; entry = ""; error = null; step = Step.PIN_CONFIRM }
                                    Step.PIN_CONFIRM -> if (entry == pin) { entry = ""; error = null; step = Step.DURESS_INTRO } else { fail("PINs didn't match. Try again."); pin = ""; step = Step.PIN }
                                    Step.DURESS -> PinRules.validateDuress(entry, pin)?.let(::fail) ?: run { duress = entry; entry = ""; error = null; step = Step.DURESS_CONFIRM }
                                    else -> if (entry == duress) {
                                        duressChosen = true
                                        entry = ""
                                        error = null
                                        afterDuress()
                                    } else { fail("PINs didn't match. Try again."); duress = ""; step = Step.DURESS }
                                }
                            }, color = HomingColors.Blush)
                        },
                    )
                }

                Step.DURESS_INTRO -> {
                    ScreenTitle("Duress PIN (optional)", null)
                    Spacer(Modifier.height(16.dp))
                    Text(
                        "If anyone ever forces you to unlock Homing, enter your duress PIN instead. The app opens normally, and your partner gets a silent SOS with your location.\n\nNothing on screen shows it was used.",
                        style = MaterialTheme.typography.bodyLarge, color = HomingColors.TextMuted, textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(40.dp))
                    GradientButton("Set duress PIN", { step = Step.DURESS }, Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    QuietButton("Skip for now", { duressChosen = false; afterDuress() })
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "You can set one up later in Settings.",
                        style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted, textAlign = TextAlign.Center,
                    )
                }

                Step.BIOMETRIC -> {
                    ScreenTitle("Unlock with fingerprint or face?", null)
                    Spacer(Modifier.height(16.dp))
                    Text(
                        "Quicker than typing your PIN. Your PIN still works, and only a typed PIN can trigger duress.",
                        style = MaterialTheme.typography.bodyLarge, color = HomingColors.TextMuted, textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(40.dp))
                    GradientButton("Turn on", { confirmBiometric { ok -> if (ok) finish(true) } }, Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    QuietButton("Not now", { finish(false) })
                }

                Step.SAVING -> {
                    ScreenTitle("Creating your keys", "This takes a moment.")
                }
            }
        }
    }
}

@Composable
private fun HomingField(value: String, onChange: (String) -> Unit, label: String, keyboard: KeyboardType = KeyboardType.Text) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        shape = MaterialTheme.shapes.large,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = HomingColors.Pink,
            unfocusedBorderColor = HomingColors.Outline,
            focusedLabelColor = HomingColors.Blush,
            cursorColor = HomingColors.Pink,
            focusedContainerColor = HomingColors.inset,
            unfocusedContainerColor = HomingColors.inset,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}
