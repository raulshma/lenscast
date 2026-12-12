package com.raulshma.lenscast.capture

import com.raulshma.lenscast.data.RetentionPolicy
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * The pure half of the detection statistics behind GET
 * /api/detection/stats: how one event lands in a [DetectionStatsSnapshot]'s
 * hour, how the housekeeping pass lets the retention window empty both tiers
 * and folds the aged hours into days, and how the snapshot reads back into
 * the response's windows, seven-day series and top lists. Caller-supplied
 * clock, JVM-tested; [DetectionStatsStore] keeps the file, the lock and the
 * persistence, and the handler only maps to the DTO.
 *
 * Counts are kept per UTC clock hour, so a rolling window is a sum of whole
 * hours rather than exact to the millisecond: it reaches back to the hour
 * holding its boundary and therefore covers at least its own length, never
 * less. A recent event is never dropped for the sake of a clean edge; the
 * far edge may carry up to one hour more.
 */
object DetectionStatsPolicy {

    const val HOUR_MS = 60 * 60 * 1000L
    const val DAY_MS = 24 * HOUR_MS
    const val RECENT_DAYS = 7

    /**
     * How many days the hour tier spans before its oldest hours fold into
     * the day tier — one more than the widest window, so a fold can never
     * take an hour the 7 d window still sums.
     */
    const val HOUR_TIER_DAYS = RECENT_DAYS + 1

    private const val TOP_LABELS = 5

    data class Stats(
        val last24h: Map<String, Int>,
        val last7d: Map<String, Int>,
        val allTime: Map<String, Int>,
        /** Per-UTC-day totals over the recent window, oldest day first. */
        val perDay: List<Pair<String, Int>>,
        val totalEvents: Int,
        val topZones: List<Pair<String, Int>>,
        val topLabels: List<Pair<String, Int>>,
    )

    /** [snapshot] with [event] counted into the clock hour it fired in. */
    fun record(snapshot: DetectionStatsSnapshot, event: DetectionEvent): DetectionStatsSnapshot {
        val hour = hourKeyOf(event.timestampMs)
        return snapshot.copy(
            hours = snapshot.hours + (hour to (snapshot.hours[hour] ?: DetectionStatsCounts()).plus(event)),
        )
    }

    /**
     * The housekeeping pass, on open and after every event: the retention
     * window ([retentionDays], 0 = keep forever) drops what aged out of both
     * tiers, and the hours past [HOUR_TIER_DAYS] fold onto their UTC day.
     * Null when there was nothing to do — the usual case between two events
     * minutes apart, so the store skips its rewrite.
     */
    fun prune(snapshot: DetectionStatsSnapshot, nowMs: Long, retentionDays: Int): DetectionStatsSnapshot? {
        val cutoff = RetentionPolicy.cutoffMs(nowMs, retentionDays)
        val firstHour = cutoff?.let(::hourKeyOf)
        val firstDay = cutoff?.let(::dayKeyOf)
        val foldBefore = hourKeyOf(nowMs - HOUR_TIER_DAYS * DAY_MS)
        val agedOut = (firstHour != null && snapshot.hours.keys.any { it < firstHour }) ||
            (firstDay != null && snapshot.days.keys.any { it < firstDay })
        val toFold = snapshot.hours.keys.any { it < foldBefore }
        if (!agedOut && !toFold) return null
        var hours = if (firstHour == null) snapshot.hours else snapshot.hours.filterKeys { it >= firstHour }
        var days = if (firstDay == null) snapshot.days else snapshot.days.filterKeys { it >= firstDay }
        hours.filterKeys { it < foldBefore }.forEach { (hour, counts) ->
            val day = hour.substringBefore('T')
            days = days + (day to ((days[day] ?: DetectionStatsCounts()).plus(counts)))
        }
        hours = hours.filterKeys { it >= foldBefore }
        return DetectionStatsSnapshot(hours = hours, days = days)
    }

    /**
     * The response's numbers off one snapshot. The windows sum the hour tier
     * back to the hour holding each boundary; the seven-day series groups
     * those hours by their UTC day; the all-time totals and the top lists
     * take both tiers.
     */
    fun build(snapshot: DetectionStatsSnapshot, nowMs: Long): Stats {
        val since24h = hourKeyOf(nowMs - DAY_MS)
        val since7d = hourKeyOf(nowMs - RECENT_DAYS * DAY_MS)
        var last24h = DetectionStatsCounts()
        var last7d = DetectionStatsCounts()
        for ((hour, counts) in snapshot.hours) {
            if (hour < since7d) continue
            last7d = last7d.plus(counts)
            if (hour >= since24h) last24h = last24h.plus(counts)
        }
        var allTime = DetectionStatsCounts()
        for (counts in snapshot.hours.values) allTime = allTime.plus(counts)
        for (counts in snapshot.days.values) allTime = allTime.plus(counts)
        return Stats(
            last24h = last24h.types,
            last7d = last7d.types,
            allTime = allTime.types,
            perDay = perDayCounts(snapshot.hours, nowMs),
            totalEvents = allTime.total,
            topZones = topCounts(allTime.zones),
            topLabels = topCounts(allTime.labels),
        )
    }

    /** Totals per UTC day over the recent window, oldest first, zero days included. */
    private fun perDayCounts(hours: Map<String, DetectionStatsCounts>, nowMs: Long): List<Pair<String, Int>> {
        val totalsByDay = hours.entries
            .groupingBy { it.key.substringBefore('T') }
            .fold(0) { total, entry -> total + entry.value.total }
        val days = mutableListOf<Pair<String, Int>>()
        val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        for (offset in RECENT_DAYS - 1 downTo 0) {
            utc.timeInMillis = nowMs - offset * DAY_MS
            val day = dayKey(utc)
            days.add(day to (totalsByDay[day] ?: 0))
        }
        return days
    }

    /** The [TOP_LABELS] entries, most first, ties by name. */
    private fun topCounts(counts: Map<String, Int>): List<Pair<String, Int>> =
        counts.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(TOP_LABELS)
            .map { it.key to it.value }

    /**
     * The UTC clock hour holding [timestampMs], as the hour tier's key:
     * "yyyy-MM-dd'T'HH". Zero-padded ISO text, so keys order and compare
     * chronologically as plain strings — what the windows and the
     * housekeeping rely on.
     */
    fun hourKeyOf(timestampMs: Long): String {
        val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        utc.timeInMillis = timestampMs
        return String.format(
            Locale.US,
            "%04d-%02d-%02dT%02d",
            utc.get(Calendar.YEAR),
            utc.get(Calendar.MONTH) + 1,
            utc.get(Calendar.DAY_OF_MONTH),
            utc.get(Calendar.HOUR_OF_DAY),
        )
    }

    /** "yyyy-MM-dd" for a UTC millisecond stamp — the day tier's key. */
    fun dayKeyOf(timestampMs: Long): String {
        val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        utc.timeInMillis = timestampMs
        return dayKey(utc)
    }

    private fun dayKey(utc: Calendar): String = String.format(
        Locale.US,
        "%04d-%02d-%02d",
        utc.get(Calendar.YEAR),
        utc.get(Calendar.MONTH) + 1,
        utc.get(Calendar.DAY_OF_MONTH),
    )
}
