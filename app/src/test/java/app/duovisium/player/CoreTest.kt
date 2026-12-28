package app.duovisium.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BarDetectTest {
    private fun frame(rows: Int, barRows: Int, cols: Int, barCols: Int): Pair<DoubleArray, DoubleArray> {
        val r = DoubleArray(rows) { if (it < barRows || it >= rows - barRows) 0.0 else 120.0 }
        val c = DoubleArray(cols) { if (it < barCols || it >= cols - barCols) 0.0 else 120.0 }
        return r to c
    }

    @Test fun letterboxDetected() {
        val (r, c) = frame(90, 12, 160, 0)
        val crop = BarDetect.detect(r, c)
        assertEquals(12.0 / 90, crop.top.toDouble(), 0.001)
        assertEquals(crop.top, crop.bottom)
        assertEquals(0f, crop.left)
    }

    @Test fun pillarboxDetected() {
        val (r, c) = frame(90, 0, 160, 20)
        val crop = BarDetect.detect(r, c)
        assertEquals(20.0 / 160, crop.left.toDouble(), 0.001)
        assertEquals(0f, crop.top)
    }

    @Test fun darkSceneNotCropped() {
        val r = DoubleArray(90) { 30.0 }; val c = DoubleArray(160) { 30.0 }
        assertTrue(BarDetect.detect(r, c).isNone)
    }

    @Test fun asymmetricNotCropped() {
        val r = DoubleArray(90) { if (it < 15) 0.0 else 120.0 }
        val c = DoubleArray(160) { 120.0 }
        assertTrue(BarDetect.detect(r, c).isNone)
    }

    @Test fun sliverIgnored() {
        val (r, c) = frame(90, 1, 160, 0)
        assertTrue(BarDetect.detect(r, c).isNone)
    }

    @Test fun latchNeedsSustainedDetection() {
        val latch = CropLatch(needed = 3)
        val crop = Crop(0f, 0.13f, 0f, 0.13f)
        assertNull(latch.offer(crop))
        assertNull(latch.offer(Crop.NONE)) // interruption resets
        assertNull(latch.offer(crop))
        assertNull(latch.offer(crop))
        assertEquals(crop, latch.offer(crop))
        assertEquals(crop, latch.offer(Crop.NONE)) // latched for the file
    }
}

class ResumeStateTest {
    @Test fun finishedVideoLeavesList() {
        val s = ResumeState().withPosition(ResumeEntry("u", "Film", 500_000, 600_000, 1))
        assertEquals(500_000, s.positionFor("u"))
        val done = s.withPosition(ResumeEntry("u", "Film", 599_000, 600_000, 2))
        assertEquals(0, done.positionFor("u"))
    }

    @Test fun barelyStartedNotSaved() {
        val s = ResumeState().withPosition(ResumeEntry("u", "Film", 2_000, 600_000, 1))
        assertTrue(s.entries.isEmpty())
    }

    @Test fun newestFirstAndCapped() {
        var s = ResumeState()
        for (i in 1..60) s = s.withPosition(ResumeEntry("u$i", "F$i", 60_000, 600_000, i.toLong()))
        assertEquals(ResumeState.MAX_ENTRIES, s.entries.size)
        assertEquals("u60", s.entries.first().uri)
    }
}

class CropLayoutTest {
    @Test fun uncroppedVideoCentredAndFit() {
        // 16:9 video on a 2400x1080 landscape phone: height-limited, centred.
        val b = CropLayout.compute(2400, 1080, 1920, 1080, Crop.NONE)
        assertEquals(1920, b.width); assertEquals(1080, b.height)
        assertEquals(240, b.left); assertEquals(0, b.top)
    }
    @Test fun letterboxCropFillsFromPictureArea() {
        // 2.39:1 picture inside 16:9 file (13% bars top/bottom).
        val b = CropLayout.compute(2400, 1080, 1920, 1080, Crop(0f, 0.13f, 0f, 0.13f))
        // Picture area is centred: its top edge sits at (1080-picH*scale)/2.
        val picTop = b.top + (0.13f * b.height).toInt()
        assertTrue(picTop >= -2 && picTop <= 2 || b.width == 2400)
        assertTrue(b.width <= 2400 && b.height >= 1080)
    }
}

class LibraryTest {
    @Test fun parsesTitleAndYear() {
        val (t, y) = FilenameParse.parse("The.Movie.2024.1080p.BluRay.x265.mkv")
        assertEquals("The Movie", t); assertEquals(2024, y)
    }
    @Test fun parsesEpisode() {
        val (t, y) = FilenameParse.parse("Some Show S02E05 The Title 720p.mkv")
        assertTrue(t.contains("S02E05")); assertEquals(0, y)
    }
    @Test fun plainNameKept() {
        val (t, y) = FilenameParse.parse("Home Video.mp4")
        assertEquals("Home Video", t); assertEquals(0, y)
    }
    @Test fun posterCacheEvictsOldestOverCaps() {
        val files = (1..510).map { Triple("p$it", 30_000L, it.toLong()) }
        val dead = PosterCachePolicy.evictions(files)
        assertEquals(10, dead.size); assertEquals("p1", dead.first())
        val big = (1..600).map { Triple("b$it", 40_000L, it.toLong()) }
        assertTrue(PosterCachePolicy.evictions(big).size >= 100)
    }
    @Test fun scanReplacesFolderAndStreamDedupes() {
        val e = LibraryEntry("u1", "A.mkv", "A", 2020, "f1", "Films", "")
        var s = LibraryState().withFolder("f1").withScan("f1", listOf(e))
        s = s.withScan("f1", listOf(e.copy(uri = "u2")))
        assertEquals(1, s.entries.size); assertEquals("u2", s.entries[0].uri)
        s = s.withStream("https://x/a.m3u8").withStream("https://x/a.m3u8")
        assertEquals(1, s.streams.size)
    }
}
