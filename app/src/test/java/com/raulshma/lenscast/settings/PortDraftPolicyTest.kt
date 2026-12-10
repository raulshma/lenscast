package com.raulshma.lenscast.settings

import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.settings.PortDraftPolicy.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PortDraftPolicyTest {

    private val webRange = StreamDefaults.WEB_PORT_MIN..StreamDefaults.WEB_PORT_MAX
    private val rtspRange = StreamDefaults.RTSP_PORT_MIN..StreamDefaults.RTSP_PORT_MAX

    // ── accept-filter ──

    @Test
    fun `the digit cap is five`() {
        assertEquals(5, PortDraftPolicy.MAX_DIGITS)
    }

    @Test
    fun `the filter accepts empty and up to five digit drafts`() {
        // Empty passes (all{} is vacuously true): clearing the field is a
        // legal mid-edit state, not a rejected keystroke.
        assertTrue(PortDraftPolicy.isAcceptedInput(""))
        assertTrue(PortDraftPolicy.isAcceptedInput("8"))
        assertTrue(PortDraftPolicy.isAcceptedInput("8080"))
        assertTrue(PortDraftPolicy.isAcceptedInput("65535"))
        assertTrue(PortDraftPolicy.isAcceptedInput("00000"))
    }

    @Test
    fun `the filter rejects a sixth character`() {
        assertFalse(PortDraftPolicy.isAcceptedInput("123456"))
        assertFalse(PortDraftPolicy.isAcceptedInput("655350"))
    }

    @Test
    fun `the filter rejects non-digits`() {
        assertFalse(PortDraftPolicy.isAcceptedInput("80a0"))
        assertFalse(PortDraftPolicy.isAcceptedInput("8080 "))
        assertFalse(PortDraftPolicy.isAcceptedInput(" 8080"))
        assertFalse(PortDraftPolicy.isAcceptedInput("-123"))
        assertFalse(PortDraftPolicy.isAcceptedInput("+123"))
        assertFalse(PortDraftPolicy.isAcceptedInput("80.80"))
    }

    @Test
    fun `the filter keeps the legacy Char isDigit rule for unicode decimal digits`() {
        // Char::isDigit accepts any Unicode decimal digit, and
        // String.toIntOrNull parses them — the inline copies behaved this
        // way, so the policy pins it rather than narrowing to ASCII.
        assertTrue(PortDraftPolicy.isAcceptedInput("٨٠٨٠"))
        assertEquals(Verdict.Valid(8080), PortDraftPolicy.evaluate("٨٠٨٠", webRange))
    }

    // ── parse + range verdict ──

    @Test
    fun `empty is neither applicable nor an error`() {
        val verdict = PortDraftPolicy.evaluate("", webRange)
        assertEquals(Verdict.Empty, verdict)
        assertNull(verdict.applicablePort)
        assertFalse(verdict.showsError)
    }

    @Test
    fun `boundary pairs at the web port range edges`() {
        // min - 1 → below, min → valid.
        assertEquals(Verdict.BelowMin, PortDraftPolicy.evaluate("1023", webRange))
        assertEquals(Verdict.Valid(1024), PortDraftPolicy.evaluate("1024", webRange))
        // max → valid, max + 1 → above.
        assertEquals(Verdict.Valid(65535), PortDraftPolicy.evaluate("65535", webRange))
        assertEquals(Verdict.AboveMax, PortDraftPolicy.evaluate("65536", webRange))
    }

    @Test
    fun `boundary pairs at the rtsp port range edges`() {
        assertEquals(Verdict.BelowMin, PortDraftPolicy.evaluate("1023", rtspRange))
        assertEquals(Verdict.Valid(1024), PortDraftPolicy.evaluate("1024", rtspRange))
        assertEquals(Verdict.Valid(65535), PortDraftPolicy.evaluate("65535", rtspRange))
        assertEquals(Verdict.AboveMax, PortDraftPolicy.evaluate("65536", rtspRange))
    }

    @Test
    fun `the verdict follows the caller's range, not a hardcoded span`() {
        val narrow = 100..200
        assertEquals(Verdict.BelowMin, PortDraftPolicy.evaluate("99", narrow))
        assertEquals(Verdict.Valid(100), PortDraftPolicy.evaluate("100", narrow))
        assertEquals(Verdict.Valid(200), PortDraftPolicy.evaluate("200", narrow))
        assertEquals(Verdict.AboveMax, PortDraftPolicy.evaluate("201", narrow))
    }

    @Test
    fun `typed prefixes below the minimum parse but do not apply`() {
        // "8" → "80" → "808" while typing toward 8080: each prefix is a
        // real parse below the minimum, live-applies nothing, and (being
        // non-empty) paints the error state exactly as the inline copies did.
        for (prefix in listOf("8", "80", "808")) {
            val verdict = PortDraftPolicy.evaluate(prefix, webRange)
            assertEquals("prefix $prefix", Verdict.BelowMin, verdict)
            assertNull("prefix $prefix", verdict.applicablePort)
            assertTrue("prefix $prefix", verdict.showsError)
        }
    }

    @Test
    fun `zero and oversized drafts are out of range`() {
        assertEquals(Verdict.BelowMin, PortDraftPolicy.evaluate("0", webRange))
        assertEquals(Verdict.AboveMax, PortDraftPolicy.evaluate("99999", webRange))
    }

    @Test
    fun `non-numeric drafts are not a number and show the error`() {
        // Unreachable through the accept-filter, but the verdict stays
        // total: a non-empty unparseable draft errors like out-of-range did.
        for (text in listOf("80a0", "abc", " 8080")) {
            val verdict = PortDraftPolicy.evaluate(text, webRange)
            assertEquals("text '$text'", Verdict.NotANumber, verdict)
            assertNull("text '$text'", verdict.applicablePort)
            assertTrue("text '$text'", verdict.showsError)
        }
    }

    @Test
    fun `a negative draft parses below the minimum`() {
        // "-1" never passes the accept-filter, but evaluate stays total and
        // mirrors the inline parse: -1 is a number below the range.
        assertEquals(Verdict.BelowMin, PortDraftPolicy.evaluate("-1", webRange))
    }

    @Test
    fun `an in-range draft hands its port to the live-apply`() {
        val verdict = PortDraftPolicy.evaluate("8080", webRange)
        assertEquals(Verdict.Valid(8080), verdict)
        assertEquals(8080, verdict.applicablePort)
        assertFalse(verdict.showsError)
        assertEquals(8554, PortDraftPolicy.evaluate("8554", rtspRange).applicablePort)
    }

    @Test
    fun `showsError truth table - only a valid or empty draft is quiet`() {
        assertFalse(PortDraftPolicy.evaluate("8080", webRange).showsError)
        assertFalse(PortDraftPolicy.evaluate("", webRange).showsError)
        assertTrue(PortDraftPolicy.evaluate("1023", webRange).showsError)
        assertTrue(PortDraftPolicy.evaluate("65536", webRange).showsError)
        assertTrue(PortDraftPolicy.evaluate("abc", webRange).showsError)
    }

    // ── external sync ──

    @Test
    fun `a draft already equal to the external port is not overwritten`() {
        assertFalse(PortDraftPolicy.shouldSyncExternal("8080", 8080))
        assertFalse(PortDraftPolicy.shouldSyncExternal("8554", 8554))
    }

    @Test
    fun `a leading-zero draft equal to the external port is not overwritten`() {
        // The comparison is on the parsed value (text.toIntOrNull() != port),
        // so "08080" survives the echo of its own live-apply.
        assertFalse(PortDraftPolicy.shouldSyncExternal("08080", 8080))
    }

    @Test
    fun `a differing external port overwrites the draft`() {
        assertTrue(PortDraftPolicy.shouldSyncExternal("8080", 9090))
        assertTrue(PortDraftPolicy.shouldSyncExternal("8554", 8080))
    }

    @Test
    fun `an empty or unparseable draft yields to the external port`() {
        assertTrue(PortDraftPolicy.shouldSyncExternal("", 8080))
        assertTrue(PortDraftPolicy.shouldSyncExternal("abc", 8080))
    }

    @Test
    fun `a typed prefix yields to an external change - the range is not consulted`() {
        // Exact legacy semantics: sync keys on parse-equality alone, so an
        // external change landing mid-typing replaces the prefix draft.
        assertTrue(PortDraftPolicy.shouldSyncExternal("808", 9090))
        assertTrue(PortDraftPolicy.shouldSyncExternal("99999", 8080))
    }

    @Test
    fun `sync never consults the range - an equal out-of-range draft stays`() {
        // Pins text.toIntOrNull() != port literally: "80" against an
        // (impossible-through-the-store) external 80 parses equal, so no sync.
        assertFalse(PortDraftPolicy.shouldSyncExternal("80", 80))
    }
}
