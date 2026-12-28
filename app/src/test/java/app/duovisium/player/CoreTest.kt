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

class CinemaLayoutTest {
    @Test fun visibleRectIsTwoToOneInsidePicture() {
        // 16:9 file, letterboxed 2.39:1 picture (13% bars).
        val crop = Crop(0f, 0.13f, 0f, 0.13f)
        val v = CinemaLayout.visibleRect(1920, 1080, crop, 1f, 0f, 0f)
        assertEquals(2f, CinemaLayout.aspectOf(v), 0.01f)
        assertTrue(CinemaLayout.panIsClamped(v, 1920, 1080, crop))
        // 2:1 from picture area: height = picture height, width cropped.
        assertEquals(1080f * 0.74f, v.h, 2f)
    }
    @Test fun fourThreeCropsTopBottom() {
        val v = CinemaLayout.visibleRect(1440, 1080, Crop.NONE, 1f, 0f, 0f)
        assertEquals(1440f, v.w, 1f); assertEquals(720f, v.h, 1f)
    }
    @Test fun zoomAndPanClampInsidePicture() {
        val crop = Crop(0f, 0.13f, 0f, 0.13f)
        val v = CinemaLayout.visibleRect(1920, 1080, crop, 3f, 1f, -1f)
        assertTrue(CinemaLayout.panIsClamped(v, 1920, 1080, crop))
        val base = CinemaLayout.visibleRect(1920, 1080, crop, 1f, 0f, 0f)
        assertEquals(base.w / 3f, v.w, 1f)
    }
}

class CinemaStateTest {
    @Test fun perVideoOverridesGlobal() {
        var s = CinemaState(CinemaSettings(defaultOn = false, preset = CinemaPreset.DRAMA))
        assertTrue(!s.cinemaOn("u1"))
        s = s.withVideo(CinemaPerVideo("u1", on = true, preset = CinemaPreset.HORROR,
            night = true, zoom = 1.5f, panX = 0.5f))
        assertTrue(s.cinemaOn("u1"))
        assertEquals(CinemaPreset.HORROR, s.presetFor("u1"))
        assertTrue(s.nightFor("u1"))
        assertEquals(CinemaPreset.DRAMA, s.presetFor("other"))
    }
    @Test fun horrorLeavesDynamicsUntouched() {
        assertEquals(0f, CinemaPresets.params(CinemaPreset.HORROR).levelling)
        assertTrue(CinemaPresets.params(CinemaPreset.DOCUMENTARY).dialogue >
            CinemaPresets.params(CinemaPreset.MUSIC).dialogue)
        assertTrue(CinemaPresets.scaled(CinemaPreset.DRAMA, 1f).room >
            CinemaPresets.scaled(CinemaPreset.DRAMA, 0f).room)
    }
}

class CinemaAudioTest {
    @Test fun downmixGainsCentreAware() {
        val g = Downmix.gains(6) // 5.1
        assertEquals(0.707f, g[0][2], 0.001f)
        assertEquals(0f, g[0][3], 0f) // LFE dropped
        assertEquals(0.5f, g[0][4], 0f)
        assertEquals(0.5f, g[1][5], 0f)
        val mono = Downmix.gains(1)
        assertEquals(1f, mono[0][0], 0f); assertEquals(1f, mono[1][0], 0f)
    }
    @Test fun limiterNeverExceedsCeiling() {
        val lim = CinemaLimiter(48000)
        val buf = FloatArray(4800) { if (it % 2 == 0) 2.5f else -2.5f }
        lim.process(buf, 2400, levelling = 1f, ceiling = 0.891f)
        assertTrue(buf.all { kotlin.math.abs(it) <= 0.891f })
        assertTrue(buf.none { it.isNaN() })
    }
    @Test fun dspBoundedAndBypassClean() {
        val dsp = CinemaDsp(48000)
        val src = FloatArray(9600) { kotlin.math.sin(it * 0.05).toFloat() * 0.8f }
        val buf = src.copyOf()
        dsp.process(buf, 4800, CinemaPresets.scaled(CinemaPreset.SPECTACLE, 1f),
            night = true, voicing = OutputVoicing.HEADPHONE, enabled = true)
        assertTrue(buf.all { it.isFinite() && kotlin.math.abs(it) <= 1.2f })
        val clean = src.copyOf()
        CinemaDsp(48000).process(clean, 4800,
            CinemaPresets.params(CinemaPreset.DRAMA), false,
            OutputVoicing.BYPASS, enabled = true)
        assertTrue(clean.contentEquals(src)) // bypass untouched
        val off = src.copyOf()
        CinemaDsp(48000).process(off, 4800,
            CinemaPresets.params(CinemaPreset.DRAMA), false,
            OutputVoicing.SPEAKER, enabled = false)
        assertTrue(off.contentEquals(src)) // cinema off untouched
    }
    @Test fun wideningIncreasesSideEnergy() {
        fun sideEnergy(buf: FloatArray): Double {
            var e = 0.0
            for (i in 0 until buf.size / 2) {
                val side = (buf[i * 2] - buf[i * 2 + 1]) / 2
                e += side.toDouble() * side
            }
            return e
        }
        val src = FloatArray(9600) {
            if (it % 2 == 0) kotlin.math.sin(it * 0.03).toFloat() * 0.5f
            else kotlin.math.cos(it * 0.021).toFloat() * 0.5f
        }
        val buf = src.copyOf()
        // Let enable crossfade settle, then measure second half.
        CinemaDsp(48000).process(buf, 4800,
            CinemaPresets.scaled(CinemaPreset.SPECTACLE, 1f), false,
            OutputVoicing.HEADPHONE, enabled = true)
        assertTrue(sideEnergy(buf.copyOfRange(4800, 9600)) >
            sideEnergy(src.copyOfRange(4800, 9600)))
    }
}


class BubbleGlassTest {
    @Test fun centreNearFlatCornersBulge() {
        val centre = BubbleGlassMath.warpFactor(0f, 1f)
        val mid = BubbleGlassMath.warpFactor(0.25f, 1f)
        val corner = BubbleGlassMath.warpFactor(1.2f, 1f)
        // Centre near-flat = tiny displacement gradient near r=0,
        // growing strongly toward the corners.
        val nearCentre = BubbleGlassMath.warpFactor(0.05f, 1f) - centre
        assertTrue(nearCentre < (corner - centre) * 0.05f)
        assertTrue(mid > centre && corner > mid)
        assertEquals(1f, BubbleGlassMath.warpFactor(1.2f, 0f), 0.001f)
        assertEquals(1f, BubbleGlassMath.falloff(0f, 1f), 0.001f)
        assertTrue(BubbleGlassMath.falloff(1.25f, 1f) < 0.60f)
        // Corner displacement must be unmistakable, not sub-pixel:
        // warp at corner vs centre differs by >15% at full intensity.
        assertTrue(BubbleGlassMath.warpFactor(1.2f, 1f) - BubbleGlassMath.warpFactor(0f, 1f) > 0.15f)
    }
    @Test fun bubbleStatePerVideoOverride() {
        var s = CinemaState(CinemaSettings(bubbleOn = false))
        assertTrue(!s.bubbleFor("u1"))
        s = s.withVideo(CinemaPerVideo("u1", bubbleOn = true))
        assertTrue(s.bubbleFor("u1"))
        assertTrue(!s.bubbleFor("other"))
    }
}

class NightTest {
    /** Programme: quiet dialogue bed with loud peaks. Night must pull
     *  peaks down measurably (>= 6 dB) without crushing the bed. */
    @Test fun nightTamesPeaksMeasurably() {
        val rate = 48000
        fun programme(): FloatArray {
            val buf = FloatArray(rate * 4 * 2)
            for (i in 0 until rate * 4) {
                val t = i.toFloat() / rate
                var v = kotlin.math.sin(t * 2 * Math.PI * 300) * 0.08 // dialogue bed
                if (i % rate in 0 until rate / 10) // loud burst each second
                    v += kotlin.math.sin(t * 2 * Math.PI * 90) * 0.95
                buf[i * 2] = v.toFloat(); buf[i * 2 + 1] = v.toFloat()
            }
            return buf
        }
        fun run(night: Boolean): Pair<Double, Double> {
            val buf = programme()
            CinemaDsp(rate).process(buf, rate * 4,
                CinemaPresets.scaled(CinemaPreset.DRAMA, 0.55f),
                night, OutputVoicing.SPEAKER, enabled = true)
            CinemaLimiter(rate).process(buf, rate * 4, if (night) 0.35f else 0.7f,
                if (night) 0.25f else 0.891f, night = night)
            // Measure last second: peak and bed RMS away from burst.
            var peak = 0.0
            for (i in rate * 3 until rate * 3 + rate / 10)
                peak = maxOf(peak, kotlin.math.abs(buf[i * 2].toDouble()))
            var bed = 0.0; var n = 0
            for (i in rate * 3 + rate / 2 until rate * 4) {
                bed += buf[i * 2].toDouble() * buf[i * 2]; n++
            }
            return peak to kotlin.math.sqrt(bed / n)
        }
        val (peakOff, bedOff) = run(false)
        val (peakNight, bedNight) = run(true)
        val grDb = 20 * kotlin.math.log10(peakOff / peakNight)
        println("Night peak GR: $grDb dB (off=$peakOff night=$peakNight bed off=$bedOff night=$bedNight)")
        assertTrue("peak gain reduction $grDb dB", grDb >= 6.0)
        assertTrue("dialogue bed kept off=$bedOff night=$bedNight", bedNight > bedOff * 0.5)
    }
}

class LibraryRescanTest {
    @Test fun libraryRescanPredicate() {
        assertTrue(LibraryState(folders = listOf("f")).needsRescan())
        assertTrue(!LibraryState().needsRescan())
    }
}

class NightEndToEndTest {
    /** Full processor chain (PCM16 in -> out), not isolated DSP:
     *  Night must tame peaks >= 8 dB vs Night off, bed kept. */
    private fun run(night: Boolean, cinema: Boolean = true): Pair<Double, Double> {
            val rate = 48000
            val proc = CinemaAudioProcessor()
            proc.cinemaOn = cinema; proc.night = night
            proc.preset = CinemaPreset.DRAMA; proc.intensity = 0.55f
            proc.voicing = OutputVoicing.SPEAKER
            proc.configure(androidx.media3.common.audio.AudioProcessor.AudioFormat(
                rate, 2, androidx.media3.common.C.ENCODING_PCM_16BIT))
            val frames = rate * 4
            val buf = java.nio.ByteBuffer.allocateDirect(frames * 4)
                .order(java.nio.ByteOrder.nativeOrder())
            for (i in 0 until frames) {
                val t = i.toFloat() / rate
                var v = kotlin.math.sin(t * 2 * Math.PI * 300) * 0.08
                if (i % rate in 0 until rate / 10)
                    v += kotlin.math.sin(t * 2 * Math.PI * 90) * 0.95
                val s = (v * 32767).toInt().coerceIn(-32768, 32767).toShort()
                buf.putShort(s); buf.putShort(s)
            }
            buf.flip(); proc.queueInput(buf)
            val out = proc.getOutput().order(java.nio.ByteOrder.nativeOrder())
            var peak = 0.0; var bed = 0.0; var n = 0
            for (i in 0 until frames) {
                val v = out.getShort(i * 4).toDouble() / 32768.0
                if (i in rate * 3 until rate * 3 + rate / 10)
                    peak = maxOf(peak, kotlin.math.abs(v))
                if (i >= rate * 3 + rate / 2) { bed += v * v; n++ }
            }
            return peak to kotlin.math.sqrt(bed / n)
    }
    @Test fun nightThroughFullProcessor() {
        val (peakOff, bedOff) = run(false)
        val (peakNight, bedNight) = run(true)
        val grDb = 20 * kotlin.math.log10(peakOff / peakNight)
        println("Night E2E peak GR: $grDb dB off=$peakOff night=$peakNight bed off=$bedOff night=$bedNight")
        assertTrue("E2E peak GR $grDb dB", grDb >= 8.0)
        assertTrue("bed kept off=$bedOff night=$bedNight", bedNight > bedOff * 0.5)
    }
    @Test fun nightStandaloneWithoutCinema() {
        // Toggling Night in the sheet must work even with Cinema off.
        val (peakOff, _) = run(night = false, cinema = false)
        val (peakNight, bedNight) = run(night = true, cinema = false)
        val grDb = 20 * kotlin.math.log10(peakOff / peakNight)
        println("Night standalone GR: $grDb dB off=$peakOff night=$peakNight bed=$bedNight")
        assertTrue("standalone Night GR $grDb dB", grDb >= 8.0)
        assertTrue(bedNight > 0.01)
    }
}

class SurfaceGeometryTest {
    // Robert's geometry: 2400x1080 landscape phone.
    private fun presented(videoW: Int, videoH: Int, crop: Crop,
                          cinema: Boolean, zoom: Float = 1f,
                          panX: Float = 0f, panY: Float = 0f,
                          rotation: Int = 0,
                          dx: Float, dy: Float) =
        SurfaceGeometry.presented(2400, 1080, videoW, videoH, rotation,
            crop, cinema, zoom, panX, panY, dx, dy)

    @Test fun cinema16x9FillsScreenImmediately() {
        // 2:1 visible rect of 1920x1080 is x 0..1920, y 60..1020.
        // Crop-fill on 2400x1080: left/right edges land exactly on
        // the screen edges, top/bottom overflow (no bars anywhere).
        val tl = presented(1920, 1080, Crop.NONE, true, dx = 0f, dy = 60f)
        val br = presented(1920, 1080, Crop.NONE, true, dx = 1920f, dy = 1020f)
        assertEquals(0f, tl.first, 1f); assertEquals(2400f, br.first, 1f)
        assertTrue("top overflows ${tl.second}", tl.second < 0f)
        assertTrue("bottom overflows ${br.second}", br.second > 1080f)
        // Centre of picture is centre of screen.
        val c = presented(1920, 1080, Crop.NONE, true, dx = 960f, dy = 540f)
        assertEquals(1200f, c.first, 1f); assertEquals(540f, c.second, 1f)
    }

    @Test fun cinemaLetterboxAnd239FillFromPictureArea() {
        // 2.39:1 picture in 16:9 file, 13% bars: picture y 140..940,
        // 2:1 visible x 160..1760 (h=800). Edges must fill screen.
        val crop = Crop(0f, 0.13f, 0f, 0.13f)
        val tl = presented(1920, 1080, crop, true, dx = 160f, dy = 140f)
        val br = presented(1920, 1080, crop, true, dx = 1760f, dy = 940f)
        assertTrue(tl.first <= 1f && br.first >= 2399f)
        assertTrue(tl.second <= 1f && br.second >= 1079f)
        // Native 2.39:1 file 2390x1000: visible 2000x1000 centred.
        val a = presented(2390, 1000, Crop.NONE, true, dx = 195f, dy = 0f)
        val b = presented(2390, 1000, Crop.NONE, true, dx = 2195f, dy = 1000f)
        assertTrue(a.first <= 1f && b.first >= 2399f)
        assertTrue(a.second <= 1f && b.second >= 1079f)
    }

    @Test fun normalModeFitsWithBarsOnlyWhereAspectNeeds() {
        // 16:9 fit on 20:9: full height, side bars 240px each.
        val tl = presented(1920, 1080, Crop.NONE, false, dx = 0f, dy = 0f)
        val br = presented(1920, 1080, Crop.NONE, false, dx = 1920f, dy = 1080f)
        assertEquals(240f, tl.first, 1f); assertEquals(0f, tl.second, 1f)
        assertEquals(2160f, br.first, 1f); assertEquals(1080f, br.second, 1f)
        // Letterbox crop in normal mode: picture area fitted, bars gone.
        val crop = Crop(0f, 0.13f, 0f, 0.13f)
        val p = presented(1920, 1080, crop, false, dx = 0f, dy = 140.4f)
        // Width-limited fit: picture top sits ~40px down, bar removed.
        assertEquals(40.5f, p.second, 2f)
        assertEquals(0f, p.first, 1f)
    }

    @Test fun panMovesCornersAndZoomScalesThem() {
        val centre = presented(1920, 1080, Crop.NONE, true, dx = 960f, dy = 540f)
        val panDown = presented(1920, 1080, Crop.NONE, true,
            panY = 1f, dx = 960f, dy = 540f)
        val panUp = presented(1920, 1080, Crop.NONE, true,
            panY = -1f, dx = 960f, dy = 540f)
        assertTrue("pan moves picture", panUp.second - panDown.second > 80f)
        assertTrue(centre.second in panDown.second..panUp.second)
        // Zoom 2: a point 480px right of centre lands twice as far
        // from screen centre as at zoom 1.
        val z1 = presented(1920, 1080, Crop.NONE, true, dx = 1440f, dy = 540f)
        val z2 = presented(1920, 1080, Crop.NONE, true,
            zoom = 2f, dx = 1440f, dy = 540f)
        assertEquals((z1.first - 1200f) * 2f, z2.first - 1200f, 2f)
        // Pan at zoom still covers the screen at extremes.
        for (pan in listOf(-1f, 1f)) {
            val v = CinemaLayout.visibleRect(1920, 1080, Crop.NONE, 2f, pan, pan)
            val tl = presented(1920, 1080, Crop.NONE, true,
                zoom = 2f, panX = pan, panY = pan, dx = v.x, dy = v.y)
            val br = presented(1920, 1080, Crop.NONE, true,
                zoom = 2f, panX = pan, panY = pan,
                dx = v.x + v.w, dy = v.y + v.h)
            assertTrue(tl.first <= 1f && tl.second <= 1f)
            assertTrue(br.first >= 2399f && br.second >= 1079f)
        }
    }

    @Test fun rotation90PresentsUpright() {
        // Stored 1080x1920, rotate 90 CW to display 1920x1080.
        // Display top-left is stored bottom-left; presented like 16:9.
        val tl = presented(1080, 1920, Crop.NONE, false,
            rotation = 90, dx = 0f, dy = 0f)
        val br = presented(1080, 1920, Crop.NONE, false,
            rotation = 90, dx = 1920f, dy = 1080f)
        assertEquals(240f, tl.first, 1f); assertEquals(0f, tl.second, 1f)
        assertEquals(2160f, br.first, 1f); assertEquals(1080f, br.second, 1f)
        val c = presented(1080, 1920, Crop.NONE, true,
            rotation = 270, dx = 960f, dy = 540f)
        assertEquals(1200f, c.first, 1f); assertEquals(540f, c.second, 1f)
    }

    @Test fun bubbleIntensityIsLiveMutable() {
        val e = BubbleGlassEffect(0.2f)
        e.intensity = 0.9f
        assertEquals(0.9f, e.intensity, 0.001f)
        e.intensity = 5f
        assertEquals(1f, e.intensity, 0.001f)
    }
}
