package com.raulshma.lenscast.streaming

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The typed foreground promotion the runtime host currently holds, as one
 * process-level truth: [mode] is which promotion landed last, [includeAudio]
 * whether the MICROPHONE type rode along (already gated on the permission, so
 * it names what the platform actually granted rather than what was asked for).
 */
data class ForegroundStanding(
    val mode: ForegroundMode,
    val includeAudio: Boolean,
) {
    /**
     * Whether a while-in-use CAMERA standing is live. [ForegroundMode.Streaming]
     * and [ForegroundMode.Surveillance] are the two camera-typed promotions;
     * [ForegroundMode.ServerOnly] is CONNECTED_DEVICE and carries no while-in-use
     * grant.
     */
    val cameraTyped: Boolean
        get() = mode == ForegroundMode.Streaming || mode == ForegroundMode.Surveillance

    companion object {
        /** Nothing typed is held — the service is down or has never promoted. */
        val None = ForegroundStanding(ForegroundMode.None, includeAudio = false)
    }
}

/**
 * The process's typed foreground standing, published by the runtime host and
 * read by whoever needs to know whether a while-in-use grant is already held.
 *
 * This is process state, not object state, because the platform grants the
 * standing to the UID: [StreamingService] is instantiated by the OS and owns no
 * reference the app-scoped recording path could hold, so the promotion it lands
 * is only observable through a shared holder. The single writer is
 * [StreamingService] — it records exactly what [StreamingService.promote] landed
 * and clears it in `onDestroy`, the same funnel that removes the notification,
 * so the two can never disagree about whether a grant is live.
 *
 * The reader that matters is the recording path: on stock Android a while-in-use
 * `startForeground` is refused for a *newly started* service while the app is in
 * the background (`allowWiu` is denied on the service start), but an
 * already-foreground service may be re-typed freely — measured on Android 17 /
 * SDK 37. So a recording may only begin by promoting its own service while the
 * host already holds camera standing; otherwise it has to run inside the host's
 * promotion instead.
 */
object RuntimeForegroundStanding {

    private val _standing = MutableStateFlow(ForegroundStanding.None)

    /** The host's current typed standing; [ForegroundStanding.None] when it holds none. */
    val standing: StateFlow<ForegroundStanding> = _standing.asStateFlow()

    /** Whether a while-in-use CAMERA grant is live right now. */
    val holdsCameraTypedForeground: Boolean
        get() = _standing.value.cameraTyped

    /**
     * Record the standing a promotion landed. Only [StreamingService] calls
     * this, and only after the typed `startForeground` returned without
     * throwing — a refused promotion leaves the previous standing in place,
     * which is exactly what the platform does.
     */
    fun record(standing: ForegroundStanding) {
        _standing.value = standing
    }
}
