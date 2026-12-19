package app.homing.ui

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.homing.ui.screens.HomeScreen
import app.homing.ui.screens.LockScreen
import app.homing.ui.screens.SetupScreen
import app.homing.ui.theme.HomingBackground
import app.homing.ui.theme.HomingTheme
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

class MainActivity : FragmentActivity() {
    private val vm: MainViewModel by viewModels()

    private val scanner = registerForActivityResult(ScanContract()) { result ->
        result.contents?.let(vm::onCodeScanned)
    }

    /** Locks the app whenever it leaves the screen. The QR scanner runs in-process, so it doesn't trigger this. */
    private val lockOnBackground = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) = vm.lock()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Block screenshots, screen recording and the recent-apps preview.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        ProcessLifecycleOwner.get().lifecycle.addObserver(lockOnBackground)

        val biometricAvailable = BiometricManager.from(this).canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

        setContent {
            HomingTheme {
                HomingBackground {
                    val screen by vm.screen.collectAsStateWithLifecycle()
                    val lock by vm.lock.collectAsStateWithLifecycle()
                    val biometric by vm.biometricEnabled.collectAsStateWithLifecycle()
                    val partner by vm.partner.collectAsStateWithLifecycle()
                    val myCode by vm.myCode.collectAsStateWithLifecycle()
                    val scan by vm.scan.collectAsStateWithLifecycle()

                    AnimatedContent(screen, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "screen") { current ->
                        when (current) {
                            Screen.LOADING -> Unit
                            Screen.SETUP -> SetupScreen(vm::completeSetup)
                            Screen.LOCKED -> LockScreen(
                                state = lock,
                                biometricEnabled = biometric && biometricAvailable,
                                onSubmit = vm::unlock,
                                onBiometric = ::promptBiometric,
                                onLockoutEnded = vm::refreshLockState,
                            )
                            Screen.HOME -> HomeScreen(
                                partner = partner,
                                myCode = myCode,
                                scan = scan,
                                biometricEnabled = biometric,
                                biometricAvailable = biometricAvailable,
                                onScan = ::launchScanner,
                                onConfirmPairing = vm::confirmPairing,
                                onDismissScan = vm::dismissScan,
                                onUnpair = vm::unpair,
                                onBiometricChange = vm::setBiometricEnabled,
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        ProcessLifecycleOwner.get().lifecycle.removeObserver(lockOnBackground)
        super.onDestroy()
    }

    private fun launchScanner() {
        scanner.launch(
            ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt("Scan your partner's Homing code")
                .setBeepEnabled(false)
                .setOrientationLocked(true),
        )
    }

    private fun promptBiometric() {
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = vm.unlockWithBiometric()
            },
        )
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle("Unlock Homing")
                .setAllowedAuthenticators(BIOMETRIC_STRONG)
                .setNegativeButtonText("Use PIN")
                .build(),
        )
    }
}
