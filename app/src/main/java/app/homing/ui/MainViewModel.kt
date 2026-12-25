package app.homing.ui

import app.homing.safety.LostPhone
import app.homing.safety.SosController
import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import app.homing.data.LocationPointEntity
import app.homing.data.SharingStateEntity
import app.homing.location.LocationService
import app.homing.map.MapFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.homing.CrashLog
import app.homing.data.DatabaseHealth
import app.homing.data.HomingDatabase
import app.homing.data.HomingRepository
import app.homing.data.HomingRepository.VerifyOutcome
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

enum class Screen { LOADING, SETUP, LOCKED, HOME, UNREADABLE, NO_SPACE }

data class LockUi(
    val message: String? = null,
    val lockoutMs: Long = 0,
    val wrongCount: Int = 0,
    val checking: Boolean = false,
)

data class SecurityUi(
    val biometricEnabled: Boolean = false,
    val duressEnabled: Boolean = false,
    val screenshotsAllowed: Boolean = false,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val repoState = MutableStateFlow<HomingRepository?>(null)
    private val repo: HomingRepository get() = checkNotNull(repoState.value) { "Database not open yet" }

    private val _screen = MutableStateFlow(Screen.LOADING)
    val screen: StateFlow<Screen> = _screen.asStateFlow()

    private val _lock = MutableStateFlow(LockUi())
    val lock: StateFlow<LockUi> = _lock.asStateFlow()

    private val _security = MutableStateFlow(SecurityUi())
    val security: StateFlow<SecurityUi> = _security.asStateFlow()

    private val _myCode = MutableStateFlow<String?>(null)
    val myCode: StateFlow<String?> = _myCode.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val _scan = MutableStateFlow<HomingRepository.ScanResult?>(null)
    val scan: StateFlow<HomingRepository.ScanResult?> = _scan.asStateFlow()

    private val _crashReport = MutableStateFlow<String?>(null)
    val crashReport: StateFlow<String?> = _crashReport.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val sharing: StateFlow<SharingStateEntity?> = repoState.filterNotNull()
        .flatMapLatest { it.sharing }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val myLatestPoint: StateFlow<LocationPointEntity?> = repoState.filterNotNull()
        .flatMapLatest { it.myLatestPoint }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val partnerLatestPoint: StateFlow<LocationPointEntity?> = repoState.filterNotNull()
        .flatMapLatest { it.partnerLatestPoint }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val partnerPaused: StateFlow<Boolean> = repoState.filterNotNull()
        .flatMapLatest { it.partnerPaused }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _mapInfo = MutableStateFlow<MapFile.Info?>(null)
    val mapInfo: StateFlow<MapFile.Info?> = _mapInfo.asStateFlow()
    val mapFile get() = MapFile.location(getApplication<Application>().filesDir)

    /** Map import progress from 0 to 1, or null when not importing. */
    private val _importProgress = MutableStateFlow<Float?>(null)
    val importProgress: StateFlow<Float?> = _importProgress.asStateFlow()

    private val _diagnostics = MutableStateFlow<app.homing.location.DiagnosticsSummary?>(null)
    val diagnostics: StateFlow<app.homing.location.DiagnosticsSummary?> = _diagnostics.asStateFlow()

    fun loadDiagnostics() {
        viewModelScope.launch { _diagnostics.value = repo.diagnostics(24) }
    }

    private val _importError = MutableStateFlow<String?>(null)
    val importError: StateFlow<String?> = _importError.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val partner: StateFlow<PartnerEntity?> = repoState.filterNotNull()
        .flatMapLatest { it.partner }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        open()
    }

    /** Opens the saved data and goes to the first screen, or to one that says why it can't be opened. */
    fun open() {
        viewModelScope.launch {
            when (withContext(Dispatchers.IO) { DatabaseHealth.check(getApplication()) }) {
                DatabaseHealth.State.UNREADABLE -> return@launch _screen.emit(Screen.UNREADABLE)
                DatabaseHealth.State.NO_SPACE -> return@launch _screen.emit(Screen.NO_SPACE)
                DatabaseHealth.State.FINE -> Unit
            }
            val repository = withContext(Dispatchers.IO) { HomingRepository(
                    HomingDatabase.get(getApplication()).dao(),
                    onDuress = { SosController.run { SosController.start(getApplication(), silent = true, duress = true) } },
                ) }
            repoState.value = repository
            _crashReport.value = withContext(Dispatchers.IO) { CrashLog.read(getApplication()) }
            _mapInfo.value = withContext(Dispatchers.IO) { MapFile.installed(getApplication<Application>().filesDir) }
            _screen.value = if (repository.isSetUp()) Screen.LOCKED else Screen.SETUP
            if (_screen.value == Screen.LOCKED) refreshLockState()
        }
    }

    /** Clears data that can't be read, and starts from setup. */
    fun startAgain() {
        viewModelScope.launch {
            _screen.value = Screen.LOADING
            withContext(Dispatchers.IO) { LostPhone.startAgain(getApplication()) }
            open()
        }
    }

    fun completeSetup(name: String, phone: String, pin: String, duressPin: String?, biometric: Boolean, onDone: () -> Unit) {
        viewModelScope.launch {
            repo.completeSetup(name, phone, pin, duressPin, biometric)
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

    /** Fingerprint or face unlock. It can never trigger duress; the duress PIN must be typed. */
    /** True after a duress unlock: anything that would reveal the silent SOS stays hidden. */
    val unlockedWithDuress: Boolean get() = repoState.value?.lastUnlockWasDuress == true

    /** Checks the PIN for ending an SOS. See [HomingRepository.checkSosPin]. */
    suspend fun checkSosPin(pin: String) = repo.checkSosPin(pin)

    fun unlockWithBiometric() {
        if (_screen.value != Screen.LOCKED) return
        _lock.value = LockUi()
        repo.biometricUnlocked()
        viewModelScope.launch { enterHome() }
    }

    fun refreshLockState() {
        viewModelScope.launch {
            val remaining = repo.lockoutRemainingMs()
            _lock.value = _lock.value.copy(lockoutMs = remaining, message = if (remaining > 0) _lock.value.message else null)
            refreshSecurity()
        }
    }

    fun lock() {
        if (_screen.value == Screen.HOME) {
            _screen.value = Screen.LOCKED
            _scanning.value = false
            _scan.value = null
            refreshLockState()
        }
    }

    fun startScanning() {
        _scan.value = null
        _scanning.value = true
    }

    fun stopScanning() {
        _scanning.value = false
    }

    fun onCodeScanned(text: String) {
        _scanning.value = false
        viewModelScope.launch {
            _scan.value = try {
                repo.inspectScannedCode(text)
            } catch (e: Exception) {
                HomingRepository.ScanResult.Rejected("That code couldn't be read. Try scanning again.")
            }
        }
    }

    fun dismissScan() {
        _scan.value = null
    }

    fun confirmPairing() {
        val ready = _scan.value as? HomingRepository.ScanResult.Ready ?: return
        viewModelScope.launch {
            repo.confirmPairing(ready.payload, ready.safetyNumber)
            _scan.value = null
            _myCode.value = repo.myPairingCode()
        }
    }

    fun unpair() {
        viewModelScope.launch { repo.unpair() }
    }

    fun setBiometricEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repo.setBiometricEnabled(enabled)
            refreshSecurity()
        }
    }

    fun setScreenshotsAllowed(allowed: Boolean) {
        viewModelScope.launch {
            repo.setScreenshotsAllowed(allowed)
            refreshSecurity()
        }
    }

    /** Sets or changes the duress PIN. [onResult] receives null on success, or a message to show. */
    fun setDuressPin(mainPin: String, duressPin: String, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            val outcome = repo.setDuressPin(mainPin, duressPin)
            refreshSecurity()
            onResult((outcome as? VerifyOutcome.Rejected)?.message)
        }
    }

    fun turnOffDuress(mainPin: String, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            val outcome = repo.turnOffDuress(mainPin)
            refreshSecurity()
            onResult((outcome as? VerifyOutcome.Rejected)?.message)
        }
    }

    fun dismissCrashReport() {
        _crashReport.value = null
        viewModelScope.launch(Dispatchers.IO) { CrashLog.clear(getApplication()) }
    }

    private suspend fun refreshSecurity() {
        _security.value = SecurityUi(
            biometricEnabled = repo.biometricEnabled(),
            duressEnabled = repo.duressEnabled(),
            screenshotsAllowed = repo.screenshotsAllowed(),
        )
    }

    fun importMap(uri: Uri) {
        if (_importProgress.value != null) return
        _importError.value = null
        _importProgress.value = 0f
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val result = try {
                val size = app.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
                } ?: -1L
                val free = app.filesDir.usableSpace
                if (size > 0 && size > free - 200L * 1024 * 1024) {
                    MapFile.Check.Invalid("Not enough space: the map needs ${size / 1_000_000} MB and ${free / 1_000_000} MB is free.")
                } else {
                    app.contentResolver.openInputStream(uri)?.use { input ->
                        MapFile.import(input, size, app.filesDir) { p -> _importProgress.value = p }
                    } ?: MapFile.Check.Invalid("That file couldn't be opened.")
                }
            } catch (e: Exception) {
                MapFile.Check.Invalid("The map couldn't be copied. Check there's enough free space and try again.")
            }
            when (result) {
                is MapFile.Check.Valid -> _mapInfo.value = result.info
                is MapFile.Check.Invalid -> _importError.value = result.reason
            }
            _importProgress.value = null
        }
    }

    /** Called once all location permissions are granted: switches sharing on and starts the service. */
    fun enableSharing() {
        viewModelScope.launch {
            repo.enableSharing()
            LocationService.start(getApplication())
        }
    }

    fun setSharingPaused(paused: Boolean) {
        LocationService.start(getApplication(), if (paused) LocationService.ACTION_PAUSE else LocationService.ACTION_RESUME)
    }

    private suspend fun enterHome() {
        val app = getApplication<Application>()
        LocationService.kickLink()
        val status = LocationService.status.value
        if (repo.sharingEnabled() && (!status.running || status.locationOff)) runCatching { LocationService.start(app) }
        _myCode.value = repo.myPairingCode()
        refreshSecurity()
        _screen.value = Screen.HOME
    }
}
