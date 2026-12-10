package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.contracttest.fixtureFile
import com.raulshma.lenscast.contracttest.stringAnyMapAdapter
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
