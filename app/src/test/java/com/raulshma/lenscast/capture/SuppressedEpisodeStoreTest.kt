package com.raulshma.lenscast.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64

/**
 * The rolling record of episodes the gate suppressed — what a user who is
 * missing events reads back on a day the event log says nothing. An entry
 * and its snapshot land together and survive a restart; the cap drops the
 * oldest with its file; and nothing here is ever read for an id the record
 * does not name.
 */
class SuppressedEpisodeStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun jpeg(vararg bytes: Int): String =
        Base64.getEncoder().encodeToString(bytes.map { it.toByte() }.toByteArray())

    private fun entry(id: String, atMs: Long) = SuppressedEpisode(
        id = id,
        timestampMs = atMs,
        labels = mapOf("cat" to 0.44f),
        zones = listOf("Porch"),
        changedCells = 31,
        threshold = 13.5f,
    )

    private fun snapshotFile(dir: File, id: String) = File(dir, "$id.jpg")

    /** The directory's own entries, by name: the index and whatever snapshots are left. */
    private fun files(dir: File): List<String> = dir.listFiles()!!.map { it.name }.sorted()

    @Test
    fun `a new record is empty, and keeps the documented capacity`() {
        val store = SuppressedEpisodeStore(temp.newFolder())

        assertTrue(store.entries().isEmpty())
        assertEquals(0, store.count())
        assertEquals(SuppressedEpisodeStore.MAX_ENTRIES, store.capacity())
    }

    @Test
    fun `an entry lands with its snapshot, and both are there after a restart`() {
        val dir = temp.newFolder()
        val snapshot = jpeg(0xFF, 0xD8, 0xFF, 0xE0)
        SuppressedEpisodeStore(dir).add(entry("a", 1_000L), snapshot)
        SuppressedEpisodeStore(dir).add(entry("b", 2_000L), null)

        val reloaded = SuppressedEpisodeStore(dir)
        assertEquals("newest first", listOf("b", "a"), reloaded.entries().map { it.id })
        assertEquals(entry("a", 1_000L), reloaded.entries().last())
        assertEquals(snapshot, reloaded.snapshot("a"))
        // An entry recorded without a snapshot still records, and has none.
        assertNull(reloaded.snapshot("b"))
    }

    @Test
    fun `the record reads newest first, however the index was written`() {
        val dir = temp.newFolder()
        // The index oldest first, as a crash mid-rewrite or an older build left it.
        File(dir, SuppressedEpisodeStore.INDEX_FILE).writeText(
            """[{"id":"old","timestampMs":1000,"labels":{},"zones":[]},""" +
                """{"id":"new","timestampMs":2000,"labels":{},"zones":[]}]""",
        )

        assertEquals(listOf("new", "old"), SuppressedEpisodeStore(dir).entries().map { it.id })
        // An entry the index lists without the diagnostic facts decodes without them.
        assertNull(SuppressedEpisodeStore(dir).entries().first().changedCells)
    }

    @Test
    fun `a corrupt index starts the record clean`() {
        val dir = temp.newFolder()
        File(dir, SuppressedEpisodeStore.INDEX_FILE).writeText("{not json")
        // Its snapshots name no entry any more: nothing is left to read.
        snapshotFile(dir, "orphan").writeBytes(byteArrayOf(1))

        val store = SuppressedEpisodeStore(dir)

        assertTrue(store.entries().isEmpty())
        assertEquals(listOf(SuppressedEpisodeStore.INDEX_FILE), files(dir))
    }

    @Test
    fun `the cap drops the oldest entry, its snapshot file with it`() {
        val dir = temp.newFolder()
        val store = SuppressedEpisodeStore(dir, maxEntries = 2)
        assertEquals("a cap below one still keeps one", 1, SuppressedEpisodeStore(temp.newFolder(), maxEntries = 0).capacity())

        store.add(entry("a", 1_000L), jpeg(1))
        store.add(entry("b", 2_000L), jpeg(2))
        store.add(entry("c", 3_000L), jpeg(3))

        assertEquals(listOf("c", "b"), store.entries().map { it.id })
        assertEquals(2, store.count())
        assertEquals(2, store.capacity())
        assertFalse("the cap's cost is the oldest snapshot", snapshotFile(dir, "a").exists())
        assertTrue(snapshotFile(dir, "b").isFile)
        assertNull(store.snapshot("a"))
    }

    @Test
    fun `a snapshot file the index no longer names is swept at start`() {
        val dir = temp.newFolder()
        val capped = SuppressedEpisodeStore(dir, maxEntries = 1)
        capped.add(entry("a", 1_000L), jpeg(1))
        capped.add(entry("b", 2_000L), jpeg(2))
        // A file a crashed prune left behind names no entry.
        snapshotFile(dir, "orphan").writeBytes(byteArrayOf(7))
        assertEquals(listOf("b.jpg", "orphan.jpg", SuppressedEpisodeStore.INDEX_FILE), files(dir))

        SuppressedEpisodeStore(dir).entries()

        assertEquals("only the index and the snapshot it names", listOf("b.jpg", SuppressedEpisodeStore.INDEX_FILE), files(dir))
    }

    @Test
    fun `clear empties the record, snapshots included, and it stays empty`() {
        val dir = temp.newFolder()
        val store = SuppressedEpisodeStore(dir)
        store.add(entry("a", 1_000L), jpeg(1))
        store.add(entry("b", 2_000L), jpeg(2))

        store.clear()

        assertTrue(store.entries().isEmpty())
        assertFalse(snapshotFile(dir, "a").exists())
        assertFalse(snapshotFile(dir, "b").exists())
        assertTrue(SuppressedEpisodeStore(dir).entries().isEmpty())
    }

    @Test
    fun `a snapshot is read only for an id the record names`() {
        val dir = temp.newFolder()
        val store = SuppressedEpisodeStore(dir)
        store.add(entry("a", 1_000L), jpeg(1))
        // A file beside the index is nobody's snapshot until an entry names it.
        snapshotFile(dir, "stray").writeBytes(byteArrayOf(9))

        assertNull(store.snapshot("stray"))
        assertNull(store.snapshot("a.jpg"))
        assertEquals(jpeg(1), store.snapshot("a"))
    }

    @Test
    fun `an id that would not stay a file name is refused`() {
        val dir = temp.newFolder()
        val store = SuppressedEpisodeStore(dir)

        for (id in listOf("../escape", "dir\\escape", SuppressedEpisodeStore.INDEX_FILE)) {
            try {
                store.add(entry(id, 1_000L), jpeg(1))
                fail("'$id' should be refused")
            } catch (e: IllegalArgumentException) {
                // The record stays what it was.
            }
        }

        assertTrue(store.entries().isEmpty())
        assertEquals(listOf<String>(), files(dir).filter { it != SuppressedEpisodeStore.INDEX_FILE })
    }

    @Test
    fun `a snapshot that is not base64 costs the file, never the entry`() {
        val store = SuppressedEpisodeStore(temp.newFolder())

        store.add(entry("a", 1_000L), "not base64!")

        assertEquals(listOf("a"), store.entries().map { it.id })
        assertNull(store.snapshot("a"))
    }
}
