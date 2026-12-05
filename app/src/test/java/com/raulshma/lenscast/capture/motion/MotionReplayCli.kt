package com.raulshma.lenscast.capture.motion

import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.system.exitProcess

/**
 * The motion replay harness's command line. It lives with the tests and runs
 * on their classes, through the Gradle tasks that wrap it:
 *
 * ```
 * ./gradlew :app:replayMotionFixtures                       # every committed fixture against its sidecar
 * ./gradlew :app:replayMotionCapture -PmotionCapture=grab.lcmo [-Psensitivity=0.7]
 * ./gradlew :app:deriveMotionFixture -PmotionCapture=grab.lcmo -Pfixture=night-door.lcmf [-Pfrom=12] [-Pto=25]
 * ./gradlew :app:writeMotionFixtures                        # rewrites the synthetic scenes
 * ```
 *
 * `replay` answers what the detector would have reported for a capture or a
 * fixture; `derive` cuts a device capture down to the grids of a stretch of
 * it — the file a fixture is committed as — and prints what the detector
 * makes of the stretch, as a first draft of its sidecar.
 */
fun main(args: Array<String>) {
    try {
        when (args.firstOrNull()) {
            "replay" -> replay(File(args.argument(1, "a capture or fixture file")), args.sensitivity(2))
            "fixtures" -> fixtures(args)
            "derive" -> derive(args)
            "write-synthetic" -> writeSynthetic(File(args.argument(1, "the directory to write into")))
            else -> usage()
        }
    } catch (e: Exception) {
        // A bad file or a wrong argument is a message, not a stack trace.
        System.err.println("error: ${e.message}")
        exitProcess(1)
    }
}

private fun Array<String>.argument(index: Int, what: String): String =
    getOrNull(index) ?: throw IllegalArgumentException("expected $what as argument ${index + 1}")

private fun Array<String>.sensitivity(index: Int): Float? =
    getOrNull(index)?.let { parsed -> parsed.toFloatOrNull() ?: throw IllegalArgumentException("no sensitivity: \"$parsed\"") }

private fun Array<String>.option(name: String): String? {
    val index = indexOf("--$name")
    return if (index == -1) null else getOrNull(index + 1) ?: throw IllegalArgumentException("--$name wants a value")
}

private fun replay(file: File, sensitivity: Float?) {
    report(MotionReplay.replay(MotionCaptureSource.of(file), sensitivity ?: MotionDetectorPolicy.DEFAULT_SENSITIVITY)).forEach(::println)
}

private fun report(result: MotionReplay.Result): List<String> = buildList {
    add("${result.name}: ${result.samples} samples over ${result.seconds.fmt()} s, ${result.grid}, sensitivity ${result.sensitivity}")
    add("  re-baselines: ${result.rebaselines}")
    add("  episodes: ${result.episodes.size}")
    result.episodes.forEachIndexed { index, episode ->
        add("    ${index + 1}. ${episode.startSec.fmt()} s → ${episode.endSec?.fmt() ?: "the end"} (${episode.seconds.fmt()} s), peak ${episode.peakDelta.roundToInt()}, zones ${episode.zones}")
    }
    if (result.recordedStartsSec.isNotEmpty()) {
        add("  opened by the phone while recording: ${result.recordedStartsSec.joinToString { "${it.fmt()} s" }}")
    }
    if (result.truncated) add("  the file is cut short; only its whole samples were replayed")
}

private fun fixtures(args: Array<String>) {
    val directory = File(args.argument(1, "the fixtures' directory"))
    val withReport = "--report" in args
    var failed = 0
    for ((capture, expectation) in MotionFixtures.load(directory)) {
        val result = MotionReplay.replay(capture, expectation.sensitivity, expectation.zones)
        val failures = MotionFixtures.verify(capture, expectation)
        if (withReport) report(result).forEach(::println)
        println("${if (failures.isEmpty()) "PASS" else "FAIL"}  ${expectation.name}")
        failures.forEach { println("      $it") }
        if (withReport) println()
        if (failures.isNotEmpty()) failed++
    }
    println(if (failed == 0) "every fixture met its sidecar" else "$failed fixture(s) did not meet their sidecar")
    if (failed != 0) exitProcess(1)
}

private fun derive(args: Array<String>) {
    val capture = File(args.argument(1, "the capture to cut"))
    val fixture = File(args.argument(2, "the fixture to write"))
    val from = args.option("from")?.toDouble() ?: 0.0
    val to = args.option("to")?.toDouble() ?: Double.POSITIVE_INFINITY
    require(from < to) { "--from must come before --to" }

    val samples = MotionFixtures.read(MotionCaptureSource.of(capture))
    val first = samples.firstOrNull() ?: throw IllegalArgumentException("${capture.name} holds no samples")
    val kept = samples.filter { (it.timestampMs - first.timestampMs) / 1_000.0 in from..to }.map(MotionFixtures::stripped)
    fixture.parentFile.mkdirs()
    fixture.writeBytes(MotionFixtures.encode(kept))

    val result = MotionReplay.replay(MotionCaptureSource.of(fixture))
    println("wrote ${fixture.name}: ${kept.size} of ${samples.size} samples, ${result.seconds.fmt()} s, ${result.grid}, ${fixture.length() / 1024} KB")
    report(result).forEach(::println)
    println()
    println("A first draft of its sidecar — the scene, the light, and what the detector SHOULD make of it are yours to write:")
    println(
        MotionFixtures.toJson(
            MotionExpectation(
                name = fixture.nameWithoutExtension,
                scene = "…",
                light = "…",
                episodes = result.episodes.size,
                note = "Cut from ${capture.name}, ${from.fmt()} s to ${(from + result.seconds).fmt()} s.",
            ),
        ),
    )
}

private fun writeSynthetic(directory: File) {
    SyntheticMotionScenes.writeAll(directory)
    for (scene in SyntheticMotionScenes.ALL) {
        val capture = File(directory, scene.expectation.name + "." + MotionCaptureFile.FIXTURE_EXTENSION)
        println("${capture.name}: ${capture.length() / 1024} KB")
    }
}

private fun usage() {
    println(
        """
        |usage:
        |  replay <capture.lcmo | fixture.lcmf> [sensitivity]
        |  fixtures <directory> [--report]
        |  derive <capture.lcmo> <fixture.lcmf> [--from SEC] [--to SEC]
        |  write-synthetic <directory>
        """.trimMargin(),
    )
}

private fun Double.fmt() = String.format(Locale.US, "%.2f", this)
