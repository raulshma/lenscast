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
