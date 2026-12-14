package com.raulshma.lenscast.companion.console

import androidx.datastore.preferences.core.mutablePreferencesOf
import com.raulshma.lenscast.camera.model.MotionZone
import com.raulshma.lenscast.camera.model.OverlayPosition
import com.raulshma.lenscast.camera.model.OverlaySettings
import com.raulshma.lenscast.data.SettingPref
import com.raulshma.lenscast.streaming.web.StreamingFieldCatalog
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The descriptor loop that replaces the remote source's per-field sentinel
 * tables: EVERY streaming catalog entry round-trips a non-default sentinel
 * through the remote adapter's lens —
 *
 * - read: the sentinel encodes through the descriptor into scratch
 *   preferences, the entry decodes it to its wire shape, and
 *   [StreamingFieldCatalog.value] reads the typed value back off that tree
 *   (secrets and the token hash read BLANK — they never round-trip);
 * - write: [StreamingFieldCatalog.wireValue] turns a fresh sentinel into
 *   exactly the entry's wire keys, the plaintext of a write-only secret
 *   rides the patch even though its read stays blank, and reading the
 *   patch back lands on the sentinel again.
 *
 * Sentinels are derived from each descriptor (bounds probed by clamp
 * round-trip, enums by non-default constants, strings by wire key), so a
 * new catalog entry is covered by the loop with no table row to add — and
 * an accessor swap between two entries fails its row, the adjacent-swap
 * pin the hand-written maximal tables carried. Pure JVM: descriptors and
 * the catalog need no Context, DataStore file, or server.
 */
class RemoteSettingsSourceDescriptorTest {

    @Suppress("UNCHECKED_CAST")
    private fun roundTripped(pref: SettingPref<*>, value: Any): Any {
        val typed = pref as SettingPref<Any>
        val scratch = mutablePreferencesOf()
        typed.encode(scratch, value)
        return typed.decode(scratch)
    }

    @Suppress("UNCHECKED_CAST")
    private fun prefsOf(pref: SettingPref<*>, value: Any) =
        mutablePreferencesOf().also { (pref as SettingPref<Any>).encode(it, value) }

    @Suppress("UNCHECKED_CAST")
    private fun lensValue(pref: SettingPref<*>, tree: Map<String, Any?>): Any =
        StreamingFieldCatalog.value(pref as SettingPref<Any>, tree)

    @Suppress("UNCHECKED_CAST")
    private fun lensWireValue(pref: SettingPref<*>, value: Any): Map<String, Any?> =
        StreamingFieldCatalog.wireValue(pref as SettingPref<Any>, value)

    /** A non-default sentinel for [pref] (phase 1 differs from phase 0), typed by the descriptor's own default. */
    private fun sentinelFor(pref: SettingPref<*>, entry: StreamingFieldCatalog.Convention, idx: Int, phase: Int): Any {
        val wireKey = entry.wireKeys.first()
        return when (val default = pref.default) {
            is Boolean -> (idx + phase) % 2 == 0
            is Int -> {
                val lo = roundTripped(pref, Int.MIN_VALUE) as Int
                val hi = roundTripped(pref, Int.MAX_VALUE) as Int
                if (hi <= lo) {
                    lo
                } else {
                    val span = hi.toLong() - lo.toLong() + 1L
                    val offset = if (phase == 0) idx * 37L else idx * 37L + span / 2 + 1L
                    (lo + (offset % span)).toInt()
                }
            }
            is Long -> 12_345L + idx + phase
            is String -> when (wireKey) {
                // The one plain string whose descriptor value must survive the
                // wire-name policy parse: the two real backup targets.
                "backupTarget" -> if (phase == 0) "telegram" else "webdav"
                else -> "sentinel-$wireKey-$phase-$idx"
            }
            is Set<*> -> if (phase == 0 || default.size <= 1) {
                default.toSet()
            } else {
                default.drop(1).toSet()
            }
            is List<*> -> listOf(
                MotionZone(
                    id = "zone-sentinel-$idx-$phase",
                    label = "SentinelZone$idx-$phase",
                    enabled = phase == 0,
                    x = 0.1f,
                    y = 0.2f,
                    width = 0.3f,
                    height = 0.25f,
                    color = "#112233",
                ),
            )
            is OverlaySettings -> OverlaySettings.DEFAULT.copy(
                enabled = phase == 0,
                showTimestamp = phase != 0,
                timestampFormat = if (phase == 0) "HH:mm:ss" else "yyyy-MM-dd",
                showBranding = true,
                brandingText = "SentinelBrand-$idx-$phase",
                showStatus = phase == 0,
                showIlluminance = phase != 0,
                showCustomText = true,
                customText = "SentinelCustom-$idx-$phase",
                position = OverlayPosition.entries[(idx + phase) % OverlayPosition.entries.size],
                fontSize = 24 + idx.coerceAtMost(40),
                textColor = "#FF0000",
                backgroundColor = "#00FF00",
                padding = 9 + phase,
                lineHeight = 5 + phase,
            )
            is Enum<*> -> {
                val declaring = (default.javaClass.enclosingClass as? Class<Enum<*>>)
                    ?.takeIf { it.isEnum } ?: default.javaClass
                @Suppress("UNCHECKED_CAST")
                val constants = (declaring.enumConstants as Array<Enum<*>>)
                val others = constants.filter { it != default }
                val pick = if (phase == 0 || others.size < 2) others.first() else others[1]
                pick
            }
            else -> error("no sentinel convention for ${pref.default} (${entry.wireKeys})")
        }
    }

    @Test
    fun `every catalog entry reads its stored sentinel back through the lens`() {
        StreamingFieldCatalog.entries.forEachIndexed { idx, entry ->
            val pref = StreamingFieldCatalog.prefOf(entry)
            val sentinel = sentinelFor(pref, entry, idx, phase = 0)
            val tree = entry.decode(prefsOf(pref, sentinel))
            val actual = lensValue(pref, tree)
            val expected = when (entry) {
                is StreamingFieldCatalog.SecretOverwrite,
                is StreamingFieldCatalog.HashStore,
                -> ""
                else -> roundTripped(pref, sentinel)
            }
            assertEquals("read round-trip for ${entry.wireKeys}", expected, actual)
        }
    }

    @Test
    fun `every catalog entry writes its sentinel through the lens and reads it back`() {
        StreamingFieldCatalog.entries.forEachIndexed { idx, entry ->
            val pref = StreamingFieldCatalog.prefOf(entry)
            val sentinel = sentinelFor(pref, entry, idx, phase = 1)
            val patch = lensWireValue(pref, sentinel)
            assertEquals("patch keys for ${entry.wireKeys}", entry.wireKeys, patch.keys)
            val actual = lensValue(pref, patch)
            when (entry) {
                is StreamingFieldCatalog.SecretOverwrite -> {
                    // The plaintext rides the patch (write-through)…
                    assertEquals(
                        "secret patch for ${entry.wireKeys}",
                        roundTripped(pref, sentinel),
                        patch[entry.wireKey],
                    )
                    // …while the read stays blank.
                    assertEquals("secret read for ${entry.wireKeys}", "", actual)
                }
                is StreamingFieldCatalog.HashStore -> {
                    assertEquals("hash patch for ${entry.wireKeys}", "", patch[entry.wireKey])
                    assertEquals("hash read for ${entry.wireKeys}", "", actual)
                }
                else -> assertEquals(
                    "write round-trip for ${entry.wireKeys}",
                    roundTripped(pref, sentinel),
                    actual,
                )
            }
        }
    }

    @Test
    fun `an unknown enum wire name reads back as the descriptor default`() {
        // One tolerant-parse pin at the lens (the catalog's own gate pins the
        // skip on encode; the remote read must never invent a value).
        val entry = StreamingFieldCatalog.entries.first {
            it is StreamingFieldCatalog.EnumTolerant<*> && it.wireKeys == setOf("rtspInputFormat")
        } as StreamingFieldCatalog.EnumTolerant<*>
        val pref = entry.pref
        assertEquals(
            pref.default,
            StreamingFieldCatalog.value(pref, mapOf("rtspInputFormat" to "BOGUS")),
        )
    }
}
