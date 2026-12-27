package com.raulshma.lenscast

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.raulshma.lenscast.navigation.NavigationGraph
import com.raulshma.lenscast.onboarding.AndroidSetupProbes
import com.raulshma.lenscast.onboarding.OnboardingScreen
import com.raulshma.lenscast.ui.theme.LensCastTheme
import com.raulshma.lenscast.update.UpdateNotifier
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    // Deep-link destination events, collected by the NavigationGraph. Policy:
    // extraBufferCapacity 8 with DROP_OLDEST — a burst of intents arriving
    // before (or faster than) collection can never wedge `tryEmit` (the
    // old capacity-1 flow silently dropped a second event when the buffer
    // was full), and when the buffer does fill the oldest uncollected
    // destination is dropped first, so the freshest intent always wins.
    private val _navigationEvents = MutableSharedFlow<String>(
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val navigationEvents: SharedFlow<String> = _navigationEvents

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as AppGraph
        app.cameraService.setLifecycleOwner(this)

        // The setup checklist's first probe pass, before any composition
        // reads it: the rationale query needs this Activity, and a surface
        // must never render off a rationale-less snapshot (it would misread
        // a one-time decline as a permanent denial).
        app.setupStatus.refresh(AndroidSetupProbes(this, app.powerManager))

        lifecycle.addObserver(LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    // Retry a foreground promotion Android may have denied
                    // while the app was backgrounded BEFORE resuming the
                    // camera so any active session re-asserts its `camera`
                    // foreground service intent before the camera rebind runs.
                    app.ensureServerForeground()
                    app.cameraService.onActivityResume()
                    // The app is visible — the state every post-death camera
                    // recovery needs. Dismiss the FSI camera-resume prompt
                    // (blueprint P1 item 11): a manual visit is the recovery
                    // the prompt exists to reach, so its notification has no
                    // reason to outlive it.
                    runCatching { app.fsiResumeController.cancel() }
                    // Every resume re-probes the setup checklist: this is the
                    // refresh that covers a grant made in system Settings, a
                    // one-time grant that expired, and an auto-reset.
                    app.setupStatus.refresh(AndroidSetupProbes(this, app.powerManager))
                }
                Lifecycle.Event.ON_STOP -> app.cameraService.onActivityStop()
                else -> {}
            }
        })

        handleNavigationIntent(intent)

        setContent {
            // The persisted dynamic-color intent drives the theme directly —
            // reactive like every other store flow, no activity-scoped mirror.
            val dynamicTheming by app.settingsDataStore.dynamicThemingEnabled.collectAsState()
            // null while the gate's disk read is in flight: the themed
            // surface holds the frame, and nothing of the app composes.
            val onboardingPending by app.onboardingGate.pending.collectAsState()
            var viewerMode by remember { mutableStateOf<Boolean?>(null) }
            LaunchedEffect(app) { viewerMode = app.settingsDataStore.viewerModeFromDisk() }
            val scope = rememberCoroutineScope()
            val selectMode: (Boolean) -> Unit = { viewer ->
                scope.launch {
                    app.settingsDataStore.saveViewerMode(viewer)
                    viewerMode = viewer
                    if (onboardingPending == true) app.onboardingGate.complete()
                }
            }
            LensCastTheme(dynamicColor = dynamicTheming) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    when (onboardingPending) {
                        // The guide or the app — never both: the camera
                        // screen's own permission flow only starts once the
                        // user has made an informed choice here.
                        true -> OnboardingScreen(
                            onFinished = { app.onboardingGate.complete() },
                            onViewer = { selectMode(true) },
                        )
                        false -> viewerMode?.let { viewer ->
                            // A mode switch replaces the root, including its Back history.
                            key(viewer) { NavigationGraph(viewer, selectMode) }
                        }
                        else -> Unit
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNavigationIntent(intent)
    }

    private fun handleNavigationIntent(intent: Intent?) {
        intent?.getStringExtra(UpdateNotifier.EXTRA_NAVIGATE_TO)?.let { destination ->
            intent.removeExtra(UpdateNotifier.EXTRA_NAVIGATE_TO)
            _navigationEvents.tryEmit(destination)
        }
    }
}
