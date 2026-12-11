package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.core.StreamAuthCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The real file mapping behind [AuthSessionStore]: a save -> fresh-store
 * load round trip over a temp filesDir, pinning which persisted field is
 * the token (`t`), which is the expiry (`e`), and which is the role wire
 * name (`r`). This is the test a positional swap of the two String
 * arguments at the save site cannot pass: the swap compiles, but the
 * reloaded keys become the `"admin"`/`"viewer"` wire names, the tokens
 * land in the role slot and fold to ADMIN, and both sessions are lost to
 * their real tokens — after a restart everyone is logged out under the
 * wrong keys. [AuthSessionStoreRoleTest]'s gate scenarios run over this
 * same real store; this suite pins the store's own save/load contract
 * (and the raw wire shape) directly.
 *
 * Harness: the shared `authStoreIn`/`authSessionsFileIn` helpers
 * (AuthSessionStoreTestHarness.kt, also used by [AuthSessionStoreRoleTest]):
 * Robolectric's application wrapped only to point `filesDir` at a
 * [TemporaryFolder] root. Everything past `filesDir` is production: the
 * real store, the atomic write, and the Moshi decode. A fresh
 * [AuthSessionStore] over the same dir is the process-restart simulation:
 * the new instance can only see what the file actually kept.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AuthSessionStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private var nowMs = 1_000_000L

    /** Distinct 64-hex-char tokens, so a token/role swap cannot hide behind equal strings. */
    private val adminToken = "0123456789abcdef".repeat(4)
    private val viewerToken = "fedcba9876543210".repeat(4)

    private val adminExpiryMs = 2_000_000L
    private val viewerExpiryMs = 3_000_000L

    private fun store(): AuthSessionStore = authStoreIn(tmp)

    private val sessionsFile: File get() = authSessionsFileIn(tmp)

    private fun cookie(token: String) = "${WebAuthGate.COOKIE_NAME}=$token"

    private fun seedTwoSessions() {
        store().saveSessions(
            mapOf(
                adminToken to WebAuthGate.StoredSession(
                    expiresAtMs = adminExpiryMs,
                    role = SessionRole.ADMIN,
                ),
                viewerToken to WebAuthGate.StoredSession(
                    expiresAtMs = viewerExpiryMs,
                    role = SessionRole.VIEWER,
                ),
            ),
        )
    }

    @Test
    fun `saved sessions reload from a fresh store with exact token expiry and role`() {
        seedTwoSessions()

        // The restart: a brand-new store instance over the same filesDir.
        val loaded = store().loadSessions()

        assertEquals(setOf(adminToken, viewerToken), loaded.keys)
        assertEquals(
            WebAuthGate.StoredSession(expiresAtMs = adminExpiryMs, role = SessionRole.ADMIN),
            loaded.getValue(adminToken),
        )
        assertEquals(
            WebAuthGate.StoredSession(expiresAtMs = viewerExpiryMs, role = SessionRole.VIEWER),
            loaded.getValue(viewerToken),
        )
        // The swapped-save failure shape, named so a regression reads clearly:
        // role wire names as keys (colliding every session of a role onto one
        // literal) and tokens folded into the role slot (unknown -> ADMIN).
        assertFalse(loaded.containsKey(SessionRole.ADMIN.wireName))
        assertFalse(loaded.containsKey(SessionRole.VIEWER.wireName))

        // The raw wire keeps token in `t`, expiry in `e`, role wire name in `r`.
        val raw = sessionsFile.readText()
        assertTrue(raw.contains("\"t\":\"$adminToken\""))
        assertTrue(raw.contains("\"e\":$adminExpiryMs"))
        assertTrue(raw.contains("\"r\":\"${SessionRole.ADMIN.wireName}\""))
        assertTrue(raw.contains("\"t\":\"$viewerToken\""))
        assertTrue(raw.contains("\"e\":$viewerExpiryMs"))
        assertTrue(raw.contains("\"r\":\"${SessionRole.VIEWER.wireName}\""))
    }

    @Test
    fun `a gate over a fresh store authenticates saved sessions with their saved roles`() {
        seedTwoSessions()

        // Restart the gate over a fresh store: authentication must answer
        // from the reloaded file, token for token and role for role.
        val gate = WebAuthGate(clock = { nowMs }, sessionPersistence = store())
        gate.setCredentials("admin", StreamAuthCrypto.hashPassword("pw"))

        assertTrue(gate.authenticate(cookie(adminToken)))
        assertEquals(SessionRole.ADMIN, gate.sessionRoleFor(cookie(adminToken)))
        assertTrue(gate.authenticate(cookie(viewerToken)))
        assertEquals(SessionRole.VIEWER, gate.sessionRoleFor(cookie(viewerToken)))
        assertFalse(gate.authenticate(cookie("f".repeat(64))))
    }

    @Test
    fun `a corrupt stored role folds to admin through the real store`() {
        sessionsFile.parentFile?.mkdirs()
        sessionsFile.writeText("""[{"t":"$adminToken","e":2000000,"r":"bogus-role"}]""")

        val loaded = store().loadSessions()
        assertEquals(
            WebAuthGate.StoredSession(expiresAtMs = 2_000_000L, role = SessionRole.ADMIN),
            loaded.getValue(adminToken),
        )
        assertEquals(1, loaded.size)

        val gate = WebAuthGate(clock = { nowMs }, sessionPersistence = store())
        gate.setCredentials("admin", StreamAuthCrypto.hashPassword("pw"))
        assertTrue(gate.authenticate(cookie(adminToken)))
        assertEquals(SessionRole.ADMIN, gate.sessionRoleFor(cookie(adminToken)))
    }

    @Test
    fun `a legacy record without a role loads as admin through the real store`() {
        sessionsFile.parentFile?.mkdirs()
        sessionsFile.writeText("""[{"t":"legacy-token","e":2000000}]""")

        val loaded = store().loadSessions()

        assertEquals(
            WebAuthGate.StoredSession(expiresAtMs = 2_000_000L, role = SessionRole.ADMIN),
            loaded.getValue("legacy-token"),
        )
        assertEquals(1, loaded.size)
    }
}
