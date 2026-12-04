package com.raulshma.lenscast.onboarding

import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.camera.model.CameraState
import com.raulshma.lenscast.camera.model.ConnectInfoPolicy
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.streaming.StreamingManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The first-run guide's state: the page index, the setup items (the
 * permission verdicts the ask pages render), the camera page's live
 * validation and the all-set page's address line. Every verdict is
 * [SetupStatus]'s; this model owns only what the guide itself drives —
 * where the user is, and whether the camera it opened is really open.
 */
class OnboardingViewModel(
    private val cameraService: CameraService,
    private val setupStatus: SetupStatus,
    private val settingsDataStore: SettingsDataStore,
    private val streamingManager: StreamingManager,
) : ViewModel() {

    /** The pages this install walks (the local-network page only where it is enforced). */
    val pages: List<OnboardingPage> = CameraValidationPolicy.pages(setupStatus.env)

    private val _page = MutableStateFlow(0)

    /** The index into [pages] on screen. */
    val page: StateFlow<Int> = _page.asStateFlow()

    /** The checklist the ask pages read; null until the first probe pass lands. */
    val items: StateFlow<List<SetupItemState>?> = setupStatus.items

    private val _cameraValidation = MutableStateFlow<CameraValidation>(CameraValidation.Idle)

    /** The camera page's validation. */
    val cameraValidation: StateFlow<CameraValidation> = _cameraValidation.asStateFlow()

    private val _cameraRetry = MutableStateFlow(0)

    /** Bumped by [retryCamera]; the preview binding keys on it, so a retry re-opens the camera. */
    val cameraRetry: StateFlow<Int> = _cameraRetry.asStateFlow()

    /** Whether switching lenses is meaningful on this device (hidden only when enumerated as 1 lens). */
    val canSwitchCamera: StateFlow<Boolean> = cameraService.availableLenses
        .map { it.size != 1 }
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    private val _dashboardUrl = MutableStateFlow<String?>(null)

    /** The dashboard's address for the all-set page — null until a network address exists. */
    val dashboardUrl: StateFlow<String?> = _dashboardUrl.asStateFlow()

    /**
     * Whether the dashboard answers anyone on the network — no password and
     * no API token. The all-set page's security note rides on it.
     */
    val dashboardUnprotected: StateFlow<Boolean> = combine(
        settingsDataStore.authSettings,
        settingsDataStore.apiTokenEnabled,
    ) { auth, apiToken -> !auth.enabled && !apiToken }
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    /** The optional page's resume-on-boot switch — the settings store's value; the applier owns the boot receiver gate. */
    val resumeStreamsOnBoot: StateFlow<Boolean> = settingsDataStore.resumeStreamsOnBoot

    private var validationJob: Job? = null
    private var timeoutJob: Job? = null

    /** The live preview binding's token — the one [releaseCamera] honours. */
    private var activeBinding: Any? = null

    init {
        refreshDashboardUrl()
    }

    /**
     * One fresh pass, on entry, on every resume and after every dialog: the
     * probe snapshot, the camera validation's alignment with the live
     * grant, and the address line (the network may have come up under the
     * guide). [probes] comes per call — this model outlives configuration
     * changes and must never hold the Activity a rationale query needs.
     */
    fun refresh(probes: SetupProbes) {
        setupStatus.refresh(probes)
        val granted = probes.isGranted(SetupAccess.CAMERA)
        if (CameraValidationPolicy.shouldStart(_cameraValidation.value, granted)) {
            _cameraValidation.value = CameraValidation.Opening
        } else if (CameraValidationPolicy.shouldReset(_cameraValidation.value, granted)) {
            resetCameraValidation()
        }
        refreshDashboardUrl()
    }

    /** Refreshes the non-loopback dashboard URL from the streaming manager. */
    fun refreshDashboardUrl() {
        viewModelScope.launch {
            _dashboardUrl.value = withContext(Dispatchers.IO) {
                ConnectInfoPolicy.dashboardUrl(streamingManager.getConnectInfo().httpUrl)
                    ?.takeUnless(ConnectInfoPolicy::isLoopbackUrl)
            }
        }
    }

    /** The optional page's resume-on-boot toggle; the settings applier folds the new value into the boot receiver gate. */
    fun updateResumeStreamsOnBoot(enabled: Boolean) {
        viewModelScope.launch { settingsDataStore.saveResumeStreamsOnBoot(enabled) }
    }

    /** Ask on the user's tap only: record the ask, then hand the permission to the launcher. */
    fun request(access: SetupAccess, launch: (String) -> Unit) {
        setupStatus.markAsked(access)
        access.runtimePermission?.let(launch)
    }

    /** Advances one page; false on the last page — the caller finishes the guide. */
    fun nextPage(): Boolean {
        if (_page.value >= pages.lastIndex) return false
        _page.value += 1
        if (pages[_page.value] == OnboardingPage.ALL_SET) {
            refreshDashboardUrl()
        }
        return true
    }

    /** Back one page; false on the first — the caller's back leaves the guide. */
    fun previousPage(): Boolean {
        if (_page.value <= 0) return false
        _page.value -= 1
        return true
    }

    /**
     * Re-opens the camera after a failed or unconfirmed validation; the
     * preview binding re-runs on the new [cameraRetry] value.
     */
    fun retryCamera() {
        _cameraRetry.value += 1
    }

    /** Cycles through available lenses during live camera validation. */
    fun switchCamera() {
        cameraService.switchCamera()
    }

    /**
     * Binds a preview for validation — called when the camera page's
     * preview surface enters composition, and again on every [retryCamera].
     * The fold runs over the camera's two live facts under an open
     * timeout; [CameraValidation.Open] is kept across a page change, so a
     * return to the page re-binds without an "opening" flash. Returns the
     * binding's token for [releaseCamera].
     */
    @androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
    fun openCamera(previewView: PreviewView, lifecycleOwner: LifecycleOwner): Any {
        val token = Any()
        cancelValidationJobs()
        activeBinding = token
        if (_cameraValidation.value != CameraValidation.Open) {
            _cameraValidation.value = CameraValidation.Opening
        }
        timeoutJob = viewModelScope.launch {
            delay(CameraValidationPolicy.OPEN_TIMEOUT_MS)
            _cameraValidation.value = CameraValidationPolicy.onTimeout(_cameraValidation.value)
        }
        validationJob = viewModelScope.launch {
            val initialized = cameraService.initialize()
            if (initialized.isFailure) {
                _cameraValidation.value = CameraValidation.Failed
                return@launch
            }
            cameraService.setLifecycleOwner(lifecycleOwner)
            cameraService.startPreview(previewView)
            cameraService.cameraOpenObserved
                .combine(cameraService.cameraState) { open, state -> open to (state is CameraState.Error) }
                .collect { (open, error) ->
                    _cameraValidation.value = CameraValidationPolicy.onObserved(_cameraValidation.value, open, error)
                }
        }
        return token
    }

    /**
     * The preview surface left composition (a page change, a lost grant):
     * drop the preview demand. A stale release — the surface of a binding
     * a newer [openCamera] already replaced — is ignored, so a fast
     * leave-and-return can't cancel the live validation.
     */
    fun releaseCamera(token: Any) {
        if (token !== activeBinding) return
        activeBinding = null
        cancelValidationJobs()
        cameraService.stopPreview()
    }

    private fun resetCameraValidation() {
        cancelValidationJobs()
        activeBinding = null
        _cameraValidation.value = CameraValidation.Idle
        cameraService.stopPreview()
    }

    private fun cancelValidationJobs() {
        validationJob?.cancel()
        timeoutJob?.cancel()
        validationJob = null
        timeoutJob = null
    }

    class Factory(
        private val cameraService: CameraService,
        private val setupStatus: SetupStatus,
        private val settingsDataStore: SettingsDataStore,
        private val streamingManager: StreamingManager,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            OnboardingViewModel(cameraService, setupStatus, settingsDataStore, streamingManager) as T
    }
}
