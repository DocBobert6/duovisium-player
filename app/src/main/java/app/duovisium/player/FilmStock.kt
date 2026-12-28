package app.duovisium.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import kotlin.random.Random

/**
 * Film Stock material (mockup parity, Build 4a): film-black matte metal
 * with fine grain, one light source from the upper left, a bevel
 * highlight along the top edge and shade along the bottom, so surfaces
 * read as layered physical material rather than flat slabs. Rendered
 * once per bounds size into a cached bitmap; drawing is a blit.
 */
class FilmSurfaceDrawable(
    private val top: Int,
    private val bottom: Int,
    private val radiusPx: Float,
    private val stroke: Int = Color.parseColor("#3D3D3F"),
    private val light: Float = 1f
) : Drawable() {
    private var cached: Bitmap? = null
    private var cachedW = 0
    private var cachedH = 0
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        if (bounds.width() != cachedW || bounds.height() != cachedH) {
            cached?.recycle(); cached = null
        }
    }

    private fun render(w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val rect = RectF(0f, 0f, w.toFloat(), h.toFloat())
        val path = Path().apply { addRoundRect(rect, radiusPx, radiusPx, Path.Direction.CW) }
        c.clipPath(path)
        // Base matte metal, lit from above.
        paint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), top, bottom, Shader.TileMode.CLAMP)
        paint.style = Paint.Style.FILL
        c.drawRect(rect, paint)
        // Single light source, upper left.
        val lightR = maxOf(w, h) * 0.9f
        paint.shader = RadialGradient(w * 0.18f, -h * 0.25f, lightR,
            Color.argb((72 * light).toInt(), 255, 255, 250),
            Color.argb(0, 255, 255, 250), Shader.TileMode.CLAMP)
        c.drawRect(rect, paint)
        paint.shader = null
        // Fine grain — the texture of the material itself.
        val rnd = Random(0xD001)
        val dots = (w * h / 90).coerceIn(200, 9000)
        for (i in 0 until dots) {
            val x = rnd.nextFloat() * w
            val y = rnd.nextFloat() * h
            val a = rnd.nextInt(10, 38)
            paint.color = if (rnd.nextBoolean())
                Color.argb(a, 255, 255, 255) else Color.argb(a, 0, 0, 0)
            c.drawPoint(x, y, paint)
        }
        // Bevel: highlight where light catches the top edge, shade below.
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.4f
        paint.color = Color.argb(140, 255, 255, 255)
        c.drawLine(radiusPx, 0.8f, w - radiusPx, 0.8f, paint)
        paint.color = Color.argb(120, 0, 0, 0)
        c.drawLine(radiusPx, h - 0.8f, w - radiusPx, h - 0.8f, paint)
        // Hairline edge.
        paint.strokeWidth = 1f
        paint.color = stroke
        val inset = RectF(0.5f, 0.5f, w - 0.5f, h - 0.5f)
        c.drawRoundRect(inset, radiusPx, radiusPx, paint)
        return bmp
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        if (cached == null) {
            cached = render(b.width(), b.height())
            cachedW = b.width(); cachedH = b.height()
        }
        canvas.drawBitmap(cached!!, b.left.toFloat(), b.top.toFloat(), null)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

object FilmStock {
    val INK: Int = Color.parseColor("#F5F4F0")
    val DIM: Int = Color.parseColor("#B8B7B2")
    val FAINT: Int = Color.parseColor("#8E8D89")
    val RED: Int = Color.parseColor("#D8232A")

    fun dp(ctx: Context, v: Int): Int =
        (v * ctx.resources.displayMetrics.density).toInt()

    fun card(ctx: Context, radius: Int = 14): FilmSurfaceDrawable =
        FilmSurfaceDrawable(Color.parseColor("#262627"), Color.parseColor("#131314"),
            dp(ctx, radius).toFloat())

    fun raised(ctx: Context, radius: Int = 12): FilmSurfaceDrawable =
        FilmSurfaceDrawable(Color.parseColor("#333334"), Color.parseColor("#1C1C1D"),
            dp(ctx, radius).toFloat())

    fun primary(ctx: Context, radius: Int = 12): FilmSurfaceDrawable =
        FilmSurfaceDrawable(Color.parseColor("#FFFFFF"), Color.parseColor("#D8D5CC"),
            dp(ctx, radius).toFloat(), stroke = Color.parseColor("#B9B6AC"), light = 0.6f)

    fun pill(ctx: Context): FilmSurfaceDrawable =
        FilmSurfaceDrawable(Color.parseColor("#2B2B2C"), Color.parseColor("#171718"),
            dp(ctx, 24).toFloat())

    /** Full-screen room: near-black with a soft pool of projector light. */
    fun room(ctx: Context): FilmSurfaceDrawable =
        FilmSurfaceDrawable(Color.parseColor("#171718"), Color.parseColor("#080809"),
            0f, stroke = Color.TRANSPARENT, light = 0.8f)
}

/** Film perforation strip, as on the mockup's hero, tiles and frame edge. */
class PerforationView(ctx: Context, private val vertical: Boolean = true) : View(ctx) {
    private val hole = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#C9C7BF")
    }
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(140, 0, 0, 0)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = resources.displayMetrics.density
        val holeW = 7f * d
        val holeH = 5f * d
        val step = 13f * d
        if (vertical) {
            val x = (width - holeW) / 2f
            var y = 6f * d
            while (y + holeH < height - 4f * d) {
                canvas.drawRoundRect(RectF(x, y + 1f, x + holeW, y + holeH + 1f),
                    1.5f * d, 1.5f * d, shade)
                canvas.drawRoundRect(RectF(x, y, x + holeW, y + holeH),
                    1.5f * d, 1.5f * d, hole)
                y += step
            }
        } else {
            val y = (height - holeH) / 2f
            var x = 8f * d
            while (x + holeW < width - 6f * d) {
                canvas.drawRoundRect(RectF(x, y + 1f, x + holeW, y + holeH + 1f),
                    1.5f * d, 1.5f * d, shade)
                canvas.drawRoundRect(RectF(x, y, x + holeW, y + holeH),
                    1.5f * d, 1.5f * d, hole)
                x += step + 4f * d
            }
        }
    }
}

/** Thin progress line with the mockup's signal-red tip. */
class FilmProgressView(ctx: Context, var fraction: Float = 0f) : View(ctx) {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3A3A3B"); strokeCap = Paint.Cap.ROUND
    }
    private val done = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = FilmStock.INK; strokeCap = Paint.Cap.ROUND
    }
    private val tip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = FilmStock.RED }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = resources.displayMetrics.density
        val y = height / 2f
        track.strokeWidth = 2.5f * d; done.strokeWidth = 2.5f * d
        canvas.drawLine(0f, y, width.toFloat(), y, track)
        val x = width * fraction.coerceIn(0f, 1f)
        if (x > 0f) canvas.drawLine(0f, y, x, y, done)
        if (fraction in 0.001f..0.999f)
            canvas.drawCircle(x, y, 3f * d, tip)
    }
}

/** Decision 31: status + nav bars hidden at all times, whole app.
 *  Edge swipe reveals them transiently, as Android insists. */
object Immersive {
    fun apply(activity: android.app.Activity) {
        val window = activity.window
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { c ->
                c.hide(android.view.WindowInsets.Type.statusBars() or
                    android.view.WindowInsets.Type.navigationBars())
                c.systemBarsBehavior =
                    android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        }
    }
}
