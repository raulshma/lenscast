package com.raulshma.lenscast.capture.motion

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.zip.GZIPInputStream
import kotlin.math.roundToInt

/**
 * The motion-capture file ("LCMO", version 1): what the detector saw, sample
 * by sample — the on-device recording a bug report or a tuning session
 * replays, and the format of the committed fixtures. Big-endian throughout:
 *
 * ```
 * "LCMO"  u8 version=1  i64 startedAtWallMs
 * then, per sample:
 *   i64 timestampMs                 the detector's monotonic clock
 *   u16 sensorWidth  u16 sensorHeight  u8 rotation
 *   u8 cols  u8 rows
 *   u8 flags                        bit 0: the raw Y plane follows
 *                                   bit 1: the detector re-baselined
 *                                   bit 2: the detector opened an episode
 *   u8 peakDelta                    the sample's peak, rounded luma
 *   cols × rows                     the luma grid, rounded
 *   sensorWidth × sensorHeight      the Y plane in sensor orientation, when flagged
 * ```
 *
 * A reader takes the file gzipped or not, so a device capture (`.lcmo`, raw
 * planes) and a committed fixture (`.lcmf`, grids only, deflated) are one
 * format.
 */
object MotionCaptureFile {

    const val MAGIC = "LCMO"
    const val VERSION = 1

    /** A device capture: grids plus the raw Y plane of every sample. */
    const val RAW_EXTENSION = "lcmo"

    /** A fixture: the grids alone, deflated — what the replay harness commits. */
    const val FIXTURE_EXTENSION = "lcmf"

    /** [MotionCaptureSample] flag bits. */
    const val FLAG_RAW_PLANE = 0x01
    const val FLAG_REBASELINED = 0x02
    const val FLAG_STARTED = 0x04

    private const val FILE_HEADER_BYTES = 4 + 1 + 8
    private const val SAMPLE_HEADER_BYTES = 8 + 2 + 2 + 1 + 1 + 1 + 1 + 1

    /** The size on disk of a file of [samples] samples shaped like [sample]. */
    fun sizeOf(sample: MotionCaptureSample, samples: Int): Long =
        FILE_HEADER_BYTES + samples * (SAMPLE_HEADER_BYTES + sample.grid.size.toLong() + sample.planeBytes)

    /** Writes the header on construction; every [write] appends one sample. Not thread-safe. */
    class Writer(out: OutputStream, startedAtWallMs: Long) : Closeable {

        private val data = DataOutputStream(out)

        init {
            data.writeBytes(MAGIC)
            data.writeByte(VERSION)
            data.writeLong(startedAtWallMs)
        }

        fun write(sample: MotionCaptureSample) {
            val planeBytes = sample.sensorWidth * sample.sensorHeight
            require(sample.rawPlane == null || sample.rawPlane.size >= planeBytes) {
                "The raw plane is shorter than ${sample.sensorWidth}×${sample.sensorHeight}"
            }
            data.writeLong(sample.timestampMs)
            data.writeShort(sample.sensorWidth)
            data.writeShort(sample.sensorHeight)
            data.writeByte(sample.rotation)
            data.writeByte(sample.grid.cols)
            data.writeByte(sample.grid.rows)
            data.writeByte(
                (if (sample.rawPlane != null) FLAG_RAW_PLANE else 0) or
                    (if (sample.rebaselined) FLAG_REBASELINED else 0) or
                    (if (sample.started) FLAG_STARTED else 0),
            )
            data.writeByte(sample.peakDelta.roundToInt().coerceIn(0, 255))
            data.write(gridBytes(sample.grid))
            sample.rawPlane?.let { data.write(it, 0, planeBytes) }
        }

        override fun close() = data.close()
    }

    class Reader(stream: InputStream) : Closeable {

        /** The wall clock when the capture started. */
        val startedAtWallMs: Long

        /** True once [next] has met a sample cut short by the end of the file. */
        var truncated = false
            private set

        private val buffered = BufferedInputStream(stream, 64 * 1024)
        private val input: InputStream
        private var exhausted = false

        init {
            // Gzip magic: the fixture on disk is the device file, deflated.
            buffered.mark(2)
            val first = buffered.read()
            val second = buffered.read()
            buffered.reset()
            input = if (first == 0x1F && second == 0x8B) GZIPInputStream(buffered) else buffered
            val magic = ByteArray(FILE_HEADER_BYTES)
            val complete = try {
                readRecord(magic)
            } catch (e: EOFException) {
                false
            }
            if (!complete) throw IOException("Not a motion capture file: it is too short")
            val header = ByteBuffer.wrap(magic)
            val signature = String(magic, 0, 4, Charsets.US_ASCII)
            if (signature != MAGIC) throw IOException("Not a motion capture file: it starts with \"$signature\"")
            val version = header.get(4).toInt() and 0xFF
            if (version != VERSION) throw IOException("Unsupported motion capture version $version (this build reads $VERSION)")
            startedAtWallMs = header.getLong(5)
        }

        /** The next sample, or null at the end of the file. */
        fun next(): MotionCaptureSample? {
            if (exhausted) return null
            val head = ByteArray(SAMPLE_HEADER_BYTES)
            try {
                if (!readRecord(head)) {
                    exhausted = true
                    return null
                }
                val bytes = ByteBuffer.wrap(head)
                val timestampMs = bytes.long
                val sensorWidth = bytes.short.toInt() and 0xFFFF
                val sensorHeight = bytes.short.toInt() and 0xFFFF
                val rotation = bytes.get().toInt() and 0xFF
                val cols = bytes.get().toInt() and 0xFF
                val rows = bytes.get().toInt() and 0xFF
                val flags = bytes.get().toInt() and 0xFF
                val peakDelta = (bytes.get().toInt() and 0xFF).toFloat()
                if (cols == 0 || rows == 0) throw IOException("A sample declares a ${cols}×${rows} grid")
                val gridBytes = ByteArray(cols * rows)
                readRecord(gridBytes)
                val rawPlane = if (flags and FLAG_RAW_PLANE != 0) ByteArray(sensorWidth * sensorHeight).also { readRecord(it) } else null
                return MotionCaptureSample(
                    timestampMs = timestampMs,
                    sensorWidth = sensorWidth,
                    sensorHeight = sensorHeight,
                    rotation = rotation,
                    grid = LumaGrid(cols, rows).also { grid -> for (i in gridBytes.indices) grid.cells[i] = (gridBytes[i].toInt() and 0xFF).toFloat() },
                    rawPlane = rawPlane,
                    rebaselined = flags and FLAG_REBASELINED != 0,
                    started = flags and FLAG_STARTED != 0,
                    peakDelta = peakDelta,
                )
            } catch (e: EOFException) {
                exhausted = true
                truncated = true
                return null
            }
        }

        /**
         * Fills [buffer]. False at a clean end of file; a record that stops
         * part-way throws [EOFException], which [next] reports as truncation.
         */
        private fun readRecord(buffer: ByteArray): Boolean {
            var got = 0
            while (got < buffer.size) {
                val read = input.read(buffer, got, buffer.size - got)
                if (read < 0) {
                    if (got == 0) return false
                    throw EOFException()
                }
                got += read
            }
            return true
        }

        override fun close() = buffered.close()
    }

    private fun gridBytes(grid: LumaGrid): ByteArray =
        ByteArray(grid.size) { grid.cells[it].roundToInt().coerceIn(0, 255).toByte() }
}

/**
 * One recorded sample, owned by whoever holds it: the recorder's copies of a
 * live [MotionCaptureFrame], or a sample read back from a file.
 */
class MotionCaptureSample(
    val timestampMs: Long,
    val sensorWidth: Int,
    val sensorHeight: Int,
    /** The clockwise degrees the sensor frame is turned by to become the upright picture. */
    val rotation: Int,
    /** The upright luma grid the detector evaluated. */
    val grid: LumaGrid,
    /** The Y plane in sensor orientation when the sample carries one; null for a grid-only recording. */
    val rawPlane: ByteArray?,
    /** The detector's own verdict at this sample, as it was recorded. */
    val rebaselined: Boolean = false,
    val started: Boolean = false,
    val peakDelta: Float = 0f,
) {

    /** Bytes the raw plane takes on disk: zero for a grid-only sample. */
    val planeBytes: Long
        get() = if (rawPlane == null) 0L else sensorWidth.toLong() * sensorHeight

    companion object {
        /** Copies what a live [frame] shows, with its Y plane when [rawPlane] is asked. */
        fun from(frame: MotionCaptureFrame, rawPlane: Boolean): MotionCaptureSample = MotionCaptureSample(
            timestampMs = frame.timestampMs,
            sensorWidth = frame.width,
            sensorHeight = frame.height,
            rotation = frame.rotation,
            grid = gridCopy(frame.grid),
            rawPlane = if (rawPlane) frame.yuv.copyOf(frame.width * frame.height) else null,
            rebaselined = frame.sample.rebaselined,
            started = frame.sample.started,
            peakDelta = frame.sample.peakDelta,
        )

        private fun gridCopy(grid: LumaGrid): LumaGrid =
            LumaGrid(grid.cols, grid.rows).also { copy -> grid.cells.copyInto(copy.cells) }
    }
}
