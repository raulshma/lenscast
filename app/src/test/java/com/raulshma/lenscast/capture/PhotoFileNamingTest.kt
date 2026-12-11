package com.raulshma.lenscast.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class PhotoFileNamingTest {

    @Test
    fun `file name carries IMG prefix and jpg suffix`() {
        val name = PhotoCaptureManager.generateFileName()
        assertTrue(name.startsWith("IMG_"))
        assertTrue(name.endsWith(".jpg"))
    }

    @Test
    fun `file name embeds a timestamp stamp`() {
        val name = PhotoCaptureManager.generateFileName()
        assertTrue(name.matches(Regex("IMG_\\d{8}_\\d{6}\\.jpg")))
        assertEquals(23, name.length)
    }

    @Test
    fun `photoName formats the shared timestamp pattern`() {
        val name = MediaFileNaming.photoName(Date(0))
        assertTrue(name.matches(Regex("IMG_\\d{8}_\\d{6}\\.jpg")))
        assertEquals(23, name.length)
    }

    @Test
    fun `raw name is the photo name with a dng suffix`() {
        val photo = MediaFileNaming.photoName(Date(1_700_000_000_000L))
        assertEquals(photo.removeSuffix(".jpg") + ".dng", PhotoCaptureManager.rawName(photo))
    }

    @Test
    fun `videoName carries VID prefix and mp4 suffix`() {
        val name = MediaFileNaming.videoName(Date())
        assertTrue(name.startsWith("VID_"))
        assertTrue(name.endsWith(".mp4"))
        assertTrue(name.matches(Regex("VID_\\d{8}_\\d{6}\\.mp4")))
        assertEquals(23, name.length)
    }

    @Test
    fun `photo and video share one timestamp stamp`() {
        val now = Date(1_700_000_000_000L)
        val stamp = "\\d{8}_\\d{6}"
        val photo = MediaFileNaming.photoName(now)
        val video = MediaFileNaming.videoName(now)
        assertEquals(photo.removePrefix("IMG_").removeSuffix(".jpg"), video.removePrefix("VID_").removeSuffix(".mp4"))
        assertTrue(photo.matches(Regex("IMG_$stamp\\.jpg")))
        assertTrue(video.matches(Regex("VID_$stamp\\.mp4")))
    }

    @Test
    fun `timelapseName shares the video stamp with its own prefix`() {
        val now = Date(1_700_000_000_000L)
        val name = MediaFileNaming.timelapseName(now)
        assertTrue(name.matches(Regex("TIMELAPSE_\\d{8}_\\d{6}\\.mp4")))
        assertEquals(
            MediaFileNaming.videoName(now).removePrefix("VID_").removeSuffix(".mp4"),
            name.removePrefix("TIMELAPSE_").removeSuffix(".mp4"),
        )
    }

    @Test
    fun `concurrent naming from many threads never garbles the stamp`() {
        val now = Date(1_700_000_000_000L)
        val expectedPhoto = MediaFileNaming.photoName(now)
        val expectedVideo = MediaFileNaming.videoName(now)
        val expectedTimelapse = MediaFileNaming.timelapseName(now)
        val mismatches = Collections.synchronizedList(mutableListOf<String>())
        val pool = Executors.newFixedThreadPool(8)
        try {
            val start = CountDownLatch(1)
            val futures = (1..8).map {
                pool.submit {
                    start.await()
                    repeat(250) {
                        val photo = MediaFileNaming.photoName(now)
                        if (photo != expectedPhoto) mismatches.add(photo)
                        val video = MediaFileNaming.videoName(now)
                        if (video != expectedVideo) mismatches.add(video)
                        val timelapse = MediaFileNaming.timelapseName(now)
                        if (timelapse != expectedTimelapse) mismatches.add(timelapse)
                    }
                }
            }
            start.countDown()
            futures.forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
        assertTrue("garbled names under concurrency: $mismatches", mismatches.isEmpty())
    }

    @Test
    fun `timelapseFrameName is zero-padded and locale-stable`() {
        assertEquals("frame_00000.jpg", MediaFileNaming.timelapseFrameName(0))
        assertEquals("frame_00042.jpg", MediaFileNaming.timelapseFrameName(42))
    }
}
