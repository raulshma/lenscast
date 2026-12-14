package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.streaming.model.StreamingSettingsDto
import com.raulshma.lenscast.streaming.rtsp.RtspInputFormat
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The documented-default invariant: a wire DTO default is only ever the
 * *documented* default (PUT writes touched keys, GET is built from prefs),
 * so it must equal the store descriptor's default — a fresh install's
 * answers and the document clients read cannot disagree. Both sides name
 * the same [StreamDefaults] constant where one exists; this test is the
 * gate for every Plain catalog entry whether they do or not.
 */
class StoreDefaultsTest {

    @Test
    fun `every Plain catalog descriptor default equals the wire DTO default`() {
        val wire = StreamingSettingsDto()
        for (entry in StreamingFieldCatalog.entries) {
            val plain = entry as? StreamingFieldCatalog.Plain<*> ?: continue
            // Through normalize: the catalog's decode of the descriptor's
            // fresh-install value, read the way the wire carries it. The
            // star projection cannot be invoked, so read through Any? —
            // normalize/accessor/pref.default all carry the entry's own T.
            @Suppress("UNCHECKED_CAST")
            val typed = plain as StreamingFieldCatalog.Plain<Any?>
            assertEquals(
                typed.wireKey,
                typed.normalize(typed.accessor(wire)),
                typed.pref.default,
            )
        }
    }

    @Test
    fun `the rtsp input format enum names the shared AUTO constant`() {
        // The descriptor defaults the enum; the DTO defaults the string
        // constant core declares (core must not depend on the rtsp package).
        assertEquals(StreamDefaults.RTSP_INPUT_FORMAT_AUTO, RtspInputFormat.AUTO.name)
    }
}
