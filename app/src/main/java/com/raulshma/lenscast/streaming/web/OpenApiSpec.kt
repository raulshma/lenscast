package com.raulshma.lenscast.streaming.web

/**
 * The OpenAPI 3.1 document behind GET /api/openapi.json — hand-assembled
 * (no codegen dependency), kept honest from both sides by
 * [OpenApiSpecParityTest]:
 *
 *  - every [ApiRouter.ROUTE_TABLE] entry must appear in the document, and
 *    every document path must be a route the router registers;
 *  - the table itself is cross-checked against the router source and the
 *    live dispatch (a stub-router probe), so a route added without a table
 *    entry — or a table entry without a `when` branch — fails the test;
 *  - every schema pinned with `x-fixture` (the contract fixtures in
 *    web/contract/) must name exactly the fixture's fields: the fixture's
 *    key set and the schema's `properties` must be equal in both directions
 *    (`nullable`-marked properties may stay undemonstrated — Moshi omits
 *    the null on the wire), and the schema's `required` fields must be
 *    present in the fixture.
 *
 * The DTO-backed schemas' property sets are not hand-listed:
 * [OpenApiDtoSchemaMapper] walks the defaults instances' wire JSON (the same
 * value trees `DtoContractFixtureTest` pins the fixtures with) and emits
 * type, default, derivable bounds, enum domain and item schemas — so a DTO
 * field reaches the spec when it reaches the wire, and one that strays
 * (a list field without a mapped item schema, a default outside its own
 * bounds or enum) fails document construction loudly. What stays
 * hand-written: the `description` strings (merged over the generated
 * entries; hand text wins), the `required` cores, and every non-DTO schema.
 * The zone schemas are generated from maximal instances instead (their DTO
 * defaults omit the nullable `polygons` key) and are `x-fixture`-pinned to
 * the settings fixture's zone elements like every other DTO schema.
 * Schemas describe the wire surface at the level the contract fixtures pin
 * (field names + the required core), not every nullable nuance — the
 * fixtures remain the exact shape source; this document is the
 * machine-readable map of it.
 */
object OpenApiSpec {

    /** The document, built once. Values are only String/Boolean/Int/Double/List/Map. */
    val document: Map<String, Any?> by lazy { build() }

    private val jsonAdapter by lazy {
        com.raulshma.lenscast.core.AppJson.moshi.adapter<Map<String, Any?>>(
            com.squareup.moshi.Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java),
        )
    }

    /** The serialized document served by the router. */
    fun json(): String = jsonAdapter.toJson(document)

    /** Every spec path the document declares (the parity test's right side). */
    fun paths(): Map<String, Map<String, Any?>> =
        @Suppress("UNCHECKED_CAST")
        (document["paths"] as Map<String, Map<String, Any?>>)

    /** The `components/schemas` block (the fixture-sanity test's source). */
    fun schemas(): Map<String, Map<String, Any?>> =
        @Suppress("UNCHECKED_CAST")
        (document["components"] as Map<String, Any?>)["schemas"] as Map<String, Map<String, Any?>>

    // ── builder helpers ──

    private fun ref(name: String): Map<String, Any?> = mapOf("\$ref" to "#/components/schemas/$name")

    /** A 200 JSON response carrying a schema reference. */
    private fun ok(schema: String?): Map<String, Any?> = mapOf(
        "description" to "The handler answer: HTTP 200 with the outcome encoded in the payload " +
            "(`{\"success\":false,\"error\":\"…\"}` on handler failure — non-200 is reserved for routing)",
        "content" to (schema?.let { mapOf("application/json" to mapOf("schema" to ref(it))) } ?: mapOf<String, Any?>()),
    )

    private fun operation(
        tags: List<String>,
        summary: String,
        responses: Map<String, Any?>,
        parameters: List<Map<String, Any?>> = emptyList(),
        requestBody: Map<String, Any?>? = null,
        security: List<Map<String, Any?>>? = null,
    ): Map<String, Any?> = buildMap {
        put("tags", tags)
        put("summary", summary)
        put("security", security ?: listOf(mapOf("sessionCookie" to emptyList<String>()), mapOf("bearerToken" to emptyList<String>())))
        if (parameters.isNotEmpty()) put("parameters", parameters)
        requestBody?.let { put("requestBody", it) }
        put("responses", responses)
    }

    private fun queryParam(name: String, description: String, schema: Map<String, Any?>): Map<String, Any?> = mapOf(
        "name" to name,
        "in" to "query",
        "required" to false,
        "description" to description,
        "schema" to schema,
    )

    private fun pathParam(name: String, description: String): Map<String, Any?> = mapOf(
        "name" to name,
        "in" to "path",
        "required" to true,
        "description" to description,
        "schema" to mapOf("type" to "string"),
    )

    private fun jsonBody(schema: String, description: String? = null): Map<String, Any?> =
        mapOf(
            "required" to true,
            "description" to description,
            "content" to mapOf("application/json" to mapOf("schema" to ref(schema))),
        ).filterValues { it != null }

    /** A named object schema with properties, required core, and optional fixture pin. */
    private fun schema(
        vararg properties: Pair<String, Map<String, Any?>>,
        required: List<String> = emptyList(),
        fixture: String? = null,
        description: String? = null,
    ): Map<String, Any?> = buildMap {
        description?.let { put("description", it) }
        put("type", "object")
        put("properties", properties.toMap())
        if (required.isNotEmpty()) put("required", required)
        fixture?.let { put("x-fixture", it) }
    }

    /**
     * The same, for an already-assembled property map — the generated DTO
     * sets from [OpenApiDtoSchemaMapper].
     */
    private fun schema(
        properties: Map<String, Map<String, Any?>>,
        required: List<String> = emptyList(),
        fixture: String? = null,
        description: String? = null,
    ): Map<String, Any?> = buildMap {
        description?.let { put("description", it) }
        put("type", "object")
        put("properties", properties)
        if (required.isNotEmpty()) put("required", required)
        fixture?.let { put("x-fixture", it) }
    }

    /**
     * Merges a generated property set with the hand-written descriptions:
     * the lookup is by property name and the hand string wins — everything
     * else about the entry stays generated. A description naming a property
     * the DTO tree no longer carries fails here rather than documenting a
     * ghost.
     */
    private fun describedProperties(
        generated: Map<String, Map<String, Any?>>,
        descriptions: Map<String, String>,
    ): Map<String, Map<String, Any?>> {
        val ghosts = descriptions.keys.filterNot { it in generated }
        require(ghosts.isEmpty()) {
            "Hand descriptions name properties the generated set does not carry: $ghosts"
        }
        return generated.mapValues { (name, entry) ->
            val description = descriptions[name] ?: return@mapValues entry
            entry + mapOf("description" to description)
        }
    }

    /**
     * The hand-written property descriptions for the generated streaming
     * settings set, keyed by property name (hand text wins over generation —
     * type, default, bounds, enum and items all stay generated).
     */
    private val streamingPropertyDescriptions: Map<String, String> = mapOf(
        "rtspTlsEnabled" to "The RTSP listener's own TLS setting (rtsps://), independent of httpsEnabled",
        "rtspResolution" to "`480p` | `720p` | `720p43` | `1080p` | `1080p43`",
        "rtspVideoCodec" to "`h264` | `h265`",
        "rtmpUrl" to "Write-only: responses are blank",
        "whipToken" to "Write-only: responses are blank",
        "srtUrl" to "Write-only: responses are blank",
        "mqttPassword" to "Write-only: responses are blank",
        "keepAwakeEnabled" to "Keep the CPU awake for the process's whole life (the security-phone posture); released on quit",
        "motionZones" to "Detection areas as main zones of disconnected sub-region polygons in normalized picture space (0..1, top-left origin); empty = the whole frame detects",
        "motionPreRollSeconds" to "Seconds buffered in memory before a motion/sound event triggers (0 = off, uses the stream encoder)",
        "fsiCameraResumeEnabled" to "Opt-in, default off: after a process death or reboot lands the app back in the server-only state, post a full-screen-intent prompt (content-tap heads-up when the FSI permission is revoked) that restarts the journal-recorded outputs while visible — the only unattended camera restore; lights the screen by design",
        "photoResolution" to "`MAX` (full standard sensor resolution) | `MATCH_STREAM` (bounded to the video resolution tier)",
        "photoAspectRatio" to "`R16_9` | `R4_3`",
        "photoJpegQuality" to "Still photo JPEG encoder quality (60–100)",
        "photoMaximizeQuality" to "Prioritize still image quality over capture latency",
        "rawCaptureEnabled" to "Capture DNG RAW alongside JPEG when supported by the bound camera",
    )

    private fun stringSchema(description: String? = null): Map<String, Any?> =
        mapOf("type" to "string").let { if (description != null) it + mapOf("description" to description) else it }

    private fun intSchema(description: String? = null): Map<String, Any?> =
        mapOf("type" to "integer").let { if (description != null) it + mapOf("description" to description) else it }

    private fun boolSchema(description: String? = null): Map<String, Any?> =
        mapOf("type" to "boolean").let { if (description != null) it + mapOf("description" to description) else it }

    private fun arrayOf(refOrType: Map<String, Any?>): Map<String, Any?> = mapOf("type" to "array", "items" to refOrType)

    // ── the document ──

    private fun build(): Map<String, Any?> {
        // path → method → operation, assembled from per-path blocks.
        val paths = LinkedHashMap<String, Map<String, Any?>>()

        fun path(specPath: String, vararg operations: Pair<String, Map<String, Any?>>) {
            paths[specPath] = operations.toMap()
        }

        // ── settings ──
        path(
            "/api/settings",
            "get" to operation(
                listOf("settings"),
                "Read the full settings document",
                mapOf("200" to ok("SettingsResponseDto")),
            ),
            "put" to operation(
                listOf("settings"),
                "Save settings (fields present in a section apply; omitted fields keep their stored values)",
                mapOf("200" to ok("SuccessResponse")),
                requestBody = jsonBody("SettingsUpdateRequestDto"),
            ),
            "post" to operation(
                listOf("settings"),
                "Save settings (alias of PUT)",
                mapOf("200" to ok("SuccessResponse")),
                requestBody = jsonBody("SettingsUpdateRequestDto"),
            ),
        )
        path(
            "/api/settings/export",
            "get" to operation(
                listOf("settings"),
                "Download the versioned settings export envelope",
                mapOf("200" to ok("SettingsExportDto")),
            ),
        )
        path(
            "/api/settings/import",
            "post" to operation(
                listOf("settings"),
                "Import a settings export envelope (or a bare settings document)",
                mapOf("200" to ok("SuccessResponse")),
                requestBody = jsonBody("SettingsExportDto"),
            ),
        )
        path(
            "/api/settings/ml-model/download",
            "post" to operation(
                listOf("settings"),
                "Request the on-demand object-detection model download (idempotent)",
                mapOf("200" to ok("SuccessResponse")),
            ),
        )
        path(
            "/api/settings/audio-model/download",
            "post" to operation(
                listOf("settings"),
                "Request the on-demand sound-classification (YAMNet) model download (idempotent)",
                mapOf("200" to ok("SuccessResponse")),
            ),
        )

        // ── automation ──
        path(
            "/api/automation",
            "get" to operation(
                listOf("automation"),
                "The automation state: the master toggle, the configured rules, and the read-only catalogs (actions, triggers, conditions)",
                mapOf("200" to ok("AutomationStateDto")),
            ),
            "put" to operation(
                listOf("automation"),
                "Save the master toggle and the rule list (catalog is read-only; rules sanitize through the schedule policy)",
                mapOf("200" to ok("AutomationStateDto")),
                requestBody = jsonBody("AutomationUpdateRequestDto"),
            ),
            "post" to operation(
                listOf("automation"),
                "Save the automation state (alias of PUT)",
                mapOf("200" to ok("AutomationStateDto")),
                requestBody = jsonBody("AutomationUpdateRequestDto"),
            ),
        )

        // ── web UI layout ──
        path(
            "/api/ui/layout",
            "get" to operation(
                listOf("ui"),
                "Read the persisted inspector column, ordered sections, and custom presets",
                mapOf("200" to ok("WebUiLayoutDto")),
            ),
            "put" to operation(
                listOf("ui"),
                "Save the sanitized inspector layout (administrator session only)",
                mapOf("200" to ok("WebUiLayoutDto")),
                requestBody = jsonBody("WebUiLayoutDto"),
                security = listOf(mapOf("sessionCookie" to emptyList<String>())),
            ),
            "delete" to operation(
                listOf("ui"),
                "Restore and return the default inspector layout (administrator session only)",
                mapOf("200" to ok("WebUiLayoutDto")),
                security = listOf(mapOf("sessionCookie" to emptyList<String>())),
            ),
        )

        // ── status / system ──
        path(
            "/api/status",
            "get" to operation(
                listOf("status"),
                "The live device snapshot (streaming, thermal, battery, camera, watchdog, network)",
                mapOf("200" to ok("StatusResponseDto")),
            ),
        )
        path(
            "/api/system",
            "get" to operation(
                listOf("system"),
                "The read-only triage snapshot (build, device, uptimes, battery and storage facts)",
                mapOf("200" to ok("SystemInfoResponseDto")),
            ),
        )
        path(
            "/api/system/restart",
            "post" to operation(
                listOf("system"),
                "Restart the app: pre-check the exact-alarm grant (typed refusal without quitting when " +
                    "ungranted), schedule the relaunch, run the quit teardown, answer OK. `?mode=soft` " +
                    "launches the in-process soft-restart ladder instead (server stop → camera rebind → " +
                    "re-arm of the persisted-enabled outputs, no process death — the camera-preserving " +
                    "tier); absent or `process` keeps the deep restart. The soft answer acknowledges " +
                    "the request (`mode:\"soft\"`) before the ladder runs — its stop step tears down " +
                    "the listener socket the request rode on, so the ladder is awaited off the " +
                    "request thread; the acknowledgment is the device's last word — a ladder failure " +
                    "surfaces through the dashboard's poll fallback, not this answer",
                mapOf("200" to ok("SystemRestartResponse")),
                parameters = listOf(
                    queryParam(
                        "mode",
                        "`soft` = the in-process soft-restart ladder (no process death); absent or " +
                            "`process` = the deep quit-and-relaunch restart",
                        mapOf("type" to "string"),
                    ),
                ),
            ),
        )
        path(
            "/api/system/reset-camera",
            "post" to operation(
                listOf("system"),
                "Reset the camera subsystem: one bounded rebind through the CameraErrorPolicy budget " +
                    "(the same lever the error observer spends) — the server NEVER stops. The verdict " +
                    "field tells the dashboard whether the lever fired (REBIND), the taxonomy says " +
                    "reboot the phone (REBOOT_REQUIRED), the camera is gone (WAIT_CAMERA_ADDED), or " +
                    "the budget is spent (CAMERAX_HANDLES)",
                mapOf("200" to ok("CameraResetResponse")),
            ),
        )

        // ── camera ──
        path(
            "/api/camera/lenses",
            "get" to operation(
                listOf("camera"),
                "List the device's lenses and the selected one",
                mapOf("200" to ok("LensesResponseDto")),
            ),
        )
        path(
            "/api/camera/lens",
            "post" to operation(
                listOf("camera"),
                "Select a lens by index",
                mapOf("200" to ok("SuccessResponse")),
                requestBody = jsonBody("LensSelectRequest"),
            ),
        )
        path(
            "/api/camera/focus",
            "post" to operation(
                listOf("camera"),
                "Tap to focus at normalized coordinates",
                mapOf("200" to ok("SuccessResponse")),
                requestBody = jsonBody("TapFocusRequest"),
            ),
        )
        path(
            "/api/camera/zoom",
            "post" to operation(
                listOf("camera"),
                "Set the zoom ratio",
                mapOf("200" to ok("SuccessResponse")),
                requestBody = jsonBody("ZoomRequest"),
            ),
        )
        path(
            "/api/camera/torch",
            "post" to operation(
                listOf("camera"),
                "Set the torch state (explicit body required)",
                mapOf("200" to ok("SuccessResponse")),
                requestBody = jsonBody("TorchRequest"),
            ),
        )

        // ── stream ──
        path(
            "/api/stream/clients",
            "get" to operation(
                listOf("stream"),
                "List connected clients on every lane (MJPEG ids, RTSP sessions, WHEP/H264/HLS counts, push connected-phase)",
                mapOf("200" to ok("StreamClientsResponseDto")),
            ),
        )
        path(
            "/api/stream/clients/{clientId}",
            "delete" to operation(
                listOf("stream"),
                "Kick one connected client by id",
                mapOf("200" to ok("StreamActionResponse")),
                parameters = listOf(pathParam("clientId", "The client id (`mjpeg_*` or an RTSP session id)")),
            ),
        )
        for ((routePath, summary) in listOf(
            "/api/stream/start" to "Start the enabled outputs (web + RTSP)",
            "/api/stream/resume" to "Resume the enabled outputs (alias of /api/stream/start)",
            "/api/stream/stop" to "Stop the live outputs and the session",
            "/api/stream/web/start" to "Start the web (MJPEG/HLS) output",
            "/api/stream/web/stop" to "Stop the web output",
            "/api/stream/rtsp/start" to "Start the RTSP output",
            "/api/stream/rtsp/stop" to "Stop the RTSP output",
            "/api/stream/rtmp/start" to "Start the RTMP push output",
            "/api/stream/rtmp/stop" to "Stop the RTMP push output",
            "/api/stream/whip/start" to "Start the WHIP push output",
            "/api/stream/whip/stop" to "Stop the WHIP push output",
            "/api/stream/srt/start" to "Start the SRT push output",
            "/api/stream/srt/stop" to "Stop the SRT push output",
        )) {
            path(
                routePath,
                "post" to operation(
                    listOf("stream"),
                    summary,
                    mapOf("200" to ok("StreamActionResponse")),
                ),
            )
        }

        // ── capture / recording ──
        path(
            "/api/capture",
            "post" to operation(
                listOf("capture"),
                "Capture one photo to the gallery",
                mapOf("200" to ok("CaptureResponse")),
            ),
        )
        path(
            "/api/capture/interval/status",
            "get" to operation(
                listOf("capture"),
                "The interval-capture series' status",
                mapOf("200" to ok("IntervalCaptureStatusDto")),
            ),
        )
        path(
            "/api/capture/interval/start",
            "post" to operation(
                listOf("capture"),
                "Start an interval-capture series",
                mapOf("200" to ok("SuccessResponse")),
                requestBody = jsonBody("IntervalCaptureConfig"),
            ),
        )
        path(
            "/api/capture/interval/stop",
            "post" to operation(
                listOf("capture"),
                "Stop the running interval-capture series",
                mapOf("200" to ok("SuccessResponse")),
            ),
        )
        path(
            "/api/recording/status",
            "get" to operation(
                listOf("recording"),
                "The recording state (live, elapsed, scheduled)",
                mapOf("200" to ok("RecordingStatusDto")),
            ),
        )
        path(
            "/api/recording/start",
            "post" to operation(
                listOf("recording"),
                "Start (or schedule) a recording. A start over a live, draining, or already-starting " +
                    "recording is refused — the device would have dropped it — with `success:false` and " +
                    "a typed `reason` instead of a success that described no recording",
                mapOf("200" to ok("RecordingStartResponse")),
                requestBody = jsonBody("RecordingConfig"),
            ),
        )
        path(
            "/api/recording/stop",
            "post" to operation(
                listOf("recording"),
                "Stop the live recording",
                mapOf("200" to ok("SuccessResponse")),
            ),
        )
        path(
            "/api/recording/cancel-schedule",
            "post" to operation(
                listOf("recording"),
                "Cancel a pending scheduled start without touching a live recording",
                mapOf("200" to ok("SuccessResponse")),
            ),
        )
        path(
            "/api/recordings/sessions",
            "get" to operation(
                listOf("recording"),
                "The NVR day timeline: the requested local day's recordings as sessions",
                mapOf("200" to ok("RecordingSessionsResponseDto")),
                parameters = listOf(queryParam("day", "Local calendar day, `YYYY-MM-DD`; absent means today", mapOf("type" to "string", "pattern" to "^\\d{4}-\\d{2}-\\d{2}$"))),
            ),
        )

        // ── gallery / media ──
        path(
            "/api/gallery",
            "get" to operation(
                listOf("gallery"),
                "The paginated media gallery",
                mapOf("200" to ok("GalleryResponseDto")),
                parameters = listOf(
                    queryParam("type", "`PHOTO` or `VIDEO`", mapOf("type" to "string")),
                    queryParam("page", "Zero-based page", mapOf("type" to "integer")),
                    queryParam("pageSize", "Items per page", mapOf("type" to "integer")),
                    queryParam("q", "File-name substring filter", mapOf("type" to "string")),
                ),
            ),
        )
        path(
            "/api/media/{mediaId}",
            "delete" to operation(
                listOf("gallery"),
                "Delete one media item (and its store row)",
                mapOf("200" to ok("SuccessResponse")),
                parameters = listOf(pathParam("mediaId", "The media id (the gallery item id)")),
            ),
        )
        path(
            "/api/media/batch-delete",
            "post" to operation(
                listOf("gallery"),
                "Delete many media items",
                mapOf("200" to ok("BatchDeleteResponse")),
                requestBody = jsonBody("BatchDeleteRequest"),
            ),
        )

        // ── detection ──
        path(
            "/api/detection/events",
            "get" to operation(
                listOf("detection"),
                "The persisted detection-event feed (newest first)",
                mapOf("200" to ok("DetectionEventsResponseDto")),
                parameters = listOf(
                    queryParam("limit", "Page size (clamped 1..200, default 50)", mapOf("type" to "integer")),
                    queryParam("type", "`motion` | `sound` | `tamper`", mapOf("type" to "string")),
                    queryParam("day", "Local calendar day filter, `YYYY-MM-DD`", mapOf("type" to "string", "pattern" to "^\\d{4}-\\d{2}-\\d{2}$")),
                ),
            ),
            "delete" to operation(
                listOf("detection"),
                "Clear the whole event log",
                mapOf("200" to ok("SuccessResponse")),
            ),
        )
        path(
            "/api/detection/events/export",
            "get" to operation(
                listOf("detection"),
                "Download the event log as CSV (default) or a bare JSON array; snapshots omitted",
                mapOf(
                    "200" to mapOf(
                        "description" to "`text/csv` (default) or a JSON array for `format=json`",
                        "content" to mapOf(
                            "text/csv" to mapOf("schema" to stringSchema("RFC 4180 CSV with a header row")),
                            "application/json" to mapOf("schema" to arrayOf(ref("DetectionEventDto"))),
                        ),
                    ),
                ),
                parameters = listOf(
                    queryParam("format", "`csv` (default) or `json`", mapOf("type" to "string")),
                    queryParam("type", "`motion` | `sound` | `tamper`", mapOf("type" to "string")),
                ),
            ),
        )
        path(
            "/api/detection/stats",
            "get" to operation(
                listOf("detection"),
                "The lifetime detection statistics (windows, per-day series, top zones/labels — kept by their own store, past the event " +
                    "log's cap) and the motion pipeline's own counters",
                mapOf("200" to ok("DetectionStatsResponseDto")),
            ),
            "delete" to operation(
                listOf("detection"),
                "Reset the detection statistics to zero; the event log keeps its events",
                mapOf("200" to ok("SuccessResponse")),
            ),
        )
        path(
            "/api/detection/motion/live",
            "get" to operation(
                listOf("detection"),
                "What the motion detector and the ML gate see right now: the changed cells, the level against the " +
                    "minimum area, the threshold, and the gate's boxes. Cheap, and meant to be polled (about 5 Hz) " +
                    "only while someone is watching the live view",
                mapOf("200" to ok("MotionLiveDto")),
            ),
        )
        path(
            "/api/detection/suppressed",
            "get" to operation(
                listOf("detection"),
                "The rolling record of episodes the ML gate suppressed — what the gate saw, and a snapshot each; " +
                    "newest first, at most 50. Never part of the event log, and not exported",
                mapOf("200" to ok("SuppressedEpisodesResponseDto")),
            ),
            "delete" to operation(
                listOf("detection"),
                "Clear the suppressed-episode record, snapshots included",
                mapOf("200" to ok("SuccessResponse")),
            ),
        )
        path(
            "/api/detection/suppressed/{id}/snapshot",
            "get" to operation(
                listOf("detection"),
                "One suppressed episode's snapshot (an empty object when it has none)",
                mapOf("200" to ok("SuppressedSnapshotResponseDto")),
                parameters = listOf(pathParam("id", "The entry's id on the suppressed record")),
            ),
        )
        path(
            "/api/detection/test",
            "post" to operation(
                listOf("detection"),
                "Fire one synthetic test alert through the alert sinks (never logged)",
                mapOf("200" to ok("DetectionTestResponseDto")),
            ),
        )
        path(
            "/api/detection/capture",
            "post" to operation(
                listOf("detection"),
                "Start recording what the motion detector sees — every sampled grid, plus the raw Y " +
                    "plane when asked — to the cache, for an off-phone replay. Replaces a running " +
                    "capture and answers at once; /capture/stop answers how it landed.",
                mapOf("200" to ok("MotionCaptureResponseDto")),
                parameters = listOf(
                    queryParam("seconds", "The capture's length limit, 1–30 (default 10)", intSchema()),
                    queryParam(
                        "rawPlanes",
                        "Record the raw Y plane under every grid (default true) — about 9 MB per " +
                            "second at 720p, against 0.15 MB for the grids alone",
                        boolSchema(),
                    ),
                ),
            ),
        )
        path(
            "/api/detection/capture/stop",
            "post" to operation(
                listOf("detection"),
                "End the running motion capture — or report the last one, when none is — and answer how it landed",
                mapOf("200" to ok("MotionCaptureResponseDto")),
            ),
        )
        path(
            "/api/automation/test",
            "post" to operation(
                listOf("automation"),
                "Arm the Automation Test: fire one rule's actions immediately (restore pending, never journaled)",
                mapOf("200" to ok("AutomationTestResponseDto")),
                requestBody = jsonBody("AutomationTestArmRequestDto"),
            ),
        )
        path(
            "/api/automation/test/restore",
            "post" to operation(
                listOf("automation"),
                "Restore the armed Automation Test's pre-test state",
                mapOf("200" to ok("AutomationTestResponseDto")),
            ),
        )

        // ── deterrence ──
        path(
            "/api/deterrence/siren",
            "post" to operation(
                listOf("deterrence"),
                "Turn the siren on or off",
                mapOf("200" to ok("SuccessResponse")),
                requestBody = jsonBody("SirenRequest"),
            ),
        )

        // ── auth ──
        path(
            "/api/auth/config",
            "get" to operation(
                listOf("auth"),
                "The auth configuration (admin sessions only; secrets blank)",
                mapOf("200" to ok("AuthConfigDto")),
                security = listOf(mapOf("sessionCookie" to emptyList<String>())),
            ),
            "put" to operation(
                listOf("auth"),
                "Save the auth configuration",
                mapOf("200" to ok("SuccessResponse")),
                requestBody = jsonBody("AuthConfigDto"),
                security = listOf(mapOf("sessionCookie" to emptyList<String>())),
            ),
            "post" to operation(
                listOf("auth"),
                "Save the auth configuration (alias of PUT)",
                mapOf("200" to ok("SuccessResponse")),
                requestBody = jsonBody("AuthConfigDto"),
                security = listOf(mapOf("sessionCookie" to emptyList<String>())),
            ),
        )
        path(
            "/api/auth/sessions",
            "get" to operation(
                listOf("auth"),
                "The live sessions (admin sessions only)",
                mapOf("200" to ok("SessionListResponse")),
                security = listOf(mapOf("sessionCookie" to emptyList<String>())),
            ),
        )
        path(
            "/api/auth/sessions/{sessionId}",
            "delete" to operation(
                listOf("auth"),
                "Revoke one session",
                mapOf("200" to ok("SuccessResponse")),
                parameters = listOf(pathParam("sessionId", "The session token id")),
                security = listOf(mapOf("sessionCookie" to emptyList<String>())),
            ),
        )

        // ── audit ──
        path(
            "/api/audit",
            "get" to operation(
                listOf("audit"),
                "The audit trail (newest first; admin sessions only)",
                mapOf("200" to ok("AuditLogResponseDto")),
                parameters = listOf(queryParam("limit", "Page size", mapOf("type" to "integer"))),
            ),
            "delete" to operation(
                listOf("audit"),
                "Clear the audit trail",
                mapOf("200" to ok("SuccessResponse")),
            ),
        )

        // ── push ──
        path(
            "/api/push/vapid-public",
            "get" to operation(
                listOf("push"),
                "The VAPID public key for `pushManager.subscribe` (public by design)",
                mapOf("200" to ok("VapidPublicKeyDto")),
            ),
        )
        path(
            "/api/push/subscriptions",
            "get" to operation(
                listOf("push"),
                "The stored browser subscriptions (session-cookie-only; key material redacted)",
                mapOf("200" to ok("PushSubscriptionsResponseDto")),
            ),
            "post" to operation(
                listOf("push"),
                "Subscribe this browser's push endpoint (session-cookie-only; never token-writable)",
                mapOf("200" to ok("SuccessResponse")),
                requestBody = jsonBody("PushSubscribeRequest"),
            ),
            "delete" to operation(
                listOf("push"),
                "Unsubscribe an endpoint (session-cookie-only)",
                mapOf("200" to ok("SuccessResponse")),
                parameters = listOf(queryParam("endpoint", "The endpoint URL to remove", mapOf("type" to "string"))),
            ),
        )
        path(
            "/api/push/unifiedpush",
            "get" to operation(
                listOf("push"),
                "Registered UnifiedPush targets plus the VAPID key for `UnifiedPush.register(vapid=…)`",
                mapOf("200" to ok("UnifiedPushTargetsResponseDto")),
            ),
            "post" to operation(
                listOf("push"),
                "Register or rotate a UnifiedPush receiver endpoint (token-writable; endpoint is the key)",
                mapOf("200" to ok("UnifiedPushRegisterResponseDto")),
                requestBody = jsonBody("UnifiedPushRegisterRequest"),
            ),
        )
        path(
            "/api/push/unifiedpush/remove",
            "post" to operation(
                listOf("push"),
                "Remove one UnifiedPush endpoint (token-writable and idempotent)",
                mapOf("200" to ok("UnifiedPushRemoveResponseDto")),
                requestBody = jsonBody("UnifiedPushRemoveRequest"),
            ),
        )

        // ── the spec itself ──
        path(
            "/api/openapi.json",
            "get" to operation(
                listOf("spec"),
                "This document",
                mapOf("200" to mapOf("description" to "The OpenAPI 3.1 document itself", "content" to mapOf("application/json" to mapOf("schema" to stringSchema())))),
            ),
        )

        return mapOf(
            "openapi" to "3.1.0",
            "info" to mapOf(
                "title" to "LensCast Web API",
                "version" to "1",
                "description" to "The JSON surface this router serves at `/api/*` (ApiRouter's route table). " +
                    "Routes answered outside the router are not described here: the auth filter's session routes " +
                    "(`/api/auth/login|logout|status|session`), the SSE feeds (`/api/events`, " +
                    "`/api/detection/events/stream`), the binary audio uplink (`/api/audio/uplink`), and the binary " +
                    "media bypasses. Handler answers ride HTTP 200 " +
                    "with the outcome encoded in the payload (`success:false` + `error`); non-200 codes are " +
                    "reserved for routing and transport. Auth: a browser session cookie (`lenscast_session`, " +
                    "minted by POST /api/auth/login outside this router) or a read-mostly API token as a " +
                    "Bearer header (GET everywhere; POST only on the token write allow-list). When auth is off, " +
                    "every route answers without credentials.",
                "summary" to "Turn a phone into a streaming camera — live view, recording, detection events, push outputs.",
            ),
            "servers" to listOf(mapOf("url" to "/", "description" to "The device (http://<phone-ip>:8080 by default)")),
            "tags" to listOf(
                mapOf("name" to "settings"), mapOf("name" to "automation"), mapOf("name" to "status"),
                mapOf("name" to "stream"), mapOf("name" to "camera"), mapOf("name" to "capture"),
                mapOf("name" to "recording"), mapOf("name" to "gallery"), mapOf("name" to "detection"),
                mapOf("name" to "deterrence"), mapOf("name" to "auth"), mapOf("name" to "audit"),
                mapOf("name" to "system"), mapOf("name" to "push"), mapOf("name" to "spec"),
            ),
            "paths" to paths,
            "components" to mapOf(
                "securitySchemes" to mapOf(
                    "sessionCookie" to mapOf(
                        "type" to "apiKey",
                        "in" to "cookie",
                        "name" to "lenscast_session",
                        "description" to "Browser session token, minted by POST /api/auth/login (outside this " +
                            "router: the login/logout contract differs from the JSON handlers).",
                    ),
                    "bearerToken" to mapOf(
                        "type" to "http",
                        "scheme" to "bearer",
                        "description" to "The read-mostly API token (when armed in settings): GET/HEAD on protected " +
                            "routes except /api/auth/* and the browser /api/push/subscriptions list, POST only on " +
                            "the fixed token write allow-list (stream/recording lifecycle, capture, siren/torch, " +
                            "model downloads, detection test, UnifiedPush receiver pairing). The browser " +
                            "/api/push/subscriptions routes stay session-cookie-only.",
                    ),
                ),
                "schemas" to schemasBlock(),
            ),
        )
    }

    /** The named schemas; `x-fixture` pins one to a checked-in contract fixture. */
    private fun schemasBlock(): Map<String, Map<String, Any?>> = mapOf(
        "SuccessResponse" to schema(
            "success" to boolSchema(),
            "error" to (stringSchema("The readable failure reason; omitted on success") +
                mapOf("nullable" to true)),
            required = listOf("success"),
            fixture = "command-response.json",
        ),
        "SystemRestartResponse" to schema(
            "success" to boolSchema("False only on the deep restart's typed refusal (exact-alarm ungranted — the device did NOT quit); the soft answer always acknowledges"),
            "mode" to (stringSchema("The mode actually run: `soft` on the soft ladder's answers; absent for the deep restart") +
                mapOf("nullable" to true)),
            "reason" to (stringSchema("Machine-readable refusal reason (`exact_alarm_not_granted`); absent on success. `soft_restart_failed` is the dashboard's locally synthesized poll-window answer, never sent by the device") +
                mapOf("nullable" to true)),
            "step" to (stringSchema("Always absent in device answers; the dashboard's synthesized soft-restart failure names the step locally (`rebindCamera`, `startServer`)") +
                mapOf("nullable" to true)),
            "hint" to (stringSchema("Device-side fallback text for the refusal; the dashboard maps reason to its localized message") +
                mapOf("nullable" to true)),
            required = listOf("success"),
            fixture = "system-restart-response.json",
        ),
        "CameraResetResponse" to schema(
            "success" to boolSchema("True only when the rebind lever fired and bound"),
            "verdict" to (stringSchema("The CameraErrorPolicy verdict that drove the answer: `REBIND` | `CAMERAX_HANDLES` | `REBOOT_REQUIRED` | `WAIT_CAMERA_ADDED`") +
                mapOf("nullable" to true)),
            "reason" to (stringSchema("Machine-readable failure reason (`rebind_denied`, `rebind_budget_spent`, `reboot_required`, `camera_removed`); absent on success") +
                mapOf("nullable" to true)),
            "hint" to (stringSchema("Device-side fallback text for the failure; the dashboard maps reason to its localized message") +
                mapOf("nullable" to true)),
            required = listOf("success"),
            fixture = "camera-reset-response.json",
        ),
        "RecordingStartResponse" to schema(
            "success" to boolSchema("False only on a refused start — nothing was launched, and the live recording is untouched"),
            "reason" to (stringSchema("Machine-readable refusal reason (`recording_active`, `recording_finalizing`, `start_denied`); absent on success") +
                mapOf("nullable" to true)),
            "hint" to (stringSchema("Device-side fallback text for the refusal; the dashboard maps reason to its localized message") +
                mapOf("nullable" to true)),
            required = listOf("success"),
            fixture = "recording-start-response.json",
        ),
        "ErrorResponse" to schema(
            "success" to boolSchema("Always false"),
            "error" to stringSchema("The readable failure reason"),
            required = listOf("success", "error"),
        ),
        "StreamActionResponse" to schema(
            "success" to boolSchema(),
            "isActive" to boolSchema(),
            "url" to (stringSchema("The web stream URL where one applies") + mapOf("nullable" to true)),
            "error" to (stringSchema("Set when success is false") + mapOf("nullable" to true)),
            required = listOf("success"),
            fixture = "stream-action-response.json",
        ),
        "CaptureResponse" to schema(
            "success" to boolSchema(),
            "fileName" to (stringSchema("The stored capture's file name") + mapOf("nullable" to true)),
            "error" to (stringSchema() + mapOf("nullable" to true)),
            required = listOf("success"),
            fixture = "capture-response.json",
        ),
        "DetectionTestResponseDto" to schema(
            "success" to boolSchema(),
            "dispatchedActions" to arrayOf(stringSchema()),
            required = listOf("success", "dispatchedActions"),
            fixture = "detection-test.json",
        ),
        "MotionCaptureResponseDto" to schema(
            "success" to boolSchema("False when no file landed; `error` says why"),
            "state" to stringSchema("`started` (the capture is recording) or `stopped`"),
            "seconds" to (intSchema("The capture's length limit in seconds") + mapOf("nullable" to true)),
            "rawPlanes" to boolSchema("Whether the file carries the raw Y plane under every grid"),
            "cols" to (intSchema("The upright grid's columns") + mapOf("nullable" to true)),
            "rows" to (intSchema("The upright grid's rows") + mapOf("nullable" to true)),
            "rotation" to (intSchema("The clockwise degrees the sensor frame is turned by to become upright") + mapOf("nullable" to true)),
            "fileName" to (stringSchema("The file's name under the app's cache/motion-capture/") + mapOf("nullable" to true)),
            "samples" to (intSchema("The samples the file holds") + mapOf("nullable" to true)),
            "bytes" to (intSchema("The file's size") + mapOf("nullable" to true)),
            "droppedSamples" to (intSchema("Frames that arrived faster than the writer took them; the file has a gap") + mapOf("nullable" to true)),
            "error" to (stringSchema("Why there is no file") + mapOf("nullable" to true)),
            required = listOf("success", "state", "rawPlanes"),
            fixture = "motion-capture.json",
        ),
        "AutomationTestResponseDto" to schema(
            "success" to boolSchema(),
            "armedRuleId" to stringSchema("The rule now armed (null after a restore or a failed arm)"),
            "error" to (stringSchema("The failure reason; omitted on success") + mapOf("nullable" to true)),
            required = listOf("success"),
            fixture = "automation-test.json",
        ),
        "AutomationTestArmRequestDto" to schema(
            "ruleId" to stringSchema("The rule to fire once"),
        ),
        "SettingsResponseDto" to schema(
            "camera" to ref("CameraSettingsDto"),
            "streaming" to ref("StreamingSettingsDto"),
            required = listOf("camera", "streaming"),
            fixture = "settings.json",
        ),
        "SettingsUpdateRequestDto" to schema(
            "camera" to ref("CameraSettingsDto"),
            "streaming" to ref("StreamingSettingsDto"),
            description = "Both sections optional; a present section persists wholesale (every field, including omitted ones at their defaults).",
        ),
        "SettingsExportDto" to schema(
            "schemaVersion" to intSchema("Bumped only on a breaking settings shape change"),
            "exportedAtMs" to intSchema(),
            "app" to stringSchema(),
            "settings" to ref("SettingsResponseDto"),
            required = listOf("schemaVersion", "exportedAtMs", "app", "settings"),
            fixture = "settings-export.json",
        ),
        "AutomationStateDto" to schema(
            "enabled" to boolSchema("The master automation toggle"),
            "rules" to arrayOf(ref("AutomationRule")),
            "catalog" to arrayOf(ref("AutomationCatalogActionDto")),
            "triggers" to arrayOf(ref("AutomationCatalogTriggerDto")),
            "conditions" to arrayOf(ref("AutomationCatalogConditionDto")),
            "limits" to ref("AutomationLimitsDto"),
            "testArmedRuleId" to (stringSchema("The armed Automation Test's rule id (omitted when nothing is armed)") +
                mapOf("nullable" to true)),
            required = listOf("enabled", "rules", "catalog", "triggers", "conditions", "limits"),
            fixture = "automation.json",
        ),
        "AutomationUpdateRequestDto" to schema(
            "enabled" to boolSchema(),
            "rules" to arrayOf(ref("AutomationRule")),
            description = "The PUT body: the toggle and the full rule list persist wholesale. The catalogs and limits " +
                "are read-only on the wire and never accepted here.",
        ),
        "WebUiLayoutDto" to schema(
            "schemaVersion" to intSchema("The persisted layout schema version"),
            "updatedAtMs" to intSchema("The device timestamp of the last successful save or reset"),
            "activePresetId" to stringSchema("The active built-in or custom preset id"),
            "column" to ref("WebUiColumnDto"),
            "sections" to arrayOf(ref("WebUiSectionPlacementDto")),
            "presets" to arrayOf(ref("WebUiLayoutPresetDto")),
            required = listOf("schemaVersion", "updatedAtMs", "activePresetId", "column", "sections", "presets"),
            fixture = "ui-layout.json",
        ),
        "WebUiColumnDto" to schema(
            "widthPx" to intSchema("The inspector column width in pixels"),
            "widthPreset" to (stringSchema("The named width preset") +
                mapOf("enum" to listOf("compact", "default", "wide", "custom"))),
            "collapsed" to boolSchema("Whether the inspector column is collapsed"),
            required = listOf("widthPx", "widthPreset", "collapsed"),
            fixture = "ui-layout.json#/column",
        ),
        "WebUiSectionPlacementDto" to schema(
            "id" to stringSchema("The stable placement id"),
            "kind" to (stringSchema("Built-in or user-authored custom section") +
                mapOf("enum" to listOf("builtin", "custom"))),
            "sectionId" to stringSchema("The built-in section id, or the custom section's derived id"),
            "visible" to boolSchema("Whether the placement is shown"),
            "collapsed" to boolSchema("Whether the placement starts collapsed"),
            "hiddenItems" to arrayOf(stringSchema("A hidden built-in item id")),
            "customTitle" to (stringSchema("The user-authored custom section title; null for built-ins") +
                mapOf("nullable" to true)),
            "items" to arrayOf(stringSchema("An item id in a custom section")),
            required = listOf("id", "kind", "sectionId", "visible", "collapsed", "hiddenItems", "items"),
            fixture = "ui-layout.json#/sections/0",
        ),
        "WebUiLayoutPresetDto" to schema(
            "id" to stringSchema("The stable custom preset id"),
            "name" to stringSchema("The user-authored preset name"),
            "column" to ref("WebUiColumnDto"),
            "sections" to arrayOf(ref("WebUiSectionPlacementDto")),
            required = listOf("id", "name", "column", "sections"),
            fixture = "ui-layout.json#/presets/0",
        ),
        "AutomationRule" to schema(
            "id" to stringSchema("Stable identity (the fire-journal key); blank/absent lets the device mint a UUID. " +
                "Every persisted rule carries a minted, non-blank id, so GET responses always emit one"),
            "name" to stringSchema("Free-form display label; trimmed on save"),
            "enabled" to boolSchema("Per-rule kill switch, independent of the master toggle"),
            "triggerType" to stringSchema("A trigger catalog id (time_of_day, motion_detected, sound_detected, " +
                "tamper_detected, charging_changed, battery_level, illuminance, streaming_changed, viewers_changed, " +
                "app_started); an unknown id folds to time_of_day on save"),
            "minuteOfDay" to intSchema("The time_of_day fire minute, local wall-clock 0..1439; clamped on save"),
            "daysMask" to intSchema("The time_of_day day mask: one bit per ISO day index, bit 0 = Monday … bit 6 = Sunday; clamped to 1..127 on save"),
            "triggerParams" to mapOf(
                "type" to "object",
                "additionalProperties" to stringSchema("Parameters for non-time triggers (e.g. battery_level's level); " +
                    "string values, parsed and clamped to the trigger catalog bounds on save"),
            ),
            "conditions" to arrayOf(ref("AutomationConditionSpec")),
            "conditionMode" to stringSchema("How multiple conditions combine: `all` | `any`; anything else folds to `all` on save"),
            "cooldownSeconds" to intSchema("Minimum seconds between two firings of an event-triggered rule; clamped to 0..86400 on save"),
            "missedRunPolicy" to stringSchema("What a time_of_day rule does when its scheduled moment passes without a firing " +
                "(device off, or ONLY WHEN conditions met later the same day): `catch_up` (fire however late — stateful " +
                "actions always, one-shots within the global grace) | `skip` (at the scheduled time or not at all) | " +
                "`window` (fire within missedWindowMinutes; every action rides). Anything else folds to catch_up on save. " +
                "Meaningless for event triggers"),
            "missedWindowMinutes" to intSchema("The window missed-run-policy catch-up span in minutes; clamped to 1..1440 on save. " +
                "Meaningless in the other modes"),
            "actions" to arrayOf(ref("AutomationActionSpec")),
            "lastFiredAt" to intSchema("Epoch milliseconds (UTC) of the rule's last actual firing, decoded from the " +
                "device's fire journal; null/absent = never fired. Read-only — a client echoing it back in a PUT " +
                "body has it reset by the sanitizer; it never persists") +
                mapOf("nullable" to true),
            required = listOf("id", "name", "enabled", "triggerType", "minuteOfDay", "daysMask",
                "triggerParams", "conditions", "conditionMode", "cooldownSeconds", "missedRunPolicy",
                "missedWindowMinutes", "actions"),
            fixture = "automation.json#/rules/0",
            description = "The ONE automation rule declaration: the domain shape IS the wire and persistence shape " +
                "(no separate DTO clone). Every field is sanitized through the schedule policy on save.",
        ),
        "AutomationConditionSpec" to schema(
            "type" to stringSchema("Condition catalog id, e.g. `time_window`; an id outside the catalog is dropped on save"),
            "params" to mapOf(
                "type" to "object",
                "additionalProperties" to stringSchema("All values serialized as strings; parsed and clamped to the catalog bounds on save"),
            ),
            required = listOf("type", "params"),
            fixture = "automation.json#/rules/0/conditions/0",
        ),
        "AutomationActionSpec" to schema(
            "type" to stringSchema("Catalog id, e.g. `torch`; an id outside the catalog is dropped on save"),
            "params" to mapOf(
                "type" to "object",
                "additionalProperties" to stringSchema("All values serialized as strings; parsed and clamped to the catalog bounds on save"),
            ),
            required = listOf("type", "params"),
            fixture = "automation.json#/rules/0/actions/0",
        ),
        "AutomationCatalogTriggerDto" to schema(
            "id" to stringSchema("The trigger id an AutomationRule.triggerType must name"),
            "params" to arrayOf(ref("AutomationCatalogParamDto")),
            "group" to stringSchema("The picker group this entry lists under: `schedule` | `device_events` | `power` | `stream_app` — device truth, so both editors group identically"),
            "icon" to stringSchema("The icon kind (AutomationIconVocabulary's closed set — e.g. `schedule`, `sensor`, `shield`); clients map kind → glyph"),
            required = listOf("id", "params", "group", "icon"),
            fixture = "automation.json#/triggers/0",
        ),
        "AutomationCatalogConditionDto" to schema(
            "id" to stringSchema("The condition id an AutomationRule.conditions[].type must name"),
            "params" to arrayOf(ref("AutomationCatalogParamDto")),
            "group" to stringSchema("The picker group this entry lists under: `time` | `power` | `connectivity` | `device_state`"),
            "icon" to stringSchema("The icon kind (AutomationIconVocabulary's closed set)"),
            required = listOf("id", "params", "group", "icon"),
            fixture = "automation.json#/conditions/0",
        ),
        "AutomationCatalogActionDto" to schema(
            "id" to stringSchema("The action id an AutomationRule.actions[].type must name"),
            "params" to arrayOf(ref("AutomationCatalogParamDto")),
            "catchUp" to stringSchema("What happens when the rule fires late: `STATEFUL` (always rides catch-up) | `ONESHOT` (grace window only)"),
            "interruptsStream" to boolSchema("UI warning flag; the executor does not force a teardown — " +
                "the lens switch rebinds when the camera is free (brief interruption) and defers to the " +
                "next natural rebind while a recording is active"),
            "group" to stringSchema("The picker group this entry lists under: `camera` | `light_sound` | `stream_capture` | `detection`"),
            "icon" to stringSchema("The icon kind (AutomationIconVocabulary's closed set)"),
            required = listOf("id", "params", "catchUp", "interruptsStream", "group", "icon"),
            fixture = "automation.json#/catalog/0",
        ),
        "AutomationLimitsDto" to schema(
            "maxRules" to intSchema("The persisted rule list's cap (StreamDefaults.AUTOMATION_MAX_RULES)"),
            "maxActionsPerRule" to intSchema("Each rule's action list cap (StreamDefaults.AUTOMATION_MAX_ACTIONS_PER_RULE)"),
            "maxConditionsPerRule" to intSchema("Each rule's ONLY WHEN condition list cap (StreamDefaults.AUTOMATION_MAX_CONDITIONS_PER_RULE)"),
            "cooldownMinSeconds" to intSchema("The event-rule cooldown clamp floor, seconds"),
            "cooldownMaxSeconds" to intSchema("The event-rule cooldown clamp ceiling, seconds"),
            "cooldownDefaultSeconds" to intSchema("The cooldown a fresh rule starts at"),
            "cooldownPresetSeconds" to arrayOf(intSchema("A cooldown preset chip, seconds, in display order")),
            "missedWindowMinMinutes" to intSchema("The missed-run window clamp floor, minutes"),
            "missedWindowMaxMinutes" to intSchema("The missed-run window clamp ceiling, minutes"),
            "missedWindowDefaultMinutes" to intSchema("The window a fresh rule starts at"),
            "missedWindowPresetMinutes" to arrayOf(intSchema("A missed-window preset chip, minutes, in display order")),
            required = listOf("maxRules", "maxActionsPerRule", "maxConditionsPerRule",
                "cooldownMinSeconds", "cooldownMaxSeconds", "cooldownDefaultSeconds", "cooldownPresetSeconds",
                "missedWindowMinMinutes", "missedWindowMaxMinutes", "missedWindowDefaultMinutes", "missedWindowPresetMinutes"),
            fixture = "automation.json#/limits",
            description = "The editor contract's published bounds, defaults and preset chips — ONE Kotlin source " +
                "(StreamDefaults' automation constants), read-only on the wire; clients pin their pre-fetch " +
                "fallbacks to this block through the contract fixtures.",
        ),
        "AutomationCatalogParamDto" to schema(
            "name" to stringSchema("The exact wire key inside a rule spec's params"),
            "kind" to stringSchema("How the string value is interpreted: `BOOL` | `INT` | `FLOAT` | `STRING`"),
            "min" to mapOf("type" to "number", "nullable" to true, "description" to "Lower bound; null when unbounded"),
            "max" to mapOf("type" to "number", "nullable" to true, "description" to "Upper bound; null when unbounded"),
            "optional" to boolSchema("When true, an absent parameter means leave the current setting unchanged"),
            "defaultValue" to stringSchema("The value an absent required or invalid value folds to; empty for optional params with no persisted default"),
            "autoAtZero" to boolSchema("'0' is the auto/unlimited sentinel — clients may render an Auto toggle; false = ordinary value"),
            "values" to mapOf(
                "type" to "array",
                "nullable" to true,
                "items" to stringSchema("One closed value of a STRING param, canonical lowercase"),
                "description" to "The closed value set of a STRING param; omitted for BOOL/INT/FLOAT params",
            ),
            required = listOf("name", "kind", "optional", "defaultValue", "autoAtZero"),
            fixture = "automation.json#/catalog/0/params/0",
        ),
        "CameraSettingsDto" to schema(
            describedProperties(OpenApiDtoSchemaMapper.cameraSettingsProperties(), emptyMap()),
            required = listOf(
                "exposureCompensation", "focusMode", "whiteBalance", "zoomRatio",
                "frameRate", "resolution", "stabilization", "hdrMode", "nightVisionMode",
                "outputRotation", "orientationLocked",
            ),
            fixture = "settings.json#/camera",
        ),
        "MaskingZoneDto" to schema(
            describedProperties(OpenApiDtoSchemaMapper.maskingZoneProperties(), emptyMap()),
            // `polygons` stays out of the required core: the DTO field is
            // nullable (null/absent = the legacy rectangle fields describe
            // the one sub-region) and its generated entry is nullable.
            required = listOf(
                "id", "label", "enabled", "type", "x", "y", "width", "height",
                "pixelateSize", "blurRadius", "color",
            ),
            fixture = "settings.json#/streaming/maskingZones/0",
            description = "One privacy-masking main zone (StreamingSettingsDto.maskingZones items): one treatment over disconnected sub-region polygons — " +
                "generated from the maximal zone instance the settings fixture pins.",
        ),
        "MotionZoneDto" to schema(
            describedProperties(OpenApiDtoSchemaMapper.motionZoneProperties(), emptyMap()),
            // `polygons` stays out of the required core for the same
            // nullable-legacy-rectangle reason as MaskingZoneDto.
            required = listOf("id", "label", "enabled", "x", "y", "width", "height", "color"),
            fixture = "settings.json#/streaming/motionZones/0",
            description = "One motion-analysis main zone (StreamingSettingsDto.motionZones items): a label " +
                "and an enabled flag over one or more disconnected sub-region polygons — " +
                "generated from the maximal zone instance the settings fixture pins.",
        ),
        "ZonePolygonDto" to schema(
            describedProperties(OpenApiDtoSchemaMapper.zonePolygonProperties(), emptyMap()),
            required = listOf("id", "points"),
            fixture = "settings.json#/streaming/maskingZones/0/polygons/0",
            description = "One disconnected sub-region ring of a main zone, as an ordered polygon of " +
                "normalized picture points — generated from the maximal ring the settings fixture pins.",
        ),
        "ZonePointDto" to schema(
            describedProperties(OpenApiDtoSchemaMapper.zonePointProperties(), emptyMap()),
            required = listOf("x", "y"),
            fixture = "settings.json#/streaming/maskingZones/0/polygons/0/points/0",
            description = "One vertex of a sub-region ring, normalized 0..1 from the picture's top-left " +
                "corner — generated from the maximal point the settings fixture pins.",
        ),
        "StreamingSettingsDto" to schema(
            describedProperties(
                OpenApiDtoSchemaMapper.streamingSettingsProperties(),
                streamingPropertyDescriptions,
            ),
            required = listOf(
                "port",
                "webStreamingEnabled",
                "rtspEnabled",
                "rtspPort",
                "mqttEnabled",
                "pushEnabled",
                "unifiedPushEnabled",
            ),
            fixture = "settings.json#/streaming",
            description = "The settings document's streaming half; the property set is generated from the " +
                "defaults instance's wire tree, so it is exactly the field set the contract fixture pins.",
        ),
        "StatusResponseDto" to schema(
            "streaming" to ref("StreamingStatusDto"),
            "thermal" to stringSchema("`NORMAL` | `LIGHT` | `MODERATE` | `SEVERE` | `CRITICAL`"),
            "camera" to stringSchema(),
            "battery" to ref("BatteryStatusDto"),
            "torchOn" to boolSchema(),
            "sirenActive" to boolSchema(),
            "illuminanceLux" to mapOf(
                "type" to "integer",
                "nullable" to true,
                "minimum" to com.raulshma.lenscast.core.StreamDefaults.LIGHT_SENSOR_MIN_LUX,
                "maximum" to com.raulshma.lenscast.core.StreamDefaults.LIGHT_SENSOR_MAX_LUX,
                "description" to "Smoothed ambient illuminance in lux; null while unsampled",
            ),
            "lightSensorAvailable" to boolSchema("Whether the device exposes an ambient-light sensor"),
            "rawCaptureSupported" to boolSchema("Whether the bound camera supports RAW+JPEG still capture"),
            "cameraBlockedByLock" to boolSchema(
                "A live stream's camera bind is being denied because the device is locked — outputs run, no frames flow"
            ),
            "zoomRatio" to mapOf("type" to "number"),
            "lensId" to stringSchema(),
            "lensLabel" to stringSchema(),
            "zoomRange" to ref("RangeDto"),
            "exposureCompensationRange" to ref("RangeDto"),
            "isoRange" to ref("RangeDto"),
            "adaptiveBitrate" to (ref("AdaptiveBitrateStatusDto") +
                mapOf("nullable" to true, "description" to "Present while the MJPEG adaptive bitrate is enabled")),
            "connectionQuality" to (ref("ConnectionQualityStatusDto") +
                mapOf("nullable" to true, "description" to "Present while any stream is live")),
            "watchdog" to (ref("WatchdogStatusDto") + mapOf("nullable" to true)),
            "encodedVideoBitrate" to intSchema("The encoded pipeline's live target bitrate in bps"),
            "encodedStream" to (ref("EncodedStreamStatusDto") + mapOf("nullable" to true)),
            "whepStream" to (ref("WhepStreamStatusDto") + mapOf("nullable" to true)),
            required = listOf("streaming", "thermal", "camera", "battery"),
            fixture = "status.json",
        ),
        "AdaptiveBitrateStatusDto" to schema(
            "enabled" to boolSchema(),
            "qualityLevel" to stringSchema(),
            "currentQuality" to intSchema(),
            "targetQuality" to intSchema(),
            "currentFps" to intSchema(),
            "targetFps" to intSchema(),
            "estimatedBandwidthKbps" to intSchema(),
            "minClientThroughputKbps" to intSchema(),
            "activeClients" to intSchema(),
            "adjustmentCount" to intSchema(),
            required = listOf(
                "enabled", "qualityLevel", "currentQuality", "targetQuality", "currentFps", "targetFps",
                "estimatedBandwidthKbps", "minClientThroughputKbps", "activeClients", "adjustmentCount",
            ),
            fixture = "status.json#/adaptiveBitrate",
        ),
        "ConnectionQualityStatusDto" to schema(
            "qualityLevel" to stringSchema(),
            "estimatedBandwidthKbps" to intSchema(),
            "avgThroughputKbps" to intSchema(),
            "minThroughputKbps" to intSchema(),
            "worstLatencyMs" to intSchema(),
            "avgFrameSizeBytes" to intSchema(),
            "totalBytesSent" to intSchema(),
            "activeClients" to intSchema(),
            "framesPerSecond" to mapOf("type" to "number"),
            "clientDetails" to mapOf(
                "type" to "object",
                "additionalProperties" to ref("ClientConnectionDetailDto"),
            ),
            required = listOf(
                "qualityLevel", "estimatedBandwidthKbps", "avgThroughputKbps", "minThroughputKbps",
                "worstLatencyMs", "avgFrameSizeBytes", "totalBytesSent", "activeClients",
                "framesPerSecond", "clientDetails",
            ),
            fixture = "status.json#/connectionQuality",
        ),
        "ClientConnectionDetailDto" to schema(
            "framesSent" to intSchema(),
            "bytesSent" to intSchema(),
            "avgThroughputKbps" to intSchema(),
            "lastFrameSizeBytes" to intSchema(),
            "lastSendDurationMs" to intSchema(),
            required = listOf(
                "framesSent", "bytesSent", "avgThroughputKbps", "lastFrameSizeBytes", "lastSendDurationMs",
            ),
            fixture = "status.json#/connectionQuality/clientDetails/192.168.1.50:51000",
        ),
        "WatchdogStatusDto" to schema(
            "enabled" to boolSchema(),
            "status" to stringSchema(),
            "consecutiveFailures" to intSchema(),
            "totalRecoveries" to intSchema(),
            "lastRecoveryTimestamp" to intSchema(),
            "lastFailureReason" to (stringSchema() + mapOf("nullable" to true)),
            required = listOf(
                "enabled", "status", "consecutiveFailures", "totalRecoveries", "lastRecoveryTimestamp",
            ),
            fixture = "status.json#/watchdog",
        ),
        "EncodedStreamStatusDto" to schema(
            "measuredBitrateKbps" to intSchema(),
            "fps" to mapOf("type" to "number"),
            "targetBitrateKbps" to intSchema(),
            "codec" to stringSchema(),
            "width" to intSchema(),
            "height" to intSchema(),
            "qualityLevel" to stringSchema(
                "Where the encoded lane sits on the quality ladder (issue #41): the level the adaptive ladder adapts " +
                    "through, graded over the drain rate the encoded sinks report — `EXCELLENT` | `GOOD` | `FAIR` | " +
                    "`POOR` | `CRITICAL`. Absent on pre-issue-41 firmware",
            ),
            required = listOf(
                "measuredBitrateKbps", "fps", "targetBitrateKbps", "codec", "width", "height", "qualityLevel",
            ),
            fixture = "status.json#/encodedStream",
            description = "The encoded lane's measured stream status — the encoder output's real bitrate/fps over " +
                "a sliding window, plus the configured target, the encode geometry and the lane's quality level; " +
                "present while the encoded pipeline runs",
        ),
        "WhepStreamStatusDto" to schema(
            "measuredBitrateKbps" to intSchema(),
            "fps" to mapOf("type" to "number"),
            "codec" to (stringSchema() + mapOf("nullable" to true)),
            "width" to (intSchema() + mapOf("nullable" to true)),
            "height" to (intSchema() + mapOf("nullable" to true)),
            "roundTripTimeMs" to mapOf(
                "type" to "number",
                "nullable" to true,
                "description" to "What the viewer's receiver reported back about the path (issue #41): the describing viewer " +
                    "session's last round trip in milliseconds; omitted until a report carried one, and on pre-issue-41 firmware",
            ),
            "packetLossPercent" to mapOf(
                "type" to "number",
                "nullable" to true,
                "description" to "The share of the describing viewer's packets it never got, over the last 10 s of accounted " +
                    "send; omitted with no sample inside that window, and on pre-issue-41 firmware",
            ),
            "qualityLevel" to (stringSchema(
                "Where the WHEP lane sits on the quality ladder (issue #41): the worse of the round trip's rung and " +
                    "the loss's — `EXCELLENT` | `GOOD` | `FAIR` | `POOR` | `CRITICAL`. Omitted while neither fact was " +
                    "ever reported, and on pre-issue-41 firmware",
            ) + mapOf("nullable" to true)),
            required = listOf("measuredBitrateKbps", "fps"),
            fixture = "status.json#/whepStream",
            description = "The WHEP (WebRTC preview) lane's measured stream status — what libwebrtc actually sent " +
                "to the viewers, summed over the live viewer sessions: measuredBitrateKbps and fps over the same " +
                "sliding window, plus the negotiated codec (lowercase, e.g. `vp8`/`h264`) and the encoded frame " +
                "size; those three are omitted until a report resolved them, as are the path facts until the viewer's " +
                "receiver reported them. Independent of encodedStream (WHEP never crosses the shared encoder, so " +
                "both may be present). Present while at least one viewer session has reported stats; absent on " +
                "pre-issue-25 firmware",
        ),
        "RangeDto" to schema(
            "min" to mapOf("type" to "number"),
            "max" to mapOf("type" to "number"),
            required = listOf("min", "max"),
            fixture = "status.json#/zoomRange",
        ),
        "StreamingStatusDto" to schema(
            "isActive" to boolSchema(),
            "url" to stringSchema(),
            "webStreamingEnabled" to boolSchema(),
            "webStreamingActive" to boolSchema(),
            "clientCount" to intSchema(),
            "audioEnabled" to boolSchema(),
            "audioUrl" to stringSchema(),
            "rtspEnabled" to boolSchema(),
            "rtspStreamingActive" to boolSchema(),
            "rtspUrl" to stringSchema(),
            "rtmpEnabled" to boolSchema(),
            "rtmpActive" to boolSchema(),
            "rtmpStatus" to stringSchema("`idle` | `connecting` | `connected` | `error`"),
            "rtmpError" to (stringSchema("The readable reason while `rtmpStatus` is `error`; omitted otherwise") +
                mapOf("nullable" to true)),
            "whipEnabled" to boolSchema(),
            "whipActive" to boolSchema(),
            "whipStatus" to stringSchema("`idle` | `connecting` | `connected` | `error`"),
            "whipError" to (stringSchema("The readable reason while `whipStatus` is `error`; omitted otherwise") +
                mapOf("nullable" to true)),
            "srtEnabled" to boolSchema(),
            "srtActive" to boolSchema(),
            "srtStatus" to stringSchema("`idle` | `connecting` | `connected` | `error`"),
            "srtError" to (stringSchema("The readable reason while `srtStatus` is `error`; omitted otherwise") +
                mapOf("nullable" to true)),
            "srtRttMs" to (intSchema("The SRT push's measured round-trip time in ms (from full ACKs); omitted while not connected") +
                mapOf("nullable" to true)),
            "whepClients" to intSchema("The live WHEP (WebRTC viewer) session count"),
            required = listOf("isActive", "url", "clientCount", "audioEnabled", "audioUrl"),
            fixture = "status.json#/streaming",
        ),
        "BatteryStatusDto" to schema(
            "level" to intSchema(),
            "isCharging" to boolSchema(),
            "isPowerSaveMode" to boolSchema(),
            required = listOf("level", "isCharging", "isPowerSaveMode"),
            fixture = "status.json#/battery",
        ),
        "LensesResponseDto" to schema(
            "lenses" to arrayOf(ref("LensDto")),
            "selectedIndex" to intSchema(),
            required = listOf("lenses", "selectedIndex"),
            fixture = "lenses.json",
        ),
        "LensDto" to schema(
            "index" to intSchema(),
            "id" to stringSchema(),
            "label" to stringSchema(),
            "kind" to stringSchema(
                "Display role for localized chip labels: FRONT, BACK, ULTRAWIDE, " +
                    "WIDE, ZOOM, FOCAL_MM or CAMERA_ID (absent on pre-kind firmware, " +
                    "where clients fall back to label)",
            ),
            "focalLength" to mapOf("type" to "number"),
            "zoomRatio" to mapOf(
                "type" to "number",
                "nullable" to true,
                "description" to "Relative magnification for ZOOM lenses; null/absent otherwise",
            ),
            "isFront" to boolSchema(),
            "selected" to boolSchema(),
            required = listOf("index", "id", "label", "kind", "focalLength", "isFront", "selected"),
            fixture = "lenses.json#/lenses/0",
        ),
        "StreamClientsResponseDto" to schema(
            "httpClients" to arrayOf(stringSchema("Connected MJPEG viewer ids (`mjpeg_*`)")),
            "httpCount" to intSchema(),
            "rtspCount" to intSchema(),
            "maxHttp" to intSchema("The HTTP viewer cap (StreamDefaults.MAX_HTTP_CLIENTS)"),
            "rtspClients" to arrayOf(ref("RtspClientDto")),
            "whepCount" to intSchema("Live WHEP viewer sessions"),
            "h264Count" to intSchema("`/ws/video` (WebCodecs preview) sockets"),
            "hlsCount" to intSchema("Distinct HLS viewer addresses inside the demand window"),
            "rtmpCount" to intSchema("1 while an RTMP push holds a connected publisher session, else 0"),
            "whipCount" to intSchema("1 while a WHIP push holds a connected publisher session, else 0"),
            "srtCount" to intSchema("1 while an SRT push holds a connected publisher session, else 0"),
            "httpClientAddresses" to mapOf(
                "type" to "object",
                "additionalProperties" to stringSchema("The address the viewer connected from, without a port"),
                "description" to "Each MJPEG viewer's address, keyed by its id in `httpClients` (issue #41); a viewer whose address is unknown has no entry",
            ),
            required = listOf(
                "httpClients", "httpCount", "rtspCount", "maxHttp", "rtspClients",
                "whepCount", "h264Count", "hlsCount", "rtmpCount", "whipCount", "srtCount",
                "httpClientAddresses",
            ),
            fixture = "stream-clients.json",
        ),
        "RtspClientDto" to schema(
            "id" to stringSchema("The RTSP session id — the kick target for DELETE /api/stream/clients/{clientId}"),
            "remoteAddress" to stringSchema(),
            "connectedAtMs" to intSchema("Connect time, epoch milliseconds"),
            "transport" to stringSchema("The negotiated transport (`RTP/AVP/TCP;interleaved`, …)"),
            "media" to arrayOf(stringSchema("`video` | `audio` | `sub`")),
            "playing" to boolSchema("Whether any PLAY landed"),
            "framesSent" to intSchema("Delivered video AUs"),
            required = listOf("id", "remoteAddress", "connectedAtMs", "transport", "media", "playing", "framesSent"),
            fixture = "stream-clients.json#/rtspClients/0",
        ),
        "LensSelectRequest" to schema("index" to intSchema(), required = listOf("index")),
        "TapFocusRequest" to schema(
            "x" to mapOf("type" to "number"),
            "y" to mapOf("type" to "number"),
            required = listOf("x", "y"),
        ),
        "ZoomRequest" to schema(
            "zoomRatio" to mapOf("type" to "number"),
            "ratio" to mapOf("type" to "number"),
        ),
        // The torch handler requires an explicit body and an explicit
        // `enabled` (an omitted/`{}` body throws — LensWebHandler.setTorch),
        // so the schema marks the field required; the siren handler treats
        // an omitted `siren` as "off" (DeterrenceWebHandler.setSiren), so
        // its field stays optional and says so.
        "TorchRequest" to schema("enabled" to boolSchema("The torch state"), required = listOf("enabled")),
        "SirenRequest" to schema("siren" to boolSchema("Siren state (omitted means off)")),
        "IntervalCaptureStatusDto" to schema(
            "isRunning" to boolSchema(),
            "completedCaptures" to intSchema(),
            required = listOf("isRunning", "completedCaptures"),
            fixture = "interval-capture-status.json",
        ),
        "IntervalCaptureConfig" to schema(
            "intervalSeconds" to intSchema("1..3600"),
            "totalCaptures" to intSchema(),
            "flashMode" to stringSchema("`ON` | `OFF` | `AUTO`"),
            required = listOf("intervalSeconds", "totalCaptures", "flashMode"),
        ),
        "RecordingFailureDto" to schema(
            "reason" to stringSchema("`start_failed` | `recording_error` | `start_dropped`"),
            "detail" to (stringSchema("Optional diagnostic detail (`foreground_start_refused`, `camera_bind_refused`, `launch_refused`, or a CameraX error name)") + mapOf("nullable" to true)),
            "atMs" to intSchema("Monotonic wall-clock failure timestamp in ms"),
            required = listOf("reason", "atMs"),
            fixture = "recording-status.json#/lastFailure",
        ),
        "RecordingStatusDto" to schema(
            "isRecording" to boolSchema(),
            "elapsedSeconds" to intSchema(),
            "isScheduled" to boolSchema(),
            "scheduledStartTimeMs" to intSchema(),
            "lastFailure" to (ref("RecordingFailureDto") + mapOf("nullable" to true, "description" to "Latest post-accept failure; absent until one occurs")),
            required = listOf("isRecording", "elapsedSeconds"),
            fixture = "recording-status.json",
        ),
        "RecordingConfig" to schema(
            "durationSeconds" to intSchema(),
            "repeatIntervalSeconds" to intSchema(),
            "quality" to stringSchema("`HIGH` | `MEDIUM` | `LOW`"),
            "includeAudio" to boolSchema(),
            "startTimeMs" to intSchema("Schedule: start at this wall-clock moment"),
            "trigger" to stringSchema("Provenance stamp carried onto the finalized capture's history entry: " +
                "`MANUAL` | `MOTION` | `SOUND` | `SCHEDULED` | `CONTINUOUS_LOOP` | `INTERVAL`"),
            "preRollSeconds" to intSchema("Pre-event buffer seconds to prepend (0 for rollover or non-buffered takes)"),
            "usePreRollMuxer" to boolSchema("Whether to route this take through the EncodedStreamHub + MediaMuxer backend"),
            required = listOf("durationSeconds", "repeatIntervalSeconds", "quality", "includeAudio"),
        ),
        "RecordingSessionsResponseDto" to schema(
            "sessions" to arrayOf(ref("RecordingSessionDto")),
            required = listOf("sessions"),
            fixture = "recording-sessions.json",
        ),
        "RecordingSessionDto" to schema(
            "id" to stringSchema(),
            "startMs" to intSchema(),
            "endMs" to intSchema(),
            "trigger" to stringSchema("`manual` | `motion` | `sound` | `continuous` | `scheduled` | `interval`"),
            "mediaId" to (stringSchema("The capture-history id; omitted when nothing is linked") +
                mapOf("nullable" to true)),
            required = listOf("id", "startMs", "endMs", "trigger"),
            fixture = "recording-sessions.json#/sessions/0",
        ),
        "GalleryResponseDto" to schema(
            "items" to arrayOf(ref("GalleryItemDto")),
            "total" to intSchema(),
            "page" to intSchema(),
            "pageSize" to intSchema(),
            "hasMore" to boolSchema(),
            required = listOf("items", "total", "page", "pageSize", "hasMore"),
            fixture = "gallery.json",
        ),
        "GalleryItemDto" to schema(
            "id" to stringSchema(),
            "type" to stringSchema("`PHOTO` | `VIDEO`"),
            "fileName" to stringSchema(),
            "timestamp" to intSchema(),
            "fileSizeBytes" to intSchema(),
            "durationMs" to intSchema(),
            "favorite" to boolSchema(),
            "thumbnailUrl" to stringSchema(),
            "url" to stringSchema(),
            "downloadUrl" to stringSchema(),
            required = listOf("id", "type", "fileName", "timestamp", "fileSizeBytes", "durationMs", "thumbnailUrl", "url", "downloadUrl"),
            fixture = "gallery.json#/items/0",
        ),
        "BatchDeleteRequest" to schema(
            "ids" to arrayOf(stringSchema()),
            required = listOf("ids"),
        ),
        "BatchDeleteResponse" to schema(
            "success" to boolSchema(),
            "deleted" to arrayOf(stringSchema()),
            required = listOf("success", "deleted"),
            fixture = "batch-delete-response.json",
        ),
        "DetectionEventsResponseDto" to schema(
            "events" to arrayOf(ref("DetectionEventDto")),
            "total" to intSchema(),
            required = listOf("events", "total"),
            fixture = "detection-events.json",
        ),
        "DetectionEventDto" to schema(
            "id" to stringSchema(),
            "type" to stringSchema("`motion` | `sound` | `tamper`"),
            "source" to stringSchema(),
            "timestampMs" to intSchema(),
            "snapshotJpegBase64" to stringSchema("Downscaled trigger frame; omitted on the export routes"),
            "dispatchedActions" to arrayOf(stringSchema()),
            "zones" to arrayOf(stringSchema()),
            "labels" to arrayOf(stringSchema("ML/YAMNet class labels")),
            "clipMediaId" to intSchema("MediaStore id once the bounded recording finalized; the first clip on an event with several"),
            "clipFileName" to stringSchema(),
            "clips" to arrayOf(ref("DetectionEventClipDto")),
            "photoId" to (stringSchema(
                "Id of the photo the event's auto-capture saved — its gallery entry id, which `/api/media/<id>` and " +
                    "the gallery page resolve directly (unlike `clipMediaId`); absent until it saved and on events that took no photo",
            ) + mapOf("nullable" to true)),
            "photoFileName" to (stringSchema("File name of the event's photo, linked together with `photoId`") +
                mapOf("nullable" to true)),
            "url" to stringSchema("Dashboard deep link: `#/gallery/<clipMediaId>` or `#/events`"),
            "changedCells" to (intSchema("Motion only: the cells that changed inside the zones in the sample that triggered the event") +
                mapOf("nullable" to true)),
            "threshold" to (mapOf("type" to "number", "nullable" to true, "description" to "Motion only: the luma distance a cell had to move to count as changed, at the trigger")),
            "durationMs" to (intSchema("Motion only: the session's span, first motion to last; written when the session closes") +
                mapOf("nullable" to true)),
            "peakChangedCells" to (intSchema("Motion only: the most changed cells any of the session's episodes showed at once") +
                mapOf("nullable" to true)),
            "gateOutcome" to (stringSchema("Motion only: `passed` | `no_verdict` | `off`") + mapOf("nullable" to true)),
            "gateReason" to (stringSchema(
                "Which frame passed (`first_frame`, `second_frame`, `recheck`), or why there was no verdict " +
                    "(`model_unavailable`, `inference_failed`, `no_frame`, `busy`)",
            ) + mapOf("nullable" to true)),
            "labelScores" to (mapOf(
                "type" to "object",
                "additionalProperties" to mapOf("type" to "number"),
                "nullable" to true,
                "description" to "Motion only: the score each label was seen at, by label",
            )),
            required = listOf("id", "type", "source", "timestampMs", "dispatchedActions", "zones"),
            fixture = "detection-events.json#/events/0",
        ),
        "DetectionEventClipDto" to schema(
            "clipMediaId" to intSchema("MediaStore id of the clip"),
            "clipFileName" to stringSchema(),
            required = listOf("clipMediaId", "clipFileName"),
            fixture = "detection-events.json#/events/0/clips/0",
        ),
        "DetectionStatsResponseDto" to schema(
            "last24h" to mapOf("type" to "object", "additionalProperties" to intSchema()),
            "last7d" to mapOf("type" to "object", "additionalProperties" to intSchema()),
            "allTime" to mapOf("type" to "object", "additionalProperties" to intSchema()),
            "perDay" to arrayOf(ref("DailyCountDto")),
            "totalEvents" to intSchema(),
            "topZones" to arrayOf(ref("LabeledCountDto")),
            "topLabels" to arrayOf(ref("LabeledCountDto")),
            "motion" to (ref("MotionCountersDto") + mapOf("nullable" to true, "description" to
                "The motion pipeline's own counters, since the app process started; absent on a device without them")),
            required = listOf("last24h", "last7d", "allTime", "perDay", "totalEvents", "topZones", "topLabels"),
            fixture = "detection-stats.json",
        ),
        "MotionCountersDto" to schema(
            "sinceMs" to intSchema("When the counting started (the app process's start), wall-clock ms"),
            "episodes" to intSchema("Motion episodes the detector reported"),
            "gatePassed" to intSchema("Episodes the gate let through on a class at or above the floor"),
            "gateSuppressed" to intSchema("Episodes the gate suppressed: two frames with nothing allowed"),
            "gateNoVerdict" to intSchema("Episodes that passed with no verdict: no model, a failed inference, or no frame"),
            "sessions" to intSchema("Motion sessions that opened — one event each"),
            "rebaselines" to intSchema("Samples that re-seeded both backgrounds because most of the grid changed at once"),
            required = listOf("sinceMs", "episodes", "gatePassed", "gateSuppressed", "gateNoVerdict", "sessions", "rebaselines"),
            fixture = "detection-stats.json#/motion",
        ),
        "MotionLiveDto" to schema(
            "stale" to boolSchema("No sample in the last two seconds (camera off, detection idle): nothing below is current"),
            "cols" to (intSchema("The upright grid's columns") + mapOf("nullable" to true)),
            "rows" to (intSchema("The upright grid's rows") + mapOf("nullable" to true)),
            "changed" to (stringSchema(
                "The changed cells, bit-packed row-major from the upright picture's top-left (MSB first), base64",
            ) + mapOf("nullable" to true)),
            "changedCells" to (intSchema("Changed cells inside the zones: the count an episode is judged by") + mapOf("nullable" to true)),
            "threshold" to (mapOf("type" to "number", "nullable" to true, "description" to "The luma distance a cell had to move to count as changed")),
            "minAreaCells" to (intSchema("Changed cells an episode needs at the current sensitivity") + mapOf("nullable" to true)),
            "hit" to (boolSchema("Whether this sample alone cleared the minimum area") + mapOf("nullable" to true)),
            "active" to (boolSchema("Whether a motion episode is open") + mapOf("nullable" to true)),
            "detections" to arrayOf(ref("MotionDetectionDto")),
            required = listOf("stale", "detections"),
            fixture = "motion-live.json",
        ),
        "MotionDetectionDto" to schema(
            "label" to stringSchema(),
            "score" to mapOf("type" to "number"),
            "box" to (ref("MotionBoxDto") + mapOf("nullable" to true)),
            required = listOf("label", "score"),
            fixture = "motion-live.json#/detections/0",
        ),
        "MotionBoxDto" to schema(
            "left" to mapOf("type" to "number"),
            "top" to mapOf("type" to "number"),
            "right" to mapOf("type" to "number"),
            "bottom" to mapOf("type" to "number", "description" to "Each edge a 0..1 fraction of the upright picture, from its top-left"),
            required = listOf("left", "top", "right", "bottom"),
            fixture = "motion-live.json#/detections/0/box",
        ),
        "SuppressedEpisodesResponseDto" to schema(
            "entries" to arrayOf(ref("SuppressedEpisodeDto")),
            "cap" to intSchema("How many entries the record keeps at most"),
            required = listOf("entries", "cap"),
            fixture = "suppressed-episodes.json",
        ),
        "SuppressedEpisodeDto" to schema(
            "id" to stringSchema(),
            "timestampMs" to intSchema(),
            "labels" to mapOf(
                "type" to "object",
                "additionalProperties" to mapOf("type" to "number"),
                "description" to "Every label the gate's last frame found, with its score — whatever the confidence floor",
            ),
            "zones" to arrayOf(stringSchema()),
            "changedCells" to (intSchema("Changed cells inside the zones when the episode opened") + mapOf("nullable" to true)),
            "threshold" to (mapOf("type" to "number", "nullable" to true, "description" to "The luma threshold the episode was judged by")),
            "snapshotUrl" to stringSchema("GET route of the snapshot: `/api/detection/suppressed/{id}/snapshot`"),
            required = listOf("id", "timestampMs", "labels", "zones", "snapshotUrl"),
            fixture = "suppressed-episodes.json#/entries/0",
        ),
        "SuppressedSnapshotResponseDto" to schema(
            "snapshotJpegBase64" to (stringSchema("Downscaled frame at the time of the suppression") + mapOf("nullable" to true)),
            fixture = "suppressed-snapshot.json",
        ),
        "DailyCountDto" to schema(
            "day" to stringSchema("`YYYY-MM-DD`, UTC"),
            "count" to intSchema(),
            required = listOf("day", "count"),
            fixture = "detection-stats.json#/perDay/0",
        ),
        "LabeledCountDto" to schema(
            "label" to stringSchema(),
            "count" to intSchema(),
            required = listOf("label", "count"),
            fixture = "detection-stats.json#/topZones/0",
        ),
        "SystemInfoResponseDto" to schema(
            "appVersion" to stringSchema(),
            "deviceModel" to stringSchema(),
            "deviceManufacturer" to stringSchema(),
            "androidVersion" to stringSchema(),
            "sdkInt" to intSchema(),
            "osUptimeMs" to intSchema(),
            "processUptimeMs" to intSchema(),
            "battery" to ref("BatteryDetailDto"),
            "storage" to ref("StorageInfoDto"),
            "torchStrengthMaxLevel" to intSchema(),
            "canScheduleExactAlarms" to boolSchema("AlarmManager.canScheduleExactAlarms(); absent below API 31"),
            "isIgnoringBatteryOptimizations" to boolSchema("The app is on the battery-optimization allowlist (the Unrestricted state)"),
            "isDeviceInDozeMode" to boolSchema("The device is in doze (device-idle) mode at snapshot time"),
            "batteryOptimizationState" to stringSchema("`UNRESTRICTED` | `OPTIMIZED` | `RESTRICTED` — the Settings > Battery per-app state"),
            "crashRelaunch" to (ref("CrashRelaunchTelemetryDto") +
                mapOf("nullable" to true, "description" to "The crash-relaunch loop guard: crashCount + state (`ARM` | `BACKOFF` | `GIVE_UP`)")),
            "heartbeat" to (ref("HeartbeatTelemetryDto") +
                mapOf("nullable" to true, "description" to "The alarm heartbeat: armed, misses, and the last escalation tier")),
            required = listOf("appVersion", "deviceModel", "deviceManufacturer", "androidVersion", "sdkInt", "osUptimeMs", "processUptimeMs", "battery", "storage", "isIgnoringBatteryOptimizations", "isDeviceInDozeMode", "batteryOptimizationState"),
            fixture = "system.json",
        ),
        "BatteryDetailDto" to schema(
            "level" to intSchema(),
            "isCharging" to boolSchema(),
            "temperatureTenthsC" to (intSchema("Tenths of a degree Celsius, as the platform reports it; omitted when absent") +
                mapOf("nullable" to true)),
            "voltageMillivolts" to (intSchema("Millivolts; omitted when absent") +
                mapOf("nullable" to true)),
            "health" to (stringSchema("The platform's health constant name (`good`, `overheat`, …); omitted when unknown") +
                mapOf("nullable" to true)),
            "batteryChargeCounterMah" to (intSchema("The battery charge counter in mAh; omitted when the device does not report it") +
                mapOf("nullable" to true)),
            "batteryCurrentMicroAmps" to (intSchema("The instant battery current in microamperes, signed as the platform reports it; omitted when unsupported") +
                mapOf("nullable" to true)),
            "batteryCycleCount" to (intSchema("The charge-cycle count (API 34+); omitted below Android 14 or when untracked") +
                mapOf("nullable" to true)),
            required = listOf("level", "isCharging"),
            fixture = "system.json#/battery",
        ),
        "StorageInfoDto" to schema(
            "usedBytes" to intSchema(),
            "quotaBytes" to intSchema(),
            "freeBytes" to intSchema(),
            "totalBytes" to intSchema(),
            required = listOf("usedBytes", "quotaBytes", "freeBytes", "totalBytes"),
            fixture = "system.json#/storage",
        ),
        "CrashRelaunchTelemetryDto" to schema(
            "crashCount" to intSchema(),
            "state" to stringSchema("`ARM` | `BACKOFF` | `GIVE_UP`"),
            required = listOf("crashCount", "state"),
            fixture = "system.json#/crashRelaunch",
        ),
        "HeartbeatTelemetryDto" to schema(
            "armed" to boolSchema(),
            "misses" to intSchema(),
            "tier" to (stringSchema("The last escalation tier (`SOFT` | `MEDIUM` | `SOFT_RESTART` | `RELAUNCH`); omitted until a verdict exists") +
                mapOf("nullable" to true)),
            required = listOf("armed", "misses"),
            fixture = "system.json#/heartbeat",
        ),
        "AuditLogResponseDto" to schema(
            "entries" to arrayOf(ref("AuditEntryDto")),
            "total" to intSchema(),
            required = listOf("entries", "total"),
            fixture = "audit-log.json",
        ),
        "AuditEntryDto" to schema(
            "timestampMs" to intSchema(),
            "action" to stringSchema("`\"POST /api/settings\"`, `login.failed`, …"),
            "detail" to stringSchema(),
            "outcome" to stringSchema("`ok` | `error`"),
            "remoteIp" to stringSchema("The address the request came from; empty where none is known and on entries recorded before the field existed"),
            required = listOf("timestampMs", "action", "detail", "outcome", "remoteIp"),
            fixture = "audit-log.json#/entries/0",
        ),
        "AuthConfigDto" to schema(
            "enabled" to boolSchema(),
            "username" to stringSchema("Admin sessions only on GET; viewer sessions get the redacted view"),
            "password" to stringSchema("Write-only on PUT; always blank on GET"),
            "viewerEnabled" to boolSchema(),
            "viewerUsername" to stringSchema(),
            "viewerPassword" to stringSchema("Write-only on PUT; always blank on GET"),
            "viewerConfigured" to boolSchema(),
            "sessionsExpire" to (
                boolSchema("Whether admin sign-ins run out after 24 hours (issue #41); always sent on GET, and left out on a write it keeps the stored value")
                    + mapOf("nullable" to true)
                ),
            "viewerSessionsExpire" to (
                boolSchema("Whether viewer sign-ins run out after 24 hours (issue #41); always sent on GET, and left out on a write it keeps the stored value")
                    + mapOf("nullable" to true)
                ),
            "trustForwardedClientIp" to (
                boolSchema("Whether a reverse proxy's X-Forwarded-For / X-Real-IP headers may name the caller in the recorded addresses (issue #41); always sent on GET, and left out on a write it keeps the stored value")
                    + mapOf("nullable" to true)
                ),
            required = listOf("enabled", "username", "password", "viewerEnabled", "viewerPassword", "viewerConfigured"),
            fixture = "auth-config.json",
        ),
        "SessionListResponse" to schema(
            "sessions" to arrayOf(
                schema(
                    "tokenPrefix" to stringSchema("The first 12 hex characters of the session token — the revocation id for DELETE /api/auth/sessions/{sessionId}, which revokes every session sharing it"),
                    "expiresAtMs" to (
                        intSchema("Session expiry, epoch milliseconds; absent when the session never runs out (issue #41)")
                            + mapOf("nullable" to true)
                        ),
                    "role" to stringSchema("`admin` | `viewer`"),
                    "remoteIp" to stringSchema("The address the session was signed in from; empty where none was kept and for sessions that predate the field"),
                    required = listOf("tokenPrefix", "role", "remoteIp"),
                ),
            ),
            "count" to intSchema("The number of live sessions"),
            required = listOf("sessions", "count"),
            fixture = "auth-sessions.json",
            description = "The live session list (admin sessions only).",
        ),
        "VapidPublicKeyDto" to schema(
            "publicKey" to stringSchema("base64url, 65-byte uncompressed P-256 point"),
            required = listOf("publicKey"),
            fixture = "vapid-public.json",
        ),
        "PushSubscriptionsResponseDto" to schema(
            "subscriptions" to arrayOf(ref("PushSubscriptionDto")),
            "count" to intSchema(),
            required = listOf("subscriptions", "count"),
            fixture = "push-subscriptions.json",
        ),
        "PushSubscriptionDto" to schema(
            "endpoint" to stringSchema("The push-service endpoint URL"),
            "createdAtMs" to intSchema(),
            required = listOf("endpoint", "createdAtMs"),
            fixture = "push-subscriptions.json#/subscriptions/0",
        ),
        "PushSubscribeRequest" to schema(
            "endpoint" to stringSchema("The push-service endpoint URL"),
            "p256dh" to stringSchema("base64url, 65-byte uncompressed P-256 point — never echoed back by any response"),
            "auth" to stringSchema("base64url, 16-byte auth secret — never echoed back by any response"),
            "labels" to arrayOf(stringSchema("Optional free-form browser label, for forward compatibility")),
            required = listOf("endpoint", "p256dh", "auth"),
        ),
        "UnifiedPushTargetsResponseDto" to schema(
            "targets" to arrayOf(ref("UnifiedPushTargetDto")),
            "count" to intSchema(),
            "maxTargets" to intSchema("The receiver population cap"),
            "vapidPublicKey" to stringSchema("base64url, 65-byte uncompressed P-256 point"),
            required = listOf("targets", "count", "maxTargets", "vapidPublicKey"),
            fixture = "unifiedpush-targets.json",
        ),
        "UnifiedPushTargetDto" to schema(
            "endpoint" to stringSchema("The distributor capability URL (sensitive)"),
            "instance" to stringSchema("The distributor instance the receiver registered on"),
            "label" to (stringSchema("A human-readable target name") + mapOf("nullable" to true)),
            "distributor" to (stringSchema("The distributor package, informational") + mapOf("nullable" to true)),
            "createdAtMs" to intSchema(),
            required = listOf("endpoint", "instance", "createdAtMs"),
            fixture = "unifiedpush-targets.json#/targets/0",
        ),
        "UnifiedPushRegisterRequest" to schema(
            "endpoint" to stringSchema("The RFC 8030 endpoint from the distributor"),
            "p256dh" to stringSchema("base64url, 65-byte uncompressed P-256 point"),
            "auth" to stringSchema("base64url, 16-byte auth secret"),
            "instance" to stringSchema("Distributor instance; blank folds to `default`"),
            "label" to stringSchema("Optional human-readable target name"),
            "distributor" to stringSchema("Optional distributor package name"),
            "replacedEndpoint" to stringSchema("The rotated-away endpoint to retire atomically"),
            required = listOf("endpoint", "p256dh", "auth"),
        ),
        "UnifiedPushRegisterResponseDto" to schema(
            "success" to boolSchema(),
            "count" to intSchema("The receiver count after the attempt"),
            "error" to (stringSchema("The readable rejection reason when success is false") + mapOf("nullable" to true)),
            required = listOf("success"),
        ),
        "UnifiedPushRemoveRequest" to schema(
            "endpoint" to stringSchema("The target endpoint to remove"),
            required = listOf("endpoint"),
        ),
        "UnifiedPushRemoveResponseDto" to schema(
            "success" to boolSchema("The request was well-formed; removal is idempotent"),
            "removed" to boolSchema("A target was actually present"),
            required = listOf("success", "removed"),
            fixture = "unifiedpush-remove.json",
        ),
    )
}
