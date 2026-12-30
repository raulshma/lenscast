package com.raulshma.lenscast.streaming.web

import android.util.Log

/**
 * The Web API seam: one suspend dispatch from the transport (StreamingServer)
 * to the per-domain handlers. Handlers suspend; the server's worker thread
 * awaits — no handler ever blocks a thread pool on Main-dispatched work.
 *
 * [ROUTE_TABLE] is the one declaration of the wire's routes: every
 * (method, path) pair the router answers, the handle that answers it, and the
 * OpenAPI facts of that operation. [dispatch] walks the table and nothing
 * else, and [OpenApiSpec] builds its `paths` from the table and nothing else
 * — so a route that is not a row is neither answered nor documented, and a
 * row is both.
 */
class ApiRouter(
    // The handlers are `internal`, not `private`: the route table's handle
    // lambdas live in the companion object and reach them through the router
    // receiver.
    internal val settings: SettingsWebHandler,
    /** GET/PUT /api/automation — the time-of-day automation state (session-auth-only writes, like settings). */
    internal val automation: AutomationWebHandler,
    /** GET/PUT/DELETE /api/ui/layout — the persisted inspector layout (session-auth-only writes). */
    internal val uiLayout: WebUiLayoutWebHandler,
    internal val status: StatusWebHandler,
    internal val stream: StreamWebHandler,
    internal val capture: CaptureWebHandler,
    internal val lens: LensWebHandler,
    internal val interval: IntervalCaptureWebHandler,
    internal val recording: RecordingWebHandler,
    /** GET /api/recordings/sessions — the NVR day timeline. */
    internal val recordingSessions: RecordingSessionsWebHandler,
    internal val gallery: GalleryWebHandler,
    internal val deterrence: DeterrenceWebHandler,
    internal val detectionEvents: DetectionEventsWebHandler,
    /** The motion diagnostics reads (/api/detection/motion/live, /api/detection/suppressed). */
    internal val motionDiagnostics: MotionDiagnosticsWebHandler,
    internal val auth: AuthWebHandler,
    internal val audit: AuditWebHandler,
    internal val detectionTest: DetectionTestWebHandler,
    /** The motion-capture pair (POST /api/detection/capture, /capture/stop). */
    internal val motionCapture: MotionCaptureWebHandler,
    /** The read-only /api/system diagnostics snapshot. */
    internal val system: SystemWebHandler,
    /** The /api/push Web Push subscription routes (session-only). */
    internal val push: PushWebHandler,
    /** The /api/push/unifiedpush receiver routes (POSTs token-writable). */
    internal val unifiedPush: UnifiedPushWebHandler,
    /** The Automation Test's arm/restore pair (POST /api/automation/test, /restore). */
    internal val automationTest: AutomationTestWebHandler,
    /** The audit trail for mutating dispatches. */
    internal val auditLog: AuditLog,
) {

    suspend fun dispatch(request: ApiRequest): ApiResponse {
        var failure: String? = null
        val response = try {
            route(request) ?: run {
                failure = "not found"
                ApiResponse.notFound()
            }
        } catch (e: Exception) {
            failure = e.message?.take(200) ?: "internal error"
            Log.e(TAG, "API request failed: ${request.method} ${request.path}", e)
            ApiResponse.ok(ApiResponse.error(e))
        }
        auditDispatch(request, failure)
        return response
    }

    /**
     * The table walk: the first row that answers the request's method and
     * matches its path, in table order. A row matches by exact path, or by
     * prefix when its path ends with `/` (the id-suffix routes); no exact row
     * can fall under a prefix row, so table order never trades exact for
     * prefix. A handle that answers null — its own finer path test failed —
     * lets the walk go on. There is no 405 branch: a method mismatch against
     * an otherwise-known path is simply no row.
     */
    private suspend fun route(r: ApiRequest): ApiResponse? =
        ROUTE_TABLE.asSequence()
            .filter { it.answers(r.method) }
            .firstNotNullOfOrNull { row ->
                if (r.path == row.path || (row.isPrefix && r.path.startsWith(row.path))) row.handle(this, r) else null
            }

    /**
     * The audit half of a mutating dispatch: every POST/PUT/DELETE this router
     * answers — dispatched or unknown-route, success or handler error — lands
     * in the trail as `"$method $path"`, the one place a config change from
     * any client (dashboard, API token, automation) is visible, with the
     * address it came from. Failures carry the handler's message. Never let a
     * broken audit write fail the audited request.
     */
    private fun auditDispatch(request: ApiRequest, failure: String?) {
        // Ordinary reads stay untrailed (the journal's 10 s poll fallback
        // would flood the cap); the sensitive-read allow-list — the audit
        // trail itself and the export/config/session reads — is audited
        // like a write so a download is never invisible either.
        if (request.method == ApiMethod.GET && request.path !in SENSITIVE_READS) return
        runCatching {
            auditLog.record(
                action = "${request.method.name} ${request.path}",
                detail = failure.orEmpty(),
                outcome = if (failure == null) AuditEntry.OUTCOME_OK else AuditEntry.OUTCOME_ERROR,
                remoteIp = request.remoteIp,
                actorKind = request.actorKind,
                role = request.actorRole,
                sessionPrefix = request.sessionPrefix,
            )
        }
    }

    companion object {
        private const val TAG = "ApiRouter"

        /**
         * The GET routes whose reads land in the audit trail beside the
         * writes: the trail itself (list + export), the event export, the
         * settings export, and the live-session registry — the reads that
         * disclose configuration or who is signed in.
         */
        val SENSITIVE_READS: Set<String> = setOf(
            "/api/audit",
            "/api/audit/export",
            "/api/detection/events/export",
            "/api/settings/export",
            "/api/auth/sessions",
        )

        /** The suppressed record's snapshot routes, of which the router matches any entry id. */
        private const val SUPPRESSED_SNAPSHOT_PREFIX = "/api/detection/suppressed/"
        private const val SUPPRESSED_SNAPSHOT_SUFFIX = "/snapshot"

        /** The one-event routes' prefix: the id is the segment behind it. */
        private const val DETECTION_EVENT_PREFIX = "/api/detection/events/"

        /**
         * True when this path remainder is one event id — a single segment
         * that is not one of the literal routes sharing the prefix
         * (`export`, `stream`, `ack`, `batch-delete` answer elsewhere, and
         * their handles decline so the walk reaches them).
         */
        private fun String.isEventIdSegment(): Boolean =
            isNotEmpty() && !contains('/') && this !in EVENT_LITERAL_SEGMENTS

        private val EVENT_LITERAL_SEGMENTS = setOf("export", "stream", "ack", "batch-delete")

        /** One entry's snapshot route: the shape the router answers, and the one the record's entries name. */
        fun suppressedSnapshotRoute(id: String): String = "$SUPPRESSED_SNAPSHOT_PREFIX$id$SUPPRESSED_SNAPSHOT_SUFFIX"

        /** The `YYYY-MM-DD` query-filter schema the day parameters share. */
        private val DATE_PATTERN: Map<String, Any?> = mapOf("type" to "string", "pattern" to "^\\d{4}-\\d{2}-\\d{2}$")

        /** The export's answer: a CSV document by default, a bare JSON array for `format=json`. */
        private val EXPORT_RESPONSES: Map<String, Any?> = mapOf(
            "200" to mapOf(
                "description" to "`text/csv` (default) or a JSON array for `format=json`",
                "content" to mapOf(
                    "text/csv" to mapOf(
                        "schema" to mapOf("type" to "string", "description" to "RFC 4180 CSV with a header row"),
                    ),
                    "application/json" to mapOf(
                        "schema" to mapOf(
                            "type" to "array",
                            "items" to mapOf("\$ref" to "#/components/schemas/DetectionEventDto"),
                        ),
                    ),
                ),
            ),
        )

        /** The audit export's answer: a CSV document by default, a bare JSON array for `format=json`. */
        private val AUDIT_EXPORT_RESPONSES: Map<String, Any?> = mapOf(
            "200" to mapOf(
                "description" to "`text/csv` (default) or a JSON array for `format=json`",
                "content" to mapOf(
                    "text/csv" to mapOf(
                        "schema" to mapOf("type" to "string", "description" to "RFC 4180 CSV with a header row"),
                    ),
                    "application/json" to mapOf(
                        "schema" to mapOf(
                            "type" to "array",
                            "items" to mapOf("\$ref" to "#/components/schemas/AuditEntryDto"),
                        ),
                    ),
                ),
            ),
        )

        /** The document route's answer: the OpenAPI document itself, as a JSON string. */
        private val DOCUMENT_RESPONSES: Map<String, Any?> = mapOf(
            "200" to mapOf(
                "description" to "The OpenAPI 3.1 document itself",
                "content" to mapOf("application/json" to mapOf("schema" to mapOf("type" to "string"))),
            ),
        )

        /** The routing table, grouped by section. See [Route] for what one row declares. */
        val ROUTE_TABLE: List<Route> = listOf(
            // ── settings ──
            Route(
                method = ApiMethod.GET, path = "/api/settings",
                summary = "Read the full settings document",
                tags = listOf("settings"),
                result = "SettingsResponseDto",
                handle = { ApiResponse.ok(settings.get()) },
            ),
            Route(
                method = ApiMethod.PUT, path = "/api/settings",
                summary = "Save settings (fields present in a section apply; omitted fields keep their "
                          + "stored values)",
                tags = listOf("settings"),
                body = "SettingsUpdateRequestDto",
                result = "SuccessResponse",
                handle = { r -> ApiResponse.ok(settings.put(r.body)) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/settings",
                summary = "Save settings (alias of PUT)",
                tags = listOf("settings"),
                body = "SettingsUpdateRequestDto",
                result = "SuccessResponse",
                handle = { r -> ApiResponse.ok(settings.put(r.body)) },
            ),
            Route(
                method = ApiMethod.GET, path = "/api/settings/export",
                summary = "Download the versioned settings export envelope",
                tags = listOf("settings"),
                result = "SettingsExportDto",
                handle = { ApiResponse.ok(settings.export()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/settings/import",
                summary = "Import a settings export envelope (or a bare settings document)",
                tags = listOf("settings"),
                body = "SettingsExportDto",
                result = "SuccessResponse",
                handle = { r -> ApiResponse.ok(settings.import(r.body)) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/settings/ml-model/download",
                summary = "Request the on-demand object-detection model download (idempotent)",
                tags = listOf("settings"),
                result = "SuccessResponse",
                handle = { ApiResponse.ok(settings.downloadModel()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/settings/audio-model/download",
                summary = "Request the on-demand sound-classification (YAMNet) model download "
                          + "(idempotent)",
                tags = listOf("settings"),
                result = "SuccessResponse",
                handle = { ApiResponse.ok(settings.downloadAudioModel()) },
            ),

            // ── automation ──
            Route(
                method = ApiMethod.GET, path = "/api/automation",
                summary = "The automation state: the master toggle, the configured rules, and the "
                          + "read-only catalogs (actions, triggers, conditions)",
                tags = listOf("automation"),
                result = "AutomationStateDto",
                handle = { ApiResponse.ok(automation.get()) },
            ),
            Route(
                method = ApiMethod.PUT, path = "/api/automation",
                summary = "Save the master toggle and the rule list (catalog is read-only; rules "
                          + "sanitize through the schedule policy)",
                tags = listOf("automation"),
                body = "AutomationUpdateRequestDto",
                result = "AutomationStateDto",
                handle = { r -> ApiResponse.ok(automation.put(r.body)) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/automation",
                summary = "Save the automation state (alias of PUT)",
                tags = listOf("automation"),
                body = "AutomationUpdateRequestDto",
                result = "AutomationStateDto",
                handle = { r -> ApiResponse.ok(automation.put(r.body)) },
            ),

            // ── ui ──
            Route(
                method = ApiMethod.GET, path = "/api/ui/layout",
                summary = "Read the persisted inspector column, ordered sections, and custom presets",
                tags = listOf("ui"),
                result = "WebUiLayoutDto",
                handle = { ApiResponse.ok(uiLayout.get()) },
            ),
            Route(
                method = ApiMethod.PUT, path = "/api/ui/layout",
                summary = "Save the sanitized inspector layout (administrator session only)",
                tags = listOf("ui"),
                body = "WebUiLayoutDto",
                result = "WebUiLayoutDto",
                handle = { r -> ApiResponse.ok(uiLayout.put(r.body)) },
            ),
            Route(
                method = ApiMethod.DELETE, path = "/api/ui/layout",
                summary = "Restore and return the default inspector layout (administrator session only)",
                tags = listOf("ui"),
                result = "WebUiLayoutDto",
                handle = { ApiResponse.ok(uiLayout.reset()) },
            ),

            // ── status ──
            Route(
                method = ApiMethod.GET, path = "/api/status",
                summary = "The live device snapshot (streaming, thermal, battery, camera, watchdog, "
                          + "network)",
                tags = listOf("status"),
                result = "StatusResponseDto",
                handle = { ApiResponse.ok(status.get()) },
            ),

            // ── system ──
            Route(
                method = ApiMethod.GET, path = "/api/system",
                summary = "The read-only triage snapshot (build, device, uptimes, battery and storage "
                          + "facts)",
                tags = listOf("system"),
                result = "SystemInfoResponseDto",
                handle = { ApiResponse.ok(system.get()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/system/restart",
                summary = "Restart the app: pre-check the exact-alarm grant (typed refusal without "
                          + "quitting when ungranted), schedule the relaunch, run the quit teardown, "
                          + "answer OK. `?mode=soft` launches the in-process soft-restart ladder instead "
                          + "(server stop → camera rebind → re-arm of the persisted-enabled outputs, no "
                          + "process death — the camera-preserving tier); absent or `process` keeps the "
                          + "deep restart. The soft answer acknowledges the request (`mode:\"soft\"`) "
                          + "before the ladder runs — its stop step tears down the listener socket the "
                          + "request rode on, so the ladder is awaited off the request thread; the "
                          + "acknowledgment is the device's last word — a ladder failure surfaces "
                          + "through the dashboard's poll fallback, not this answer",
                tags = listOf("system"),
                parameters = listOf(
                    RouteParameter(
                        "mode",
                        "`soft` = the in-process soft-restart ladder (no process death); absent or " +
                            "`process` = the deep quit-and-relaunch restart",
                    ),
                ),
                result = "SystemRestartResponse",
                handle = { r -> ApiResponse.ok(system.restart(r.query["mode"])) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/system/reset-camera",
                summary = "Reset the camera subsystem: one bounded rebind through the "
                          + "CameraErrorPolicy budget (the same lever the error observer spends) — the "
                          + "server NEVER stops. The verdict field tells the dashboard whether the lever "
                          + "fired (REBIND), the taxonomy says reboot the phone (REBOOT_REQUIRED), the "
                          + "camera is gone (WAIT_CAMERA_ADDED), or the budget is spent (CAMERAX_HANDLES)",
                tags = listOf("system"),
                result = "CameraResetResponse",
                handle = { ApiResponse.ok(system.resetCamera()) },
            ),

            // ── camera ──
            Route(
                method = ApiMethod.GET, path = "/api/camera/lenses",
                summary = "List the device's lenses and the selected one",
                tags = listOf("camera"),
                result = "LensesResponseDto",
                handle = { ApiResponse.ok(lens.getLenses()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/camera/lens",
                summary = "Select a lens by index",
                tags = listOf("camera"),
                body = "LensSelectRequest",
                result = "SuccessResponse",
                handle = { r -> ApiResponse.ok(lens.selectLens(r.body)) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/camera/focus",
                summary = "Tap to focus at normalized coordinates",
                tags = listOf("camera"),
                body = "TapFocusRequest",
                result = "SuccessResponse",
                handle = { r -> ApiResponse.ok(lens.tapFocus(r.body)) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/camera/zoom",
                summary = "Set the zoom ratio",
                tags = listOf("camera"),
                body = "ZoomRequest",
                result = "SuccessResponse",
                handle = { r -> ApiResponse.ok(lens.setZoom(r.body)) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/camera/torch",
                summary = "Set the torch state (explicit body required)",
                tags = listOf("camera"),
                body = "TorchRequest",
                result = "SuccessResponse",
                handle = { r -> ApiResponse.ok(lens.setTorch(r.body)) },
            ),

            // ── stream ──
            Route(
                method = ApiMethod.GET, path = "/api/stream/clients",
                summary = "List connected clients on every lane (HTTP ids incl. muxed-TS, RTSP sessions, "
                          + "WHEP/H264/HLS counts, push connected-phase)",
                tags = listOf("stream"),
                result = "StreamClientsResponseDto",
                handle = { ApiResponse.ok(stream.listClients()) },
            ),
            Route(
                method = ApiMethod.DELETE, path = "/api/stream/clients/", specPath = "/api/stream/clients/{clientId}",
                summary = "Kick one connected client by id",
                tags = listOf("stream"),
                parameters = listOf(RouteParameter("clientId", "The client id (`mjpeg_*`, `ts_*`, or an RTSP session id)")),
                result = "StreamActionResponse",
                handle = { r -> ApiResponse.ok(stream.kickClient(r.path.removePrefix("/api/stream/clients/"))) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/stream/start",
                summary = "Start the enabled outputs (web + RTSP)",
                tags = listOf("stream"),
                result = "StreamActionResponse",
                handle = { ApiResponse.ok(stream.startAll()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/stream/resume",
                summary = "Resume the enabled outputs (alias of /api/stream/start)",
                tags = listOf("stream"),
                result = "StreamActionResponse",
                handle = { ApiResponse.ok(stream.startAll()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/stream/stop",
                summary = "Stop the live outputs and the session",
                tags = listOf("stream"),
                result = "StreamActionResponse",
                handle = { ApiResponse.ok(stream.stopAll()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/stream/web/start",
                summary = "Start the web (MJPEG/HLS) output",
                tags = listOf("stream"),
                result = "StreamActionResponse",
                handle = { ApiResponse.ok(stream.startWeb()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/stream/web/stop",
                summary = "Stop the web output",
                tags = listOf("stream"),
                result = "StreamActionResponse",
                handle = { ApiResponse.ok(stream.stopWeb()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/stream/rtsp/start",
                summary = "Start the RTSP output",
                tags = listOf("stream"),
                result = "StreamActionResponse",
                handle = { ApiResponse.ok(stream.startRtsp()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/stream/rtsp/stop",
                summary = "Stop the RTSP output",
                tags = listOf("stream"),
                result = "StreamActionResponse",
                handle = { ApiResponse.ok(stream.stopRtsp()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/stream/rtmp/start",
                summary = "Start the RTMP push output",
                tags = listOf("stream"),
                result = "StreamActionResponse",
                handle = { ApiResponse.ok(stream.startRtmp()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/stream/rtmp/stop",
                summary = "Stop the RTMP push output",
                tags = listOf("stream"),
                result = "StreamActionResponse",
                handle = { ApiResponse.ok(stream.stopRtmp()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/stream/whip/start",
                summary = "Start the WHIP push output",
                tags = listOf("stream"),
                result = "StreamActionResponse",
                handle = { ApiResponse.ok(stream.startWhip()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/stream/whip/stop",
                summary = "Stop the WHIP push output",
                tags = listOf("stream"),
                result = "StreamActionResponse",
                handle = { ApiResponse.ok(stream.stopWhip()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/stream/srt/start",
                summary = "Start the SRT push output",
                tags = listOf("stream"),
                result = "StreamActionResponse",
                handle = { ApiResponse.ok(stream.startSrt()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/stream/srt/stop",
                summary = "Stop the SRT push output",
                tags = listOf("stream"),
                result = "StreamActionResponse",
                handle = { ApiResponse.ok(stream.stopSrt()) },
            ),

            // ── capture ──
            Route(
                method = ApiMethod.POST, path = "/api/capture",
                summary = "Capture one photo to the gallery",
                tags = listOf("capture"),
                result = "CaptureResponse",
                handle = { ApiResponse.ok(capture.capturePhoto()) },
            ),
            Route(
                method = ApiMethod.GET, path = "/api/capture/interval/status",
                summary = "The interval-capture series' status",
                tags = listOf("capture"),
                result = "IntervalCaptureStatusDto",
                handle = { ApiResponse.ok(interval.status()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/capture/interval/start",
                summary = "Start an interval-capture series",
                tags = listOf("capture"),
                body = "IntervalCaptureConfig",
                result = "SuccessResponse",
                handle = { r -> ApiResponse.ok(interval.start(r.body)) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/capture/interval/stop",
                summary = "Stop the running interval-capture series",
                tags = listOf("capture"),
                result = "SuccessResponse",
                handle = { ApiResponse.ok(interval.stop()) },
            ),

            // ── recording ──
            Route(
                method = ApiMethod.GET, path = "/api/recording/status",
                summary = "The recording state (live, elapsed, scheduled)",
                tags = listOf("recording"),
                result = "RecordingStatusDto",
                handle = { ApiResponse.ok(recording.status()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/recording/start",
                summary = "Start (or schedule) a recording. A start over a live, draining, or "
                          + "already-starting recording is refused — the device would have dropped it — "
                          + "with `success:false` and a typed `reason` instead of a success that "
                          + "described no recording",
                tags = listOf("recording"),
                body = "RecordingConfig",
                result = "RecordingStartResponse",
                handle = { r -> ApiResponse.ok(recording.start(r.body)) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/recording/stop",
                summary = "Stop the live recording",
                tags = listOf("recording"),
                result = "SuccessResponse",
                handle = { ApiResponse.ok(recording.stop()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/recording/cancel-schedule",
                summary = "Cancel a pending scheduled start without touching a live recording",
                tags = listOf("recording"),
                result = "SuccessResponse",
                handle = { ApiResponse.ok(recording.cancelSchedule()) },
            ),
            Route(
                method = ApiMethod.GET, path = "/api/recordings/sessions",
                summary = "The NVR day timeline: the requested local day's recordings as sessions",
                tags = listOf("recording"),
                parameters = listOf(
                    RouteParameter("day", "Local calendar day, `YYYY-MM-DD`; absent means today", DATE_PATTERN),
                    RouteParameter("type", "Filter markers by event type"),
                    RouteParameter("label", "Comma-separated marker labels (any match)"),
                ),
                result = "RecordingSessionsResponseDto",
                handle = { r ->
                    ApiResponse.ok(recordingSessions.sessions(r.query["day"], r.query["type"], r.query["label"]))
                },
            ),

            // ── gallery ──
            Route(
                method = ApiMethod.GET, path = "/api/gallery",
                summary = "The paginated media gallery",
                tags = listOf("gallery"),
                parameters = listOf(
                    RouteParameter("type", "`PHOTO` or `VIDEO`"),
                    RouteParameter("page", "Zero-based page", mapOf("type" to "integer")),
                    RouteParameter("pageSize", "Items per page", mapOf("type" to "integer")),
                    RouteParameter("q", "File-name substring filter"),
                    RouteParameter("favorite", "Only favorites when `true`", mapOf("type" to "boolean")),
                    RouteParameter("order", "`newest` (default) | `oldest`"),
                ),
                result = "GalleryResponseDto",
                handle = { r ->
                    ApiResponse.ok(
                        gallery.getGallery(
                            type = r.query["type"],
                            page = r.query["page"]?.toIntOrNull() ?: 0,
                            pageSize = r.query["pageSize"]?.toIntOrNull() ?: 0,
                            query = r.query["q"],
                            favoriteOnly = r.query["favorite"] == "true",
                            order = r.query["order"],
                        ),
                    )
                },
            ),
            Route(
                method = ApiMethod.DELETE, path = "/api/media/", specPath = "/api/media/{mediaId}",
                summary = "Delete one media item (and its store row)",
                tags = listOf("gallery"),
                parameters = listOf(RouteParameter("mediaId", "The media id (the gallery item id)")),
                result = "SuccessResponse",
                handle = { r -> ApiResponse.ok(gallery.deleteMedia(r.path.removePrefix("/api/media/"))) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/media/batch-delete",
                summary = "Delete many media items",
                tags = listOf("gallery"),
                body = "BatchDeleteRequest",
                result = "BatchDeleteResponse",
                handle = { r -> ApiResponse.ok(gallery.batchDelete(r.body)) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/media/batch-favorite",
                summary = "Set the favorite flag on many media items",
                tags = listOf("gallery"),
                body = "BatchFavoriteRequest",
                result = "BatchFavoriteResponse",
                handle = { r -> ApiResponse.ok(gallery.batchFavorite(r.body)) },
            ),

            // ── detection ──
            Route(
                method = ApiMethod.GET, path = "/api/detection/events",
                summary = "The persisted detection-event feed (newest first)",
                tags = listOf("detection"),
                parameters = listOf(
                    RouteParameter("limit", "Page size (clamped 1..200, default 50)", mapOf("type" to "integer")),
                    RouteParameter("type", "`motion` | `sound` | `tamper`"),
                    RouteParameter("day", "Local calendar day filter, `YYYY-MM-DD`", DATE_PATTERN),
                    RouteParameter("beforeId", "Cursor anchor: the page strictly after this event id"),
                    RouteParameter("order", "`newest` (default) | `oldest`"),
                    RouteParameter("zone", "Comma-separated zone names (any match)"),
                    RouteParameter("label", "Comma-separated ML/sound labels (any match)"),
                    RouteParameter("action", "Comma-separated dispatched actions (any match)"),
                    RouteParameter("gateOutcome", "`passed` | `no_verdict` | `off`"),
                    RouteParameter("hasClip", "Only events with a linked clip", mapOf("type" to "boolean")),
                    RouteParameter("hasPhoto", "Only events with a linked photo", mapOf("type" to "boolean")),
                    RouteParameter("acknowledged", "Only read (`true`) or only unread (`false`) events", mapOf("type" to "boolean")),
                    RouteParameter("q", "Substring over id, zones, labels, actions, file names"),
                    RouteParameter("from", "Range start, epoch milliseconds (inclusive)", mapOf("type" to "integer")),
                    RouteParameter("to", "Range end, epoch milliseconds (exclusive)", mapOf("type" to "integer")),
                ),
                result = "DetectionEventsResponseDto",
                handle = { r -> ApiResponse.ok(detectionEvents.listQuery(r.query)) },
            ),
            Route(
                method = ApiMethod.DELETE, path = "/api/detection/events",
                summary = "Clear the whole event log",
                tags = listOf("detection"),
                result = "SuccessResponse",
                handle = { ApiResponse.ok(detectionEvents.clear()) },
            ),
            Route(
                method = ApiMethod.GET, path = "/api/detection/events/export",
                summary = "Download the event log as CSV (default) or a bare JSON array; snapshots "
                          + "omitted",
                tags = listOf("detection"),
                parameters = listOf(
                    RouteParameter("format", "`csv` (default) or `json`"),
                    RouteParameter("type", "`motion` | `sound` | `tamper`"),
                    RouteParameter("zone", "Comma-separated zone names (any match)"),
                    RouteParameter("label", "Comma-separated labels (any match)"),
                    RouteParameter("action", "Comma-separated dispatched actions (any match)"),
                    RouteParameter("gateOutcome", "`passed` | `no_verdict` | `off`"),
                    RouteParameter("hasClip", "Only events with a linked clip", mapOf("type" to "boolean")),
                    RouteParameter("hasPhoto", "Only events with a linked photo", mapOf("type" to "boolean")),
                    RouteParameter("acknowledged", "Only read or only unread events", mapOf("type" to "boolean")),
                    RouteParameter("q", "Substring filter, as on the list read"),
                    RouteParameter("day", "Local calendar day filter, `YYYY-MM-DD`", DATE_PATTERN),
                    RouteParameter("from", "Range start, epoch milliseconds (inclusive)", mapOf("type" to "integer")),
                    RouteParameter("to", "Range end, epoch milliseconds (exclusive)", mapOf("type" to "integer")),
                    RouteParameter("order", "`newest` (default) | `oldest`"),
                ),
                responses = EXPORT_RESPONSES,
                handle = { r -> detectionEvents.exportQuery(r.query) },
            ),
            Route(
                method = ApiMethod.GET, path = DETECTION_EVENT_PREFIX, specPath = "/api/detection/events/{id}",
                summary = "One detection event by id (feed shape)",
                tags = listOf("detection"),
                parameters = listOf(RouteParameter("id", "The event id")),
                result = "DetectionEventDto",
                handle = { r ->
                    r.path.removePrefix(DETECTION_EVENT_PREFIX).takeIf { it.isEventIdSegment() }
                        ?.let { ApiResponse.ok(detectionEvents.getOne(it)) }
                },
            ),
            Route(
                method = ApiMethod.DELETE, path = DETECTION_EVENT_PREFIX, specPath = "/api/detection/events/{id}",
                summary = "Delete one event (log row only; its clip/photo files stay in the gallery)",
                tags = listOf("detection"),
                parameters = listOf(RouteParameter("id", "The event id")),
                result = "DetectionEventMutationResponseDto",
                handle = { r ->
                    r.path.removePrefix(DETECTION_EVENT_PREFIX).takeIf { it.isEventIdSegment() }
                        ?.let { ApiResponse.ok(detectionEvents.deleteOne(it)) }
                },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/detection/events/batch-delete",
                summary = "Delete the named events (log rows only)",
                tags = listOf("detection"),
                body = "BatchDeleteRequest",
                result = "DetectionEventMutationResponseDto",
                handle = { r -> ApiResponse.ok(detectionEvents.batchDelete(r.body)) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/detection/events/ack",
                summary = "Triage events read/unread by ids, or by filter when the body carries one",
                tags = listOf("detection"),
                body = "AckEventsRequestDto",
                result = "DetectionEventMutationResponseDto",
                handle = { r -> ApiResponse.ok(detectionEvents.ackBulk(r.body)) },
            ),
            Route(
                method = ApiMethod.POST, path = DETECTION_EVENT_PREFIX, specPath = "/api/detection/events/{id}/ack",
                summary = "Triage one event read/unread",
                tags = listOf("detection"),
                parameters = listOf(RouteParameter("id", "The event id")),
                body = "AckEventsRequestDto",
                result = "DetectionEventMutationResponseDto",
                handle = { r ->
                    val rest = r.path.removePrefix(DETECTION_EVENT_PREFIX)
                    rest.takeIf { it.endsWith("/ack") }
                        ?.removeSuffix("/ack")
                        ?.takeIf { it.isEventIdSegment() }
                        ?.let { ApiResponse.ok(detectionEvents.ackOne(it, r.body)) }
                },
            ),
            Route(
                method = ApiMethod.GET, path = "/api/detection/stats",
                summary = "The lifetime detection statistics (windows, per-day series, top "
                          + "zones/labels — kept by their own store, past the event log's cap) and the "
                          + "motion pipeline's own counters",
                tags = listOf("detection"),
                result = "DetectionStatsResponseDto",
                handle = { ApiResponse.ok(detectionEvents.stats()) },
            ),
            Route(
                method = ApiMethod.DELETE, path = "/api/detection/stats",
                summary = "Reset the detection statistics to zero; the event log keeps its events",
                tags = listOf("detection"),
                result = "SuccessResponse",
                handle = { ApiResponse.ok(detectionEvents.resetStats()) },
            ),
            Route(
                method = ApiMethod.GET, path = "/api/detection/motion/live",
                summary = "What the motion detector and the ML gate see right now: the changed cells, "
                          + "the level against the minimum area, the threshold, and the gate's boxes. "
                          + "Cheap, and meant to be polled (about 5 Hz) only while someone is watching "
                          + "the live view",
                tags = listOf("detection"),
                result = "MotionLiveDto",
                handle = { ApiResponse.ok(motionDiagnostics.live()) },
            ),
            Route(
                method = ApiMethod.GET, path = "/api/detection/suppressed",
                summary = "The rolling record of episodes the ML gate suppressed — what the gate saw, "
                          + "and a snapshot each; newest first, at most 50. Never part of the event log, "
                          + "and not exported",
                tags = listOf("detection"),
                result = "SuppressedEpisodesResponseDto",
                handle = { ApiResponse.ok(motionDiagnostics.suppressed()) },
            ),
            Route(
                method = ApiMethod.DELETE, path = "/api/detection/suppressed",
                summary = "Clear the suppressed-episode record, snapshots included",
                tags = listOf("detection"),
                result = "SuccessResponse",
                handle = { ApiResponse.ok(motionDiagnostics.clearSuppressed()) },
            ),
            Route(
                method = ApiMethod.GET,
                path = SUPPRESSED_SNAPSHOT_PREFIX,
                specPath = "/api/detection/suppressed/{id}/snapshot",
                summary = "One suppressed episode's snapshot (an empty object when it has none)",
                tags = listOf("detection"),
                parameters = listOf(RouteParameter("id", "The entry's id on the suppressed record")),
                result = "SuppressedSnapshotResponseDto",
                // The id is the segment between the prefix and the `/snapshot`
                // suffix; anything else under the prefix is not a route (null
                // keeps the walk going).
                handle = { r ->
                    r.path.takeIf { it.endsWith(SUPPRESSED_SNAPSHOT_SUFFIX) }?.let {
                        ApiResponse.ok(
                            motionDiagnostics.suppressedSnapshot(
                                it.removePrefix(SUPPRESSED_SNAPSHOT_PREFIX).removeSuffix(SUPPRESSED_SNAPSHOT_SUFFIX),
                            ),
                        )
                    }
                },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/detection/test",
                summary = "Fire one synthetic test alert through the alert sinks (never logged)",
                tags = listOf("detection"),
                result = "DetectionTestResponseDto",
                handle = { ApiResponse.ok(detectionTest.test()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/detection/capture",
                summary = "Start recording what the motion detector sees — every sampled grid, plus "
                          + "the raw Y plane when asked — to the cache, for an off-phone replay. "
                          + "Replaces a running capture and answers at once; /capture/stop answers how "
                          + "it landed.",
                tags = listOf("detection"),
                parameters = listOf(
                    RouteParameter("seconds", "The capture's length limit, 1–30 (default 10)"),
                    RouteParameter(
                        "rawPlanes",
                        "Record the raw Y plane under every grid (default true) — about 9 MB per second " +
                            "at 720p, against 0.15 MB for the grids alone",
                        mapOf("type" to "boolean"),
                    ),
                ),
                result = "MotionCaptureResponseDto",
                handle = { r ->
                    ApiResponse.ok(
                        motionCapture.start(
                            seconds = r.query["seconds"]?.toIntOrNull(),
                            rawPlanes = r.query["rawPlanes"]?.toBooleanStrictOrNull(),
                        ),
                    )
                },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/detection/capture/stop",
                summary = "End the running motion capture — or report the last one, when none is — "
                          + "and answer how it landed",
                tags = listOf("detection"),
                result = "MotionCaptureResponseDto",
                handle = { ApiResponse.ok(motionCapture.stop()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/automation/test",
                summary = "Arm the Automation Test: fire one rule's actions immediately (restore "
                          + "pending, never journaled)",
                tags = listOf("automation"),
                body = "AutomationTestArmRequestDto",
                result = "AutomationTestResponseDto",
                handle = { r -> ApiResponse.ok(automationTest.arm(r.body)) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/automation/test/restore",
                summary = "Restore the armed Automation Test's pre-test state",
                tags = listOf("automation"),
                result = "AutomationTestResponseDto",
                handle = { ApiResponse.ok(automationTest.restore()) },
            ),

            // ── deterrence ──
            Route(
                method = ApiMethod.POST, path = "/api/deterrence/siren",
                summary = "Turn the siren on or off",
                tags = listOf("deterrence"),
                body = "SirenRequest",
                result = "SuccessResponse",
                handle = { r -> ApiResponse.ok(deterrence.setSiren(r.body)) },
            ),

            // ── auth ──
            Route(
                method = ApiMethod.GET, path = "/api/auth/config",
                summary = "The auth configuration (admin sessions only; secrets blank)",
                tags = listOf("auth"),
                result = "AuthConfigDto",
                handle = { r -> ApiResponse.ok(auth.get(r.sessionRole)) },
            ),
            Route(
                method = ApiMethod.PUT, path = "/api/auth/config",
                summary = "Save the auth configuration",
                tags = listOf("auth"),
                body = "AuthConfigDto",
                result = "SuccessResponse",
                handle = { r -> ApiResponse.ok(auth.put(r.body)) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/auth/config",
                summary = "Save the auth configuration (alias of PUT)",
                tags = listOf("auth"),
                body = "AuthConfigDto",
                result = "SuccessResponse",
                handle = { r -> ApiResponse.ok(auth.put(r.body)) },
            ),
            Route(
                method = ApiMethod.GET, path = "/api/auth/sessions",
                summary = "The live sessions (admin sessions only)",
                tags = listOf("auth"),
                result = "SessionListResponse",
                handle = { ApiResponse.ok(auth.listSessions()) },
            ),
            Route(
                method = ApiMethod.DELETE, path = "/api/auth/sessions/", specPath = "/api/auth/sessions/{sessionId}",
                summary = "Revoke one session",
                tags = listOf("auth"),
                parameters = listOf(RouteParameter("sessionId", "The session token id")),
                result = "SuccessResponse",
                handle = { r -> ApiResponse.ok(auth.revokeSession(r.path.removePrefix("/api/auth/sessions/"))) },
            ),

            // ── audit ──
            Route(
                method = ApiMethod.GET, path = "/api/audit",
                summary = "The audit trail (newest first; admin sessions only)",
                tags = listOf("audit"),
                parameters = listOf(
                    RouteParameter("limit", "Page size (default 50, clamped 1..1000)", mapOf("type" to "integer")),
                    RouteParameter("beforeId", "Cursor anchor: the page strictly after this entry id"),
                    RouteParameter("order", "`newest` (default) | `oldest`"),
                    RouteParameter("q", "Substring over action, detail, address, actor fields"),
                    RouteParameter("outcome", "`ok` | `error`"),
                    RouteParameter("actorKind", "`session` | `basic` | `token` | `local`"),
                    RouteParameter("role", "`admin` | `viewer`"),
                    RouteParameter("from", "Range start, epoch milliseconds (inclusive)", mapOf("type" to "integer")),
                    RouteParameter("to", "Range end, epoch milliseconds (exclusive)", mapOf("type" to "integer")),
                ),
                result = "AuditLogResponseDto",
                handle = { r -> ApiResponse.ok(audit.listQuery(r.query)) },
            ),
            Route(
                method = ApiMethod.GET, path = "/api/audit/export",
                summary = "Download the filtered audit trail as CSV (default) or a bare JSON array; "
                          + "admin sessions only",
                tags = listOf("audit"),
                parameters = listOf(
                    RouteParameter("format", "`csv` (default) or `json`"),
                    RouteParameter("q", "Substring filter, as on the list read"),
                    RouteParameter("outcome", "`ok` | `error`"),
                    RouteParameter("actorKind", "`session` | `basic` | `token` | `local`"),
                    RouteParameter("role", "`admin` | `viewer`"),
                    RouteParameter("from", "Range start, epoch milliseconds (inclusive)", mapOf("type" to "integer")),
                    RouteParameter("to", "Range end, epoch milliseconds (exclusive)", mapOf("type" to "integer")),
                    RouteParameter("order", "`newest` (default) | `oldest`"),
                ),
                responses = AUDIT_EXPORT_RESPONSES,
                handle = { r -> audit.export(r.query) },
            ),
            Route(
                method = ApiMethod.DELETE, path = "/api/audit",
                summary = "Clear the audit trail",
                tags = listOf("audit"),
                result = "SuccessResponse",
                handle = { ApiResponse.ok(audit.clear()) },
            ),

            // ── push ──
            Route(
                method = ApiMethod.GET, path = "/api/push/vapid-public",
                summary = "The VAPID public key for `pushManager.subscribe` (public by design)",
                tags = listOf("push"),
                result = "VapidPublicKeyDto",
                handle = { ApiResponse.ok(push.vapidPublicKey()) },
            ),
            Route(
                method = ApiMethod.GET, path = "/api/push/subscriptions",
                summary = "The stored browser subscriptions (session-cookie-only; key material redacted)",
                tags = listOf("push"),
                result = "PushSubscriptionsResponseDto",
                handle = { ApiResponse.ok(push.list()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/push/subscriptions",
                summary = "Subscribe this browser's push endpoint (session-cookie-only; never "
                          + "token-writable)",
                tags = listOf("push"),
                body = "PushSubscribeRequest",
                result = "SuccessResponse",
                handle = { r -> ApiResponse.ok(push.subscribe(r.body)) },
            ),
            Route(
                method = ApiMethod.DELETE, path = "/api/push/subscriptions",
                summary = "Unsubscribe an endpoint (session-cookie-only)",
                tags = listOf("push"),
                parameters = listOf(RouteParameter("endpoint", "The endpoint URL to remove")),
                result = "SuccessResponse",
                handle = { r -> ApiResponse.ok(push.unsubscribe(r.query["endpoint"])) },
            ),
            Route(
                method = ApiMethod.GET, path = "/api/push/unifiedpush",
                summary = "Registered UnifiedPush targets plus the VAPID key for "
                          + "`UnifiedPush.register(vapid=…)`",
                tags = listOf("push"),
                result = "UnifiedPushTargetsResponseDto",
                handle = { ApiResponse.ok(unifiedPush.list()) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/push/unifiedpush",
                summary = "Register or rotate a UnifiedPush receiver endpoint (token-writable; "
                          + "endpoint is the key)",
                tags = listOf("push"),
                body = "UnifiedPushRegisterRequest",
                result = "UnifiedPushRegisterResponseDto",
                handle = { r -> ApiResponse.ok(unifiedPush.register(r.body)) },
            ),
            Route(
                method = ApiMethod.POST, path = "/api/push/unifiedpush/remove",
                summary = "Remove one UnifiedPush endpoint (token-writable and idempotent)",
                tags = listOf("push"),
                body = "UnifiedPushRemoveRequest",
                result = "UnifiedPushRemoveResponseDto",
                handle = { r -> ApiResponse.ok(unifiedPush.remove(r.body)) },
            ),

            // ── spec ──
            Route(
                method = ApiMethod.GET, path = "/api/openapi.json",
                summary = "This document",
                tags = listOf("spec"),
                responses = DOCUMENT_RESPONSES,
                handle = { ApiResponse(200, "application/json", OpenApiSpec.json()) },
            ),
        )
    }
}

/**
 * One route's parameter as the OpenAPI document describes it. A path
 * parameter is one whose `{name}` placeholder stands in the owning
 * route's [Route.specPath]; every other parameter is a query one.
 * The schema defaults to a free-form string.
 */
data class RouteParameter(
    val name: String,
    val description: String,
    val schema: Map<String, Any?> = mapOf("type" to "string"),
)

/**
 * One route as data: what [ApiRouter.dispatch] answers and what the OpenAPI
 * document says about it, in the same row.
 *
 *  - [method] + [path] are what the walk matches. A [path] that ends
 *    with `/` is a prefix row: it matches every request path under
 *    it, and its handle digs the id out itself.
 *  - [specPath] is the path template the document names the operation
 *    by — the same as [path] except for the prefix rows, whose id
 *    segment it spells as a `{param}` placeholder.
 *  - [summary] and [tags] are the operation's; [result] names the
 *    schema of its 200 JSON answer, [body] the schema of its JSON
 *    request body, [parameters] its query/path parameters. A route
 *    whose answer is not one JSON document ([responses]) spells its
 *    own response map instead of a [result].
 *  - [handle] is the dispatch itself. It receives the router, so the
 *    rows read like the `when` branches they replaced, and answers
 *    null only to decline a path the row's own test rejects.
 *
 * Authentication is never written on a row: the document derives each
 * operation's `security` from [TokenWritePolicy] over [method] and
 * [path], the same verdict [com.raulshma.lenscast.streaming.WebAuthGate]
 * enforces on a bearer token.
 *
 * To add a route: add one row. It is dispatched, documented and
 * probed (a row that 404s fails the `WireDocumentTest` probe) from that alone.
 */
data class Route(
    val method: ApiMethod,
    val path: String,
    val specPath: String = path,
    val summary: String,
    val tags: List<String>,
    val result: String? = null,
    val body: String? = null,
    val parameters: List<RouteParameter> = emptyList(),
    val responses: Map<String, Any?>? = null,
    val handle: suspend ApiRouter.(ApiRequest) -> ApiResponse? = { null },
) {
    init {
        require(result != null || responses != null) {
            "Route $method $specPath documents neither a result schema nor its own responses"
        }
    }

    /** A prefix row: its path is the literal everything under it starts with. */
    val isPrefix: Boolean get() = path.endsWith("/")

    /**
     * Whether the walk offers this row a request of [method]. A PUT
     * request is also offered the POST rows: the write paths never
     * distinguished the two verbs (a write path answered both, with
     * `/api/ui/layout` the one PUT-only exception — it declares no
     * POST row), and the document lists each write path under its
     * canonical verb only.
     */
    fun answers(method: ApiMethod): Boolean =
        method == this.method || (method == ApiMethod.PUT && this.method == ApiMethod.POST)
}
