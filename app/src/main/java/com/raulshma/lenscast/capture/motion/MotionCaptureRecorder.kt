package com.raulshma.lenscast.capture.motion

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Records what the detector sees — every sampled grid, and on request the
 * raw Y plane under it — to the cache directory, so a capture can be
 * replayed through the detector off the phone.
 *
 * The frame thread only reaches [offer], which copies the sample and hands
 * it to a writer thread: no disk work on the frame path, and the copy is the
 * only wait. A capture ends by its own length limit (the detector's clock,
 * counted from its first frame), by [stop], or when its frames stop coming —
 * the grace after the last one, or the limit plus the grace when none ever
 * came. A capture that recorded nothing leaves no file; the directory keeps
 * the newest [MAX_FILES] within [maxTotalBytes], the newest of them whatever
 * its size.
 */
class MotionCaptureRecorder(
    private val directory: () -> File,
    private val wallClockMs: () -> Long = { System.currentTimeMillis() },
    private val uptimeMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val autoStopGraceMs: Long = AUTO_STOP_GRACE_MS,
    private val maxTotalBytes: Long = MAX_TOTAL_BYTES,
    private val onAutoStopped: () -> Unit = {},
) {

    /** How an ended capture landed on disk. */
    data class Summary(
        /** The capture file; null when nothing was recorded or the write failed. */
        val file: File?,
        val samples: Int,
        val bytes: Long,
        val cols: Int,
        val rows: Int,
        val sensorWidth: Int,
        val sensorHeight: Int,
        val rotation: Int,
        val rawPlanes: Boolean,
        /** Frames that arrived faster than the writer took them; the file has a gap. */
        val dropped: Int,
        /** Why there is no file, when [file] is null. */
        val failure: String?,
    ) {
        val recorded: Boolean get() = file != null
    }

    private class Session(
        val file: File,
        val writer: MotionCaptureFile.Writer,
        val maxMs: Long,
        val rawPlanes: Boolean,
        private val startedAtUptimeMs: Long,
    ) {
        @Volatile var firstTimestampMs: Long? = null
        @Volatile var lastFrameUptimeMs: Long? = null

        /** Set under the lock once no further frame belongs to the capture. */
        var closing = false
        var dropped = 0

        /**
         * How the capture landed, and the latch [finish] counts down once the
         * file is closed and [summary] is in place. A latch rather than a
         * `CompletableFuture`: that is API 24, and the app runs on 23.
         */
        @Volatile var summary: Summary? = null
        val done = CountDownLatch(1)

        /** The moment a capture with no further frame gives up: the grace after its last frame, or after the limit when none came. */
        fun deadlineMs(graceMs: Long): Long {
            val last = lastFrameUptimeMs
            return if (last == null) startedAtUptimeMs + maxMs + graceMs else last + graceMs
        }

        /** A capture that left nothing on disk. */
        fun empty(failure: String) = Summary(
            file = null,
            samples = 0,
            bytes = 0,
            cols = 0,
            rows = 0,
            sensorWidth = 0,
            sensorHeight = 0,
            rotation = 0,
            rawPlanes = rawPlanes,
            dropped = dropped,
            failure = failure,
        )
    }

    private sealed interface Command
    private class Frame(val session: Session, val sample: MotionCaptureSample, val closes: Boolean) : Command
    private object Finish : Command
    private object Wake : Command

    private val lock = Any()
    private val queue = LinkedBlockingQueue<Command>(MAX_PENDING_FRAMES)
    private var current: Session? = null
    private var writerThread: Thread? = null

    @Volatile
    private var lastFinished: Summary? = null

    /** True while a capture is recording. */
    val active: Boolean
        get() = synchronized(lock) { current != null }

    /** How the most recent capture ended, once one has. */
    val lastSummary: Summary?
        get() = lastFinished

    /**
     * Opens a capture of at most [maxMs] of the detector's clock — frames
     * past it are not recorded — with the raw Y plane under every grid when
     * [rawPlanes]. Throws when the directory cannot be written
     * ([IOException]) or a capture is already running
     * ([IllegalStateException]).
     */
    fun start(maxMs: Long, rawPlanes: Boolean) {
        val dir = directory()
        dir.mkdirs()
        val file = freshFile(dir)
        val writer = open(file)
        synchronized(lock) {
            if (current != null) {
                runCatching { writer.close() }
                file.delete()
                throw IllegalStateException("a capture is already running")
            }
            current = Session(file, writer, maxMs, rawPlanes, uptimeMs())
            ensureWriterThread()
            queue.offer(Wake)
        }
    }

    /**
     * Hands one sampled frame to the running capture; false when none is, or
     * when it closed while the copy was made. The caller keeps owning [frame]:
     * its buffers are live, so they are copied here, off the writer thread.
     */
    fun offer(frame: MotionCaptureFrame): Boolean {
        val session = synchronized(lock) { current?.takeUnless { it.closing } } ?: return false
        val sample = MotionCaptureSample.from(frame, session.rawPlanes)
        synchronized(lock) {
            if (current !== session || session.closing) return false
            val first = session.firstTimestampMs ?: frame.timestampMs.also { session.firstTimestampMs = it }
            session.lastFrameUptimeMs = uptimeMs()
            val closes = frame.timestampMs - first >= session.maxMs
            if (!queue.offer(Frame(session, sample, closes))) {
                session.dropped++
                return false
            }
            if (closes) session.closing = true
            return true
        }
    }

    /**
     * Ends the running capture and answers how it landed; null when none is.
     * The slot stays taken until the file is closed, so a capture that
     * follows cannot open over one still being written.
     */
    fun stop(): Summary? {
        val session = synchronized(lock) {
            current?.also {
                it.closing = true
                queue.offer(Finish)
            }
        } ?: return null
        return await(session)
    }

    private fun await(session: Session): Summary = try {
        session.done.await(STOP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        session.summary ?: session.empty("still writing after ${STOP_TIMEOUT_MS / 1_000} s")
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        session.empty("interrupted while waiting for the file")
    }

    private fun open(file: File): MotionCaptureFile.Writer {
        val out = BufferedOutputStream(FileOutputStream(file), IO_BUFFER_BYTES)
        return try {
            MotionCaptureFile.Writer(out, wallClockMs())
        } catch (e: IOException) {
            runCatching { out.close() }
            file.delete()
            throw e
        }
    }

    private fun freshFile(dir: File): File {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(wallClockMs()))
        val base = "${FILE_PREFIX}$stamp"
        var candidate = File(dir, "$base.${MotionCaptureFile.RAW_EXTENSION}")
        var suffix = 1
        while (candidate.exists() && suffix < 1_000) {
            candidate = File(dir, "$base-$suffix.${MotionCaptureFile.RAW_EXTENSION}")
            suffix++
        }
        return candidate
    }

    /** Under the lock: the writer thread is started by the first capture, and leaves after a long idle. */
    private fun ensureWriterThread() {
        val thread = writerThread
        if (thread == null || !thread.isAlive) {
            writerThread = Thread(::writeLoop, "motion-capture").apply {
                isDaemon = true
                start()
            }
        }
    }

    /** The writer thread: owns the open file and every write, and ends a capture on its own when its frames run out. */
    private fun writeLoop() {
        var session: Session? = null
        var written = 0
        var first: MotionCaptureSample? = null

        fun end(owner: Session, auto: Boolean, failure: String? = null) {
            finish(owner, written, first, failure, auto)
            session = null
            written = 0
            first = null
        }

        while (true) {
            // A capture opened since the last one ended is the one written from here on.
            if (session == null) session = synchronized(lock) { current }
            val open = session
            val command = try {
                if (open == null) {
                    val polled = queue.poll(IDLE_EXIT_MS, TimeUnit.MILLISECONDS)
                    // Leave only when nothing opened while the poll was timing out.
                    if (polled == null) {
                        synchronized(lock) {
                            if (current == null) {
                                writerThread = null
                                return
                            }
                        }
                    }
                    polled
                } else {
                    val wait = (open.deadlineMs(autoStopGraceMs) - uptimeMs()).coerceAtLeast(0L)
                    queue.poll(wait, TimeUnit.MILLISECONDS)
                }
            } catch (e: InterruptedException) {
                continue
            }
            val owner = session
            try {
                when (command) {
                    Wake -> Unit
                    is Frame -> {
                        if (command.session !== session) continue
                        try {
                            command.session.writer.write(command.sample)
                        } catch (e: IOException) {
                            end(command.session, auto = true, failure = e.message ?: "the write failed")
                            continue
                        }
                        if (first == null) first = command.sample
                        written++
                        if (command.closes) end(command.session, auto = true)
                    }
                    Finish -> if (owner != null) end(owner, auto = false)
                    null -> if (owner != null && synchronized(lock) { uptimeMs() >= owner.deadlineMs(autoStopGraceMs) }) {
                        end(owner, auto = true)
                    }
                }
            } catch (e: Throwable) {
                if (owner != null) end(owner, auto = true, failure = e.toString())
            }
        }
    }

    /**
     * Closes the file and lands the summary. An [auto] capture ended without
     * [stop], so its listener is told — once the summary is in place to be
     * asked for, and while the slot is still taken: a capture started after
     * that call installs its own sink afterwards.
     */
    private fun finish(session: Session, written: Int, first: MotionCaptureSample?, failure: String?, auto: Boolean) {
        var cause = failure
        try {
            session.writer.close()
        } catch (e: IOException) {
            cause = cause ?: e.message ?: "the write failed"
        }
        val head = first
        val summary = runCatching {
            if (cause == null && head != null) {
                Summary(
                    file = session.file,
                    samples = written,
                    bytes = session.file.length(),
                    cols = head.grid.cols,
                    rows = head.grid.rows,
                    sensorWidth = head.sensorWidth,
                    sensorHeight = head.sensorHeight,
                    rotation = head.rotation,
                    rawPlanes = session.rawPlanes,
                    dropped = session.dropped,
                    failure = null,
                )
            } else {
                session.file.delete()
                session.empty(cause ?: NO_FRAMES)
            }
        }.getOrElse { session.empty(it.toString()) }
        runCatching { prune(session.file.parentFile) }
        lastFinished = summary
        synchronized(lock) {
            if (auto) runCatching { onAutoStopped() }
            session.closing = true
            if (current === session) current = null
        }
        session.summary = summary
        session.done.countDown()
    }

    /**
     * Keeps the newest [MAX_FILES] captures — newest by name, which carries
     * the time — whose running total stays within [maxTotalBytes]; the rest
     * go. The newest stays whatever its size: a capture longer than the
     * budget is still the one just made.
     */
    private fun prune(directory: File?) {
        val files = directory?.listFiles { file -> file.isFile && file.name.startsWith(FILE_PREFIX) }
            ?.sortedByDescending { it.name }
            ?: return
        var total = 0L
        for ((kept, file) in files.withIndex()) {
            val size = file.length()
            if (kept >= MAX_FILES || (kept > 0 && total + size > maxTotalBytes)) file.delete() else total += size
        }
    }

    companion object {
        /** How long a capture with no frame to write waits before ending on its own. */
        const val AUTO_STOP_GRACE_MS = 2_000L
        /** How long [stop] waits for the file to land before answering without it. */
        const val STOP_TIMEOUT_MS = 10_000L
        const val MAX_FILES = 5
        const val MAX_TOTAL_BYTES = 256L * 1024 * 1024
        /** Frames the writer takes beyond the one in hand; a full queue drops the frame. */
        const val MAX_PENDING_FRAMES = 16
        const val NO_FRAMES = "no frames arrived"
        private const val IO_BUFFER_BYTES = 64 * 1024
        private const val FILE_PREFIX = "motion-capture-"
        private const val IDLE_EXIT_MS = 30_000L
    }
}
