package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.StreamAuthCrypto
import com.squareup.moshi.Types
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The persisted-session role contract: records from before roles existed
 * (no `r` field — the legacy `{"t","e"}` wire) decode back-compatibly as
 * ADMIN, and the live gate treats them exactly like freshly-minted admin
 * sessions.
 *
 * The gate scenarios run over the REAL [AuthSessionStore] on a temp
 * filesDir (the shared `authStoreIn` harness, AuthSessionStoreTestHarness.kt):
 * [gateOverStore] seeds the production
 * `auth/sessions.json` with raw wire text, so a drift in the store's own
 * save/load mapping fails here instead of hiding behind a copy of that
 * mapping in the test. Only the first test stays at the adapter level —
 * it pins the generated Moshi adapter's default for a missing `r`
 * directly, with no gate or store in between.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AuthSessionStoreRoleTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val listAdapter by lazy {
        AppJson.moshi.adapter<List<AuthStoredSession>>(
            Types.newParameterizedType(List::class.java, AuthStoredSession::class.java),
        )
    }

    private var nowMs = 1_000_000L

    /** A gate over the real store seeded with [json] (the raw store file's contents). */
    private fun gateOverStore(json: String): WebAuthGate {
        val file = authSessionsFileIn(tmp)
        file.parentFile?.mkdirs()
        file.writeText(json)
        return WebAuthGate(clock = { nowMs }, sessionPersistence = authStoreIn(tmp))
    }

    @Test
    fun `a legacy record without the role field decodes as admin`() {
        val legacy = """[{"t":"abc123","e":2000000}]"""
        val parsed = listAdapter.fromJson(legacy)!!.single()
        assertEquals("abc123", parsed.t)
        assertEquals(2_000_000L, parsed.e)
        assertEquals("admin", parsed.r)
        assertEquals("", parsed.i)
    }

    @Test
    fun `a legacy restored session authenticates as admin in the live gate`() {
        val gate = gateOverStore("""[{"t":"legacy-token","e":2000000}]""")
        gate.setCredentials("admin", StreamAuthCrypto.hashPassword("pw"))
        val cookie = "${WebAuthGate.COOKIE_NAME}=legacy-token"
        assertTrue(gate.authenticate(cookie))
        assertEquals(SessionRole.ADMIN, gate.sessionRoleFor(cookie))
    }

    @Test
    fun `raw-seeded viewer and admin records load through the store with their roles`() {
        // Load-only: the raw wire is seeded directly (no save), so this pins
        // that both roles decode from the store file as stored.
        val gate = gateOverStore(
            """[{"t":"viewer-token","e":2000000,"r":"viewer"},""" +
                """{"t":"admin-token","e":2000000,"r":"admin"}]""",
        )
        gate.setCredentials("admin", StreamAuthCrypto.hashPassword("pw"))
        assertEquals(
            SessionRole.VIEWER,
            gate.sessionRoleFor("${WebAuthGate.COOKIE_NAME}=viewer-token"),
        )
        assertEquals(
            SessionRole.ADMIN,
            gate.sessionRoleFor("${WebAuthGate.COOKIE_NAME}=admin-token"),
        )
    }

    @Test
    fun `an expired legacy record is dropped on restore`() {
        val gate = gateOverStore("""[{"t":"dead-token","e":500}]""")
        // authenticate is auth-off until credentials exist; arm the gate so
        // the session ladder (not the auth-off short-circuit) answers.
        gate.setCredentials("admin", StreamAuthCrypto.hashPassword("pw"))
        assertFalse(gate.authenticate("${WebAuthGate.COOKIE_NAME}=dead-token"))
    }

    @Test
    fun `saving after restore persists roles alongside legacy entries`() {
        val gate = gateOverStore("""[{"t":"legacy-token","e":2000000}]""")
        // A fresh viewer login mutates the map and mirrors it back.
        nowMs = 1_500_000L
        gate.setCredentials("admin", StreamAuthCrypto.hashPassword("pw"))
        gate.setViewerCredentials("door", StreamAuthCrypto.hashPassword("pw2"))
        val viewerToken = gate.login("192.0.2.25", "door", "pw2").token!!
        // The gate mirrored the mutation to the real store file; a fresh
        // store instance re-reads it — legacy ADMIN beside the new VIEWER,
        // and the fresh login beside the address it came from.
        val saved = authStoreIn(tmp).loadSessions()
        assertEquals(setOf("legacy-token", viewerToken), saved.keys)
        assertEquals(
            SessionRole.ADMIN,
            saved.getValue("legacy-token").role,
        )
        assertEquals(
            SessionRole.VIEWER,
            saved.getValue(viewerToken).role,
        )
        assertEquals("192.0.2.25", saved.getValue(viewerToken).remoteIp)
        assertEquals("", saved.getValue("legacy-token").remoteIp)
    }
}
