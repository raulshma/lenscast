package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.contracttest.fixtureFile
import com.raulshma.lenscast.contracttest.stringAnyMapAdapter
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * The wire document as a contract, from both sides:
 *
 *  - it is pinned, byte for byte, to web/contract/openapi.json — the file the
 *    web console generates its API types from, so a change to the route table
 *    or to a wire sample that skips regeneration fails here;
 *  - it does not lie about the router: every route it documents answers (a
 *    stub-router probe per row), and a path it does not document is not found;
 *  - it does not over-promise: no operation offers a bearer token the gate
 *    refuses, and every schema reference resolves;
 *  - it does not drift from the DTOs: every pinned schema names exactly its
 *    fixture's fields, and every declared DTO property is documented (the
 *    reflection half [WireShape] itself must not do — it runs minified, where
 *    field names are renamed; this JVM is not).
 *
 * What is deliberately NOT here: a second list of paths, methods, summaries,
 * property sets or defaults. Those are the route table's and the wire shape
 * registry's to declare once.
 * See CONTEXT.md "Route Table" and "Wire Shape".
 */
class WireDocumentTest {

    private val sessionOnly = listOf(mapOf("sessionCookie" to emptyList<Any>()))
    private val both = listOf(mapOf("sessionCookie" to emptyList<Any>()), mapOf("bearerToken" to emptyList<Any>()))

    /** A router whose handlers are all relaxed mocks: dispatch is real, answers are stubs. */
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

    /** The JSON a sample's `file.json` or `file.json#/a/0/b` fixture pin names, nulls kept. */
    private fun fixtureTree(pin: String): Any? {
        val file = pin.substringBefore("#/")
        val pointer = pin.substringAfter("#/", "").ifEmpty { null }
        var node: Any? = stringAnyMapAdapter.fromJson(fixtureFile(file).readText())
        for (step in pointer?.split('/').orEmpty()) {
            node = when (node) {
                is Map<*, *> -> node[step]
                is List<*> -> node[step.toInt()]
                else -> null
            }
        }
        return node
    }

    private fun properties(schema: String): Map<String, Map<String, Any?>> {
        @Suppress("UNCHECKED_CAST")
        return OpenApiSpec.schemas().getValue(schema).getValue("properties") as Map<String, Map<String, Any?>>
    }

    /** The instance property names a class declares (backing fields; statics and compiler synthetics out). */
    private fun declaredProperties(type: Class<*>): Set<String> =
        type.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }.map { it.name }.toSet()

    /** Every `#/components/schemas/...` reference in a document subtree. */
    private fun references(node: Any?, out: MutableSet<String> = mutableSetOf()): Set<String> {
        when (node) {
            is Map<*, *> -> {
                (node["\$ref"] as? String)?.let(out::add)
                node.values.forEach { references(it, out) }
            }
            is List<*> -> node.forEach { references(it, out) }
            else -> Unit
        }
        return out
    }

    // ── the golden ──

    @Test
    fun `the document is pinned byte for byte to the golden the web types generate from`() {
        // A single trailing newline (a POSIX text file's) is the one byte the
        // serialized document does not carry and an editor may add.
        assertEquals(fixtureFile("openapi.json").readText().trimEnd('\n'), OpenApiSpec.json())
    }

    // ── the document against the router ──

    @Test
    fun `every documented route answers and an undocumented path is not found`() {
        val router = stubbedRouter()
        for (route in ApiRouter.ROUTE_TABLE) {
            val probe = route.specPath.replace(Regex("\\{[^}]+}"), "probe-id")
            val answer = runBlocking { router.dispatch(ApiRequest(route.method, probe, body = "{}")) }
            assertNotEquals("documented route ${route.method} ${route.specPath} is not dispatched", 404, answer.httpStatus)
        }
        val unknown = runBlocking { router.dispatch(ApiRequest(ApiMethod.GET, "/api/definitely-not-a-route")) }
        assertEquals(404, unknown.httpStatus)
    }

    @Test
    fun `a write path answers PUT where the document lists it under POST only`() {
        // The table's one documented alias (see Route.answers): the write
        // paths never told the verbs apart, layout excepted.
        val router = stubbedRouter()
        val aliased = runBlocking { router.dispatch(ApiRequest(ApiMethod.PUT, "/api/camera/lens", body = "{}")) }
        assertNotEquals(404, aliased.httpStatus)
        val putOnly = runBlocking { router.dispatch(ApiRequest(ApiMethod.POST, "/api/ui/layout", body = "{}")) }
        assertEquals(404, putOnly.httpStatus)
    }

    // ── the document against the gate ──

    /** One operation's map, by spec path and lower-cased method. */
    private fun operation(specPath: String, method: String): Map<String, Any?> =
        @Suppress("UNCHECKED_CAST")
        OpenApiSpec.paths().getValue(specPath).getValue(method) as Map<String, Any?>

    @Test
    fun `every operation offers the session and none offers a bearer token the gate refuses`() {
        for ((specPath, operations) in OpenApiSpec.paths()) {
            for ((method, _) in operations) {
                val schemes = (operation(specPath, method).getValue("security") as List<Map<String, Any?>>).flatMap { it.keys }
                assertTrue("$method $specPath offers no session credential", "sessionCookie" in schemes)
                if ("bearerToken" in schemes) {
                    val path = specPath.replace(Regex("\\{[^}]+}"), "probe-id")
                    assertTrue(
                        "$method $specPath documents a bearer token the gate refuses",
                        TokenWritePolicy.allows(method.uppercase(), path),
                    )
                }
            }
        }
    }

    @Test
    fun `layout writes are session-only while the read stays token-readable`() {
        assertEquals(sessionOnly, operation("/api/ui/layout", "put")["security"])
        assertEquals(sessionOnly, operation("/api/ui/layout", "delete")["security"])
        assertEquals(both, operation("/api/ui/layout", "get")["security"])
    }

    @Test
    fun `every schema reference resolves`() {
        val names = OpenApiSpec.schemas().keys
        val dangling = references(OpenApiSpec.document).filterNot { it.removePrefix("#/components/schemas/") in names }
        assertEquals(emptySet<String>(), dangling.toSet())
    }

    // ── the document against the fixtures and the DTOs ──

    @Test
    fun `every pinned schema names exactly its fixture's fields`() {
        for (sample in WireShape.samples) {
            val pin = sample.fixture ?: continue
            val properties = properties(sample.schema)
            val fixture = requireNotNull(fixtureTree(pin) as? Map<*, *>) { "$pin resolves to no object" }
            val fixtureKeys = fixture.keys
            val undocumented = fixtureKeys - properties.keys
            assertTrue("${sample.schema}: fixture $pin carries undocumented keys $undocumented", undocumented.isEmpty())
            val missing = properties.filterValues { it["nullable"] != true }.keys - fixtureKeys
            assertTrue("${sample.schema}: non-nullable properties absent from fixture $pin: $missing", missing.isEmpty())
            val required = OpenApiSpec.schemas().getValue(sample.schema)["required"] as List<*>? ?: emptyList<Any>()
            val undemonstrated = required - fixtureKeys
            assertTrue("${sample.schema}: required properties absent from fixture $pin: $undemonstrated", undemonstrated.isEmpty())
        }
    }

    @Test
    fun `every declared DTO property is documented and the no-arg wire carries exactly the non-nullable ones`() {
        for (sample in WireShape.samples) {
            val declared = declaredProperties(sample.instance().javaClass)
            val properties = properties(sample.schema).keys
            assertEquals("${sample.schema}: declared properties the document omits", declared - sample.neverSent, properties)
            assertTrue("${sample.schema}: neverSent names undeclared properties", (sample.neverSent - declared).isEmpty())
            val nonNullable = properties(sample.schema).filterValues { it["nullable"] != true }.keys
            assertEquals(
                "${sample.schema}: the properties without `nullable` are not the no-arg wire's keys",
                nonNullable,
                WireShape.defaults(sample).wire.keys,
            )
        }
    }
}
