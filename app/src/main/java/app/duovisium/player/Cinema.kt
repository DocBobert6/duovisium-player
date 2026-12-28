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

    /** Pan range in screen px for drag reframing at current zoom. */
    fun panRangePx(parentW: Int, parentH: Int, videoW: Int, videoH: Int,
                   crop: Crop, zoom: Float): Pair<Float, Float> {
        val v = visibleRect(videoW, videoH, crop, zoom, 0f, 0f)
        val scale = maxOf(parentW / v.w, parentH / v.h)
        val picW = videoW * (1f - crop.left - crop.right)
        val picH = videoH * (1f - crop.top - crop.bottom)
        return ((picW - v.w) / 2f * scale) to ((picH - v.h) / 2f * scale)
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

/**
 * Presented-geometry maths for our own TextureView surface (0.4.2
 * surface-layer rewrite). No PlayerView, no AspectRatioFrameLayout,
 * no resize modes, no view scale/translation: the TextureView is
 * exactly match-parent and this affine is applied with
 * TextureView.setTransform, which maps the content (initially the
 * whole frame stretched to the view bounds) in view pixels.
 *
 * The affine is (a, b, c, d, tx, ty): screenX = a*x + b*y + tx,
 * screenY = c*x + d*y + ty, where (x, y) is where a frame pixel sits
 * under the identity transform. Tests assert where the visible
 * picture corners actually land on screen, not intermediate maths.
 *
 * Why the old chain failed on device (0.4.0/0.4.1): configuring
 * Media3 video effects (even an empty list, before prepare) stops
 * onVideoSizeChanged being delivered (androidx/media#2284), so the
 * video size stayed 0 and every geometry path early-returned.
 * Geometry now takes its size from the selected track format and is
 * presented by a matrix we own end to end.
 */
object SurfaceGeometry {
    data class Affine(val a: Float, val b: Float, val c: Float,
                      val d: Float, val tx: Float, val ty: Float) {
        fun mapX(x: Float, y: Float) = a * x + b * y + tx
        fun mapY(x: Float, y: Float) = c * x + d * y + ty
    }

    /** Display-orientation dimensions for a stored frame. */
    fun displaySize(videoW: Int, videoH: Int, rotation: Int): Pair<Int, Int> =
        if (rotation == 90 || rotation == 270) videoH to videoW else videoW to videoH

    /**
     * Affine presenting [crop]-trimmed picture fitted (normal mode) or
     * the 2:1 Cinema visible rect crop-filled to the whole view
     * (Cinema mode, zoom/pan reframing inside the picture area).
     * [rotation] is VideoSize.unappliedRotationDegrees / format
     * rotationDegrees: degrees clockwise to display correctly.
     */
    fun affine(viewW: Int, viewH: Int, videoW: Int, videoH: Int,
               rotation: Int, crop: Crop, cinema: Boolean,
               zoom: Float, panX: Float, panY: Float): Affine {
        if (viewW <= 0 || viewH <= 0 || videoW <= 0 || videoH <= 0)
            return Affine(1f, 0f, 0f, 1f, 0f, 0f)
        val (dw, dh) = displaySize(videoW, videoH, rotation)
        val v = if (cinema) CinemaLayout.visibleRect(dw, dh, crop, zoom, panX, panY)
            else CinemaLayout.Visible(crop.left * dw, crop.top * dh,
                dw * (1f - crop.left - crop.right),
                dh * (1f - crop.top - crop.bottom))
        // Cinema fills the screen (crop); normal mode fits inside it.
        val k = if (cinema) maxOf(viewW / v.w, viewH / v.h)
            else minOf(viewW / v.w, viewH / v.h)
        val offX = (viewW - v.w * k) / 2f - v.x * k
        val offY = (viewH - v.h * k) / 2f - v.y * k
        // Display pixel (dx, dy) -> screen: (k*dx + offX, k*dy + offY).
        // Stored frame pixel (fx, fy) -> display pixel, per rotation.
        // Identity-transform view coords: x = fx/videoW*viewW,
        // y = fy/videoH*viewH, so fx = x*videoW/viewW etc.
        val sx = videoW.toFloat() / viewW
        val sy = videoH.toFloat() / viewH
        return when (((rotation % 360) + 360) % 360) {
            90 -> Affine(0f, -k * sy, k * sx, 0f,
                k * videoH + offX, offY)
            180 -> Affine(-k * sx, 0f, 0f, -k * sy,
                k * videoW + offX, k * videoH + offY)
            270 -> Affine(0f, k * sy, -k * sx, 0f,
                offX, k * videoW + offY)
            else -> Affine(k * sx, 0f, 0f, k * sy, offX, offY)
        }
    }

    /** Where a display-orientation picture point lands on screen. */
    fun presented(viewW: Int, viewH: Int, videoW: Int, videoH: Int,
                  rotation: Int, crop: Crop, cinema: Boolean,
                  zoom: Float, panX: Float, panY: Float,
                  dispX: Float, dispY: Float): Pair<Float, Float> {
        val m = affine(viewW, viewH, videoW, videoH, rotation, crop,
            cinema, zoom, panX, panY)
        // Display point -> stored frame pixel -> identity view coords.
        val (fx, fy) = when (((rotation % 360) + 360) % 360) {
            90 -> dispY to (videoH - dispX)
            180 -> (videoW - dispX) to (videoH - dispY)
            270 -> (videoW - dispY) to dispX
            else -> dispX to dispY
        }
        val x = fx / videoW * viewW
        val y = fy / videoH * viewH
        return m.mapX(x, y) to m.mapY(x, y)
    }
}
