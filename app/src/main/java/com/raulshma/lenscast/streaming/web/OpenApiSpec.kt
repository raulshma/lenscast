package com.raulshma.lenscast.streaming.web

/**
 * The OpenAPI 3.1 document behind GET /api/openapi.json — assembled, never
 * written by hand. Its `paths` are [ApiRouter.ROUTE_TABLE]: one operation per
 * row, each with the `security` [TokenWritePolicy] gives that row's method
 * and path. Its `components/schemas` are [WireShape]'s: one per sample,
 * derived from the bytes the production adapters answer. Nothing about a
 * route or a DTO is declared a second time here, so the document cannot
 * drift from the dispatch or from the wire — a route or a field reaches the
 * document exactly when it reaches the router, and a row naming a schema no
 * sample documents fails construction loudly. [WireDocumentTest] pins the
 * serialized bytes to web/contract/openapi.json, the file the web console
 * generates its API types from; regenerate that golden whenever the table or
 * a sample changes.
 *
 * What stays here is composition only: the document envelope (`info`,
 * `servers`, the security schemes) and the operation skeleton a row's facts
 * are laid into. Hand-assembled — no codegen dependency. The document's
 * values are only String/Boolean/Int/Long/Double/List/Map.
 */
object OpenApiSpec {

    /** The document, built once. */
    val document: Map<String, Any?> by lazy { build() }

    private val jsonAdapter by lazy {
        com.raulshma.lenscast.core.AppJson.moshi.adapter<Map<String, Any?>>(
            com.squareup.moshi.Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java),
        )
    }

    /** The serialized document served by the router. */
    fun json(): String = jsonAdapter.toJson(document)

    /** Every operation, keyed by path template, then by the lower-cased method. */
    fun paths(): Map<String, Map<String, Any?>> =
        @Suppress("UNCHECKED_CAST")
        (document["paths"] as Map<String, Map<String, Any?>>)

    /** The `components.schemas` block. */
    fun schemas(): Map<String, Map<String, Any?>> =
        @Suppress("UNCHECKED_CAST")
        (document["components"] as Map<String, Any?>)["schemas"] as Map<String, Map<String, Any?>>

    // ── builder helpers ──

    private fun ref(name: String): Map<String, Any?> = mapOf("\$ref" to "#/components/schemas/$name")

    private val SESSION_ONLY: List<Map<String, Any?>> = listOf(mapOf("sessionCookie" to emptyList<String>()))

    private val SESSION_OR_TOKEN: List<Map<String, Any?>> =
        listOf(mapOf("sessionCookie" to emptyList<String>()), mapOf("bearerToken" to emptyList<String>()))

    /** A 200 JSON response carrying a schema reference. */
    private fun ok(schema: String): Map<String, Any?> = mapOf(
        "description" to "The handler answer: HTTP 200 with the outcome encoded in the payload " +
            "(`{\"success\":false,\"error\":\"…\"}` on handler failure — non-200 is reserved for routing)",
        "content" to mapOf("application/json" to mapOf("schema" to ref(schema))),
    )

    /**
     * A row's credentials: both when the token gate admits the row's method
     * and path, the session cookie alone otherwise. This is the gate's own
     * verdict, not a claim — an operation cannot promise a bearer token the
     * gate refuses.
     */
    private fun security(route: Route): List<Map<String, Any?>> =
        if (TokenWritePolicy.allows(route.method.name, route.path)) SESSION_OR_TOKEN else SESSION_ONLY

    /** A row parameter in the document: a path parameter when its `{name}` placeholder stands in the row's spec path. */
    private fun parameter(parameter: RouteParameter, specPath: String): Map<String, Any?> = buildMap {
        put("name", parameter.name)
        if ("{${parameter.name}}" in specPath) {
            put("in", "path")
            put("required", true)
        } else {
            put("in", "query")
            put("required", false)
        }
        put("description", parameter.description)
        put("schema", parameter.schema)
    }

    private fun jsonBody(schema: String): Map<String, Any?> = mapOf(
        "required" to true,
        "content" to mapOf("application/json" to mapOf("schema" to ref(schema))),
    )

    /** One row as one operation. */
    private fun operation(route: Route, schemas: Set<String>): Map<String, Any?> {
        fun documented(name: String, role: String) {
            require(name in schemas) {
                "OpenApiSpec: ${route.method} ${route.specPath} $role $name, which no WireShape sample documents"
            }
        }
        route.result?.let { documented(it, "answers") }
        route.body?.let { documented(it, "takes the body") }
        return buildMap {
            put("tags", route.tags)
            put("summary", route.summary)
            put("security", security(route))
            if (route.parameters.isNotEmpty()) put("parameters", route.parameters.map { parameter(it, route.specPath) })
            route.body?.let { put("requestBody", jsonBody(it)) }
            put("responses", route.responses ?: mapOf("200" to ok(requireNotNull(route.result))))
        }
    }

    /** The table grouped by spec path, a path item's operations in table order. */
    private fun paths(schemas: Set<String>): Map<String, Map<String, Any?>> {
        val paths = LinkedHashMap<String, LinkedHashMap<String, Any?>>()
        for (route in ApiRouter.ROUTE_TABLE) {
            val method = route.method.name.lowercase()
            val operations = paths.getOrPut(route.specPath) { LinkedHashMap() }
            check(method !in operations) { "OpenApiSpec: ${route.method} ${route.specPath} is declared twice" }
            operations[method] = operation(route, schemas)
        }
        return paths
    }

    /** The tag list, in first-appearance order over the table. */
    private fun tags(): List<Map<String, Any?>> =
        ApiRouter.ROUTE_TABLE.flatMap { it.tags }.distinct().map { mapOf("name" to it) }

    // ── the document ──

    private fun build(): Map<String, Any?> {
        val schemas = WireShape.schemas()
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
            "tags" to tags(),
            "paths" to paths(schemas.keys),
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
                "schemas" to schemas,
            ),
        )
    }
}
