package app.duovisium.player

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.app.AlertDialog
import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.common.audio.AudioProcessor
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
    private lateinit var overlay: LinearLayout
    private lateinit var playButton: Button
    private lateinit var seekBar: SeekBar
    private lateinit var timeLabel: TextView
    private lateinit var titleLabel: TextView
    private var scrubbing = false
    private var uri: Uri? = null
    private var title: String = "Video"
    private var queueUris: List<String> = emptyList()
    private var queueTitles: List<String> = emptyList()
    private val latch = CropLatch(needed = 3)
    private var cropEnabled = true
    private var videoW = 0
    private var videoH = 0
    private val handler = Handler(Looper.getMainLooper())
    private var sampling = false
    // Cinema Mode (Phase 3)
    private val cinemaAudio = CinemaAudioProcessor()
    private var cinemaState = CinemaState()
    private var cinemaOn = false
    private var zoomEnabled = false
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    private lateinit var cinemaButton: Button
    private lateinit var zoomButton: Button
    private lateinit var presetButton: Button
    private lateinit var nightButton: Button
    private var audioManager: AudioManager? = null
    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) { updateVoicing() }
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) { updateVoicing() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        uri = intent.data
        title = intent.getStringExtra(EXTRA_TITLE) ?: uri?.lastPathSegment ?: "Video"
        queueUris = intent.getStringArrayExtra(EXTRA_QUEUE_URIS)?.toList() ?: emptyList()
        queueTitles = intent.getStringArrayExtra(EXTRA_QUEUE_TITLES)?.toList() ?: emptyList()
        if (uri == null) { finish(); return }

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        playerView = layoutInflater.inflate(R.layout.player_view, root, false) as PlayerView
        root.addView(playerView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Custom Film Stock controls overlay (not the stock Media3 look).
        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()
        fun shape(top: String, bottom: String) = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.parseColor(top), Color.parseColor(bottom))).apply {
            cornerRadius = 12.dp().toFloat()
            setStroke(1.dp(), Color.parseColor("#454547"))
        }
        fun ctl(text: String, size: Float = 14f) = Button(this).apply {
            this.text = text; textSize = size; isAllCaps = false
            setTextColor(Color.parseColor("#F5F4F0"))
            background = shape("#2E2E2F", "#1C1C1D")
            elevation = 5.dp().toFloat()
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            setPadding(10.dp(), 0, 10.dp(), 0)
        }
        cropButton = ctl("Bars: Auto", 13f).apply { setOnClickListener { toggleCrop() } }
        cinemaButton = ctl("Cinema: Off", 13f).apply { setOnClickListener { toggleCinema() } }
        zoomButton = ctl("Zoom", 13f).apply { setOnClickListener { toggleZoom() } }
        presetButton = ctl("Drama", 13f).apply { setOnClickListener { presetDialog() } }
        nightButton = ctl("Night", 13f).apply { setOnClickListener { toggleNight() } }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(16.dp(), 10.dp(), 16.dp(), 0)
            titleLabel = TextView(this@PlayerActivity).apply {
                text = title; textSize = 15f; maxLines = 1
                setTextColor(Color.parseColor("#F5F4F0"))
            }
            addView(titleLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(cinemaButton, LinearLayout.LayoutParams(112.dp(), 38.dp()).apply { rightMargin = 8.dp() })
            addView(presetButton, LinearLayout.LayoutParams(118.dp(), 38.dp()).apply { rightMargin = 8.dp() })
            addView(nightButton, LinearLayout.LayoutParams(72.dp(), 38.dp()).apply { rightMargin = 8.dp() })
            addView(zoomButton, LinearLayout.LayoutParams(72.dp(), 38.dp()).apply { rightMargin = 8.dp() })
            addView(cropButton, LinearLayout.LayoutParams(118.dp(), 38.dp()))
        }
        playButton = ctl("\u275A\u275A", 17f).apply {
            setOnClickListener {
                player?.let { if (it.isPlaying) it.pause() else it.play() }
                showOverlay()
            }
        }
        val back = ctl("-10").apply { setOnClickListener { player?.seekTo((player!!.currentPosition - 10_000).coerceAtLeast(0)); showOverlay() } }
        val fwd = ctl("+10").apply { setOnClickListener { player?.seekTo(player!!.currentPosition + 10_000); showOverlay() } }
        timeLabel = TextView(this).apply {
            text = "0:00"; textSize = 12.5f; maxLines = 1; setTextColor(Color.parseColor("#F5F4F0"))
            setPadding(12.dp(), 0, 4.dp(), 0)
        }
        seekBar = SeekBar(this).apply {
            max = 1000
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) player?.let { if (it.duration > 0) timeLabel.text = fmt(it.duration * progress / 1000) }
                }
                override fun onStartTrackingTouch(sb: SeekBar) { scrubbing = true }
                override fun onStopTrackingTouch(sb: SeekBar) {
                    scrubbing = false
                    player?.let { if (it.duration > 0) it.seekTo(it.duration * sb.progress / 1000) }
                    showOverlay()
                }
            })
        }
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = shape("#262627", "#151516")
            elevation = 8.dp().toFloat()
            setPadding(10.dp(), 7.dp(), 14.dp(), 7.dp())
            addView(back, LinearLayout.LayoutParams(54.dp(), 42.dp()))
            addView(playButton, LinearLayout.LayoutParams(58.dp(), 42.dp()).apply {
                leftMargin = 8.dp(); rightMargin = 8.dp() })
            addView(fwd, LinearLayout.LayoutParams(54.dp(), 42.dp()))
            addView(timeLabel)
            addView(seekBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(topBar)
            addView(View(this@PlayerActivity), LinearLayout.LayoutParams(1, 0, 1f))
            val blp = LinearLayout.LayoutParams(
                minOf(resources.displayMetrics.widthPixels - 32.dp(), 760.dp()),
                ViewGroup.LayoutParams.WRAP_CONTENT)
            blp.gravity = Gravity.CENTER_HORIZONTAL
            blp.setMargins(16.dp(), 0, 16.dp(), 14.dp())
            addView(bottomBar, blp)
        }
        root.addView(overlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        installGestures(root)
        setContentView(root)
        loadCinemaForCurrent()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        updateVoicing()
        hideSystemUi()
    }

    override fun onStart() {
        super.onStart()
        audioManager?.registerAudioDeviceCallback(deviceCallback, handler)
        updateVoicing()
        initPlayer()
    }

    override fun onPause() {
        // Save before MainActivity resumes, so Continue watching is fresh
        // the moment Robert returns home (0.1.1 saved too late, in onStop).
        saveResume()
        super.onPause()
    }

    override fun onStop() {
        saveCinema()
        audioManager?.unregisterAudioDeviceCallback(deviceCallback)
        saveResume()
        releasePlayer()
        super.onStop()
    }

    private fun initPlayer() {
        if (player != null) return
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context, enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): androidx.media3.exoplayer.audio.AudioSink =
                DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf<AudioProcessor>(cinemaAudio))
                    .build()
        }.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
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
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                // Folder playlist advanced: follow title/uri, reset crop latch.
                val idx = p.currentMediaItemIndex
                if (queueUris.isNotEmpty() && idx in queueUris.indices) {
                    uri = Uri.parse(queueUris[idx])
                    title = queueTitles.getOrElse(idx) { title }
                    titleLabel.text = title
                    latch.reset(); cropEnabled = true
                    cropButton.text = "Bars: Auto"
                    loadCinemaForCurrent()
                }
            }
        })
        if (queueUris.size > 1) {
            // Explicit Play folder only (decision 27): queue with auto-next.
            p.setMediaItems(queueUris.map { MediaItem.fromUri(Uri.parse(it)) })
        } else {
            p.setMediaItem(MediaItem.fromUri(uri!!))
        }
        val resumeAt = ResumeStore.load(this).positionFor(uri.toString())
        p.prepare()
        if (resumeAt > 0) p.seekTo(resumeAt)
        p.playWhenReady = true
        showOverlay()
        handler.post(progressTick)
    }

    private val progressTick = object : Runnable {
        override fun run() {
            val p = player ?: return
            playButton.text = if (p.isPlaying) "\u275A\u275A" else "\u25B6"
            if (!scrubbing && p.duration > 0) {
                seekBar.progress = (p.currentPosition * 1000 / p.duration).toInt()
                timeLabel.text = fmt(p.currentPosition) + " / " + fmt(p.duration)
            }
            handler.postDelayed(this, 500)
        }
    }

    private fun fmt(ms: Long): String = MainActivity.formatTime(ms)

    private fun showOverlay() {
        overlay.visibility = View.VISIBLE
        handler.removeCallbacks(hideTick)
        handler.postDelayed(hideTick, 3500)
    }
    private fun hideOverlay() { overlay.visibility = View.GONE }
    private val hideTick = Runnable { hideOverlay() }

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

    /** Scale the player view: Cinema on = 2:1 crop from the detected
     *  picture area with zoom/pan; off = detected picture area fitted. */
    private fun applyCrop(crop: Crop) {
        if (videoW == 0 || videoH == 0) return
        val parent = playerView.parent as? View ?: return
        if (parent.width == 0 || parent.height == 0) { playerView.post { applyCrop(crop) }; return }
        val box = if (cinemaOn) CinemaLayout.compute(
                parent.width, parent.height, videoW, videoH, crop, zoom, panX, panY)
            else CropLayout.compute(parent.width, parent.height, videoW, videoH, crop)
        val lp = playerView.layoutParams as FrameLayout.LayoutParams
        lp.width = box.width; lp.height = box.height
        lp.gravity = Gravity.TOP or Gravity.START
        lp.leftMargin = box.left; lp.topMargin = box.top
        playerView.layoutParams = lp
    }

    // ---- Cinema Mode ----

    private fun currentCrop(): Crop =
        if (cropEnabled) latch.latched ?: Crop.NONE else Crop.NONE

    private fun loadCinemaForCurrent() {
        val u = uri?.toString() ?: return
        cinemaState = CinemaStore.load(this)
        cinemaOn = cinemaState.cinemaOn(u)
        val per = cinemaState.forVideo(u)
        zoom = per.zoom; panX = per.panX; panY = per.panY
        syncCinemaAudio()
        refreshCinemaButtons()
        applyCrop(currentCrop())
    }

    private fun syncCinemaAudio() {
        val u = uri?.toString() ?: return
        cinemaAudio.cinemaOn = cinemaOn
        cinemaAudio.preset = cinemaState.presetFor(u)
        cinemaAudio.night = cinemaState.nightFor(u)
        cinemaAudio.intensity = cinemaState.settings.intensity
    }

    private fun refreshCinemaButtons() {
        if (!::cinemaButton.isInitialized) return
        val u = uri?.toString() ?: return
        cinemaButton.text = if (cinemaOn) "Cinema: On" else "Cinema: Off"
        cinemaButton.setTextColor(Color.parseColor(if (cinemaOn) "#FF6B6B" else "#F5F4F0"))
        presetButton.text = cinemaState.presetFor(u).label
        val night = cinemaState.nightFor(u)
        nightButton.text = if (night) "Night ●" else "Night"
        zoomButton.text = if (zoomEnabled) "Zoom ●" else "Zoom"
    }

    private fun saveCinema() {
        val u = uri?.toString() ?: return
        val per = cinemaState.forVideo(u).copy(
            on = cinemaOn, zoom = zoom, panX = panX, panY = panY)
        cinemaState = cinemaState.withVideo(per)
        CinemaStore.save(this, cinemaState)
    }

    private fun toggleCinema() {
        cinemaOn = !cinemaOn
        saveCinema(); syncCinemaAudio(); refreshCinemaButtons()
        applyCrop(currentCrop()); showOverlay()
    }

    private fun toggleNight() {
        val u = uri?.toString() ?: return
        val per = cinemaState.forVideo(u).copy(night = !cinemaState.nightFor(u))
        cinemaState = cinemaState.withVideo(per)
        CinemaStore.save(this, cinemaState)
        syncCinemaAudio(); refreshCinemaButtons(); showOverlay()
    }

    private fun presetDialog() {
        val u = uri?.toString() ?: return
        val names = CinemaPreset.entries.map { it.label }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Cinema preset")
            .setItems(names) { _, which ->
                val per = cinemaState.forVideo(u)
                    .copy(preset = CinemaPreset.entries[which])
                cinemaState = cinemaState.withVideo(per)
                CinemaStore.save(this, cinemaState)
                syncCinemaAudio(); refreshCinemaButtons(); showOverlay()
            }.show()
    }

    private fun toggleZoom() {
        zoomEnabled = !zoomEnabled
        if (!zoomEnabled) { /* keep framing; gestures off */ }
        refreshCinemaButtons(); showOverlay()
        if (zoomEnabled) Toast.makeText(this,
            "Pinch to zoom, drag to pan", Toast.LENGTH_SHORT).show()
    }

    /** Output-route voicing (decision 22): Bluetooth/receiver = clean
     *  bypass of cinema processing; wired/USB headphones = headphone
     *  voicing; otherwise phone-speaker voicing. */
    private fun updateVoicing() {
        val am = audioManager ?: return
        val devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        var voicing = OutputVoicing.SPEAKER
        for (d in devices) {
            when (d.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_HDMI,
                AudioDeviceInfo.TYPE_HDMI_ARC,
                AudioDeviceInfo.TYPE_HDMI_EARC,
                AudioDeviceInfo.TYPE_LINE_DIGITAL -> voicing = OutputVoicing.BYPASS
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_USB_HEADSET ->
                    if (voicing != OutputVoicing.BYPASS) voicing = OutputVoicing.HEADPHONE
            }
        }
        cinemaAudio.voicing = voicing
    }

    private fun installGestures(root: View) {
        val scaleDetector = ScaleGestureDetector(this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(d: ScaleGestureDetector): Boolean {
                    if (!zoomEnabled) return false
                    zoom = (zoom * d.scaleFactor).coerceIn(1f, 3f)
                    if (!cinemaOn) { cinemaOn = true; syncCinemaAudio(); refreshCinemaButtons() }
                    applyCrop(currentCrop())
                    return true
                }
            })
        var lastX = 0f; var lastY = 0f; var moved = 0f; var downAt = 0L
        root.setOnTouchListener { _, ev ->
            scaleDetector.onTouchEvent(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = ev.x; lastY = ev.y; moved = 0f
                    downAt = System.currentTimeMillis()
                }
                MotionEvent.ACTION_MOVE -> {
                    if (zoomEnabled && ev.pointerCount == 1) {
                        val dx = ev.x - lastX; val dy = ev.y - lastY
                        moved += kotlin.math.abs(dx) + kotlin.math.abs(dy)
                        val parent = playerView.parent as? View
                        if (parent != null && videoW > 0) {
                            val (dpx, dpy) = CinemaLayout.panDelta(
                                dx, dy, parent.width, parent.height,
                                videoW, videoH, currentCrop(), zoom)
                            panX = (panX + dpx).coerceIn(-1f, 1f)
                            panY = (panY + dpy).coerceIn(-1f, 1f)
                            applyCrop(currentCrop())
                        }
                    }
                    lastX = ev.x; lastY = ev.y
                }
                MotionEvent.ACTION_UP -> {
                    val quick = System.currentTimeMillis() - downAt < 300
                    if (quick && moved < 24f) {
                        if (overlay.visibility == View.VISIBLE) hideOverlay()
                        else showOverlay()
                    } else if (zoomEnabled) saveCinema()
                }
            }
            true
        }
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

    companion object {
        const val EXTRA_TITLE = "title"
        const val EXTRA_QUEUE_URIS = "queue_uris"
        const val EXTRA_QUEUE_TITLES = "queue_titles"
    }
}
