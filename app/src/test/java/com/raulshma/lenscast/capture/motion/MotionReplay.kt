package com.raulshma.lenscast.capture.motion

import com.raulshma.lenscast.camera.model.MotionZone
import com.raulshma.lenscast.camera.model.ZonePoint
import com.raulshma.lenscast.camera.model.ZonePolygon
import com.raulshma.lenscast.camera.model.ZoneRect
import com.raulshma.lenscast.core.AppJson
import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.Types
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.JarURLConnection
import java.util.Locale
import java.util.zip.GZIPOutputStream
import kotlin.math.roundToInt

/**
 * A capture or fixture to read, opened afresh each time it is read: a file,
 * or a resource on the test classpath — which is a jar under Gradle, so
 * nothing here holds a stream or a path.
 */
class MotionCaptureSource(val name: String, val open: () -> InputStream) {
    companion object {
        fun of(file: File) = MotionCaptureSource(file.name) { file.inputStream() }
    }
}

/**
 * Runs a motion-capture file through the detector the phone runs — every
 * sample's grid into a fresh [MotionGridPipeline], on the sample's own clock —
 * and reads off what it would have reported. Pure JVM, so the tuning loop is
 * edit a constant in [MotionDetectorPolicy], replay the fixtures, read the
 * failures.
 *
 * A sample that carries its raw Y plane is re-sampled on the way and must
 * give back the grid the phone recorded over it: a capture written wrong
 * never passes for a quiet scene.
 */
object MotionReplay {

    /** One episode the replay opened, timed from the first sample. */
    class Episode(
        val startSec: Double,
        /** Null when the episode was still open at the last sample. */
        val endSec: Double?,
        /** The strongest changed cell's distance from the scene, in luma, on the sample that opened it. */
        val peakDelta: Float,
        val zones: List<String>,
    ) {
        /** To its end, or to the last sample while it is still open. */
        val seconds: Double get() = (endSec ?: startSec) - startSec
    }

    class Result(
        val name: String,
        val sensitivity: Float,
        val samples: Int,
        /** From the first sample to the last. */
        val seconds: Double,
        val grid: String,
        /** The file ends inside a sample; only its whole samples were replayed. */
        val truncated: Boolean,
        /** Samples after the first on which the detector re-baselined both backgrounds. */
        val rebaselines: Int,
        val episodes: List<Episode>,
        /** Where the phone's own detector opened episodes while it recorded, for raw captures. */
        val recordedStartsSec: List<Double>,
    )

    private class Open(val startMs: Long, val peakDelta: Float, val zones: List<String>, var endMs: Long? = null)

    fun replay(
        source: MotionCaptureSource,
        sensitivity: Float = MotionDetectorPolicy.DEFAULT_SENSITIVITY,
        zones: List<MotionZone> = emptyList(),
    ): Result {
        val pipeline = MotionGridPipeline()
        pipeline.setSensitivity(sensitivity)
        pipeline.setZones(zones)
        var first = Long.MIN_VALUE
        var last = 0L
        var samples = 0
        var rebaselines = 0
        var grid = "-"
        var open: Open? = null
        val episodes = ArrayList<Open>()
        val recordedStarts = ArrayList<Long>()
        var truncated = false

        fun sec(ms: Long) = (ms - first) / 1_000.0

        MotionCaptureFile.Reader(source.open()).use { reader ->
            while (true) {
                val sample = reader.next() ?: run {
                    truncated = reader.truncated
                    break
                }
                if (first == Long.MIN_VALUE) {
                    first = sample.timestampMs
                    grid = "${sample.grid.cols}×${sample.grid.rows}"
                }
                last = sample.timestampMs
                sample.rawPlane?.let { verifyPlane(sample, samples) }
                val verdict = pipeline.process(sample.grid, sample.timestampMs)
                samples++
                if (samples > 1 && verdict.rebaselined) rebaselines++
                if (sample.started) recordedStarts.add(sample.timestampMs)
                if (verdict.started) {
                    open = Open(sample.timestampMs, verdict.peakDelta, verdict.zones)
                    episodes.add(open!!)
                }
                if (verdict.ended) open?.endMs = sample.timestampMs
            }
        }
        return Result(
            name = source.name,
            sensitivity = sensitivity,
            samples = samples,
            seconds = if (samples == 0) 0.0 else sec(last),
            grid = grid,
            truncated = truncated,
            rebaselines = rebaselines,
            episodes = episodes.map { Episode(sec(it.startMs), it.endMs?.let(::sec), it.peakDelta, it.zones) },
            recordedStartsSec = recordedStarts.map(::sec),
        )
    }

    private fun verifyPlane(sample: MotionCaptureSample, index: Int) {
        val resampled = LumaGridSampler.sample(sample.rawPlane!!, sample.sensorWidth, sample.sensorHeight, sample.rotation)
        val same = resampled.cols == sample.grid.cols && resampled.rows == sample.grid.rows &&
            resampled.cells.indices.none { resampled.cells[it].roundToInt() != sample.grid.cells[it].toInt() }
        check(same) {
            "Sample $index's raw plane does not sample back to the grid recorded over it " +
                "(${sample.sensorWidth}×${sample.sensorHeight} turned ${sample.rotation}°)"
        }
    }
}

/**
 * What the detector must make of one capture. A fixture is committed as a
 * grid-only capture (`<name>.lcmf`) beside this sidecar (`<name>.json`), and
 * its expectations describe the scene, never the phone or the detector's
 * numbers of the day: "a person crosses a sunlit room" opens one episode
 * within two seconds; "a lamp is switched on" opens none. Every count is
 * exact, so an improvement that changes a result must be acknowledged here.
 */
data class MotionExpectation(
    val name: String,
    /** What the clip shows. */
    val scene: String,
    /** The light the clip was shot in: daylight, night under IR, a lit room. */
    val light: String,
    /** The slider position the expectations hold at. */
    val sensitivity: Float = MotionDetectorPolicy.DEFAULT_SENSITIVITY,
    /** The zones drawn over the picture; none watches the whole frame. */
    val zones: List<MotionZone> = emptyList(),
    /** Exactly this many episodes must open. */
    val episodes: Int? = null,
    /** The first episode must open no later than this, in seconds from the first sample. */
    val detectWithinSec: Double? = null,
    /** No episode may last longer than this. */
    val maxEpisodeSec: Double? = null,
    /** No episode may open at or after this: the scene is still from there on. */
    val quietFromSec: Double? = null,
    val rebaselinesMin: Int? = null,
    val rebaselinesMax: Int? = null,
    /** The same grids must open nothing at each of these other slider positions. */
    val neverDetectAt: List<Float> = emptyList(),
    /** For the reader: what the fixture documents. */
    val note: String? = null,
)

object MotionFixtures {

    /** The directory under the test resources where the committed fixtures live. */
    const val DIRECTORY = "motion"

    /** A synthetic fixture, through which the classpath's fixtures are found. */
    private const val ANCHOR = "headlight-flash"

    private val adapter: JsonAdapter<Map<String, Any?>> =
        AppJson.moshi.adapter(Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java))

    /** Every committed fixture in [directory], by name, each with the sidecar it must answer to. */
    fun load(directory: File): List<Pair<MotionCaptureSource, MotionExpectation>> {
        check(directory.isDirectory) { "$directory is no directory" }
        return paired(
            entries = directory.listFiles()!!.map { "$DIRECTORY/${it.name}" },
            open = { path -> File(directory, path.substringAfterLast('/')).inputStream() },
            where = directory.name,
        )
    }

    /**
     * Every committed fixture on the test classpath. Gradle packs the test
     * resources into a jar, where a directory cannot be listed — so one
     * fixture known to be there leads to the jar, and its entries are the
     * listing. Under an IDE the same resources are a directory.
     */
    fun onClasspath(): List<Pair<MotionCaptureSource, MotionExpectation>> {
        val loader = checkNotNull(javaClass.classLoader)
        val anchor = checkNotNull(loader.getResource("$DIRECTORY/$ANCHOR.${MotionCaptureFile.FIXTURE_EXTENSION}")) {
            "no \"$DIRECTORY\" resources on the test classpath"
        }
        val (entries, open) = when (anchor.protocol) {
            "file" -> {
                val directory = File(anchor.toURI()).parentFile
                directory.listFiles()!!.map { "$DIRECTORY/${it.name}" } to
                    { path: String -> File(directory, path.substringAfterLast('/')).inputStream() }
            }
            "jar" -> {
                val connection = anchor.openConnection() as JarURLConnection
                connection.useCaches = false
                connection.jarFile.use { jar -> jar.entries().asSequence().map { it.name }.toList() } to
                    { path: String -> checkNotNull(loader.getResourceAsStream(path)) { "$path vanished from the classpath" } }
            }
            else -> error("the fixtures are a ${anchor.protocol}: URL on the classpath, which cannot be listed")
        }
        return paired(entries, open, where = "the classpath")
    }

    private fun paired(
        entries: List<String>,
        open: (path: String) -> InputStream,
        where: String,
    ): List<Pair<MotionCaptureSource, MotionExpectation>> {
        val captures = entries.filter { it.startsWith("$DIRECTORY/") && it.endsWith(".${MotionCaptureFile.FIXTURE_EXTENSION}") }
        val sidecars = entries.filter { it.startsWith("$DIRECTORY/") && it.endsWith(".json") }
        val orphans = sidecars.filter { sidecar -> captures.none { sidecarOf(it) == sidecar } }
        check(orphans.isEmpty()) { "Sidecars without a capture on $where: ${orphans.joinToString { it.substringAfterLast('/') }}" }
        return captures.sorted().map { path ->
            val sidecar = sidecarOf(path)
            check(sidecar in sidecars) { "${path.substringAfterLast('/')} on $where has no sidecar" }
            val expectation = parse(open(sidecar).bufferedReader().use { it.readText() })
            MotionCaptureSource(path.substringAfterLast('/')) { open(path) } to expectation
        }
    }

    private fun sidecarOf(capture: String) = capture.removeSuffix(".${MotionCaptureFile.FIXTURE_EXTENSION}") + ".json"

    fun parse(json: String): MotionExpectation {
        val map = adapter.fromJson(json) ?: error("an empty fixture sidecar")
        val unknown = map.keys - KNOWN_KEYS
        check(unknown.isEmpty()) { "Unknown sidecar keys: ${unknown.joinToString()}" }
        fun text(key: String) = map[key] as? String ?: error("the sidecar has no \"$key\"")
        return MotionExpectation(
            name = text("name"),
            scene = text("scene"),
            light = text("light"),
            sensitivity = map.double("sensitivity")?.toFloat() ?: MotionDetectorPolicy.DEFAULT_SENSITIVITY,
            zones = (map["zones"] as? List<*>).orEmpty().map { entry ->
                val zone = entry as Map<*, *>
                val label = zone["label"] as? String ?: ""
                // Sub-region rings (issue #36) when the sidecar draws them;
                // the legacy x/y/width/height rectangle otherwise.
                val rings = (zone["polygons"] as? List<*>).orEmpty()
                if (rings.isNotEmpty()) {
                    MotionZone(
                        label = label,
                        polygons = rings.map { ringEntry ->
                            val ring = ringEntry as Map<*, *>
                            val pts = (ring["points"] as? List<*>).orEmpty()
                            ZonePolygon(
                                id = ring["id"] as? String ?: java.util.UUID.randomUUID().toString(),
                                points = pts.map { pt ->
                                    val p = pt as Map<*, *>
                                    ZonePoint(
                                        x = (p["x"] as Number).toFloat(),
                                        y = (p["y"] as Number).toFloat(),
                                    )
                                },
                            )
                        },
                    )
                } else {
                    MotionZone(
                        label = label,
                        x = (zone["x"] as Number).toFloat(),
                        y = (zone["y"] as Number).toFloat(),
                        width = (zone["width"] as Number).toFloat(),
                        height = (zone["height"] as Number).toFloat(),
                    )
                }
            },
            episodes = map.int("episodes"),
            detectWithinSec = map.double("detectWithinSec"),
            maxEpisodeSec = map.double("maxEpisodeSec"),
            quietFromSec = map.double("quietFromSec"),
            rebaselinesMin = map.int("rebaselinesMin"),
            rebaselinesMax = map.int("rebaselinesMax"),
            neverDetectAt = (map["neverDetectAt"] as? List<*>).orEmpty().map { (it as Number).toFloat() },
            note = map["note"] as? String,
        )
    }

    fun sidecarFile(capture: File): File = File(capture.parentFile, capture.nameWithoutExtension + ".json")

    /** The sidecar of [expectation], as [SyntheticMotionScenes] writes it and the committed files carry it. */
    fun toJson(expectation: MotionExpectation): String {
        val document = linkedMapOf<String, Any?>(
            "name" to expectation.name,
            "scene" to expectation.scene,
            "light" to expectation.light,
            "sensitivity" to expectation.sensitivity,
            "zones" to expectation.zones.map { zone ->
                // A single rectangle sub-region keeps the legacy rectangle
                // shape the committed sidecars carry; anything else (a
                // multi-area zone or a non-rect ring) writes its rings.
                val single = zone.polygons.singleOrNull()
                val isLegacyRect = single != null && single.points.size == 4 &&
                    single.bbox() == ZoneRect(zone.x, zone.y, zone.width, zone.height)
                if (isLegacyRect) {
                    mapOf("label" to zone.label, "x" to zone.x, "y" to zone.y, "width" to zone.width, "height" to zone.height)
                } else {
                    mapOf(
                        "label" to zone.label,
                        "polygons" to zone.polygons.map { polygon ->
                            mapOf(
                                "id" to polygon.id,
                                "points" to polygon.points.map { mapOf("x" to it.x, "y" to it.y) },
                            )
                        },
                    )
                }
            },
            "episodes" to expectation.episodes,
            "detectWithinSec" to expectation.detectWithinSec,
            "maxEpisodeSec" to expectation.maxEpisodeSec,
            "quietFromSec" to expectation.quietFromSec,
            "rebaselinesMin" to expectation.rebaselinesMin,
            "rebaselinesMax" to expectation.rebaselinesMax,
            "neverDetectAt" to expectation.neverDetectAt,
            "note" to expectation.note,
        ).filterValues { it != null && it != emptyList<Any>() }
        return adapter.indent("  ").toJson(document)
    }

    /**
     * Replays [source] as [expectation] demands — at its slider position and
     * zones, then at every [MotionExpectation.neverDetectAt] — and answers
     * each way the detector fell short; empty when it held.
     */
    fun verify(source: MotionCaptureSource, expectation: MotionExpectation): List<String> {
        val failures = ArrayList<String>()
        fun fail(what: String) = failures.add("${expectation.name}: $what")

        val result = MotionReplay.replay(source, expectation.sensitivity, expectation.zones)
        if (result.truncated) fail("the file is cut short")
        if (result.samples == 0) fail("the file holds no samples")
        expectation.episodes?.let { want ->
            if (result.episodes.size != want) fail("${result.episodes.size} episode(s) opened where $want were expected — ${result.episodes.describe()}")
        }
        expectation.detectWithinSec?.let { limit ->
            val first = result.episodes.firstOrNull()
            when {
                first == null -> fail("nothing opened within $limit s")
                first.startSec > limit -> fail("the first episode opened at ${first.startSec.fmt()} s, past $limit s")
            }
        }
        expectation.maxEpisodeSec?.let { limit ->
            for (episode in result.episodes) {
                if (episode.seconds > limit) fail("the episode from ${episode.startSec.fmt()} s lasted ${episode.seconds.fmt()} s, past $limit s")
            }
        }
        expectation.quietFromSec?.let { from ->
            for (episode in result.episodes) {
                if (episode.startSec >= from) fail("an episode opened at ${episode.startSec.fmt()} s; the scene is still from $from s")
            }
        }
        expectation.rebaselinesMin?.let { min -> if (result.rebaselines < min) fail("${result.rebaselines} re-baselines where at least $min were expected") }
        expectation.rebaselinesMax?.let { max -> if (result.rebaselines > max) fail("${result.rebaselines} re-baselines where at most $max were expected") }
        for (sensitivity in expectation.neverDetectAt) {
            val other = MotionReplay.replay(source, sensitivity, expectation.zones)
            if (other.episodes.isNotEmpty()) fail("sensitivity $sensitivity opened ${other.episodes.describe()} where nothing was expected")
        }
        return failures
    }

    /** [samples] as a grid-only capture file, deflated: the committed fixture bytes. */
    fun encode(samples: List<MotionCaptureSample>): ByteArray {
        val bytes = ByteArrayOutputStream()
        MotionCaptureFile.Writer(GZIPOutputStream(bytes), 0L).use { writer -> samples.forEach(writer::write) }
        return bytes.toByteArray()
    }

    /** Every sample of a capture or fixture file, gzipped or not. */
    fun read(source: MotionCaptureSource): List<MotionCaptureSample> =
        MotionCaptureFile.Reader(source.open()).use { reader -> generateSequence { reader.next() }.toList() }

    /** The same sample without its raw plane: what a device capture keeps as a fixture. */
    fun stripped(sample: MotionCaptureSample) = MotionCaptureSample(
        timestampMs = sample.timestampMs,
        sensorWidth = sample.sensorWidth,
        sensorHeight = sample.sensorHeight,
        rotation = sample.rotation,
        grid = sample.grid,
        rawPlane = null,
        rebaselined = sample.rebaselined,
        started = sample.started,
        peakDelta = sample.peakDelta,
    )

    /** A file's grids as the file stores them: integers, in file order. */
    fun grids(source: MotionCaptureSource): List<IntArray> =
        read(source).map { sample -> IntArray(sample.grid.size) { sample.grid.cells[it].roundToInt() } }

    private fun Map<String, Any?>.double(key: String) = this[key]?.let { (it as Number).toDouble() }
    private fun Map<String, Any?>.int(key: String) = this[key]?.let { (it as Number).toInt() }

    private val KNOWN_KEYS = setOf(
        "name", "scene", "light", "sensitivity", "zones", "episodes", "detectWithinSec", "maxEpisodeSec", "quietFromSec",
        "rebaselinesMin", "rebaselinesMax", "neverDetectAt", "note",
    )

    private fun Double.fmt() = String.format(Locale.US, "%.2f", this)

    private fun List<MotionReplay.Episode>.describe(): String =
        if (isEmpty()) "none" else joinToString { "${it.startSec.fmt()} s → ${it.endSec?.fmt() ?: "the end"}" }
}
