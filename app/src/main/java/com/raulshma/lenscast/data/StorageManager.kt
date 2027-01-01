package com.raulshma.lenscast.data

import com.raulshma.lenscast.capture.model.CaptureHistory
import com.raulshma.lenscast.core.StreamDefaults

/**
 * Pure storage-manager policy: quota bar + auto-delete-oldest eviction order.
 * The store keeps persistence/deletion; this owns the numbers so they're JVM-tested.
 */
object StorageManager {
    const val LOW_SPACE_FLOOR_BYTES: Long = StreamDefaults.STORAGE_LOW_SPACE_MIN_MB * 1024L * 1024

    /** A large quota may exceed the entire volume. Still reclaim the actual shortfall. */
    fun lowSpaceTarget(usedBytes: Long, quotaBytes: Long, freeBytes: Long): Long? {
        if (freeBytes >= LOW_SPACE_FLOOR_BYTES) return null
        val deficit = LOW_SPACE_FLOOR_BYTES - freeBytes.coerceAtLeast(0)
        return minOf(quotaBytes / 2, (usedBytes - deficit).coerceAtLeast(0))
    }

    fun quotaBytes(quotaMb: Int): Long =
        quotaMb.coerceIn(StreamDefaults.STORAGE_QUOTA_MB_MIN, StreamDefaults.STORAGE_QUOTA_MB_MAX) * 1024L * 1024

    fun storageBar(usedBytes: Long, quotaBytes: Long): CaptureHistoryStore.StorageBar {
        val pct = if (quotaBytes <= 0) 0 else ((usedBytes * 100) / quotaBytes).toInt().coerceIn(0, 100)
        return CaptureHistoryStore.StorageBar(usedBytes, quotaBytes, pct)
    }

    /** Oldest-first victims until usage fits quota; empty when already under. */
    fun evictionOrder(
        history: List<CaptureHistory>,
        usedBytes: Long,
        quotaBytes: Long,
    ): List<CaptureHistory> {
        if (usedBytes <= quotaBytes) return emptyList()
        val victims = mutableListOf<CaptureHistory>()
        var freed = 0L
        for (entry in history.sortedBy { it.timestamp }) {
            victims.add(entry)
            freed += entry.fileSizeBytes.coerceAtLeast(0)
            if (usedBytes - freed <= quotaBytes) break
        }
        return victims
    }

    /**
     * The capture-history victims of the time-based retention window, oldest
     * first; empty when retention is off or nothing has aged out. Pure
     * routing over [RetentionPolicy] so the store's deletion pass is pinned
     * by the same JVM tests as the quota eviction order.
     */
    fun retentionVictims(
        history: List<CaptureHistory>,
        nowMs: Long,
        retentionDays: Int,
    ): List<CaptureHistory> =
        history.filter { RetentionPolicy.shouldDelete(it.timestamp, nowMs, retentionDays) }
            .sortedBy { it.timestamp }
}
