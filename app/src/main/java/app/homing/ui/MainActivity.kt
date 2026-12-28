package app.homing.ui

import androidx.activity.SystemBarStyle
import android.content.Intent
import app.homing.safety.PartnerAlerts
import app.homing.safety.SosAlarm
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.homing.ui.screens.HomeScreen
import app.homing.location.LocationService
import app.homing.ui.screens.LockScreen
import app.homing.ui.screens.NoSpaceScreen
import app.homing.ui.screens.UnreadableScreen
import app.homing.ui.screens.MapScreen
import app.homing.ui.screens.SettingsExtras
import app.homing.ui.screens.SafetySettingsCard
import app.homing.ui.screens.QrScanner
import app.homing.ui.screens.SetupScreen
import app.homing.ui.theme.HomingBackground
import app.homing.ui.theme.HomingTheme

class MainActivity : FragmentActivity() {
    private val vm: MainViewModel by viewModels()

    /** Locks the app whenever it leaves the screen. */
    private val lockOnBackground = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) = vm.lock()
    }

    private fun answer(intent: Intent?) {
        if (intent?.getBooleanExtra(PartnerAlerts.EXTRA_ANSWERS_SOS, false) == true) SosAlarm.stop(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        answer(intent)
    }

    /** Any touch or key: someone's looking, so an SOS alarm has done its job. */
    override fun onUserInteraction() {
        super.onUserInteraction()
        SosAlarm.answered(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) answer(intent)
        preferTopRefreshRate()
        // Block screenshots, screen recording and the recent-apps preview.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        // Homing is always dark, so the clock and battery are always light, whatever the phone's theme.
        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT).let { enableEdgeToEdge(it, it) }
        ProcessLifecycleOwner.get().lifecycle.addObserver(lockOnBackground)

        val biometricAvailable = BiometricManager.from(this).canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

        setContent {
            HomingTheme {
                HomingBackground {
                    val screen by vm.screen.collectAsStateWithLifecycle()
                    val lock by vm.lock.collectAsStateWithLifecycle()
                    val security by vm.security.collectAsStateWithLifecycle()
                    LaunchedEffect(security.screenshotsAllowed) { applyScreenshotSetting(security.screenshotsAllowed) }
                    val partner by vm.partner.collectAsStateWithLifecycle()
                    val myCode by vm.myCode.collectAsStateWithLifecycle()
                    val scanning by vm.scanning.collectAsStateWithLifecycle()
                    val scan by vm.scan.collectAsStateWithLifecycle()
                    val crashReport by vm.crashReport.collectAsStateWithLifecycle()

                    // The map and its cards turn with the phone (following its auto-rotate setting); the PIN
                    // and setup screens stay upright, as the keypad doesn't fit sideways. Turning doesn't restart
                    // the screen (see configChanges), so nothing you're doing is lost.
                    LaunchedEffect(screen) {
                        requestedOrientation = if (screen == Screen.HOME) {
                            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_USER
                        } else {
                            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        }
                    }
                    AnimatedContent(screen, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "screen") { current ->
                        when (current) {
                            Screen.LOADING -> Unit
                            Screen.UNREADABLE -> UnreadableScreen(vm::open, vm::startAgain)
                            Screen.NO_SPACE -> NoSpaceScreen(vm::open)
                            Screen.SETUP -> SetupScreen(
                                biometricAvailable = biometricAvailable,
                                confirmBiometric = { onResult -> promptBiometric("Turn on biometric unlock", onResult) },
                                onComplete = vm::completeSetup,
                            )
                            Screen.LOCKED -> LockScreen(
                                state = lock,
                                biometricEnabled = security.biometricEnabled && biometricAvailable,
                                onSubmit = vm::unlock,
                                onBiometric = { promptBiometric("Unlock Homing") { ok -> if (ok) vm.unlockWithBiometric() } },
                                onLockoutEnded = vm::refreshLockState,
                            )
                            Screen.HOME -> if (scanning) {
                                QrScanner(onCode = vm::onCodeScanned, onCancel = vm::stopScanning)
                            } else {
                                HomeScreen(
                                    partner = partner,
                                    myCode = myCode,
                                    scan = scan,
                                    security = security,
                                    biometricAvailable = biometricAvailable,
                                    crashReport = crashReport,
                                    onScan = vm::startScanning,
                                    onConfirmPairing = vm::confirmPairing,
                                    onDismissScan = vm::dismissScan,
                                    onUnpair = vm::unpair,
                                    onBiometricChange = { enable ->
                                        if (enable) {
                                            promptBiometric("Turn on biometric unlock") { ok -> if (ok) vm.setBiometricEnabled(true) }
                                        } else {
                                            vm.setBiometricEnabled(false)
                                        }
                                    },
                                    onScreenshotsChange = vm::setScreenshotsAllowed,
                                    onSetDuress = vm::setDuressPin,
                                    onTurnOffDuress = vm::turnOffDuress,
                                    onDismissCrashReport = vm::dismissCrashReport,
                                    settingsExtras = run {
                                        val diagnostics by vm.diagnostics.collectAsStateWithLifecycle()
                                        val sharingStatus by LocationService.status.collectAsStateWithLifecycle()
                                        SettingsExtras(diagnostics, sharingStatus, vm::loadDiagnostics) { SafetySettingsCard(partner) }
                                    },
                                    mapContent = { openSettings ->
                                        val currentPartner = partner ?: return@HomeScreen
                                        val mapInfo by vm.mapInfo.collectAsStateWithLifecycle()
                                        val me by vm.myLatestPoint.collectAsStateWithLifecycle()
                                        val partnerPoint by vm.partnerLatestPoint.collectAsStateWithLifecycle()
                                        val partnerPaused by vm.partnerPaused.collectAsStateWithLifecycle()
                                        val link by LocationService.link.collectAsStateWithLifecycle()
                                        val torState by LocationService.torState.collectAsStateWithLifecycle()
                                        val sharing by vm.sharing.collectAsStateWithLifecycle()
                                        val status by LocationService.status.collectAsStateWithLifecycle()
                                        val importProgress by vm.importProgress.collectAsStateWithLifecycle()
                                        val importError by vm.importError.collectAsStateWithLifecycle()
                                        MapScreen(
                                            partner = currentPartner,
                                            mapFile = vm.mapFile,
                                            mapInfo = mapInfo,
                                            me = me,
                                            partnerPoint = partnerPoint,
                                            partnerPaused = partnerPaused,
                                            link = link,
                                            torState = torState,
                                            myCode = myCode,
                                            onScanPartner = vm::startScanning,
                                            sharing = sharing,
                                            status = status,
                                            importProgress = importProgress,
                                            importError = importError,
                                            onImportMap = vm::importMap,
                                            onEnableSharing = vm::enableSharing,
                                            onPauseChange = vm::setSharingPaused,
                                            onOpenSettings = openSettings,
                                            unlockedWithDuress = vm.unlockedWithDuress,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    /** Screenshots stay blocked unless the person has turned them on in Settings. */
    private fun applyScreenshotSetting(allowed: Boolean) {
        if (allowed) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    override fun onDestroy() {
        ProcessLifecycleOwner.get().lifecycle.removeObserver(lockOnBackground)
        super.onDestroy()
    }

    private fun promptBiometric(title: String, onResult: (Boolean) -> Unit) {
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onResult(true)
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onResult(false)
            },
        )
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .setSubtitle("Fingerprint or face")
                .setAllowedAuthenticators(AUTHENTICATORS)
                .setNegativeButtonText("Use PIN")
                .build(),
        )
    }

    private companion object {
        /** Fingerprint, plus face unlock on phones where it's classed as weaker (as on many Samsungs). */
        const val AUTHENTICATORS = BIOMETRIC_STRONG or BIOMETRIC_WEAK
    }
}
