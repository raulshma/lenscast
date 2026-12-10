package com.raulshma.lenscast.automation.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The shared sanitize ladder ([AutomationParamValues.sanitizeParams]) the
 * action/trigger/condition catalogs all ride. The catalog suites pin the
 * unknown-key and null-skip verdicts through their wrappers; these direct
 * cases pin the ladder itself — above all the schema-order fold, which a
 * plain map-equality assertion cannot see.
 */
class AutomationParamValuesTest {

    private fun spec(
        name: String,
        kind: ParamKind = ParamKind.INT,
        optional: Boolean = false,
        defaultValue: String = "1",
        values: List<String> = emptyList(),
    ): AutomationParamSpec = AutomationParamSpec(
        name = name,
        kind = kind,
        min = null,
        max = null,
        optional = optional,
        defaultValue = defaultValue,
        values = values,
    )

    @Test
    fun `folds in schema order, not raw-map order`() {
        val specs = listOf(
            spec("b"),
            spec("a", kind = ParamKind.BOOL, defaultValue = "true"),
            spec("opt", kind = ParamKind.STRING, optional = true, defaultValue = "", values = listOf("x")),
        )
        // Raw map lists `a` first; the result must follow the schema (b, a),
        // and the absent optional `opt` is skipped (null-skip semantics).
        val sanitized = AutomationParamValues.sanitizeParams(
            specs,
            mapOf("a" to "FALSE", "b" to "2"),
        )
        assertEquals(listOf("b", "a"), sanitized!!.keys.toList())
        assertEquals(mapOf("b" to "2", "a" to "false"), sanitized)
    }

    @Test
    fun `any unknown key rejects the whole map`() {
        val specs = listOf(spec("known"))
        assertNull(AutomationParamValues.sanitizeParams(specs, mapOf("bogus" to "1")))
        assertNull(
            AutomationParamValues.sanitizeParams(
                specs,
                mapOf("known" to "1", "bogus" to "2"),
            ),
        )
        // An empty schema knows no keys at all: any key is a violation,
        // while an empty raw map canonicalizes to an empty result.
        assertNull(AutomationParamValues.sanitizeParams(emptyList(), mapOf("bogus" to "1")))
        assertEquals(emptyMap<String, String>(), AutomationParamValues.sanitizeParams(emptyList(), emptyMap()))
    }

    @Test
    fun `null canonical values are skipped, required params fold to their default`() {
        val specs = listOf(
            spec("required"),
            spec("opt_absent", optional = true, defaultValue = ""),
            spec("opt_invalid", kind = ParamKind.BOOL, optional = true, defaultValue = ""),
        )
        // `required` absent folds to its default; the absent optional and
        // the invalid-on-a-defaultless-optional both canonicalize to null
        // and are skipped — the result is present (not the null verdict).
        val sanitized = AutomationParamValues.sanitizeParams(
            specs,
            mapOf("opt_invalid" to "bogus"),
        )
        assertEquals(mapOf("required" to "1"), sanitized)
    }
}
