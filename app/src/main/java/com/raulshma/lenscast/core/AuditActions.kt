package com.raulshma.lenscast.core

/**
 * The on-device audit action verbs, single-homed: every local UI action the
 * trail records names itself here (`local.<area>.<verb>`), so the trail's
 * vocabulary is one table — not free strings at call sites across packages.
 * Remote/API actions keep the router's `"$method $path"` form server-side;
 * these verbs are only for actions the phone's own user takes on-device.
 */
object AuditActions {
    const val EVENTS_CLEAR = "local.events.clear"
    const val EVENTS_DELETE = "local.events.delete"
    const val EVENTS_ACK = "local.events.ack"
    const val EVENTS_EXPORT = "local.events.export"
    const val AUDIT_CLEAR = "local.audit.clear"
    const val SETTINGS_SAVE = "local.settings.save"
    const val STREAM_START = "local.stream.start"
    const val STREAM_STOP = "local.stream.stop"
    const val RECORDING_START = "local.recording.start"
    const val RECORDING_STOP = "local.recording.stop"
    const val AUTOMATION_SAVE = "local.automation.save"
}
