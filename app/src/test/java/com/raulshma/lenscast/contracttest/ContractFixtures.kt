package com.raulshma.lenscast.contracttest

import com.raulshma.lenscast.core.AppJson
import com.squareup.moshi.Types
import java.io.File

/**
 * Shared primitives for the contract-fixture tests: the `web/contract`
 * fixture locator, the null-member strip for wire comparisons, and the
 * `Map<String, Any?>` adapter over [AppJson.moshi]. One home so the
 * server-side DTO lockstep (streaming.model, streaming.web), the companion
 * client's decode-side lockstep (companion.client.dto), the detection
 * class-group fixture (capture.model) and the motion sidecars
 * (capture.motion) cannot drift into divergent copies.
 */

/** Unit tests run from the app module dir; the fixtures live in web/contract. */
internal fun fixtureFile(name: String): File =
    listOf(File("../web/contract/$name"), File("web/contract/$name"))
        .firstOrNull { it.exists() }
        ?: error("Contract fixture $name not found; tried ../web/contract and web/contract")

/** Moshi omits null object members; remove fixture-only nulls before a wire comparison. */
internal fun withoutNullObjectMembers(value: Any?): Any? = when (value) {
    is Map<*, *> -> value.entries.mapNotNull { (key, entry) ->
        if (entry == null) null else key to withoutNullObjectMembers(entry)
    }.toMap()
    is List<*> -> value.map(::withoutNullObjectMembers)
    else -> value
}

/** The `Map<String, Any?>` adapter every fixture wire comparison parses through. */
internal val stringAnyMapAdapter = AppJson.moshi.adapter<Map<String, Any?>>(
    Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java),
)
