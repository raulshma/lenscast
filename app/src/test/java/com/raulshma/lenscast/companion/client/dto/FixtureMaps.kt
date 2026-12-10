package com.raulshma.lenscast.companion.client.dto

/** Moshi omits null object members; remove fixture-only nulls before a wire comparison. */
internal fun withoutNullObjectMembers(value: Any?): Any? = when (value) {
    is Map<*, *> -> value.entries.mapNotNull { (key, entry) ->
        if (entry == null) null else key to withoutNullObjectMembers(entry)
    }.toMap()
    is List<*> -> value.map(::withoutNullObjectMembers)
    else -> value
}
