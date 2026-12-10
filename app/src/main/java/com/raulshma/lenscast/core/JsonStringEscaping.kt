package com.raulshma.lenscast.core

import java.util.Locale

/**
 * The one JSON string escaper: quotes, backslashes, and every control
 * character become their `\uXXXX` (or short) escape, so a value interpolated
 * into a hand-built JSON string can never break out of the string it lives
 * in. Returns the escaped contents WITHOUT the surrounding quotes — callers
 * add those (see `HttpResult.jsonError` and the PushEncryption claims
 * builder, the two former homes of this rule, now delegating here).
 */
fun escapeJsonString(value: String): String {
    val out = StringBuilder(value.length + 8)
    for (c in value) {
        when (c) {
            '\\' -> out.append("\\\\")
            '"' -> out.append("\\\"")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            '\b' -> out.append("\\b")
            '\u000C' -> out.append("\\f")
            else ->
                if (c < ' ') out.append(String.format(Locale.US, "\\u%04x", c.code))
                else out.append(c)
        }
    }
    return out.toString()
}
