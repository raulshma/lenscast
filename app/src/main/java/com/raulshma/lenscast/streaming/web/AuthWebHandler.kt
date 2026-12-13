package com.raulshma.lenscast.streaming.web

import com.squareup.moshi.JsonClass

import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.StreamAuthCrypto
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.data.StreamAuthSettings
import com.raulshma.lenscast.streaming.SessionRole
import com.raulshma.lenscast.streaming.WebAuthGate
import com.raulshma.lenscast.streaming.model.SuccessResponse

/**
 * /api/auth/config + /api/auth/sessions — remote credential rotation and
 * session management. Unlike the four special-cased auth routes, these
 * follow the standard JSON contract (outcome in a 200 payload): they require a
 * live session through the ordinary protected-route gate, so a dashboard can
 * rotate credentials and revoke sessions without touching the phone. Both are
 * admin-only reads at the gate; [get] still takes the caller's role and
 * redacts the admin username from a viewer session — defense in depth at the
 * DTO should the gate ever change.
 */
class AuthWebHandler(
    private val settingsDataStore: SettingsDataStore,
    private val webAuthGate: WebAuthGate,
) {

    private val configAdapter by lazy { AppJson.moshi.adapter(AuthConfigDto::class.java) }
    private val successAdapter by lazy { AppJson.moshi.adapter(SuccessResponse::class.java) }
    private val sessionsAdapter by lazy {
        AppJson.moshi.adapter(SessionsResponseDto::class.java)
    }

    /** The admin view shows both usernames; the viewer view hides the admin's. */
    fun get(callerRole: SessionRole = SessionRole.ADMIN): String {
        val auth = settingsDataStore.authSettings.value
        val viewerConfigured = !auth.viewerUsername.isNullOrEmpty() && !auth.viewerPasswordHash.isNullOrEmpty()
        return configAdapter.toJson(
            AuthConfigDto(
                enabled = auth.enabled,
                username = if (callerRole == SessionRole.VIEWER) "" else auth.username,
                password = "",
                viewerEnabled = viewerConfigured,
                viewerUsername = auth.viewerUsername,
                viewerConfigured = viewerConfigured,
                sessionsExpire = auth.sessionsExpire,
                viewerSessionsExpire = auth.viewerSessionsExpire,
                trustForwardedClientIp = auth.trustForwardedClientIp,
            ),
        )
    }

    /**
     * A validation verdict thrown out of the [SettingsDataStore.editAuthSettings]
     * transform: DataStore abandons a transaction whose transform throws, so
     * a rejected config is answered without any write landing — and the
     * checks ran against the record the write would actually have folded
     * onto, not a snapshot taken before it.
     */
    private class AuthConfigRejected(val reason: String) : RuntimeException(reason)

    /**
     * Rotate credentials: an empty password keeps the stored hash (the
     * write-only-secret contract). A rotated admin password revokes every
     * session so stale browsers re-authenticate. The viewer section follows
     * the same contract: an empty viewerPassword keeps the stored viewer hash,
     * and any viewer change (username edit, password rotation, enable/disable)
     * revokes only the viewer sessions — admin browsers stay signed in.
     *
     * The whole merge runs inside the store's [SettingsDataStore.editAuthSettings]
     * transaction — the fold base is the on-disk record, never the lagging
     * shared flow — so a concurrent phone-side auth edit survives this
     * rotation, and this rotation survives the phone's drain.
     */
    suspend fun put(body: String): String {
        val request = configAdapter.fromJson(body)
            ?: return failure("Invalid auth config")
        val username = request.username.trim()

        // PBKDF2 runs BEFORE the transaction: hashing inside the store's
        // edit would hold the settings write lock for the whole derivation.
        // The hashes bind only to the request text, so precomputing them is
        // safe — the transform below decides keep-or-overwrite against the
        // record it actually folds onto.
        val passwordHash = if (request.password.isEmpty()) {
            null
        } else {
            StreamAuthCrypto.hashPassword(request.password)
        }
        val passwordHa1 = if (request.password.isEmpty()) {
            null
        } else {
            StreamAuthCrypto.computeRtspDigestHa1(username, request.password)
        }
        val viewerHash = if (request.viewerPassword.isEmpty()) {
            null
        } else {
            StreamAuthCrypto.hashPassword(request.viewerPassword)
        }

        var adminCredentialsChanged = false
        var disabledNow = false
        var viewerChanged = false
        try {
            settingsDataStore.editAuthSettings { current ->
                if (request.enabled &&
                    (username.isEmpty() || (request.password.isEmpty() && current.passwordHash.isEmpty()))
                ) {
                    throw AuthConfigRejected("Username and password are required to enable authentication")
                }
                // The RTSP Digest HA1 is md5(username:realm:password). Only the
                // password hash is stored, so a username change cannot recompute it
                // without the plaintext password; keeping the old HA1 would lock out
                // both the old and the new username (the verifier also checks the
                // presented username). Require the password instead of silently
                // leaving RTSP in a broken state.
                if (request.enabled && username != current.username && request.password.isEmpty() &&
                    current.rtspDigestHa1.isNotBlank()
                ) {
                    throw AuthConfigRejected("Password is required when changing the username")
                }

                // The viewer pair mirrors the admin write-only-secret contract. The
                // whole-config DTO cannot tell an omitted viewer section from an
                // explicit disable, so viewerEnabled is nullable: null preserves the
                // stored pair (the admin section's own save), and only an explicit
                // viewer write may clear or rotate it.
                val storedViewerUsername = current.viewerUsername.orEmpty()
                val storedViewerHash = current.viewerPasswordHash.orEmpty()
                var nextViewerUsername = current.viewerUsername
                var nextViewerHash = current.viewerPasswordHash
                val viewerTouched = request.viewerEnabled != null ||
                    request.viewerUsername != null ||
                    request.viewerPassword.isNotEmpty()
                if (viewerTouched) {
                    when (request.viewerEnabled) {
                        false -> {
                            // Disabling clears the pair; a previously configured viewer
                            // loses its sessions exactly like a rotation would.
                            viewerChanged =
                                storedViewerUsername.isNotEmpty() || storedViewerHash.isNotEmpty()
                            nextViewerUsername = null
                            nextViewerHash = null
                        }
                        else -> {
                            val candidateUsername = request.viewerUsername?.trim()
                                ?.takeIf { it.isNotEmpty() }
                                ?: storedViewerUsername
                            val candidateHash = viewerHash ?: storedViewerHash
                            // Enabling without a usable pair is rejected without
                            // saving — the same verdict the admin section gets.
                            if (candidateUsername.isEmpty() || candidateHash.isEmpty()) {
                                throw AuthConfigRejected("Viewer username and password are required")
                            }
                            nextViewerUsername = candidateUsername
                            nextViewerHash = candidateHash
                            viewerChanged = request.viewerPassword.isNotEmpty() ||
                                candidateUsername != storedViewerUsername
                        }
                    }
                }

                val next = StreamAuthSettings(
                    enabled = request.enabled,
                    username = username,
                    passwordHash = passwordHash ?: current.passwordHash,
                    rtspDigestHa1 = passwordHa1 ?: when {
                        // A rename while auth is off cannot keep the old HA1 (it would
                        // bind the old username to the new stored one). Drop it; RTSP
                        // falls back to Basic until a password is entered.
                        !request.enabled && username != current.username -> ""
                        else -> current.rtspDigestHa1
                    },
                    viewerUsername = nextViewerUsername,
                    viewerPasswordHash = nextViewerHash,
                    // Each account's expiry flag keeps its stored value unless
                    // the write names it (issue #41): a client that predates
                    // the flags, or a save speaking for the other account,
                    // cannot clear one by saying nothing.
                    sessionsExpire = request.sessionsExpire ?: current.sessionsExpire,
                    viewerSessionsExpire = request.viewerSessionsExpire ?: current.viewerSessionsExpire,
                    // The forwarded-address trust keeps its stored value unless
                    // the write names it, like the flags above: the viewer and
                    // companion saves never speak for it, so neither can clear
                    // it by saying nothing (issue #41 follow-up).
                    trustForwardedClientIp = request.trustForwardedClientIp ?: current.trustForwardedClientIp,
                )
                adminCredentialsChanged = request.password.isNotEmpty() || username != current.username
                disabledNow = current.enabled && !request.enabled
                next
            }
        } catch (e: AuthConfigRejected) {
            return failure(e.reason)
        }
        // Revocation rides the committed transaction: the verdicts above were
        // computed against the record the write actually folded onto.
        if (adminCredentialsChanged || disabledNow) {
            webAuthGate.revokeAllSessions()
        }
        if (viewerChanged) {
            webAuthGate.revokeViewerSessions()
        }
        return successAdapter.toJson(SuccessResponse())
    }

    private fun failure(message: String): String =
        successAdapter.toJson(SuccessResponse(success = false, error = message))

    fun listSessions(): String {
        val sessions = webAuthGate.sessionsInfo()
        return sessionsAdapter.toJson(
            SessionsResponseDto(
                sessions = sessions.map {
                    SessionDto(
                        tokenPrefix = it.tokenPrefix,
                        expiresAtMs = it.expiresAtMs,
                        role = it.role.wireName,
                        remoteIp = it.remoteIp,
                    )
                },
                count = sessions.size,
            ),
        )
    }

    fun revokeSession(prefix: String): String {
        val revoked = webAuthGate.revokeSessionByPrefix(prefix)
        return successAdapter.toJson(SuccessResponse(success = revoked))
    }

    @JsonClass(generateAdapter = true)
    data class AuthConfigDto(
        val enabled: Boolean = false,
        val username: String = "",
        val password: String = "",
        /**
         * Null means "viewer fields were not part of this write" — the admin
         * section's save omits them, and a whole-config replace semantics
         * would otherwise read the missing field as `false` and delete the
         * viewer account on every admin edit.
         */
        val viewerEnabled: Boolean? = null,
        val viewerUsername: String? = null,
        val viewerPassword: String = "",
        val viewerConfigured: Boolean = false,
        /**
         * Whether sign-ins for each account run out after a day (issue #41).
         * The GET always sends both. On a write, null — or an absent field, as
         * from a client that predates them — keeps the stored value, so the
         * admin section's save cannot speak for the viewer account's choice
         * by leaving it out.
         */
        val sessionsExpire: Boolean? = null,
        val viewerSessionsExpire: Boolean? = null,
        /**
         * Whether a reverse proxy's `X-Forwarded-For` / `X-Real-IP` headers may
         * name the caller in the recorded addresses (issue #41 follow-up).
         * The GET always sends it; on a write, null — or an absent field, as
         * from a client that predates it — keeps the stored value.
         */
        val trustForwardedClientIp: Boolean? = null,
    )

    @JsonClass(generateAdapter = true)
    data class SessionDto(
        val tokenPrefix: String,
        /** Absent on the wire for a session that never runs out (issue #41). */
        val expiresAtMs: Long?,
        val role: String = SessionRole.ADMIN.wireName,
        /** The address the session was signed in from; empty where none was kept. */
        val remoteIp: String = "",
    )

    @JsonClass(generateAdapter = true)
    data class SessionsResponseDto(val sessions: List<SessionDto>, val count: Int)
}
