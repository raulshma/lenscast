package com.raulshma.lenscast.data

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The issue-#37 Basic-compat default flip: the first store init after the
 * upgrade writes the compat key ON and stamps the marker — including for
 * installs whose stored value is the OLD default materialized by a
 * settings-section save (the read-default flip alone never reaches those,
 * their stored "false" decodes false forever). Every later run is a no-op,
 * so a user who turns the toggle back off keeps Digest advertised. Pure
 * over DataStore maps, exactly as the store's init applies it; the keys
 * mirror the store's (the file-private Keys object is the production
 * spelling) — same idiom as RtspTlsMigrationTest.
 */
class RtspBasicAuthCompatMigrationTest {

    private val compatKey = stringPreferencesKey("rtsp_basic_auth_compat")
    private val markerKey = stringPreferencesKey("rtsp_basic_auth_compat_defaulted")

    private fun migrate(vararg pairs: Pair<Preferences.Key<String>, String>): Preferences =
        emptyPreferences().toMutablePreferences().also { prefs ->
            pairs.forEach { (key, value) -> prefs[key] = value }
            migrateRtspBasicAuthCompatDefault(prefs)
        }

    @Test
    fun `absent compat key flips on and stamps the marker`() {
        val prefs = migrate()
        assertEquals("true", prefs[compatKey])
        assertEquals("true", prefs[markerKey])
    }

    @Test
    fun `a stored old-default false flips on once`() {
        // The shape a settings-section save materialized under the old
        // default-off descriptor: stored "false", no marker yet.
        val prefs = migrate(Pair(compatKey, "false"))
        assertEquals("true", prefs[compatKey])
        assertEquals("true", prefs[markerKey])
    }

    @Test
    fun `a stamped marker makes every later run a no-op`() {
        // User turned the toggle back off after the flip: stored false WITH
        // the marker must survive re-runs untouched.
        assertEquals(
            "false",
            migrate(Pair(compatKey, "false"), Pair(markerKey, "true"))[compatKey],
        )
        // And a stamped-on value is equally untouched.
        assertEquals(
            "true",
            migrate(Pair(compatKey, "true"), Pair(markerKey, "true"))[compatKey],
        )
    }

    @Test
    fun `the migration never writes unrelated keys`() {
        val other = stringPreferencesKey("unrelated")
        val prefs = migrate(Pair(other, "keep-me"))
        assertEquals("keep-me", prefs[other])
        assertNull(prefs[stringPreferencesKey("rtsp_tls")])
    }
}
