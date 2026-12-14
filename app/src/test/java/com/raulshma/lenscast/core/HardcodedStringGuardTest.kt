package com.raulshma.lenscast.core

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Hardcoded-string guard: user-visible Android text (Compose UI, system
 * notifications, the home widget, manifest labels) resolves from
 * `res/values*` resources in all six locales — a literal at one of these
 * sinks ships English on every non-English device. This scan is the
 * tripwire for the sink shapes below; catalog-fed values (descriptor
 * titles, ViewModel message tokens) resolve at the sink, so they never
 * match. Scope is deliberately the literal-at-sink patterns:
 *
 *  - `Text("...")` and multiline `Text(` + literal next line
 *  - `text = "..."` / `contentDescription = "..."` parameters
 *    (interpolation-first templates like `"$seconds"` are numeric/data
 *    formatting, not prose, and pass; raw `"""` strings are JSON/data
 *    bodies — OkHttp's `ResponseBody.Text("""…""")` — never Compose copy)
 *  - `text = if (...) "..."` ternaries
 *  - notification `setContentTitle("...")` / `setContentText("...")`
 *  - `createChannel(..., "Name")` / `NotificationChannel(..., "Name")`
 *  - literal `android:label` in the manifests
 *
 * Animation `label = "..."` params and API/wire strings (error bodies,
 * SDP labels, example hints) are not user-visible Android chrome and stay
 * out of scope. Wear sources scan too — the watch shipped English-only
 * literals (and no locale catalogs) until the i18n audit localized both.
 */
class HardcodedStringGuardTest {

    private val literalAtSink = listOf(
        Regex("""\bText\(\s*""""),
        Regex("""\b(?:text|contentDescription)\s*=\s*"(?!\$)"""),
        Regex("""\btext\s*=\s*if\s*\([^)]*\)\s*"(?!\$)"""),
        Regex("""\.setContent(?:Title|Text)\(\s*""""),
        Regex("""\bcreateChannel\([^)]*,\s*""""),
        Regex("""\bNotificationChannel\([^,]*,\s*""""),
    )

    private fun sourceRoots(): Pair<File, File> {
        // Unit tests run from the app module dir or the repo root depending
        // on invocation (see ContractFixtures) — accept both layouts.
        val appFromModule = File("src/main/java")
        val appFromRoot = File("app/src/main/java")
        val wearFromModule = File("../wear/src/main/java")
        val wearFromRoot = File("wear/src/main/java")
        val app = when {
            appFromModule.isDirectory -> appFromModule
            appFromRoot.isDirectory -> appFromRoot
            else -> fail("app source tree not found from ${File("").absolutePath}").let { appFromModule }
        }
        val wear = when {
            wearFromModule.isDirectory -> wearFromModule
            wearFromRoot.isDirectory -> wearFromRoot
            else -> fail("wear source tree not found from ${File("").absolutePath}").let { wearFromModule }
        }
        return app to wear
    }

    private fun kotlinFiles(root: File): List<File> =
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    @Test
    fun `no literal user-visible strings at android UI sinks`() {
        val (appRoot, wearRoot) = sourceRoots()
        val offenders = mutableListOf<String>()
        for (file in kotlinFiles(appRoot) + kotlinFiles(wearRoot)) {
            val lines = file.readLines()
            lines.forEachIndexed { index, raw ->
                val trimmed = raw.trimStart()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                if (raw.contains("\"\"\"")) return@forEachIndexed
                if (literalAtSink.any { it.containsMatchIn(raw) }) {
                    offenders += "${file.path}:${index + 1}: ${trimmed.take(140)}"
                    return@forEachIndexed
                }
                // Multiline Text( with the literal on the next line.
                if (Regex("""\bText\(\s*$""").containsMatchIn(raw)) {
                    val next = lines.getOrNull(index + 1)?.trimStart().orEmpty()
                    if (next.startsWith("\"") && !next.startsWith("\"$") && !next.startsWith("\"\"\"")) {
                        offenders += "${file.path}:${index + 2}: ${next.take(140)}"
                    }
                }
            }
        }
        assertTrue(offenders.joinToString("\n"), offenders.isEmpty())
    }

    @Test
    fun `manifest labels are resources`() {
        val (appRoot, wearRoot) = sourceRoots()
        val manifests = listOf(
            appRoot.parentFile.resolve("AndroidManifest.xml"),
            wearRoot.parentFile.resolve("AndroidManifest.xml"),
        )
        val literalLabel = Regex("""android:label="(?!\@string)[^"]+"""")
        val offenders = manifests.filter { it.isFile }.flatMap { manifest ->
            manifest.readLines().mapIndexedNotNull { index, line ->
                if (literalLabel.containsMatchIn(line)) "${manifest.path}:${index + 1}: ${line.trim()}" else null
            }
        }
        assertTrue(offenders.joinToString("\n"), offenders.isEmpty())
    }
}
