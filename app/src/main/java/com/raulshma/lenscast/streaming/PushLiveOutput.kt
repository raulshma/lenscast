package com.raulshma.lenscast.streaming

import android.util.Log
import kotlinx.coroutines.flow.StateFlow

/**
 * The one [LiveOutput] adapter for every push output (RTMP/SRT/WHIP): the
 * enabled gate with its readable refusal line, the already-live no-op true,
 * the deep [PushOutput] validation ladder's verdict mapped to the Boolean
 * contract, the stopped log, and the connected-phase roster count. The
 * [id]'s name reproduces the manager's old per-transport log lines exactly,
 * and the log tag stays the manager's, as those lines carried before.
 *
 * The enabled gate lives here — the one place a *refused* start is kept off
 * the status line: a disabled start answers false and leaves the status
 * untouched (`Idle`), never the deep module's own `Error` rejection (which
 * stays the race backstop inside [PushOutput.start] and publishes there).
 * The deep start still settles its transition epilogue (the encoded-hub
 * refresh for RTMP/SRT) inside the call.
 */
internal class PushLiveOutput(
    override val id: OutputId,
    private val core: PushOutput<*, *, *, *>,
) : LiveOutput {

    override val activeState: StateFlow<Boolean> get() = core.activeState

    override fun isEnabled(): Boolean = core.isEnabled()

    override fun setEnabled(on: Boolean): Boolean = core.setEnabled(on)

    override fun isActive(): Boolean = core.isActive()

    override fun start(): Boolean {
        if (!core.isEnabled()) {
            Log.w(TAG, "Cannot start ${id.name} push: ${id.name} is disabled")
            return false
        }
        if (core.isActive()) return true
        val started = core.start() is PushOutput.StartResult.Started
        if (started) Log.d(TAG, "${id.name} push started")
        return started
    }

    override fun stop() {
        if (core.isActive()) {
            core.stop()
            Log.d(TAG, "${id.name} push stopped")
        }
    }

    /** The roster's push lane: the single session counts only while connected. */
    override fun connectedCount(): Int = if (core.phase() == PushPhase.Connected) 1 else 0

    private companion object {
        private const val TAG = "StreamingManager"
    }
}
