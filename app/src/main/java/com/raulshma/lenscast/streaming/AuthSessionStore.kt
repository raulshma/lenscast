package com.raulshma.lenscast.streaming
import com.squareup.moshi.JsonClass

import android.content.Context
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.readJsonOrDefault
import com.raulshma.lenscast.core.writeAtomicallyOrWarn
import com.squareup.moshi.Types
import java.io.File

/**
 * One persisted session: the token, its expiry epoch-ms, the role it
 * speaks for (`"admin"` | `"viewer"`), the address it was signed in from,
 * and when. The `t`/`e` field names are the legacy org.json wire names, kept
 * decode-compatible through the App Json migration; `r` postdates them, so
 * its default folds pre-role records (and any malformed value) back to
 * [SessionRole.ADMIN]. `i` postdates those: records written before
 * addresses were kept load with none. `e` is null for a session that never
 * runs out (issue #41), and the wire omits it there — so it must default:
 * every record before it carried a number, and a required field the writer
 * leaves out would fail the whole file on the next start. `c` postdates
 * that again: records without it load as signed in at the epoch, which only
 * matters where it breaks a tie between two sessions that never run out —
 * and none of those predates it.
 */
@JsonClass(generateAdapter = true)
internal class AuthStoredSession(
    val t: String,
    val e: Long? = null,
    val r: String = SessionRole.ADMIN.wireName,
    val i: String = "",
    val c: Long = 0,
)

/**
 * File-backed [WebAuthGate.SessionPersistence]: the session map survives
 * server recreations and process death, so a port/TLS change or an app
 * restart no longer logs every dashboard out. Tokens are secrets — the store
 * lives in app-private filesDir and is written atomically (tmp file +
 * rename), so a crash mid-write never corrupts the map. Serialization goes
 * through the one App Json Moshi instance.
 */
class AuthSessionStore(context: Context) : WebAuthGate.SessionPersistence {

    private val file: File = File(File(context.filesDir, "auth"), "sessions.json")

    private val listAdapter by lazy {
        AppJson.moshi.adapter<List<AuthStoredSession>>(
            Types.newParameterizedType(List::class.java, AuthStoredSession::class.java),
        )
    }

    // Session mutations arrive from Ktor server threads with no shared lock,
    // and the atomic write uses a fixed `.tmp` name — concurrent saves could
    // interleave and corrupt the file. One monitor serializes them.
    @Synchronized
    override fun loadSessions(): Map<String, WebAuthGate.StoredSession> = file.readJsonOrDefault(
        listAdapter,
        emptyList(),
        warn = "Failed to read persisted sessions; starting clean",
    ).associate {
        it.t to WebAuthGate.StoredSession(
            // Absent as well as null reads as a session that never runs out.
            expiresAtMs = it.e,
            // Pre-role records carry no `r` (Moshi fills the "admin" default);
            // an unparseable role folds to admin rather than dropping the session.
            role = SessionRole.fromWireName(it.r) ?: SessionRole.ADMIN,
            remoteIp = it.i,
            createdAtMs = it.c,
        )
    }

    @Synchronized
    override fun saveSessions(sessions: Map<String, WebAuthGate.StoredSession>) {
        // Losing the persisted copy only means a re-login after restart.
        val wire = sessions.map {
            AuthStoredSession(
                t = it.key,
                e = it.value.expiresAtMs,
                r = it.value.role.wireName,
                i = it.value.remoteIp,
                c = it.value.createdAtMs,
            )
        }
        file.writeAtomicallyOrWarn(
            listAdapter.toJson(wire),
            warn = "Failed to persist sessions",
        )
    }
}
