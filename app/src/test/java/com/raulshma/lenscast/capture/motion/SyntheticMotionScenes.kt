package com.raulshma.lenscast.capture.motion

import com.raulshma.lenscast.camera.model.MotionZone
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Scenes no phone has filmed: each paints a 160×90 luma grid for every
 * 100 ms of a clip, and says what the detector must make of it. They are
 * written once into committed fixtures (`:app:writeMotionFixtures`), and the
 * harness replays the files, never these recipes — a change to a recipe is a
 * change to a committed file.
 *
 * Every picture is built from luma alone, at the grid's own resolution, so
 * it carries none of what makes real footage hard: sensor noise, compression,
 * a moving camera's sub-pixel shake, light flicker. Those come from device
 * captures (`:app:deriveMotionFixture`); what these pin is the arithmetic —
 * how backgrounds follow a scene, what a median shift forgives, how big a
 * change has to be, and what the first stage admits that the ML gate exists
 * to drop.
 */
object SyntheticMotionScenes {

    const val COLS = 160
    const val ROWS = 90

    /** The phone's analysis frame and clock: 1280×720, a sample every 100 ms. */
    const val SENSOR_WIDTH = 1280
    const val SENSOR_HEIGHT = 720
    const val STEP_MS = MotionDetectorPolicy.SAMPLE_INTERVAL_MS

    class Scene(
        val expectation: MotionExpectation,
        /** The clip's length, in whole seconds. */
        val seconds: Int,
        /** Paints the whole picture at [t] seconds from the clip's start, into the grid's cells. */
        val frame: (t: Double, grid: LumaGrid) -> Unit,
    )

    val ALL: List<Scene> = listOf(
        dayWalker(),
        walkerPauses(),
        outsideZones(),
        nightSmallWalker(),
        brightnessStep(),
        cloudPass(),
        headlightFlash(),
        lampOn(),
        cameraBump(),
        cameraNudge(),
    )

    /** The clip of [scene], sample by sample, rounded the way the file stores it. */
    fun samples(scene: Scene): List<MotionCaptureSample> {
        val painted = LumaGrid(COLS, ROWS)
        return (0 until scene.seconds * SAMPLES_PER_SECOND).map { index ->
            scene.frame(index * STEP_MS / 1_000.0, painted)
            MotionCaptureSample(
                timestampMs = index * STEP_MS,
                sensorWidth = SENSOR_WIDTH,
                sensorHeight = SENSOR_HEIGHT,
                rotation = 0,
                grid = LumaGrid(COLS, ROWS).also { grid ->
                    for (i in grid.cells.indices) grid.cells[i] = painted.cells[i].roundToInt().toFloat()
                },
                rawPlane = null,
            )
        }
    }

    /** Writes every scene as a fixture and its sidecar into [directory], over what is there. */
    fun writeAll(directory: File) {
        check(directory.isDirectory || directory.mkdirs()) { "$directory is no directory to write fixtures into" }
        for (scene in ALL) {
            val capture = File(directory, scene.expectation.name + "." + MotionCaptureFile.FIXTURE_EXTENSION)
            capture.writeBytes(MotionFixtures.encode(samples(scene)))
            MotionFixtures.sidecarFile(capture).writeText(MotionFixtures.toJson(scene.expectation) + "\n")
        }
    }

    private const val SAMPLES_PER_SECOND = (1_000 / STEP_MS).toInt()

    // ── The scenes ──

    /** The baseline: a person, in full view, crossing once. */
    private fun dayWalker() = Scene(
        expectation = MotionExpectation(
            name = "day-walker",
            scene = "A person walks across a sunlit room, left to right, and out of the picture.",
            light = "daylight",
            episodes = 1,
            detectWithinSec = 2.0,
            maxEpisodeSec = 7.5,
            quietFromSec = 8.0,
        ),
        seconds = 9,
    ) { t, grid ->
        room(grid)
        if (t >= 0.3) grid.person(x = -12f + WALK_SPEED * (t - 0.3).toFloat())
    }

    /**
     * The first stage reports motion, not presence: once someone stands
     * still the fast background learns them, the episode ends, and the first
     * step onwards opens a new one. The session layer above is what joins
     * these into one alert.
     */
    private fun walkerPauses() = Scene(
        expectation = MotionExpectation(
            name = "walker-pauses",
            scene = "A person walks in, stands still for six seconds in front of the window, and walks on out of the picture.",
            light = "daylight",
            episodes = 2,
            detectWithinSec = 2.0,
            quietFromSec = 14.5,
            note = "Two episodes, not one: a person who stands still is learned by the fast background — " +
                "against the bright window that takes five seconds — and reported afresh when they move again. " +
                "One alert for the visit is the session layer's job.",
        ),
        seconds = 15,
    ) { t, grid ->
        room(grid)
        val x = when {
            t < 0.3 -> -12f
            t < 2.3 -> -12f + WALK_SPEED * (t - 0.3).toFloat()
            t < 8.3 -> -12f + WALK_SPEED * 2f
            else -> -12f + WALK_SPEED * 2f + WALK_SPEED * (t - 8.3).toFloat()
        }
        grid.person(x)
    }

    /** Zones are a mask on the picture: motion where no zone watches is no motion. */
    private fun outsideZones() = Scene(
        expectation = MotionExpectation(
            name = "outside-zones",
            scene = "A person walks across the left half of a sunlit room; the only zone watches the right half.",
            light = "daylight",
            zones = listOf(MotionZone(label = "walkway", x = 0.5f, y = 0f, width = 0.5f, height = 1f)),
            episodes = 0,
            note = "The same walk opens one episode with no zone drawn.",
        ),
        seconds = 5,
    ) { t, grid ->
        room(grid)
        if (t in 0.3..3.3) grid.person(x = -12f + WALK_SPEED * (t - 0.3).toFloat())
    }

    /** What the slider's quiet end is for: something small, a long way off. */
    private fun nightSmallWalker() = Scene(
        expectation = MotionExpectation(
            name = "night-small-walker",
            scene = "A small animal crosses an IR-lit yard, left to right, far from the camera.",
            light = "night, IR",
            episodes = 1,
            detectWithinSec = 3.0,
            maxEpisodeSec = 21.0,
            quietFromSec = 22.0,
            neverDetectAt = listOf(0.2f),
            note = "Fourteen to sixteen changed cells a sample: seen at the default, under the 38 cells " +
                "sensitivity 0.2 asks for.",
        ),
        seconds = 23,
    ) { t, grid ->
        fill(grid, 80f)
        if (t >= 1.0) grid.block(x = -4f + 8f * (t - 1.0).toFloat(), top = 40, width = 4, height = 4, luma = 30f)
    }

    /** The whole frame brightens at once: a light, a day's change, auto-exposure. */
    private fun brightnessStep() = Scene(
        expectation = MotionExpectation(
            name = "brightness-step",
            scene = "A lit room brightens by a step at two seconds, as when the exposure settles.",
            light = "lit room",
            episodes = 0,
            rebaselinesMin = 0,
            rebaselinesMax = 0,
            note = "A frame-wide shift is the median's to remove: no cell is changed, no background is reset.",
        ),
        seconds = 5,
    ) { t, grid ->
        room(grid)
        if (t >= 2.0) for (i in grid.cells.indices) grid.cells[i] += 40f
    }

    /** A cloud dims the whole picture gently. */
    private fun cloudPass() = Scene(
        expectation = MotionExpectation(
            name = "cloud-pass",
            scene = "A cloud takes a tenth of the light off a room over a second and a half.",
            light = "daylight",
            episodes = 0,
            rebaselinesMin = 0,
            rebaselinesMax = 0,
        ),
        seconds = 5,
    ) { t, grid ->
        room(grid)
        val dimmed = ((t - 1.0) / 1.5).coerceIn(0.0, 1.0)
        for (i in grid.cells.indices) grid.cells[i] *= (1.0 - 0.10 * dimmed).toFloat()
    }

    /** Headlights wash across a wall: a gradient that rises and fades in place. */
    private fun headlightFlash() = Scene(
        expectation = MotionExpectation(
            name = "headlight-flash",
            scene = "A car's headlights wash over a dark wall — bright at one edge, fading across — then pass.",
            light = "night",
            episodes = 0,
            rebaselinesMin = 0,
            rebaselinesMax = 0,
            note = "A wash that holds still while it rises is spread over the frame; its spread sets the " +
                "threshold above what any one cell moves.",
        ),
        seconds = 5,
    ) { t, grid ->
        val strength = when (t) {
            in 2.0..2.3 -> (t - 2.0) / 0.3
            in 2.3..2.7 -> 1.0
            in 2.7..3.0 -> (3.0 - t) / 0.3
            else -> 0.0
        }
        for (y in 0 until ROWS) for (x in 0 until COLS) {
            grid.cells[y * COLS + x] = 35f + (strength * (10.0 + 70.0 * (1.0 - x.toDouble() / (COLS - 1)))).toFloat()
        }
    }

    /** A known limit of the first stage: a local light, switched on. */
    private fun lampOn() = Scene(
        expectation = MotionExpectation(
            name = "lamp-on",
            scene = "A lamp is switched on in the corner of a room at two seconds and stays on.",
            light = "lit room",
            episodes = 1,
            detectWithinSec = 3.0,
            maxEpisodeSec = 1.5,
            quietFromSec = 4.0,
            note = "A known limit, pinned as is: the lamp lights more cells than the minimum area, so one " +
                "short episode opens until the fast background catches up. The ML gate is what drops it.",
        ),
        seconds = 6,
    ) { t, grid ->
        room(grid)
        if (t >= 2.0) for (y in 0 until ROWS) for (x in 0 until COLS) {
            grid.cells[y * COLS + x] += lampFallOff(x, y)
        }
    }

    /** The camera is knocked: a detailed picture jumps, and everything changes at once. */
    private fun cameraBump() = Scene(
        expectation = MotionExpectation(
            name = "camera-bump",
            scene = "The camera is knocked on its mount: a detailed picture jumps by a few cells at two seconds.",
            light = "daylight",
            episodes = 0,
            rebaselinesMin = 1,
            rebaselinesMax = 1,
            note = "More than three fifths of the grid changes with it, so both backgrounds re-baseline once.",
        ),
        seconds = 5,
    ) { t, grid ->
        val (dx, dy) = if (t >= 2.0) 5 to 3 else 0 to 0
        for (y in 0 until ROWS) for (x in 0 until COLS) {
            grid.cells[y * COLS + x] = texture(x + dx, y + dy)
        }
    }

    /** The other known limit: a small nudge, where only the edges move. */
    private fun cameraNudge() = Scene(
        expectation = MotionExpectation(
            name = "camera-nudge",
            scene = "The camera is nudged at two seconds: the room's picture slides a few cells and stays there.",
            light = "daylight",
            episodes = 1,
            detectWithinSec = 3.0,
            maxEpisodeSec = 6.0,
            quietFromSec = 8.0,
            note = "A known limit, pinned as is: only the edges change, fewer than re-baselineing needs but " +
                "more than the minimum area, so one episode opens — and the brightest edges stay changed for five " +
                "seconds, until the fast background learns the new view. The ML gate is what drops it.",
        ),
        seconds = 9,
    ) { t, grid ->
        if (t >= 2.0) room(grid, shiftX = 4, shiftY = 2) else room(grid)
    }

    // ── The pictures ──

    private const val WALK_SPEED = 26f

    /**
     * The room the indoor scenes are set in, seen from [shiftX] cells further
     * right and [shiftY] further down: a wall in a soft gradient, a bright
     * window with a frame, a dark door, skirting at the floor.
     */
    private fun room(grid: LumaGrid, shiftX: Int = 0, shiftY: Int = 0) {
        for (y in 0 until ROWS) for (x in 0 until COLS) grid.cells[y * COLS + x] = roomLuma(x + shiftX, y + shiftY)
    }

    private fun roomLuma(x: Int, y: Int): Float = when {
        x in 20..59 && y in 12..41 -> if (x == 20 || x == 40 || x == 59 || y == 12 || y == 27 || y == 41) 60f else 210f
        x in 120..139 && y in 25 until ROWS -> if (x == 120 || x == 139) 40f else 70f
        y in 76..77 -> 50f
        else -> 150f - 60f * y / (ROWS - 1)
    }

    private fun fill(grid: LumaGrid, luma: Float) {
        grid.cells.fill(luma)
    }

    /** A person: a dark block twelve cells wide, thirty-two tall, from row 30 to the floor. */
    private fun LumaGrid.person(x: Float) = block(x, top = 30, width = 12, height = 32, luma = 45f)

    /**
     * Paints a block [width]×[height] cells at [luma], its top-left at column
     * [x] — fractional, so it can move smoothly — and row [top], over the
     * picture: a cell the block only partly covers takes a share of its luma.
     */
    private fun LumaGrid.block(x: Float, top: Int, width: Int, height: Int, luma: Float) {
        val first = max(0, floor(x).toInt())
        val last = min(COLS, ceil(x + width).toInt())
        for (row in top until top + height) {
            for (column in first until last) {
                val covered = min(column + 1f, x + width) - max(column.toFloat(), x)
                if (covered > 0f) {
                    val i = row * COLS + column
                    cells[i] += (luma - cells[i]) * covered
                }
            }
        }
    }

    /** The light a lamp at (120, 15) throws: full at the lamp, gone 180 cells away. */
    private fun lampFallOff(x: Int, y: Int): Float =
        (90.0 * (1.0 - min(1.0, hypot(x - 120.0, y - 15.0) / 180.0)).pow(2)).toFloat()

    /** A detailed picture: five luma levels, scattered so that no two neighbours agree. */
    private fun texture(x: Int, y: Int): Float = (40 + 40 * ((x * 73856093) xor (y * 19349663)).mod(5)).toFloat()
}
