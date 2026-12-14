package com.raulshma.lenscast.core

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * The keep-awake setting's runtime arm: while the setting is on, the device
 * CPU stays awake for the process's whole life — the security-phone posture,
 * where a mounted phone must not go dark because the screen locked — and
 * the hold drops the moment the setting turns off. Process death is the
 * other release guarantee: quitting is an explicit act ([MainApplication]
 * quits through an exit ladder), so the hold never has to guess whether the
 * app is still in use.
 *
 * [start] takes the setting's placeholder-free flow — the settings store's
 * `live` view of the descriptor, whose first value is the persisted one
 * because it suspends until the disk read lands. So the hold's first act is
 * already the truth: a user who turned the setting off never gets one tick
 * of it. There is nothing to seed from a separate disk read and nothing to
 * confirm against one — the body is a diff against what the controller is
 * holding, and that is the whole machine.
 */
class KeepAwakeController(
    private val powerManager: PowerManager,
    private val scope: CoroutineScope,
) {
    private var holding = false
    private var job: Job? = null

    fun start(keepAwakeEnabled: Flow<Boolean>) {
        if (job != null) return
        job = scope.launch {
            keepAwakeEnabled.collect { enabled ->
                if (enabled == holding) return@collect
                holding = enabled
                if (enabled) {
                    Log.d(TAG, "Keep-awake enabled: holding")
                    powerManager.acquireKeepAwake()
                } else {
                    Log.d(TAG, "Keep-awake disabled: releasing")
                    powerManager.releaseKeepAwake()
                }
            }
        }
    }

    companion object {
        private const val TAG = "KeepAwakeController"
    }
}
