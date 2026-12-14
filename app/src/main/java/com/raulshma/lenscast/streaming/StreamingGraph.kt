package com.raulshma.lenscast.streaming

import android.content.Context
import com.raulshma.lenscast.AppGraph
import com.raulshma.lenscast.camera.model.CameraState
import com.raulshma.lenscast.capture.ContinuousRecordingController
import com.raulshma.lenscast.core.TlsCertManager
import com.raulshma.lenscast.data.SettingsDataStore
import kotlinx.coroutines.flow.StateFlow

/**
 * The five app-graph facts [StreamingManager] resolves: the settings store,
 * the camera HAL's published state, the charging bit, the TLS identity, and
 * the continuous-recording controller. Constructor-injected (defaulting to
 * [AppGraphStreamingGraph]) so the manager no longer names `AppGraph` at its
 * six former cast sites — finishing what the `webApiStackFactory` parameter
 * started. One adapter exists today, so this is a hypothetical seam; its
 * value is locality: the graph reach lives in this one file.
 */
internal interface StreamingGraph {
    val settingsDataStore: SettingsDataStore
    val cameraState: StateFlow<CameraState>
    fun isChargingNow(): Boolean
    fun tlsIdentity(ips: List<String>): TlsCertManager.Identity
    val continuousRecording: ContinuousRecordingController
}

/**
 * The production [StreamingGraph]: the single `as AppGraph` cast, held
 * behind a lazy so every fact still resolves at its first use exactly as
 * the old cast sites resolved theirs (the manager is built lazily at the
 * composition root; the adapter itself constructs nothing eagerly).
 */
internal class AppGraphStreamingGraph(context: Context) : StreamingGraph {

    private val app: AppGraph by lazy { context.applicationContext as AppGraph }

    override val settingsDataStore: SettingsDataStore get() = app.settingsDataStore

    override val cameraState: StateFlow<CameraState> get() = app.cameraService.cameraState

    override fun isChargingNow(): Boolean = app.powerManager.isChargingNow()

    override fun tlsIdentity(ips: List<String>): TlsCertManager.Identity =
        app.tlsCertManager.identity(ips)

    override val continuousRecording: ContinuousRecordingController by lazy {
        ContinuousRecordingController(
            settingsDataStore = app.settingsDataStore,
            recordingController = app.recordingController,
        )
    }
}
