package app.duovisium.player

/**
 * Baked-in black-bar detection (spec decision 5).
 * Pure logic, unit-tested: given per-row and per-column mean luminance
 * (0..255) of a sampled frame, find sustained, symmetric black bars.
 * A bar must be near-black, at least [MIN_FRACTION] of the dimension,
 * and matched on the opposite side within tolerance. Anything else
 * (dark scenes, asymmetric mattes, subtitles in bars) yields no crop.
 */
data class Crop(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val isNone get() = left == 0f && top == 0f && right == 0f && bottom == 0f
    companion object { val NONE = Crop(0f, 0f, 0f, 0f) }
}

object BarDetect {
    const val BLACK_LEVEL = 16.0      // mean luminance at/below this = black
    const val MIN_FRACTION = 0.02     // ignore slivers under 2%
    const val MAX_FRACTION = 0.30     // never crop more than 30% a side
    const val SYMMETRY_TOL = 0.02     // opposite bars must match within 2%

    private fun leadingBar(means: DoubleArray): Int {
        var n = 0
        while (n < means.size && means[n] <= BLACK_LEVEL) n++
        return n
    }

    private fun axisCrop(means: DoubleArray): Pair<Float, Float> {
        if (means.isEmpty()) return 0f to 0f
        val lead = leadingBar(means)
        val trail = leadingBar(means.reversedArray())
        val size = means.size.toDouble()
        val lf = lead / size
        val tf = trail / size
        if (lf < MIN_FRACTION || tf < MIN_FRACTION) return 0f to 0f
        if (lf > MAX_FRACTION || tf > MAX_FRACTION) return 0f to 0f
        if (kotlin.math.abs(lf - tf) > SYMMETRY_TOL) return 0f to 0f
        // Use the smaller side for both: symmetric crop, never eats picture.
        val f = minOf(lf, tf).toFloat()
        return f to f
    }

    fun detect(rowMeans: DoubleArray, colMeans: DoubleArray): Crop {
        val (top, bottom) = axisCrop(rowMeans)
        val (left, right) = axisCrop(colMeans)
        return Crop(left, top, right, bottom)
    }
}

/**
 * Sustained-detection latch: a crop is only applied after the same
 * detection repeats [needed] times, then it latches for the file.
 * Manual override always wins (handled by caller clearing the latch).
 */
class CropLatch(private val needed: Int = 3) {
    var latched: Crop? = null; private set
    private var candidate: Crop? = null
    private var count = 0

    fun offer(c: Crop): Crop? {
        latched?.let { return it }
        if (c.isNone) { candidate = null; count = 0; return null }
        if (candidate != null && close(candidate!!, c)) count++ else { candidate = c; count = 1 }
        if (count >= needed) latched = candidate
        return latched
    }

    fun reset() { latched = null; candidate = null; count = 0 }

    private fun close(a: Crop, b: Crop): Boolean =
        kotlin.math.abs(a.top - b.top) < 0.01f && kotlin.math.abs(a.left - b.left) < 0.01f
}

/** Pure layout maths for the cropped player surface (unit-tested).
 *  The surface is sized to the whole video scaled so the detected
 *  picture area fits the screen, then offset so that picture area is
 *  centred. The PlayerView must use resize_mode=fill: with "fit" it
 *  letterboxes a second time inside this already-sized surface, which
 *  was the 0.1.1 landscape defect (video small and offset). */
object CropLayout {
    data class Box(val width: Int, val height: Int, val left: Int, val top: Int)
    fun compute(parentW: Int, parentH: Int, videoW: Int, videoH: Int, crop: Crop): Box {
        val picW = videoW * (1f - crop.left - crop.right)
        val picH = videoH * (1f - crop.top - crop.bottom)
        val scale = minOf(parentW / picW, parentH / picH)
        return Box(
            (videoW * scale).toInt(), (videoH * scale).toInt(),
            ((parentW - picW * scale) / 2 - crop.left * videoW * scale).toInt(),
            ((parentH - picH * scale) / 2 - crop.top * videoH * scale).toInt())
    }
}
