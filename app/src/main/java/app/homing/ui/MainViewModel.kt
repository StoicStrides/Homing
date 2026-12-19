package app.homing.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.homing.data.HomingDatabase
import app.homing.data.HomingRepository
import app.homing.data.PartnerEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Screen { LOADING, SETUP, LOCKED, HOME }

data class LockUi(
    val message: String? = null,
    val lockoutMs: Long = 0,
    val wrongCount: Int = 0,
    val checking: Boolean = false,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val repoState = MutableStateFlow<HomingRepository?>(null)
    private val repo: HomingRepository get() = checkNotNull(repoState.value) { "Database not open yet" }

    private val _screen = MutableStateFlow(Screen.LOADING)
    val screen: StateFlow<Screen> = _screen.asStateFlow()

    private val _lock = MutableStateFlow(LockUi())
    val lock: StateFlow<LockUi> = _lock.asStateFlow()

    private val _biometricEnabled = MutableStateFlow(false)
    val biometricEnabled: StateFlow<Boolean> = _biometricEnabled.asStateFlow()

    private val _myCode = MutableStateFlow<String?>(null)
    val myCode: StateFlow<String?> = _myCode.asStateFlow()

    private val _scan = MutableStateFlow<HomingRepository.ScanResult?>(null)
    val scan: StateFlow<HomingRepository.ScanResult?> = _scan.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val partner: StateFlow<PartnerEntity?> = repoState.filterNotNull()
        .flatMapLatest { it.partner }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        viewModelScope.launch {
            val repository = withContext(Dispatchers.IO) { HomingRepository(HomingDatabase.get(getApplication()).dao()) }
            repoState.value = repository
            _screen.value = if (repository.isSetUp()) Screen.LOCKED else Screen.SETUP
            if (_screen.value == Screen.LOCKED) refreshLockState()
        }
    }

    fun completeSetup(name: String, phone: String, pin: String, duressPin: String, onDone: () -> Unit) {
        viewModelScope.launch {
            repo.completeSetup(name, phone, pin, duressPin)
            onDone()
            enterHome()
        }
    }

    fun unlock(pin: String) {
        if (_lock.value.checking) return
        _lock.value = _lock.value.copy(checking = true, message = null)
        viewModelScope.launch {
            when (val outcome = repo.unlock(pin)) {
                HomingRepository.UnlockOutcome.Unlocked -> {
                    _lock.value = LockUi()
                    enterHome()
                }
                is HomingRepository.UnlockOutcome.Wrong -> _lock.value = LockUi(
                    message = if (outcome.lockedForMs > 0) "Too many attempts. Try again shortly." else "That PIN isn't right.",
                    lockoutMs = outcome.lockedForMs,
                    wrongCount = _lock.value.wrongCount + 1,
                )
                is HomingRepository.UnlockOutcome.LockedOut -> _lock.value = LockUi(
                    message = "Too many attempts. Try again shortly.",
                    lockoutMs = outcome.remainingMs,
                    wrongCount = _lock.value.wrongCount + 1,
                )
            }
        }
    }

    /** Fingerprint unlock. It can never trigger duress; the duress PIN must be typed. */
    fun unlockWithBiometric() {
        _lock.value = LockUi()
        viewModelScope.launch { enterHome() }
    }

    fun refreshLockState() {
        viewModelScope.launch {
            val remaining = repo.lockoutRemainingMs()
            _lock.value = _lock.value.copy(lockoutMs = remaining, message = if (remaining > 0) _lock.value.message else null)
            _biometricEnabled.value = repo.biometricEnabled()
        }
    }

    fun lock() {
        if (_screen.value == Screen.HOME) {
            _screen.value = Screen.LOCKED
            _scan.value = null
            refreshLockState()
        }
    }

    fun onCodeScanned(text: String) {
        viewModelScope.launch { _scan.value = repo.inspectScannedCode(text) }
    }

    fun dismissScan() {
        _scan.value = null
    }

    fun confirmPairing() {
        val ready = _scan.value as? HomingRepository.ScanResult.Ready ?: return
        viewModelScope.launch {
            repo.confirmPairing(ready.payload, ready.safetyNumber)
            _scan.value = null
        }
    }

    fun unpair() {
        viewModelScope.launch { repo.unpair() }
    }

    fun setBiometricEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repo.setBiometricEnabled(enabled)
            _biometricEnabled.value = enabled
        }
    }

    private suspend fun enterHome() {
        _myCode.value = repo.myPairingCode()
        _biometricEnabled.value = repo.biometricEnabled()
        _screen.value = Screen.HOME
    }
}
