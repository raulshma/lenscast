package com.raulshma.lenscast.capture

import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.core.MediaCrypto
import com.raulshma.lenscast.data.CaptureHistoryStore
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.streaming.StreamingManager

/**
 * The application as [RecordingService] sees it: the app-scoped
 * collaborators one recording reads, and nothing wider. The service resolves
 * this off its application context — never the full
 * [com.raulshma.lenscast.AppGraph] — for the same reason the runtime service
 * reads [com.raulshma.lenscast.core.ReliabilityRelay]: what a start depends
 * on is spelled here, and a Robolectric application can implement the
 * interface to drive the service for real (issue #30's regression is exactly
 * that: a start Android refuses must give back only the holds it took).
 *
 * The host is MainApplication, whose lazy graph `val`s already satisfy every
 * member.
 */
interface RecordingHost {
    /** The camera seam: the keep-alive and exclusive-session brackets, and the recording bind. */
    val cameraService: CameraService

    /** The audio-exclusivity lever (`setRecordingAudioCaptureActive`): a recording owns the mic while it runs. */
    val streamingManager: StreamingManager

    /** Read for media encryption — the write seam picks MediaStore or the encrypted temp file. */
    val settingsDataStore: SettingsDataStore

    /** The at-rest key source, read only on the encrypted write path. */
    val mediaKeyProvider: MediaCrypto.KeyProvider

    /** The finalized clip's history entry lands here. */
    val captureHistoryStore: CaptureHistoryStore

    /** Every transition is reported here; the service owns no public state of its own. */
    val recordingController: RecordingController
}
