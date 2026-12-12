package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.automation.schedule.AutomationActionSpec
import com.raulshma.lenscast.automation.schedule.AutomationConditionSpec
import com.raulshma.lenscast.automation.schedule.AutomationRule
import com.raulshma.lenscast.automation.schedule.AutomationRuleJson
import com.raulshma.lenscast.automation.schedule.AutomationTriggerKind
import com.raulshma.lenscast.automation.schedule.ConditionMode
import com.raulshma.lenscast.automation.schedule.MissedRunPolicy
import com.raulshma.lenscast.capture.model.FlashMode
import com.raulshma.lenscast.capture.model.IntervalCaptureConfig
import com.raulshma.lenscast.capture.model.RecordingConfig
import com.raulshma.lenscast.capture.model.RecordingQuality
import com.raulshma.lenscast.capture.model.RecordingTrigger
import com.raulshma.lenscast.contracttest.fixtureFile
import com.raulshma.lenscast.contracttest.stringAnyMapAdapter
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.streaming.model.AutomationTestArmRequestDto
import com.raulshma.lenscast.streaming.model.AutomationUpdateRequestDto
import com.raulshma.lenscast.streaming.model.BatchDeleteRequest
import com.raulshma.lenscast.streaming.model.CameraSettingsDto
import com.raulshma.lenscast.streaming.model.ErrorResponse
import com.raulshma.lenscast.streaming.model.LensSelectRequest
import com.raulshma.lenscast.streaming.model.MaskingZoneDto
import com.raulshma.lenscast.streaming.model.MotionZoneDto
import com.raulshma.lenscast.streaming.model.SettingsUpdateRequestDto
import com.raulshma.lenscast.streaming.model.StreamingSettingsDto
import com.raulshma.lenscast.streaming.model.TapFocusRequest
import com.raulshma.lenscast.streaming.model.TorchRequest
import com.raulshma.lenscast.streaming.model.UnifiedPushRegisterResponseDto
import com.raulshma.lenscast.streaming.model.ZonePointDto
import com.raulshma.lenscast.streaming.model.ZonePolygonDto
import com.raulshma.lenscast.streaming.model.ZoomRequest
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The OpenAPI drift guard, three ways:
 *
 *  1. [ApiRouter.ROUTE_TABLE] ↔ router source: every `/api/...` string
 *     literal in ApiRouter.kt must be a declared table path, and every table
 *     path must appear in the source — a route added without a table entry,
 *     or a table entry whose `when` branch is gone, fails.
 *  2. [ApiRouter.ROUTE_TABLE] ↔ live dispatch: every table entry probed
 *     against a stub-wired real router answers non-404 (and an undeclared
 *     path still 404s), so the table never drifts from what the router
 *     actually answers.
 *  3. [ApiRouter.ROUTE_TABLE] ↔ [OpenApiSpec] document: same path sets (via
 *     the specPath templates), same method sets per path, both directions.
 *     The spec's `x-fixture` schemas are additionally checked against the
 *     checked-in contract fixtures STRICTLY: the documented property set and
 *     the fixture's key set must be EQUAL, both directions — a fixture field
 *     without a schema property and a schema property the fixture never
 *     carries both fail. `nullable`-marked properties are the one allowance
 *     (Moshi omits the null on the wire, so the fixture may legitimately
 *     leave them out), and every `required` field must appear in the fixture.
 *  4. Every `$ref` in the document resolves to a defined schema — the
 *     fixture checks above never resolve references, so a route naming a
 *     schema the `schemas` block never defines (a dangling `$ref` in the
 *     served `/api/openapi.json`) would otherwise ship undetected.
 *  5. Every schema in the document is accounted for: fixture-pinned
 *     (`x-fixture`) or pinned by a maximal DTO instance (below) — those
 *     are the only two buckets (every mapper-generated schema also carries
 *     a fixture pin today), so a new schema joins one of them or this
 *     suite fails, and a stale pin (naming a schema the spec no longer
 *     defines, or one that has since gained a fixture pin) fails too.
 *  6. Placement: every operation points at the CORRECT schema. The checks
 *     above prove a route exists, its methods match, and every `$ref`
 *     resolves — swapping `ok("GalleryResponseDto")` for
 *     `ok("DetectionEventsResponseDto")` would pass all of them while the
 *     served spec misdocuments the route. So the expected 200-response
 *     schema (and, where present, the request-body schema) of every
 *     operation is pinned by path+method in a table whose keys must equal
 *     the document's operation set exactly — a new route without a row,
 *     a stale row, or a swapped schema all fail.
 *  7. Nested placement: a property whose schema `$ref`s a fixture-pinned
 *     schema must point at the schema that property's fixture section
 *     names (target section = parent section + `/` + property, allowing
 *     an array-index suffix such as `/events/0`). The handful of reused
 *     schemas (pinned once, referenced from several properties) and the
 *     one cross-fixture reference are accounted for by an explicit,
 *     stale-checked exemption map, so a new mismatch fails closed.
 *  8. Numeric bounds: every `minimum`/`maximum` the DTO schema mapper
 *     derives (`OpenApiDtoSchemaMapper.numericBounds`) is pinned against a
 *     LITERAL table on the served generated schemas — generation only
 *     requires each default to sit INSIDE its span, so swapping e.g.
 *     `jpegQuality` (10..100) with `photoJpegQuality` (60..100) would pass
 *     generation while misdocumenting both; the literal compare fails.
 *     A reverse census (bounded properties on those schemas == table
 *     cells) fails closed on a new bound without a table row.
 */
class OpenApiSpecParityTest {

    // ── 1. route table ↔ router source ──

    @Test
    fun `every api path literal in the router source is a declared route`() {
        val source = routerSource()
        val literals = Regex("\"(/api[^\"]*)\"").findAll(source)
            .map { it.groupValues[1] }
            // `{param}` templates are ROUTE_TABLE specPath arguments (the
            // DELETE prefix routes), not dispatch-path literals.
            .filterNot { it.contains('{') }
            .toSortedSet()
        val declared = ApiRouter.ROUTE_TABLE.map { it.path }.toSet()
        val undeclared = literals.filterNot { it in declared }
        assertTrue(
            "Router answers paths without a ROUTE_TABLE entry: $undeclared — add them to the table (and to the spec)",
            undeclared.isEmpty(),
        )
    }

    @Test
    fun `every declared route appears in the router source`() {
        val source = routerSource()
        val missing = ApiRouter.ROUTE_TABLE.map { it.path }.filterNot { source.contains("\"$it\"") }
        assertTrue(
            "ROUTE_TABLE names paths the router no longer answers: $missing — drop them from the table and the spec",
            missing.isEmpty(),
        )
    }

    // ── 2. route table ↔ live dispatch ──

    @Test
    fun `every declared route answers non-404 on the real router`() {
        val router = stubbedRouter()
        for (route in ApiRouter.ROUTE_TABLE) {
            // A templated route is probed at its spec template, the parameter
            // filled in: the router matches the route's whole shape, not only
            // the prefix before the id (a snapshot route wants its suffix too).
            val probePath = route.specPath.replace(Regex("\\{[^}]+}"), "probe-id")
            val response = runBlocking { router.dispatch(ApiRequest(route.method, probePath, body = "{}")) }
            assertEquals(
                "Declared route ${route.method} $probePath answered 404 — the dispatch `when` lost its branch",
                false,
                response.httpStatus == 404,
            )
        }
    }

    @Test
    fun `an undeclared path still answers 404`() {
        val router = stubbedRouter()
        val response = runBlocking { router.dispatch(ApiRequest(ApiMethod.GET, "/api/definitely-not-a-route")) }
        assertEquals(404, response.httpStatus)
    }

    // ── 3. route table ↔ spec document ──

    @Test
    fun `spec paths and route table name the same paths`() {
        val specPaths = OpenApiSpec.paths().keys
        val tablePaths = ApiRouter.ROUTE_TABLE.map { it.specPath }.toSet()
        assertEquals(
            "Spec paths must equal the route table's spec paths (missing in spec: ${(tablePaths - specPaths)}; " +
                "undocumented in table: ${(specPaths - tablePaths)})",
            tablePaths,
            specPaths,
        )
    }

    @Test
    fun `spec methods per path match the route table`() {
        val tableByPath = ApiRouter.ROUTE_TABLE.groupBy({ it.specPath }) { it.method.name.lowercase() }
        for ((specPath, operations) in OpenApiSpec.paths()) {
            val expected = tableByPath[specPath]?.toSet() ?: emptySet()
            val documented = operations.keys.filterNot { it in setOf("parameters", "summary") }.toSet()
            assertEquals("Method mismatch for $specPath", expected, documented)
        }
    }

    @Test
    fun `ui layout writes are session-only while its read remains token-readable`() {
        @Suppress("UNCHECKED_CAST")
        val operations = OpenApiSpec.paths().getValue("/api/ui/layout") as Map<String, Map<String, Any?>>
        val sessionOnly = listOf(mapOf("sessionCookie" to emptyList<String>()))
        assertEquals(sessionOnly, operations.getValue("put")["security"])
        assertEquals(sessionOnly, operations.getValue("delete")["security"])
        @Suppress("UNCHECKED_CAST")
        val readSecurity = operations.getValue("get")["security"] as List<Map<String, List<String>>>
        assertTrue("GET /api/ui/layout must stay readable to API tokens", readSecurity.any { "bearerToken" in it })
    }

    @Test
    fun `the spec serializes and carries the OpenAPI 3_1 marker`() {
        val json = OpenApiSpec.json()
        assertTrue(json.contains("\"openapi\":\"3.1.0\""))
        assertNotNull(OpenApiSpec.document["paths"])
    }

    @Test
    fun `every schema reference in the spec resolves to a defined schema`() {
        val defined = OpenApiSpec.schemas().keys
        val refs = mutableListOf<String>()
        fun collect(node: Any?) {
            when (node) {
                is Map<*, *> -> node.forEach { (key, value) ->
                    if (key == "\$ref" && value is String) refs += value else collect(value)
                }
                is List<*> -> node.forEach { collect(it) }
            }
        }
        collect(OpenApiSpec.document)
        val prefix = "#/components/schemas/"
        val unresolved = refs.filterNot { it.startsWith(prefix) && it.removePrefix(prefix) in defined }
        assertTrue(
            "Spec \$refs without a defined schema: $unresolved — define the schema in schemasBlock() " +
                "(the served /api/openapi.json must not dangle)",
            unresolved.isEmpty(),
        )
    }

    // ── 6. placement: every operation points at the CORRECT schema ──

    /**
     * The expected 200-response schema per operation (`"METHOD /path"` →
     * schema name), extracted in the tests below from
     * `paths[path][method].responses["200"].content["application/json"]
     * .schema` — the shape [OpenApiSpec]'s `ok()` builder emits. Two
     * operations are not plain `ok($ref)` answers and carry a descriptor
     * instead of a schema name: `GET /api/detection/events/export` answers
     * a bare JSON array (`DetectionEventDto[]`, items `$ref`), and
     * `GET /api/openapi.json` answers the document itself (`<string>`).
     * The table must cover EVERY operation in the document (78 at the
     * time of writing): the key-set equality in the test fails on a new
     * route without a row or a stale row, mirroring the accounting
     * meta-test below — and a swapped `ok(...)` schema fails the per-row
     * compare.
     */
    private val expectedResponsePlacements: Map<String, String> = mapOf(
        "GET /api/settings" to "SettingsResponseDto",
        "PUT /api/settings" to "SuccessResponse",
        "POST /api/settings" to "SuccessResponse",
        "GET /api/settings/export" to "SettingsExportDto",
        "POST /api/settings/import" to "SuccessResponse",
        "POST /api/settings/ml-model/download" to "SuccessResponse",
        "POST /api/settings/audio-model/download" to "SuccessResponse",
        "GET /api/automation" to "AutomationStateDto",
        "PUT /api/automation" to "AutomationStateDto",
        "POST /api/automation" to "AutomationStateDto",
        "GET /api/ui/layout" to "WebUiLayoutDto",
        "PUT /api/ui/layout" to "WebUiLayoutDto",
        "DELETE /api/ui/layout" to "WebUiLayoutDto",
        "GET /api/status" to "StatusResponseDto",
        "GET /api/system" to "SystemInfoResponseDto",
        "POST /api/system/restart" to "SystemRestartResponse",
        "POST /api/system/reset-camera" to "CameraResetResponse",
        "GET /api/camera/lenses" to "LensesResponseDto",
        "POST /api/camera/lens" to "SuccessResponse",
        "POST /api/camera/focus" to "SuccessResponse",
        "POST /api/camera/zoom" to "SuccessResponse",
        "POST /api/camera/torch" to "SuccessResponse",
        "GET /api/stream/clients" to "StreamClientsResponseDto",
        "DELETE /api/stream/clients/{clientId}" to "StreamActionResponse",
        "POST /api/stream/start" to "StreamActionResponse",
        "POST /api/stream/resume" to "StreamActionResponse",
        "POST /api/stream/stop" to "StreamActionResponse",
        "POST /api/stream/web/start" to "StreamActionResponse",
        "POST /api/stream/web/stop" to "StreamActionResponse",
        "POST /api/stream/rtsp/start" to "StreamActionResponse",
        "POST /api/stream/rtsp/stop" to "StreamActionResponse",
        "POST /api/stream/rtmp/start" to "StreamActionResponse",
        "POST /api/stream/rtmp/stop" to "StreamActionResponse",
        "POST /api/stream/whip/start" to "StreamActionResponse",
        "POST /api/stream/whip/stop" to "StreamActionResponse",
        "POST /api/stream/srt/start" to "StreamActionResponse",
        "POST /api/stream/srt/stop" to "StreamActionResponse",
        "POST /api/capture" to "CaptureResponse",
        "GET /api/capture/interval/status" to "IntervalCaptureStatusDto",
        "POST /api/capture/interval/start" to "SuccessResponse",
        "POST /api/capture/interval/stop" to "SuccessResponse",
        "GET /api/recording/status" to "RecordingStatusDto",
        "POST /api/recording/start" to "RecordingStartResponse",
        "POST /api/recording/stop" to "SuccessResponse",
        "POST /api/recording/cancel-schedule" to "SuccessResponse",
        "GET /api/recordings/sessions" to "RecordingSessionsResponseDto",
        "GET /api/gallery" to "GalleryResponseDto",
        "DELETE /api/media/{mediaId}" to "SuccessResponse",
        "POST /api/media/batch-delete" to "BatchDeleteResponse",
        "GET /api/detection/events" to "DetectionEventsResponseDto",
        "DELETE /api/detection/events" to "SuccessResponse",
        "GET /api/detection/events/export" to "DetectionEventDto[]",
        "GET /api/detection/stats" to "DetectionStatsResponseDto",
        "DELETE /api/detection/stats" to "SuccessResponse",
        "GET /api/detection/motion/live" to "MotionLiveDto",
        "GET /api/detection/suppressed" to "SuppressedEpisodesResponseDto",
        "DELETE /api/detection/suppressed" to "SuccessResponse",
        "GET /api/detection/suppressed/{id}/snapshot" to "SuppressedSnapshotResponseDto",
        "POST /api/detection/test" to "DetectionTestResponseDto",
        "POST /api/detection/capture" to "MotionCaptureResponseDto",
        "POST /api/detection/capture/stop" to "MotionCaptureResponseDto",
        "POST /api/automation/test" to "AutomationTestResponseDto",
        "POST /api/automation/test/restore" to "AutomationTestResponseDto",
        "POST /api/deterrence/siren" to "SuccessResponse",
        "GET /api/auth/config" to "AuthConfigDto",
        "PUT /api/auth/config" to "SuccessResponse",
        "POST /api/auth/config" to "SuccessResponse",
        "GET /api/auth/sessions" to "SessionListResponse",
        "DELETE /api/auth/sessions/{sessionId}" to "SuccessResponse",
        "GET /api/audit" to "AuditLogResponseDto",
        "DELETE /api/audit" to "SuccessResponse",
        "GET /api/push/vapid-public" to "VapidPublicKeyDto",
        "GET /api/push/subscriptions" to "PushSubscriptionsResponseDto",
        "POST /api/push/subscriptions" to "SuccessResponse",
        "DELETE /api/push/subscriptions" to "SuccessResponse",
        "GET /api/push/unifiedpush" to "UnifiedPushTargetsResponseDto",
        "POST /api/push/unifiedpush" to "UnifiedPushRegisterResponseDto",
        "POST /api/push/unifiedpush/remove" to "UnifiedPushRemoveResponseDto",
        "GET /api/openapi.json" to "<string>",
    )

    /**
     * The expected request-body schema per operation that carries one
     * (20 at the time of writing), extracted from
     * `paths[path][method].requestBody.content["application/json"].schema`.
     * Key-set equality with the operations that actually carry a
     * `requestBody` fails closed both ways: a body added to an operation
     * without a row here, a row for an operation that lost its body, and
     * a swapped `jsonBody(...)` schema all fail.
     */
    private val expectedRequestPlacements: Map<String, String> = mapOf(
        "PUT /api/settings" to "SettingsUpdateRequestDto",
        "POST /api/settings" to "SettingsUpdateRequestDto",
        "POST /api/settings/import" to "SettingsExportDto",
        "PUT /api/automation" to "AutomationUpdateRequestDto",
        "POST /api/automation" to "AutomationUpdateRequestDto",
        "PUT /api/ui/layout" to "WebUiLayoutDto",
        "POST /api/camera/lens" to "LensSelectRequest",
        "POST /api/camera/focus" to "TapFocusRequest",
        "POST /api/camera/zoom" to "ZoomRequest",
        "POST /api/camera/torch" to "TorchRequest",
        "POST /api/capture/interval/start" to "IntervalCaptureConfig",
        "POST /api/recording/start" to "RecordingConfig",
        "POST /api/media/batch-delete" to "BatchDeleteRequest",
        "POST /api/automation/test" to "AutomationTestArmRequestDto",
        "POST /api/deterrence/siren" to "SirenRequest",
        "PUT /api/auth/config" to "AuthConfigDto",
        "POST /api/auth/config" to "AuthConfigDto",
        "POST /api/push/subscriptions" to "PushSubscribeRequest",
        "POST /api/push/unifiedpush" to "UnifiedPushRegisterRequest",
        "POST /api/push/unifiedpush/remove" to "UnifiedPushRemoveRequest",
    )

    private fun refSchemaName(schema: Any?): String? {
        @Suppress("UNCHECKED_CAST")
        val ref = (schema as? Map<String, Any?>)?.get("\$ref") as? String ?: return null
        return ref.removePrefix("#/components/schemas/")
    }

    /** A schema's placement descriptor: `$ref` name, `Name[]` for an array of `$ref`s, `<string>` for a bare string. */
    private fun schemaDescriptor(schema: Any?): String {
        refSchemaName(schema)?.let { return it }
        @Suppress("UNCHECKED_CAST")
        val map = schema as? Map<String, Any?> ?: return "<none>"
        if (map["type"] == "array") {
            refSchemaName(map["items"])?.let { return "$it[]" }
        }
        return if (map["type"] == "string") "<string>" else "<none>"
    }

    /** The `application/json` schema descriptor under a response/requestBody holder, or a loud sentinel when absent. */
    private fun contentDescriptor(holder: Any?): String {
        @Suppress("UNCHECKED_CAST")
        val content = (holder as? Map<String, Any?>)?.get("content") as? Map<String, Any?>
            ?: return "<missing:content>"
        @Suppress("UNCHECKED_CAST")
        val json = content["application/json"] as? Map<String, Any?> ?: return "<missing:application/json>"
        return schemaDescriptor(json["schema"])
    }

    @Test
    fun `every operation response points at its placement-pinned schema`() {
        val actual = LinkedHashMap<String, String>()
        for ((path, operations) in OpenApiSpec.paths()) {
            for ((method, operationAny) in operations) {
                if (method in setOf("parameters", "summary")) continue
                @Suppress("UNCHECKED_CAST")
                val operation = operationAny as Map<String, Any?>
                @Suppress("UNCHECKED_CAST")
                val responses = operation["responses"] as? Map<String, Any?>
                actual["${method.uppercase()} $path"] = contentDescriptor(responses?.get("200"))
            }
        }
        assertEquals(
            "Response placement table must cover every operation exactly " +
                "(operations without a row: ${actual.keys - expectedResponsePlacements.keys}; " +
                "rows naming no operation: ${expectedResponsePlacements.keys - actual.keys}) — " +
                "a new route needs a row here, a removed route must drop it",
            expectedResponsePlacements.keys,
            actual.keys,
        )
        for ((key, expected) in expectedResponsePlacements) {
            assertEquals("Response schema placement for $key", expected, actual[key])
        }
    }

    @Test
    fun `every request body points at its placement-pinned schema`() {
        val actual = LinkedHashMap<String, String>()
        for ((path, operations) in OpenApiSpec.paths()) {
            for ((method, operationAny) in operations) {
                if (method in setOf("parameters", "summary")) continue
                @Suppress("UNCHECKED_CAST")
                val operation = operationAny as Map<String, Any?>
                val requestBody = operation["requestBody"] ?: continue
                actual["${method.uppercase()} $path"] = contentDescriptor(requestBody)
            }
        }
        assertEquals(
            "Request placement table must cover every operation carrying a requestBody exactly " +
                "(bodies without a row: ${actual.keys - expectedRequestPlacements.keys}; " +
                "rows naming no body: ${expectedRequestPlacements.keys - actual.keys})",
            expectedRequestPlacements.keys,
            actual.keys,
        )
        for ((key, expected) in expectedRequestPlacements) {
            assertEquals("Request schema placement for $key", expected, actual[key])
        }
    }

    // ── 7. nested placement: property $refs name the schema their section pins ──

    /**
     * The nested `$ref`s the section-prefix rule below cannot bless,
     * keyed `"Schema.property"` → target schema name. Every entry is a
     * schema pinned once and reused: its single `x-fixture` section can
     * name only one of its referencing properties (the others fail the
     * prefix rule by construction), plus the one cross-fixture wrap
     * (`SettingsExportDto.settings` carries the whole settings document,
     * pinned at `settings.json`'s root). The test below fails closed on
     * both sides: a mismatch without an entry here fails, and an entry
     * that no longer matches a live mismatched `$ref` (stale, or since
     * made consistent) fails too — so this map cannot quietly grow to
     * mask a swapped ref such as `StatusResponseDto.battery`.
     */
    private val nestedRefExemptions: Map<String, String> = mapOf(
        // Cross-fixture: the export envelope wraps the settings document.
        "SettingsExportDto.settings" to "SettingsResponseDto",
        // Reused shapes: pinned at their first/primary referencing section.
        "WebUiLayoutPresetDto.column" to "WebUiColumnDto",
        "WebUiLayoutPresetDto.sections" to "WebUiSectionPlacementDto",
        "AutomationCatalogTriggerDto.params" to "AutomationCatalogParamDto",
        "AutomationCatalogConditionDto.params" to "AutomationCatalogParamDto",
        "MotionZoneDto.polygons" to "ZonePolygonDto",
        "StatusResponseDto.exposureCompensationRange" to "RangeDto",
        "StatusResponseDto.isoRange" to "RangeDto",
        "DetectionStatsResponseDto.topLabels" to "LabeledCountDto",
    )

    /**
     * Walks every schema's properties; for each `$ref` found in a
     * property schema (direct, array-item, or `additionalProperties` —
     * found by walking the property subtree), the target must be the
     * fixture-pinned schema that property's section names:
     *
     *  - both schemas fixture-pinned in the SAME file, and the target's
     *    section equals the parent's section + `/` + property, or starts
     *    with that plus `/` (the array-index suffix: `events` →
     *    `#/events/0`, `clips` → `#/events/0/clips/0`); or
     *  - the parent is instance-pinned (no `x-fixture` section to prefix
     *    from — `SettingsUpdateRequestDto`, `AutomationUpdateRequestDto`)
     *    and the target's section segments contain the property name
     *    (`camera`, `streaming`, `rules`); or
     *  - the pair is listed in [nestedRefExemptions] with that target.
     *
     * Census (asserted below, not just noted here): 58 nested `$ref`s =
     * 46 by the prefix rule + 3 by the unpinned-parent rule + the 9
     * exemptions above. A new nested `$ref` changes the walked count and
     * must update this census together with its placement/exemption
     * accounting. Anything else — a battery ref swapped to
     * `StorageInfoDto`, a fresh cross-file or reused ref without an
     * exemption — fails.
     */
    @Test
    fun `nested property refs point at the schema their fixture section names`() {
        val schemas = OpenApiSpec.schemas()

        // ("file.json", sectionPath) where sectionPath is "" at a fixture
        // root or "/a/0" below the `#`: parent "" + "/battery" = "/battery".
        fun fixtureParts(fixture: String?): Pair<String, String>? {
            fixture ?: return null
            val hash = fixture.indexOf('#')
            return if (hash < 0) fixture to "" else fixture.substring(0, hash) to fixture.substring(hash + 1)
        }

        fun collectRefs(node: Any?, acc: MutableList<String>) {
            when (node) {
                is Map<*, *> -> node.forEach { (key, value) ->
                    if (key == "\$ref" && value is String) acc.add(value) else collectRefs(value, acc)
                }
                is List<*> -> node.forEach { collectRefs(it, acc) }
            }
        }

        val failures = mutableListOf<String>()
        val exemptUsed = mutableSetOf<String>()
        val consistentKeys = mutableSetOf<String>()
        var nestedRefCount = 0
        for ((parentName, schema) in schemas) {
            val parentFixture = fixtureParts(schema["x-fixture"] as? String)
            @Suppress("UNCHECKED_CAST")
            val properties = (schema["properties"] as? Map<String, Any?>) ?: continue
            for ((property, propertySchema) in properties) {
                val refs = mutableListOf<String>()
                collectRefs(propertySchema, refs)
                for (ref in refs) {
                    nestedRefCount++
                    val targetName = ref.removePrefix("#/components/schemas/")
                    val key = "$parentName.$property"
                    val target = schemas[targetName]
                    if (target == null) {
                        failures += "$key -> $targetName: no such schema (also caught by \$ref resolution)"
                        continue
                    }
                    val targetFixture = fixtureParts(target["x-fixture"] as? String)
                    val prefix = (parentFixture?.second ?: "") + "/" + property
                    val strict = parentFixture != null && targetFixture != null &&
                        parentFixture.first == targetFixture.first &&
                        (targetFixture.second == prefix || targetFixture.second.startsWith("$prefix/"))
                    val unpinnedParent = parentFixture == null && targetFixture != null &&
                        targetFixture.second.split('/').filter { it.isNotEmpty() }.contains(property)
                    when {
                        strict || unpinnedParent -> consistentKeys += key
                        nestedRefExemptions[key] == targetName -> exemptUsed += key
                        else -> failures += "$key -> $targetName (parent x-fixture ${schema["x-fixture"]}, " +
                            "target x-fixture ${target["x-fixture"]}): neither the section-prefix rule " +
                            "(target section = parent section + /$property, array index allowed) nor an " +
                            "unpinned-parent match nor a nestedRefExemptions entry — if this placement is " +
                            "a deliberate reuse/cross-fixture wrap, add it there; otherwise fix the \$ref"
                    }
                }
            }
        }
        // Census pin: the walked nested-$ref count is asserted here (not
        // only noted in the doc above) — adding a nested $ref must update
        // this count together with the placement/exemption accounting,
        // so a silently unwalked or duplicate ref cannot drift past.
        assertEquals(
            "Nested \$ref census changed — update the census in this test's doc " +
                "together with the placements/exemptions for the new ref",
            58,
            nestedRefCount,
        )
        assertTrue("Nested placement mismatches: $failures", failures.isEmpty())
        assertTrue(
            "Stale nested-ref exemptions (no live mismatched \$ref names them): " +
                "${nestedRefExemptions.keys - exemptUsed} — remove them",
            (nestedRefExemptions.keys - exemptUsed).isEmpty(),
        )
        assertTrue(
            "Nested-ref exemptions that now satisfy the section rule: " +
                "${nestedRefExemptions.keys intersect consistentKeys} — remove them",
            (nestedRefExemptions.keys intersect consistentKeys).isEmpty(),
        )
    }

    // ── fixture sanity: x-fixture schemas ↔ web/contract fixtures ──

    /**
     * STRICT parity, both directions: the schema's documented property set
     * must EQUAL the pinned fixture's key set. The one allowance is explicit
     * in the schema: a property marked `nullable` may stay undemonstrated
     * (Moshi omits the null on the wire), but it must be documented — so the
     * equality is checked against the non-nullable property set. A schema
     * property the fixture never carries is rot exactly like a fixture field
     * the schema never documents.
     */
    @Test
    fun `fixture-pinned schemas match their contract fixtures both ways`() {
        for ((name, schema) in OpenApiSpec.schemas()) {
            val fixtureName = schema["x-fixture"] as? String ?: continue
            val fixture = fixtureSection(fixtureName)
            @Suppress("UNCHECKED_CAST")
            val properties = (schema["properties"] as? Map<String, Map<String, Any?>>) ?: emptyMap()
            val nullable = properties.filterValues { it["nullable"] == true }.keys
            val nonNullable = properties.keys - nullable
            val missingInSpec = fixture.keys.filterNot { it in properties.keys }
            assertTrue(
                "$name (x-fixture $fixtureName): fixture keys missing from the schema: $missingInSpec",
                missingInSpec.isEmpty(),
            )
            val absentFromFixture = nonNullable.filterNot { it in fixture.keys }
            assertTrue(
                "$name (x-fixture $fixtureName): schema properties the fixture never carries: $absentFromFixture — " +
                    "the property set must equal the fixture's key set (mark wire-omitted nulls `nullable` to allow their absence)",
                absentFromFixture.isEmpty(),
            )
            val required = (schema["required"] as? List<*>) ?: emptyList<Any>()
            val missingInFixture = required.filterNot { fixture.containsKey(it) }
            assertTrue(
                "$name (x-fixture $fixtureName): required fields absent from the fixture: $missingInFixture",
                missingInFixture.isEmpty(),
            )
        }
    }

    // ── DTO-instance pins (schemas with no fixture and no web mirror) ──

    /**
     * Schemas pinned by serializing a maximal DTO instance through the
     * production adapters instead of a contract fixture: the property set
     * must EQUAL the instance's wire keys exactly, both directions (the
     * maximal instance populates every nullable, so no allowance is needed
     * or given). Each entry serializes through the very Moshi instance its
     * handler decodes with — `AutomationRuleJson` for the automation update
     * (its embedded rules carry the vocabulary enums), `AppJson` everywhere
     * else.
     *
     *  - `ErrorResponse`: the orphan schema no operation `$ref`s — it backs
     *    `ApiResponse.error`'s exception answers (`{"success":false,"error":…}`)
     *    in Api.kt, so there is no route response to pin it through, and the
     *    web client mirrors no named shape for it. Kept (external consumers
     *    may reference it) and pinned here rather than deleted.
     *  - `UnifiedPushRegisterResponseDto`: the register answer is
     *    receiver-facing only (no dashboard client function mirrors it on
     *    the web side), so an instance pin is the strongest available.
     *  - `SettingsUpdateRequestDto`: neither a fixture nor a generated
     *    schema pins it (the real DTO behind the wrapper exists in
     *    WebApiDtos.kt), so the maximal instance — both sections populated
     *    at their settings-fixture shapes, zones included — pins its
     *    top-level wire keys `{camera, streaming}` exactly. The sections
     *    themselves are pinned by their own fixtures.
     *  - The other 13 request-body schemas: no response fixture can pin what a
     *    handler ACCEPTS, so each pins the DTO its handler decodes —
     *    `PushSubscribeRequest` is `PushWebHandler.SubscribeRequest`,
     *    `UnifiedPushRegisterRequest`/`UnifiedPushRemoveRequest` are
     *    `UnifiedPushWebHandler.RegisterRequest`/`RemoveRequest`, and
     *    `SirenRequest` documents `DeterrenceWebHandler.DeterrenceRequest`
     *    (the siren DTO the handler actually parses). `RecordingConfig`
     *    and `IntervalCaptureConfig` are the domain classes their handlers
     *    decode; the maximal `RecordingConfig` instance populates all
     *    eight fields, including `trigger`/`preRollSeconds`/
     *    `usePreRollMuxer`, so a schema field the handler no longer accepts
     *    (or an accepted field the schema omits) fails both ways.
     */
    private val dtoInstancePins: Map<String, () -> String> = mapOf(
        "ErrorResponse" to {
            AppJson.moshi.adapter(ErrorResponse::class.java)
                .toJson(ErrorResponse(success = false, error = "Internal error"))
        },
        "UnifiedPushRegisterResponseDto" to {
            AppJson.moshi.adapter(UnifiedPushRegisterResponseDto::class.java)
                .toJson(UnifiedPushRegisterResponseDto(success = false, count = 0, error = "endpoint_rejected"))
        },
        "AutomationTestArmRequestDto" to {
            AppJson.moshi.adapter(AutomationTestArmRequestDto::class.java)
                .toJson(AutomationTestArmRequestDto(ruleId = "rule-1"))
        },
        "AutomationUpdateRequestDto" to {
            AutomationRuleJson.moshi.adapter(AutomationUpdateRequestDto::class.java)
                .toJson(
                    AutomationUpdateRequestDto(
                        enabled = true,
                        rules = listOf(
                            AutomationRule(
                                id = "rule-1",
                                name = "Nightly torch",
                                enabled = true,
                                triggerType = AutomationTriggerKind.TIME_OF_DAY,
                                minuteOfDay = 1320,
                                daysMask = 127,
                                triggerParams = mapOf("level" to "20"),
                                conditions = listOf(
                                    AutomationConditionSpec(
                                        type = "time_window",
                                        params = mapOf("start_minute" to "1320", "end_minute" to "360"),
                                    ),
                                ),
                                conditionMode = ConditionMode.ALL,
                                cooldownSeconds = 60,
                                missedRunPolicy = MissedRunPolicy.CATCH_UP,
                                missedWindowMinutes = 30,
                                actions = listOf(
                                    AutomationActionSpec(type = "torch", params = mapOf("enabled" to "true")),
                                ),
                                lastFiredAt = 1_793_862_000_000L,
                            ),
                        ),
                    ),
                )
        },
        "BatchDeleteRequest" to {
            AppJson.moshi.adapter(BatchDeleteRequest::class.java)
                .toJson(BatchDeleteRequest(ids = listOf("a", "b")))
        },
        "IntervalCaptureConfig" to {
            AppJson.moshi.adapter(IntervalCaptureConfig::class.java)
                .toJson(
                    IntervalCaptureConfig(
                        intervalSeconds = 30L,
                        totalCaptures = 50,
                        flashMode = FlashMode.AUTO,
                    ),
                )
        },
        "LensSelectRequest" to {
            AppJson.moshi.adapter(LensSelectRequest::class.java)
                .toJson(LensSelectRequest(index = 2))
        },
        "PushSubscribeRequest" to {
            AppJson.moshi.adapter(PushWebHandler.SubscribeRequest::class.java)
                .toJson(
                    PushWebHandler.SubscribeRequest(
                        endpoint = "https://push.example.com/send/a",
                        p256dh = "p256dh-key",
                        auth = "auth-secret",
                        labels = listOf("browser"),
                    ),
                )
        },
        "RecordingConfig" to {
            AppJson.moshi.adapter(RecordingConfig::class.java)
                .toJson(
                    RecordingConfig(
                        durationSeconds = 600L,
                        repeatIntervalSeconds = 30L,
                        quality = RecordingQuality.MEDIUM,
                        includeAudio = false,
                        startTimeMs = 1_788_825_600_000L,
                        trigger = RecordingTrigger.MANUAL,
                        preRollSeconds = 5,
                        usePreRollMuxer = true,
                    ),
                )
        },
        "SirenRequest" to {
            AppJson.moshi.adapter(DeterrenceWebHandler.DeterrenceRequest::class.java)
                .toJson(DeterrenceWebHandler.DeterrenceRequest(siren = true))
        },
        "TapFocusRequest" to {
            AppJson.moshi.adapter(TapFocusRequest::class.java)
                .toJson(TapFocusRequest(x = 0.25, y = 0.75))
        },
        "TorchRequest" to {
            AppJson.moshi.adapter(TorchRequest::class.java)
                .toJson(TorchRequest(enabled = true))
        },
        "UnifiedPushRegisterRequest" to {
            AppJson.moshi.adapter(UnifiedPushWebHandler.RegisterRequest::class.java)
                .toJson(
                    UnifiedPushWebHandler.RegisterRequest(
                        endpoint = "https://up.example.com/send/a",
                        p256dh = "p256dh-key",
                        auth = "auth-secret",
                        instance = "default",
                        label = "Phone",
                        distributor = "org.unifiedpush.distributor.nextpush",
                        replacedEndpoint = "https://up.example.com/send/old",
                    ),
                )
        },
        "UnifiedPushRemoveRequest" to {
            AppJson.moshi.adapter(UnifiedPushWebHandler.RemoveRequest::class.java)
                .toJson(UnifiedPushWebHandler.RemoveRequest(endpoint = "https://up.example.com/send/a"))
        },
        "ZoomRequest" to {
            AppJson.moshi.adapter(ZoomRequest::class.java)
                .toJson(ZoomRequest(zoomRatio = 2.0, ratio = 2.0))
        },
        "SettingsUpdateRequestDto" to {
            // Both sections populated (the maximal instance for this
            // wrapper): the camera nullable fields at their settings-fixture
            // fallback values, the streaming section at its DTO defaults
            // with the fixture's maximal zones — the same construction
            // DtoContractFixtureTest pins settings.json with. Only the
            // top-level keys `{camera, streaming}` are asserted here; each
            // section's own shape is pinned by its fixture/generated schema.
            AppJson.moshi.adapter(SettingsUpdateRequestDto::class.java)
                .toJson(
                    SettingsUpdateRequestDto(
                        camera = CameraSettingsDto().copy(
                            iso = 800,
                            exposureTime = 10_000_000L,
                            focusDistance = 0f,
                            colorTemperature = 5500,
                            sceneMode = "",
                        ),
                        streaming = StreamingSettingsDto().copy(
                            rtspInputFormat = "AUTO",
                            // The shared maximal-zone construction (homed
                            // with the schema mapper so the literal exists
                            // once in Kotlin).
                            maskingZones = listOf(OpenApiDtoSchemaMapper.zoneSchemaExamples.maskingZone),
                            motionZones = listOf(OpenApiDtoSchemaMapper.zoneSchemaExamples.motionZone),
                        ),
                    ),
                )
        },
    )

    @Test
    fun `instance-pinned schemas match their maximal DTO instances both ways`() {
        val schemas = OpenApiSpec.schemas()
        for ((name, maximalJson) in dtoInstancePins) {
            val schema = schemas[name]
                ?: error("DTO-instance pin names a schema the spec no longer defines: $name")
            @Suppress("UNCHECKED_CAST")
            val properties = (schema["properties"] as? Map<String, Map<String, Any?>>) ?: emptyMap()
            val wire = requireNotNull(stringAnyMapAdapter.fromJson(maximalJson()))
            assertEquals(
                "$name: schema property set must equal the maximal DTO instance's wire keys",
                properties.keys,
                wire.keys,
            )
            @Suppress("UNCHECKED_CAST")
            val required = (schema["required"] as? List<String>) ?: emptyList()
            assertTrue(
                "$name: required fields absent from the maximal instance: ${required.filterNot { it in wire.keys }}",
                required.all { it in wire.keys },
            )
        }
    }

    // ── zone schema defaults: DTO defaults, not the maximal fixture values ──

    /**
     * The zone schemas discover their KEYS from the maximal fixture
     * instances (the DTO defaults omit the null `polygons` on the wire), but
     * every emitted `default` must be the DTO's own — the served spec must
     * not claim `MaskingZoneDto.id` defaults "zone-1" or `type` defaults
     * "PIXELATE". Full-map compare, both generations, for every field the
     * default-constructed DTOs carry; the one field they omit (`polygons`,
     * null and absent on the wire) stays nullable with no default.
     */
    @Test
    fun `zone schema defaults are the DTO defaults, not the maximal fixture values`() {
        val schemas = OpenApiSpec.schemas()
        val defaultsJson = mapOf(
            "MaskingZoneDto" to AppJson.moshi.adapter(MaskingZoneDto::class.java).toJson(MaskingZoneDto()),
            "MotionZoneDto" to AppJson.moshi.adapter(MotionZoneDto::class.java).toJson(MotionZoneDto()),
            "ZonePolygonDto" to AppJson.moshi.adapter(ZonePolygonDto::class.java).toJson(ZonePolygonDto()),
            "ZonePointDto" to AppJson.moshi.adapter(ZonePointDto::class.java).toJson(ZonePointDto()),
        )
        for ((name, json) in defaultsJson) {
            @Suppress("UNCHECKED_CAST")
            val properties = (schemas.getValue(name)["properties"] as? Map<String, Map<String, Any?>>) ?: emptyMap()
            val wire = requireNotNull(stringAnyMapAdapter.fromJson(json))
            for ((field, defaultValue) in wire) {
                assertEquals(
                    "$name.$field: schema default must equal the DTO default",
                    defaultValue,
                    properties.getValue(field)["default"],
                )
            }
        }
        for (name in listOf("MaskingZoneDto", "MotionZoneDto")) {
            @Suppress("UNCHECKED_CAST")
            val properties = (schemas.getValue(name)["properties"] as? Map<String, Map<String, Any?>>) ?: emptyMap()
            val polygons = properties.getValue("polygons")
            assertEquals("$name.polygons must stay nullable", true, polygons["nullable"])
            assertTrue("$name.polygons must pin no default", "default" !in polygons)
        }
    }

    // ── numeric bounds: the mapper's clamp spans, pinned literally ──

    /**
     * Every `numericBounds` entry in `OpenApiDtoSchemaMapper` (38 distinct
     * wire fields) served with its LITERAL pair on the generated schema
     * that carries the field: the streaming section for the settings
     * fields (including `photoJpegQuality`, which lives on
     * `StreamingSettingsDto`, not the camera section), the zone schemas
     * for the rectangle/point fields (`x`/`y` also serve on
     * `ZonePointDto`, whose coordinates run through the same bound).
     * Values are literals, NOT the `StreamDefaults`/`OverlaySettings`/
     * zone constants the mapper derives from — a constant edit or a
     * swapped pair (the `jpegQuality` 10..100 ↔ `photoJpegQuality`
     * 60..100 swap generation's inside-the-span `require` cannot see)
     * must fail here drift-visibly. `width`'s minimum is the float
     * `SIZE_MIN` widened (`0.01f.toDouble()`), exactly as the mapper
     * widens it; the other double bounds are exact.
     *
     * The reverse census below walks EVERY schema in
     * `OpenApiSpec.schemas()`, collects every property cell carrying a
     * `minimum`/`maximum`, and requires that collected set to EQUAL the
     * literal table cells (44) plus the one hand-written bound the global
     * walk surfaced — `StatusResponseDto.illuminanceLux` (bound directly
     * in `OpenApiSpec`, not via the mapper; pinned literally below too) —
     * so a new bound anywhere in the spec (or a row whose field lost its
     * bound) fails closed.
     */
    @Test
    fun `every mapper numeric bound serves its literal minimum and maximum`() {
        val schemas = OpenApiSpec.schemas()
        val expected: Map<String, Map<String, Pair<Number, Number>>> = mapOf(
            "StreamingSettingsDto" to mapOf(
                "port" to (1024 to 65535),
                "jpegQuality" to (10 to 100),
                "streamAudioBitrateKbps" to (32 to 320),
                "streamAudioChannels" to (1 to 2),
                "rtspPort" to (1024 to 65535),
                "hlsDvrSegments" to (0 to 120),
                "watchdogMaxRetries" to (1 to 20),
                "watchdogCheckIntervalSeconds" to (3 to 30),
                "motionSensitivityPercent" to (1 to 100),
                "motionPreRollSeconds" to (0 to 15),
                "motionPostRollSeconds" to (0 to 120),
                "motionArmStartMinute" to (0 to 1439),
                "motionArmEndMinute" to (0 to 1439),
                "motionArmDaysMask" to (1 to 127),
                "soundThresholdPercent" to (1 to 100),
                "alertQuietHoursStartMinute" to (0 to 1439),
                "alertQuietHoursEndMinute" to (0 to 1439),
                "motionCooldownSeconds" to (1 to 300),
                "soundCooldownSeconds" to (1 to 300),
                "soundClassificationConfidencePercent" to (10 to 95),
                "mlMinScorePercent" to (10 to 95),
                "continuousSegmentMinutes" to (5 to 60),
                "sirenDurationSeconds" to (5 to 60),
                "autoDeterrenceCooldownSeconds" to (30 to 600),
                "photoJpegQuality" to (60 to 100),
                "mqttBrokerPort" to (1 to 65535),
                "captureRetentionDays" to (0 to 365),
                "eventRetentionDays" to (0 to 365),
                "statsRetentionDays" to (0 to 365),
                "storageQuotaMb" to (100 to 32768),
                "overlayFontSize" to (8 to 120),
                "overlayPadding" to (0 to 48),
                "overlayLineHeight" to (0 to 32),
            ),
            "MaskingZoneDto" to mapOf(
                "x" to (0.0 to 1.0),
                "y" to (0.0 to 1.0),
                "width" to (0.01f.toDouble() to 1.0),
                "height" to (0.01f.toDouble() to 1.0),
                "pixelateSize" to (4 to 64),
                "blurRadius" to (1.0 to 50.0),
            ),
            "MotionZoneDto" to mapOf(
                "x" to (0.0 to 1.0),
                "y" to (0.0 to 1.0),
                "width" to (0.01f.toDouble() to 1.0),
                "height" to (0.01f.toDouble() to 1.0),
            ),
            "ZonePointDto" to mapOf(
                "x" to (0.0 to 1.0),
                "y" to (0.0 to 1.0),
            ),
        )

        fun propertiesOf(schemaName: String): Map<String, Map<String, Any?>> {
            @Suppress("UNCHECKED_CAST")
            return (schemas.getValue(schemaName)["properties"] as? Map<String, Map<String, Any?>>) ?: emptyMap()
        }

        // Forward: every literal cell serves its exact pair.
        val expectedCells = mutableSetOf<String>()
        for ((schemaName, fields) in expected) {
            val properties = propertiesOf(schemaName)
            for ((field, bounds) in fields) {
                val key = "$schemaName.$field"
                expectedCells += key
                val property = properties[key.substringAfter('.')]
                    ?: error("Bound table names $key, which the served $schemaName schema does not carry")
                assertEquals("$key minimum", bounds.first, property["minimum"])
                assertEquals("$key maximum", bounds.second, property["maximum"])
            }
        }

        // The one hand-written bound outside the mapper's numericBounds:
        // StatusResponseDto.illuminanceLux carries its minimum/maximum
        // directly in OpenApiSpec (StreamDefaults.LIGHT_SENSOR_MIN_LUX /
        // _MAX_LUX). Pinned literally here so the global census below has
        // exactly one accounted-for extra cell.
        val handBoundCells = setOf("StatusResponseDto.illuminanceLux")
        val illuminance = propertiesOf("StatusResponseDto")["illuminanceLux"]
            ?: error("StatusResponseDto schema lost its illuminanceLux property")
        assertEquals("StatusResponseDto.illuminanceLux minimum", 0, illuminance["minimum"])
        assertEquals("StatusResponseDto.illuminanceLux maximum", 100_000, illuminance["maximum"])

        // Reverse census over ALL schemas: every property cell carrying a
        // minimum/maximum, anywhere in the spec, is exactly a table cell
        // or the hand-written illuminanceLux cell above — no new bound
        // reaches the spec without a row, and no row outlives its bound.
        val actualCells = mutableSetOf<String>()
        for ((schemaName, schema) in schemas) {
            val properties = schema["properties"] as? Map<*, *> ?: continue
            for ((field, propertyCell) in properties) {
                val property = propertyCell as? Map<*, *> ?: continue
                if ("minimum" in property || "maximum" in property) {
                    actualCells += "$schemaName.$field"
                }
            }
        }
        val accountedCells = expectedCells + handBoundCells
        assertEquals(
            "Bounded properties across ALL schemas must equal the literal bound table " +
                "plus the hand-written illuminanceLux cell " +
                "(unaccounted: ${actualCells - accountedCells}; accounted-but-unbounded: ${accountedCells - actualCells})",
            accountedCells,
            actualCells,
        )
        // Census pin: 39 distinct numericBounds wire fields (33 streaming
        // settings + x/y/width/height/pixelateSize/blurRadius), served on
        // 45 schema cells (x/y repeat across the zone schemas and points);
        // the global census collects those 45 plus illuminanceLux = 46.
        assertEquals(
            "Distinct bound fields pinned changed — update the table (and this census) with the mapper",
            39,
            expected.values.flatMap { it.keys }.toSet().size,
        )
        assertEquals(45, expectedCells.size)
        assertEquals(46, actualCells.size)
    }

    // ── meta-assertion: every schema is accounted for ──

    /**
     * Fail-closed accounting: every schema is fixture-pinned (`x-fixture`)
     * or instance-pinned (`dtoInstancePins`) — there is no third bucket.
     * Census at the deletion of the (empty) generated-by-mapper and
     * pure-$ref-wrapper buckets: 96 schemas = 80 fixture-pinned + 16
     * instance-pinned, so the two real buckets already covered 100% and a
     * future schema must earn a real pin rather than ride an exemption.
     * (Every mapper-generated schema carries a fixture pin today, so the
     * fixture bucket accounts for the generated set too.)
     */
    @Test
    fun `every schema is fixture-pinned or instance-pinned`() {
        val schemas = OpenApiSpec.schemas()

        val unaccounted = schemas.filter { (name, schema) ->
            name !in dtoInstancePins && schema["x-fixture"] == null
        }.keys
        assertTrue(
            "Schemas accounted by neither a fixture pin nor a DTO-instance pin: $unaccounted — " +
                "pin the new schema (x-fixture, or dtoInstancePins)",
            unaccounted.isEmpty(),
        )

        // Stale-pin guards: a pin naming a schema that no longer exists — or
        // one that has since gained an `x-fixture` pin — fails here, so the
        // pin set above cannot quietly rot. (A pin whose schema vanished
        // would also fail the instance-pin test above, which resolves every
        // pin by name.)
        val stale = dtoInstancePins.keys.filterNot { it in schemas.keys }
        assertTrue("DTO-instance pins naming schemas the spec no longer defines: $stale", stale.isEmpty())
        val nowPinned = dtoInstancePins.keys
            .filter { it in schemas.keys && schemas.getValue(it)["x-fixture"] != null }
        assertTrue(
            "Schemas with a DTO-instance pin that now carry an x-fixture pin: $nowPinned — " +
                "remove them from dtoInstancePins",
            nowPinned.isEmpty(),
        )
    }

    // ── plumbing ──

    /** Unit tests run from the app module dir; the router lives in the source tree. */
    private fun routerSource(): String =
        listOf(
            File("src/main/java/com/raulshma/lenscast/streaming/web/ApiRouter.kt"),
            File("../app/src/main/java/com/raulshma/lenscast/streaming/web/ApiRouter.kt"),
        ).firstOrNull { it.exists() }?.readText()
            ?: error("ApiRouter.kt not found; tried the app module dir and the repo root")

    /** A real router whose handlers are relaxed stubs — dispatch is exercised, not plumbing. */
    private fun stubbedRouter(): ApiRouter = ApiRouter(
        settings = mockk(relaxed = true),
        automation = mockk(relaxed = true),
        uiLayout = mockk(relaxed = true),
        status = mockk(relaxed = true),
        stream = mockk(relaxed = true),
        capture = mockk(relaxed = true),
        lens = mockk(relaxed = true),
        interval = mockk(relaxed = true),
        recording = mockk(relaxed = true),
        recordingSessions = mockk(relaxed = true),
        gallery = mockk(relaxed = true),
        deterrence = mockk(relaxed = true),
        detectionEvents = mockk(relaxed = true),
        motionDiagnostics = mockk(relaxed = true),
        auth = mockk(relaxed = true),
        audit = mockk(relaxed = true),
        detectionTest = mockk(relaxed = true),
        motionCapture = mockk(relaxed = true),
        system = mockk(relaxed = true),
        push = mockk(relaxed = true),
        unifiedPush = mockk(relaxed = true),
        automationTest = mockk(relaxed = true),
        auditLog = mockk(relaxed = true),
    )

    /**
     * The fixture (section) an `x-fixture` names: a bare file name pins the
     * document root (`settings.json`), a `file#/section` pointer pins a
     * nested section (`settings.json#/streaming` — the streaming and camera
     * schemas pin inside the settings fixture's two halves).
     */
    private fun fixtureSection(fixtureName: String): Map<String, Any?> {
        val parts = fixtureName.split("#/")
        val file = fixtureFile(parts.first())
        var node: Any? = fixtureMap(file)
        val pointer = parts.getOrNull(1)
        if (pointer != null) {
            for (segment in pointer.split('/')) {
                node = when (node) {
                    is Map<*, *> -> node[segment]
                    is List<*> -> node.getOrNull(segment.toIntOrNull() ?: -1)
                    else -> null
                } ?: error("x-fixture $fixtureName has no '$segment' section in ${file.name}")
            }
        }
        @Suppress("UNCHECKED_CAST")
        val section = node as? Map<String, Any?>
        return requireNotNull(section) { "x-fixture $fixtureName is not a JSON object" }
    }

    private fun fixtureMap(file: File): Map<String, Any?> =
        requireNotNull(stringAnyMapAdapter.fromJson(file.readText())) { "Fixture ${file.name} is not a JSON object" }
}
