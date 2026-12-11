package com.raulshma.lenscast.streaming

import android.content.Context
import android.content.ContextWrapper
import org.junit.rules.TemporaryFolder
import org.robolectric.RuntimeEnvironment
import java.io.File

/**
 * The shared temp-filesDir harness for the real [AuthSessionStore] suites:
 * Robolectric's application wrapped only to point `filesDir` at a
 * [TemporaryFolder] root, plus the production `auth/sessions.json` path
 * under it. Everything past `filesDir` is production — the real store, the
 * atomic write, and the Moshi decode.
 */
internal fun authContextIn(tmp: TemporaryFolder): Context =
    object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getFilesDir(): File = tmp.root
    }

internal fun authStoreIn(tmp: TemporaryFolder): AuthSessionStore = AuthSessionStore(authContextIn(tmp))

internal fun authSessionsFileIn(tmp: TemporaryFolder): File = File(File(tmp.root, "auth"), "sessions.json")
