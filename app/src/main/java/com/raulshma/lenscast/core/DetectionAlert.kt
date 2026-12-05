package com.raulshma.lenscast.core

import com.squareup.moshi.JsonClass

/**
 * The detection-event vocabulary every producer and sink shares: detectors
 * raise one of these, and every consumer (webhook, MQTT, local notification,
 * event log) switches on it instead of re-matching wire strings. [wireName]
 * is the JSON/topic spelling, the one form that crosses a process boundary.
 */
enum class EventKind(val wireName: String) {
    MOTION("motion"),
    SOUND("sound"),
    TAMPER("tamper"),

    /**
     * The dashboard's "send test alert" pseudo-kind: dispatched through the
     * alert sinks (webhook, MQTT, local notification) to verify an
     * integration end to end, but never recorded to the event log and never
     * armed against the schedule, the ML gate, the deterrence automation, or
     * quiet hours — the test exists to prove the sinks fire, so it posts
     * even inside a quiet window.
     */
    TEST("test");

    companion object {
        private val byWireName: Map<String, EventKind> = entries.associateBy { it.wireName }

        /**
         * The tolerant wire-name decode (the event feed's `?type=` filter):
         * a null, blank, or unknown name yields null, a valid wire name
         * decodes — [parseWireNameOrNull]'s convention.
         */
        fun fromWireNameOrNull(name: String?): EventKind? =
            parseWireNameOrNull(name, byWireName)
    }
}

/**
 * One detection event as every alert sink receives it — webhook, MQTT, and
 * the local notification all consume this shape instead of carrying private
 * twins. [value] is the detector's own metric for the event: for motion, the
 * episode's peak — the most-changed cell's distance from the scene, in luma,
 * at the sample that opened it; the sound RMS percent; or the battery
 * percent for a tamper event (the metric the tamper monitor has at hand).
 * [timestampMs] is the
 * event moment, stamped once by the coordinator — every sink (and the
 * persisted log) reads it, so webhook and MQTT bodies carry the identical
 * timestamp instead of each re-reading a clock at queue time.
 */
@JsonClass(generateAdapter = true)
data class DetectionAlert(
    val kind: EventKind,
    val value: Double,
    val zones: List<String> = emptyList(),
    /**
     * ML class labels (person, dog, car...) attached by the object-detection
     * gate; empty when the gate is off, unavailable, or the event never went
     * through it.
     */
    val labels: List<String> = emptyList(),
    val batteryPercent: Int? = null,
    val snapshotJpegBase64: String? = null,
    val timestampMs: Long,
    /**
     * Motion diagnostics a motion event carries at dispatch: the changed cells
     * and the luma threshold the detector judged the triggering episode by,
     * how the ML gate ruled (`passed`, `no_verdict`, or `off`) and why, and
     * the score each label was seen at. Null on the other kinds and on
     * callers that predate them.
     */
    val changedCells: Int? = null,
    val threshold: Float? = null,
    val gateOutcome: String? = null,
    val gateReason: String? = null,
    val labelScores: Map<String, Float>? = null,
)

/**
 * The outbound JSON body both remote sinks (webhook and MQTT event topic)
 * publish: one wire shape, serialized through App Json, so an NVR or
 * automation consuming either channel sees identical field names.
 */
@JsonClass(generateAdapter = true)
data class DetectionEventWire(
    val type: String,
    val value: Double,
    val timestampMs: Long,
    val source: String,
    val zones: List<String>,
    /** ML class labels from the object-detection gate; always present (`[]` like [zones]). */
    val labels: List<String>,
    val batteryPercent: Int?,
    val snapshotJpeg: String?,
    /**
     * The dashboard deep link for the event (`#/gallery/<clipMediaId>` once a
     * clip is linked, else `#/events` — see
     * [com.raulshma.lenscast.capture.model.DetectionEventDeepLink]). Null
     * never serializes, so payloads from callers that do not pass one keep
     * the historical shape exactly.
     */
    val url: String? = null,
    /**
     * The motion diagnostics of [DetectionAlert], same rule: null never
     * serializes, so a payload without them keeps its shape exactly.
     */
    val changedCells: Int? = null,
    val threshold: Float? = null,
    val gateOutcome: String? = null,
    val gateReason: String? = null,
    val labelScores: Map<String, Float>? = null,
) {
    companion object {
        /** The `source` stamp every event carries. */
        const val SOURCE = "lenscast"

        private val adapter by lazy { AppJson.moshi.adapter(DetectionEventWire::class.java) }

        /** The alert→wire field mapping both sinks share. */
        fun of(alert: DetectionAlert, deepLink: String? = null): DetectionEventWire =
            DetectionEventWire(
                type = alert.kind.wireName,
                value = alert.value,
                timestampMs = alert.timestampMs,
                source = SOURCE,
                zones = alert.zones,
                labels = alert.labels,
                batteryPercent = alert.batteryPercent,
                snapshotJpeg = alert.snapshotJpegBase64,
                url = deepLink,
                changedCells = alert.changedCells,
                threshold = alert.threshold,
                gateOutcome = alert.gateOutcome,
                gateReason = alert.gateReason,
                // No label, no scores: an empty map is left off the wire like a
                // null, so the key is never an empty object.
                labelScores = alert.labelScores?.takeIf { it.isNotEmpty() },
            )

        /**
         * The encoded body for [of]. Serialized through the one Moshi
         * instance: locale-independent number formatting and real string
         * escaping — hand-concatenation emitted invalid JSON under
         * comma-decimal locales.
         */
        fun encode(alert: DetectionAlert, deepLink: String? = null): ByteArray =
            adapter.toJson(of(alert, deepLink)).toByteArray(Charsets.UTF_8)
    }
}
