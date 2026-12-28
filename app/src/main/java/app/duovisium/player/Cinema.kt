package app.duovisium.player

import android.content.Context
import kotlin.math.abs

/**
 * Cinema Mode state + presets (spec decisions 3,4,11,12,22,23,24).
 * Laghu state/policy pattern: immutable values, host persists snapshots
 * (mirrored in state/cinema.laghu; no compiled Laghu module claimed).
 *
 * One toggle switches 2:1 framing + cinema audio together. Cinema,
 * preset, Night and zoom/pan are remembered per video; global defaults
 * live in settings. No genre auto-detection.
 */
enum class CinemaPreset(val label: String) {
    DRAMA("Drama"), COMEDY("Comedy"), HORROR("Horror"), ACTION("Action"),
    SPECTACLE("Spectacle"), MUSIC("Music / concert"), THEATRE("Theatre / stage"),
    DOCUMENTARY("Documentary / speech"), ANIMATION("Animation / family"),
    CLASSIC("Classic / mono"), CUSTOM("Custom");

    companion object {
        fun fromName(n: String?): CinemaPreset =
            entries.firstOrNull { it.name == n } ?: DRAMA
    }
}

/** DSP amounts for a preset, before intensity scaling. All 0..1-ish. */
data class CinemaParams(
    val width: Float,        // stereo widening amount (side gain added)
    val room: Float,         // early-reflection + tail wet amount
    val dialogue: Float,     // centre/dialogue lift amount
    val levelling: Float,    // loudness normalisation strength (0 = dynamics untouched)
    val bass: Float,         // low-shelf weight
    val presence: Float,     // presence shelf
    val mono: Boolean = false,
    val hfRoll: Float = 0f   // gentle high-frequency rolloff (classic)
)

object CinemaPresets {
    fun params(p: CinemaPreset): CinemaParams = when (p) {
        CinemaPreset.DRAMA -> CinemaParams(0.35f, 0.35f, 0.55f, 0.7f, 0.15f, 0.25f)
        CinemaPreset.COMEDY -> CinemaParams(0.30f, 0.25f, 0.65f, 0.8f, 0.05f, 0.35f)
        // Horror: dynamics untouched — no loudness flattening (decision 24).
        CinemaPreset.HORROR -> CinemaParams(0.55f, 0.45f, 0.25f, 0f, 0.35f, 0.10f)
        CinemaPreset.ACTION -> CinemaParams(0.60f, 0.35f, 0.40f, 0.6f, 0.55f, 0.20f)
        CinemaPreset.SPECTACLE -> CinemaParams(0.75f, 0.55f, 0.35f, 0.6f, 0.50f, 0.25f)
        CinemaPreset.MUSIC -> CinemaParams(0.20f, 0.30f, 0f, 0.3f, 0.20f, 0.15f)
        CinemaPreset.THEATRE -> CinemaParams(0.40f, 0.65f, 0.50f, 0.5f, 0.10f, 0.30f)
        CinemaPreset.DOCUMENTARY -> CinemaParams(0.05f, 0.10f, 0.90f, 0.9f, 0f, 0.45f)
        CinemaPreset.ANIMATION -> CinemaParams(0.45f, 0.30f, 0.60f, 0.8f, 0.25f, 0.30f)
        CinemaPreset.CLASSIC -> CinemaParams(0f, 0.20f, 0.40f, 0.7f, 0.10f, 0.10f,
            mono = true, hfRoll = 0.6f)
        CinemaPreset.CUSTOM -> CinemaParams(0.40f, 0.40f, 0.50f, 0.7f, 0.25f, 0.25f)
    }

    /** Intensity slider (decision 23) fine-tunes within the preset:
     *  0 = barely-there, 0.55 = as authored, 1 = full. */
    fun scaled(p: CinemaPreset, intensity: Float): CinemaParams {
        val b = params(p)
        val k = 0.25f + intensity.coerceIn(0f, 1f) * 1.35f
        return b.copy(
            width = b.width * k, room = b.room * k,
            dialogue = b.dialogue * (0.5f + intensity.coerceIn(0f, 1f)),
            bass = b.bass * k, presence = b.presence * k)
    }
}

data class CinemaSettings(
    val defaultOn: Boolean = false,
    val preset: CinemaPreset = CinemaPreset.DRAMA,
    val night: Boolean = false,
    val intensity: Float = 0.55f,
    val bubbleOn: Boolean = false,      // Bubble Glass, off by default (D30)
    val bubbleIntensity: Float = 0.55f
)

data class CinemaPerVideo(
    val uri: String,
    val on: Boolean? = null,           // null = follow global default
    val preset: CinemaPreset? = null,  // null = follow global default
    val night: Boolean? = null,
    val zoom: Float = 1f,
    val panX: Float = 0f,              // -1..1 within available pan range
    val panY: Float = 0f,
    val bubbleOn: Boolean? = null      // null = follow global Bubble Glass
)

data class CinemaState(
    val settings: CinemaSettings = CinemaSettings(),
    val perVideo: List<CinemaPerVideo> = emptyList()
) {
    fun forVideo(uri: String): CinemaPerVideo =
        perVideo.firstOrNull { it.uri == uri } ?: CinemaPerVideo(uri)
    fun withVideo(v: CinemaPerVideo): CinemaState =
        copy(perVideo = (listOf(v) + perVideo.filter { it.uri != v.uri }).take(200))
    fun cinemaOn(uri: String): Boolean = forVideo(uri).on ?: settings.defaultOn
    fun presetFor(uri: String): CinemaPreset = forVideo(uri).preset ?: settings.preset
    fun nightFor(uri: String): Boolean = forVideo(uri).night ?: settings.night
    fun bubbleFor(uri: String): Boolean = forVideo(uri).bubbleOn ?: settings.bubbleOn
}

object CinemaStore {
    private const val PREFS = "duovisium_state"
    private const val KEY = "cinema_v1"
    private const val SEP = "\u001F"
    private const val REC = "\u001E"

    fun load(ctx: Context): CinemaState {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, "") ?: ""
        if (raw.isEmpty()) return CinemaState()
        val recs = raw.split(REC)
        val s = recs.firstOrNull()?.split(SEP) ?: return CinemaState()
        val settings = if (s.size >= 4) CinemaSettings(
            s[0] == "1", CinemaPreset.fromName(s[1]), s[2] == "1",
            s[3].toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.55f,
            if (s.size >= 5) s[4] == "1" else false,
            if (s.size >= 6) s[5].toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.55f else 0.55f)
        else CinemaSettings()
        val per = recs.drop(1).mapNotNull { rec ->
            val p = rec.split(SEP)
            if (p.size < 7) null else CinemaPerVideo(
                p[0],
                if (p[1].isEmpty()) null else p[1] == "1",
                if (p[2].isEmpty()) null else CinemaPreset.fromName(p[2]),
                if (p[3].isEmpty()) null else p[3] == "1",
                p[4].toFloatOrNull()?.coerceIn(1f, 3f) ?: 1f,
                p[5].toFloatOrNull()?.coerceIn(-1f, 1f) ?: 0f,
                p[6].toFloatOrNull()?.coerceIn(-1f, 1f) ?: 0f,
                if (p.size < 8 || p[7].isEmpty()) null else p[7] == "1")
        }
        return CinemaState(settings, per)
    }

    fun save(ctx: Context, state: CinemaState) {
        val s = state.settings
        val head = listOf(if (s.defaultOn) "1" else "0", s.preset.name,
            if (s.night) "1" else "0", s.intensity.toString(),
            if (s.bubbleOn) "1" else "0", s.bubbleIntensity.toString()).joinToString(SEP)
        val body = state.perVideo.joinToString(REC) { v ->
            listOf(v.uri.replace(SEP, " ").replace(REC, " "),
                v.on?.let { if (it) "1" else "0" } ?: "",
                v.preset?.name ?: "",
                v.night?.let { if (it) "1" else "0" } ?: "",
                v.zoom.toString(), v.panX.toString(), v.panY.toString(),
                v.bubbleOn?.let { if (it) "1" else "0" } ?: "")
                .joinToString(SEP)
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, if (body.isEmpty()) head else head + REC + body).apply()
    }
}

/**
 * Cinema framing maths (decisions 3,4,5): crop to fill 2:1 from the
 * detected real picture area, then pinch-zoom + drag-pan reframe.
 * Pure and unit-tested. The visible rect is the largest 2:1 rect inside
 * the picture area, shrunk by zoom and offset by pan (clamped so it
 * never leaves the picture). The surface box scales the whole video so
 * that visible rect fits the screen, centred.
 */
object CinemaLayout {
    const val TARGET_ASPECT = 2f

    data class Visible(val x: Float, val y: Float, val w: Float, val h: Float)

    fun visibleRect(videoW: Int, videoH: Int, crop: Crop,
                    zoom: Float, panX: Float, panY: Float): Visible {
        val picX = crop.left * videoW
        val picY = crop.top * videoH
        val picW = videoW * (1f - crop.left - crop.right)
        val picH = videoH * (1f - crop.top - crop.bottom)
        var vw = picW
        var vh = picW / TARGET_ASPECT
        if (vh > picH) { vh = picH; vw = picH * TARGET_ASPECT }
        val z = zoom.coerceIn(1f, 3f)
        vw /= z; vh /= z
        val maxOffX = (picW - vw) / 2f
        val maxOffY = (picH - vh) / 2f
        val cx = picX + picW / 2f + panX.coerceIn(-1f, 1f) * maxOffX
        val cy = picY + picH / 2f + panY.coerceIn(-1f, 1f) * maxOffY
        return Visible(cx - vw / 2f, cy - vh / 2f, vw, vh)
    }

    fun compute(parentW: Int, parentH: Int, videoW: Int, videoH: Int,
                crop: Crop, zoom: Float, panX: Float, panY: Float): CropLayout.Box {
        val v = visibleRect(videoW, videoH, crop, zoom, panX, panY)
        // Crop-FILL: scale so the 2:1 frame covers the whole screen.
        // Fit (min) left side bars on wider-than-2:1 phones and Cinema
        // never filled the screen (Robert's 0.3.0 device defect).
        val scale = maxOf(parentW / v.w, parentH / v.h)
        return CropLayout.Box(
            (videoW * scale).toInt(), (videoH * scale).toInt(),
            ((parentW - v.w * scale) / 2f - v.x * scale).toInt(),
            ((parentH - v.h * scale) / 2f - v.y * scale).toInt())
    }

    /** Pan delta in screen px -> normalised pan change at current scale. */
    fun panDelta(dxPx: Float, dyPx: Float, parentW: Int, parentH: Int,
                 videoW: Int, videoH: Int, crop: Crop, zoom: Float): Pair<Float, Float> {
        val v = visibleRect(videoW, videoH, crop, zoom, 0f, 0f)
        val scale = maxOf(parentW / v.w, parentH / v.h)
        val picW = videoW * (1f - crop.left - crop.right)
        val picH = videoH * (1f - crop.top - crop.bottom)
        val rangeX = (picW - v.w) / 2f * scale
        val rangeY = (picH - v.h) / 2f * scale
        // Dragging the picture right reveals its left: pan moves opposite.
        val dpx = if (rangeX > 1f) -dxPx / rangeX else 0f
        val dpy = if (rangeY > 1f) -dyPx / rangeY else 0f
        return dpx to dpy
    }

    /** Screen-px pan range at zoom 1 (for view-transform reframing,
     *  which avoids relayout stutter while pinching/dragging). */
    fun panRangePx(parentW: Int, parentH: Int, videoW: Int, videoH: Int,
                   crop: Crop): Pair<Float, Float> {
        val v = visibleRect(videoW, videoH, crop, 1f, 0f, 0f)
        val scale = maxOf(parentW / v.w, parentH / v.h)
        val picW = videoW * (1f - crop.left - crop.right)
        val picH = videoH * (1f - crop.top - crop.bottom)
        return ((picW - v.w) / 2f * scale) to ((picH - v.h) / 2f * scale)
    }

    /** View transform for Cinema on a match-parent PlayerView whose
     *  resize mode is ZOOM (centre-crop fill). The old path sized the
     *  PlayerView to an oversized box with negative margins and scaled
     *  that box; on device the internal AspectRatioFrameLayout /
     *  TextureView chain did not present that box as computed, so
     *  Cinema did not fill and zoom/pan transforms acted on a surface
     *  that was not where the maths assumed. Now the view always
     *  exactly covers the screen, ZOOM fills it, and reframing is a
     *  plain scale/translate of a known-size view. Base scale lifts
     *  the 2.22:1 screen crop back toward the 2:1 frame, giving real
     *  vertical pan headroom at zoom 1. */
    data class Transform(val scale: Float, val tx: Float, val ty: Float)
    fun transform(parentW: Int, parentH: Int, zoom: Float,
                  panX: Float, panY: Float): Transform {
        if (parentW <= 0 || parentH <= 0) return Transform(1f, 0f, 0f)
        val screenAspect = parentW.toFloat() / parentH
        val base = maxOf(1f, screenAspect / TARGET_ASPECT)
        val scale = base * zoom.coerceIn(1f, 3f)
        val headX = parentW * (scale - 1f) / 2f
        val headY = parentH * (scale - 1f) / 2f
        return Transform(scale,
            -panX.coerceIn(-1f, 1f) * headX,
            -panY.coerceIn(-1f, 1f) * headY)
    }
    /** Does the transformed match-parent view cover the screen? */
    fun covers(parentW: Int, parentH: Int, t: Transform): Boolean {
        val w = parentW * t.scale; val h = parentH * t.scale
        val left = (parentW - w) / 2f + t.tx
        val top = (parentH - h) / 2f + t.ty
        return left <= 0.5f && top <= 0.5f &&
            left + w >= parentW - 0.5f && top + h >= parentH - 0.5f
    }

    fun aspectOf(v: Visible): Float = if (v.h == 0f) 0f else v.w / v.h
    fun panIsClamped(v: Visible, videoW: Int, videoH: Int, crop: Crop): Boolean {
        val picX = crop.left * videoW; val picY = crop.top * videoH
        val picW = videoW * (1f - crop.left - crop.right)
        val picH = videoH * (1f - crop.top - crop.bottom)
        return v.x >= picX - 0.5f && v.y >= picY - 0.5f &&
            v.x + v.w <= picX + picW + 0.5f && v.y + v.h <= picY + picH + 0.5f &&
            abs(aspectOf(v) - TARGET_ASPECT) < 0.01f
    }
}
