package app.duovisium.player

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

/**
 * Player surface (Phase 1).
 * Hardware video decoding; FFmpeg audio only as fallback for codecs the
 * phone cannot decode (extension renderer mode ON prefers platform
 * decoders). All aspect ratios fit by default; baked-in black bars are
 * auto-detected (sustained + symmetric, latched per file) and cropped,
 * with a manual override in the controls.
 */
class PlayerActivity : Activity() {

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var cropButton: Button
    private var uri: Uri? = null
    private var title: String = "Video"
    private val latch = CropLatch(needed = 3)
    private var cropEnabled = true
    private var videoW = 0
    private var videoH = 0
    private val handler = Handler(Looper.getMainLooper())
    private var sampling = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        uri = intent.data
        title = intent.getStringExtra(EXTRA_TITLE) ?: uri?.lastPathSegment ?: "Video"
        if (uri == null) { finish(); return }

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        playerView = layoutInflater.inflate(R.layout.player_view, root, false) as PlayerView
        root.addView(playerView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        cropButton = Button(this).apply {
            text = "Bars: Auto"
            textSize = 13f
            setTextColor(Color.parseColor("#F5F4F0"))
            background = getDrawable(R.drawable.card_depth)
            setPadding(28, 10, 28, 10)
            setOnClickListener { toggleCrop() }
        }
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
        lp.setMargins(0, 48, 32, 0)
        root.addView(cropButton, lp)
        setContentView(root)
        hideSystemUi()
    }

    override fun onStart() {
        super.onStart()
        initPlayer()
    }

    override fun onStop() {
        saveResume()
        releasePlayer()
        super.onStop()
    }

    private fun initPlayer() {
        if (player != null) return
        val renderers = DefaultRenderersFactory(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        val p = ExoPlayer.Builder(this, renderers).build()
        player = p
        playerView.player = p
        p.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(size: VideoSize) {
                videoW = size.width; videoH = size.height
                applyCrop(latch.latched ?: Crop.NONE)
                startSampling()
            }
            override fun onPlayerError(error: PlaybackException) {
                val msg = when (error.errorCode) {
                    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
                        "This phone's hardware cannot decode this video. " +
                        "DuoVisium Player does not use software video decoding."
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                        "That file could not be found. It may have moved."
                    else -> "This video could not be played (${error.errorCodeName})."
                }
                Toast.makeText(this@PlayerActivity, msg, Toast.LENGTH_LONG).show()
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) saveResume()
            }
        })
        p.setMediaItem(MediaItem.fromUri(uri!!))
        val resumeAt = ResumeStore.load(this).positionFor(uri.toString())
        p.prepare()
        if (resumeAt > 0) p.seekTo(resumeAt)
        p.playWhenReady = true
    }

    private fun releasePlayer() {
        sampling = false
        handler.removeCallbacksAndMessages(null)
        playerView.player = null
        player?.release()
        player = null
    }

    private fun saveResume() {
        val p = player ?: return
        val u = uri ?: return
        val dur = if (p.duration == C.TIME_UNSET) 0 else p.duration
        val next = ResumeStore.load(this).withPosition(
            ResumeEntry(u.toString(), title, p.currentPosition, dur, System.currentTimeMillis()))
        ResumeStore.save(this, next)
    }

    // ---- black-bar detection + crop ----

    private fun toggleCrop() {
        cropEnabled = !cropEnabled
        cropButton.text = if (cropEnabled) "Bars: Auto" else "Bars: Off"
        if (!cropEnabled) applyCrop(Crop.NONE)
        else { latch.reset(); startSampling() }
    }

    private fun startSampling() {
        if (sampling || !cropEnabled || latch.latched != null) return
        sampling = true
        handler.postDelayed({ sampleOnce() }, 1200)
    }

    private fun sampleOnce() {
        if (!sampling) return
        val p = player
        if (p == null || !cropEnabled || latch.latched != null) { sampling = false; return }
        if (!p.isPlaying) { handler.postDelayed({ sampleOnce() }, 1000); return }
        val texture = findTexture(playerView)
        val bmp = texture?.getBitmap(160, 90)
        if (bmp != null) {
            val crop = BarDetect.detect(rowMeans(bmp), colMeans(bmp))
            bmp.recycle()
            val latched = latch.offer(crop)
            if (latched != null) {
                applyCrop(latched)
                cropButton.text = "Bars: Cropped"
                sampling = false
                return
            }
        }
        handler.postDelayed({ sampleOnce() }, 1500)
    }

    private fun findTexture(v: View): TextureView? {
        if (v is TextureView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findTexture(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun luminance(bmp: Bitmap, x: Int, y: Int): Double {
        val c = bmp.getPixel(x, y)
        return 0.2126 * Color.red(c) + 0.7152 * Color.green(c) + 0.0722 * Color.blue(c)
    }

    private fun rowMeans(bmp: Bitmap): DoubleArray = DoubleArray(bmp.height) { y ->
        var sum = 0.0; var n = 0
        var x = 0
        while (x < bmp.width) { sum += luminance(bmp, x, y); n++; x += 4 }
        sum / n
    }

    private fun colMeans(bmp: Bitmap): DoubleArray = DoubleArray(bmp.width) { x ->
        var sum = 0.0; var n = 0
        var y = 0
        while (y < bmp.height) { sum += luminance(bmp, x, y); n++; y += 4 }
        sum / n
    }

    /** Scale the player view so the detected picture area fills the frame. */
    private fun applyCrop(crop: Crop) {
        if (videoW == 0 || videoH == 0) return
        val parent = playerView.parent as? View ?: return
        val pw = parent.width; val ph = parent.height
        if (pw == 0 || ph == 0) { playerView.post { applyCrop(crop) }; return }
        val picW = videoW * (1f - crop.left - crop.right)
        val picH = videoH * (1f - crop.top - crop.bottom)
        val scale = minOf(pw / picW, ph / picH)
        val viewW = (videoW * scale).toInt()
        val viewH = (videoH * scale).toInt()
        val lp = playerView.layoutParams as FrameLayout.LayoutParams
        lp.width = viewW; lp.height = viewH
        lp.gravity = Gravity.TOP or Gravity.START
        lp.leftMargin = ((pw - picW * scale) / 2 - crop.left * videoW * scale).toInt()
        lp.topMargin = ((ph - picH * scale) / 2 - crop.top * videoH * scale).toInt()
        playerView.layoutParams = lp
    }

    private fun hideSystemUi() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }

    companion object { const val EXTRA_TITLE = "title" }
}
