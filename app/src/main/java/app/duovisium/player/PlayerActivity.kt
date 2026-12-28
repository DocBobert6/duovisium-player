package app.duovisium.player

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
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
import android.widget.Switch
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.Tracks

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
    private lateinit var textureView: TextureView
    private var videoRotation = 0
    private var configuredBubble = false
    private var bubbleEffect: BubbleGlassEffect? = null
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
    private lateinit var sliderPanel: FrameLayout
    private lateinit var zoomSlider: SeekBar
    private lateinit var panXSlider: SeekBar
    private lateinit var panYSlider: SeekBar
    private var syncingSliders = false
    private var bubbleOn = false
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
        // Our own surface (0.4.2): a match-parent TextureView whose
        // content transform we own end to end. No PlayerView, no
        // AspectRatioFrameLayout, no resize modes.
        textureView = TextureView(this).apply { isOpaque = true }
        root.addView(textureView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            applySurface()
        }

        // Custom Film Stock controls, regrouped per the mockup (4a):
        // title top-left, Bars alone top-right, one bottom pill bar
        // (-10, white pause disc, +10, time, seek, Cinema, Zoom, menu).
        // Preset/Night/Bubble Glass live in the menu sheet, not a
        // crowded pill strip across the picture.
        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()
        fun ctl(text: String, size: Float = 13f) = Button(this).apply {
            this.text = text; textSize = size; isAllCaps = false
            setTextColor(FilmStock.INK)
            background = FilmStock.pill(this@PlayerActivity)
            elevation = 6.dp().toFloat()
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            setPadding(10.dp(), 0, 10.dp(), 0)
        }
        cropButton = ctl("Bars: Auto \u2304").apply { setOnClickListener { toggleCrop() } }
        cinemaButton = ctl("Cinema").apply { setOnClickListener { toggleCinema() } }
        zoomButton = ctl("Zoom").apply { setOnClickListener { toggleZoom() } }
        val menuButton = ctl("\u2022\u2022\u2022").apply {
            setOnClickListener { cinemaSheet() }
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP
            setPadding(20.dp(), 14.dp(), 20.dp(), 0)
            val titles = LinearLayout(this@PlayerActivity).apply {
                orientation = LinearLayout.VERTICAL
                titleLabel = TextView(this@PlayerActivity).apply {
                    text = title; textSize = 17f; maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(FilmStock.INK)
                    setShadowLayer(6f, 0f, 2f, Color.BLACK)
                }
                addView(titleLabel)
                addView(TextView(this@PlayerActivity).apply {
                    text = "DuoVisium Player"; textSize = 11f
                    setTextColor(FilmStock.DIM)
                    setShadowLayer(6f, 0f, 2f, Color.BLACK)
                })
                addView(View(this@PlayerActivity).apply {
                    setBackgroundColor(FilmStock.RED)
                }, LinearLayout.LayoutParams(22.dp(), 2.dp()).apply { topMargin = 5.dp() })
            }
            addView(titles, LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(cropButton, LinearLayout.LayoutParams(118.dp(), 36.dp()))
        }
        playButton = Button(this).apply {
            text = "\u275A\u275A"; textSize = 16f; isAllCaps = false
            setTextColor(Color.parseColor("#111111"))
            background = FilmSurfaceDrawable(Color.parseColor("#FFFFFF"),
                Color.parseColor("#D8D5CC"), 26.dp().toFloat(),
                stroke = Color.parseColor("#B9B6AC"), light = 0.6f)
            elevation = 7.dp().toFloat()
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            setPadding(0, 0, 0, 0)
            setOnClickListener {
                player?.let { if (it.isPlaying) it.pause() else it.play() }
                showOverlay()
            }
        }
        val back = ctl("\u21BA 10").apply { setOnClickListener { player?.seekTo((player!!.currentPosition - 10_000).coerceAtLeast(0)); showOverlay() } }
        val fwd = ctl("10 \u21BB").apply { setOnClickListener { player?.seekTo(player!!.currentPosition + 10_000); showOverlay() } }
        timeLabel = TextView(this).apply {
            text = "0:00"; textSize = 12.5f; maxLines = 1; setTextColor(FilmStock.INK)
            setPadding(12.dp(), 0, 4.dp(), 0)
        }
        seekBar = SeekBar(this).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(FilmStock.INK)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#4A4A4B"))
            thumbTintList = android.content.res.ColorStateList.valueOf(FilmStock.RED)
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
            background = FilmSurfaceDrawable(Color.parseColor("#232324"),
                Color.parseColor("#101011"), 30.dp().toFloat())
            elevation = 10.dp().toFloat()
            setPadding(12.dp(), 7.dp(), 12.dp(), 7.dp())
            addView(back, LinearLayout.LayoutParams(58.dp(), 42.dp()))
            addView(playButton, LinearLayout.LayoutParams(52.dp(), 52.dp()).apply {
                leftMargin = 8.dp(); rightMargin = 8.dp() })
            addView(fwd, LinearLayout.LayoutParams(58.dp(), 42.dp()))
            addView(timeLabel)
            addView(seekBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(cinemaButton, LinearLayout.LayoutParams(92.dp(), 40.dp()).apply {
                leftMargin = 8.dp() })
            addView(zoomButton, LinearLayout.LayoutParams(78.dp(), 40.dp()).apply {
                leftMargin = 8.dp() })
            addView(menuButton, LinearLayout.LayoutParams(52.dp(), 40.dp()).apply {
                leftMargin = 8.dp() })
        }
        overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(topBar)
            addView(View(this@PlayerActivity), LinearLayout.LayoutParams(1, 0, 1f))
            val blp = LinearLayout.LayoutParams(
                minOf(resources.displayMetrics.widthPixels - 48.dp(), 820.dp()),
                ViewGroup.LayoutParams.WRAP_CONTENT)
            blp.gravity = Gravity.CENTER_HORIZONTAL
            blp.setMargins(24.dp(), 0, 24.dp(), 16.dp())
            addView(bottomBar, blp)
        }
        root.addView(overlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        sliderPanel = buildSliders()
        root.addView(sliderPanel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        installGestures(root)
        installGestures(overlay)
        installGestures(sliderPanel)
        setContentView(root)
        loadCinemaForCurrent()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        updateVoicing()
        Immersive.apply(this)
    }

    override fun onResume() {
        super.onResume()
        Immersive.apply(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) Immersive.apply(this)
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
        // Cinema framing too: zoom/pan must survive leave-and-return.
        saveCinema()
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

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun initPlayer(startIndex: Int = -1, startPos: Long = -1L,
                           startPlaying: Boolean = true) {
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
        // Video effects must be configured once before prepare() or
        // later setVideoEffects calls never present (androidx/media
        // #1393); configuring them also suppresses onVideoSizeChanged
        // (#2284), which is why geometry reads size from the track
        // format instead. Only configure when Bubble Glass is on, so
        // off means no GL pipeline at all; toggling rebuilds the
        // player at the same position.
        configuredBubble = bubbleOn
        bubbleEffect = if (bubbleOn) BubbleGlassEffect(
            cinemaState.settings.bubbleIntensity) else null
        if (bubbleOn) p.setVideoEffects(listOf(bubbleEffect!!))
        p.setVideoTextureView(textureView)
        p.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(size: VideoSize) {
                // Not delivered while video effects are configured;
                // kept for the no-effects path. Track format is the
                // reliable source (onTracksChanged below).
                if (size.width > 0 && size.height > 0) {
                    videoW = size.width; videoH = size.height
                    videoRotation = size.unappliedRotationDegrees
                    applySurface(); startSampling()
                }
            }
            override fun onTracksChanged(tracks: Tracks) {
                for (group in tracks.groups) {
                    if (group.type != C.TRACK_TYPE_VIDEO) continue
                    for (i in 0 until group.length) {
                        if (!group.isTrackSelected(i)) continue
                        val f = group.getTrackFormat(i)
                        if (f.width > 0 && f.height > 0) {
                            videoW = f.width; videoH = f.height
                            videoRotation =
                                if (f.rotationDegrees in 0..359)
                                    f.rotationDegrees else 0
                            applySurface(); startSampling()
                        }
                    }
                }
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
                    if (bubbleOn != configuredBubble) rebuildPlayer()
                }
            }
        })
        val resumeAt = if (startPos >= 0) startPos
            else ResumeStore.load(this).positionFor(uri.toString())
        if (queueUris.size > 1) {
            // Explicit Play folder only (decision 27): queue with auto-next.
            p.setMediaItems(queueUris.map { MediaItem.fromUri(Uri.parse(it)) },
                if (startIndex >= 0) startIndex else 0, resumeAt)
        } else {
            p.setMediaItem(MediaItem.fromUri(uri!!), resumeAt)
        }
        p.prepare()
        p.playWhenReady = startPlaying
        applySurface()
        showOverlay()
        handler.post(progressTick)
    }

    private val progressTick = object : Runnable {
        override fun run() {
            val p = player ?: return
            val vs = p.videoSize
            if (vs.width > 0 && (vs.width != videoW || vs.height != videoH)) {
                videoW = vs.width; videoH = vs.height
                videoRotation = vs.unappliedRotationDegrees
                applySurface(); startSampling()
            }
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
        player?.clearVideoTextureView(textureView)
        player?.release()
        player = null
        bubbleEffect = null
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
        if (!cropEnabled) applySurface()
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
        // getBitmap applies our presentation transform; sample the
        // full frame under identity, then restore synchronously
        // (same thread, no draw pass between, so no flicker).
        textureView.setTransform(null)
        val bmp = textureView.getBitmap(160, 90)
        applySurface()
        if (bmp != null) {
            val crop = BarDetect.detect(rowMeans(bmp), colMeans(bmp))
            bmp.recycle()
            val latched = latch.offer(crop)
                if (latched != null) {
                    applySurface()
                cropButton.text = "Bars: Cropped"
                sampling = false
                return
            }
        }
        handler.postDelayed({ sampleOnce() }, 1500)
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

    /**
     * Present the picture through our own TextureView transform.
     * Normal mode fits the detected picture area inside the screen;
     * Cinema crop-fills the 2:1 visible rect to the whole screen,
     * zoom/pan reframing inside the picture. One matrix, owned end
     * to end (SurfaceGeometry); no resize modes, no view transforms.
     */
    private fun applySurface() {
        if (!::textureView.isInitialized) return
        val w = textureView.width; val h = textureView.height
        if (w == 0 || h == 0) { textureView.post { applySurface() }; return }
        if (videoW == 0 || videoH == 0) return
        val m = SurfaceGeometry.affine(w, h, videoW, videoH, videoRotation,
            currentCrop(), cinemaOn, zoom, panX, panY)
        textureView.setTransform(Matrix().apply {
            setValues(floatArrayOf(
                m.a, m.b, m.tx,
                m.c, m.d, m.ty,
                0f, 0f, 1f))
        })
    }

    /** Rebuild the player at the same position/index. Needed when
     *  Bubble Glass toggles: the effects pipeline can only be
     *  configured before prepare(), so on/off is a fresh player. */
    private fun rebuildPlayer() {
        val p = player ?: return
        val pos = p.currentPosition
        val idx = p.currentMediaItemIndex
        val playing = p.playWhenReady
        releasePlayer()
        initPlayer(idx, pos, playing)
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
        bubbleOn = cinemaState.bubbleFor(u)
        syncCinemaAudio()
        refreshCinemaButtons()
        applySurface()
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
        cinemaButton.text = if (cinemaOn) "Cinema \u25CF" else "Cinema"
        cinemaButton.setTextColor(Color.parseColor(if (cinemaOn) "#FF6B6B" else "#F5F4F0"))
        zoomButton.text = if (zoomEnabled) "Zoom \u25CF" else "Zoom"
        if (::sliderPanel.isInitialized)
            sliderPanel.visibility = if (zoomEnabled) View.VISIBLE else View.GONE
        syncSliders()
    }

    private fun saveCinema() {
        val u = uri?.toString() ?: return
        val per = cinemaState.forVideo(u).copy(
            on = cinemaOn, zoom = zoom, panX = panX, panY = panY,
            bubbleOn = bubbleOn)
        cinemaState = cinemaState.withVideo(per)
        CinemaStore.save(this, cinemaState)
    }

    private fun toggleCinema() {
        cinemaOn = !cinemaOn
        saveCinema(); syncCinemaAudio(); refreshCinemaButtons()
        applySurface(); showOverlay()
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
            "Sliders or pinch to zoom, drag to pan", Toast.LENGTH_SHORT).show()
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

    // ---- zoom/pan sliders (decision 32) ----

    private fun buildSliders(): FrameLayout {
        // All-horizontal sliders in one compact panel. The 0.4.0
        // rotated vertical SeekBars were unreliable to touch on
        // device (zoom/pan dead); horizontal bars are the platform's
        // native, tested touch path.
        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()
        fun slider(max: Int, onChange: (Int) -> Unit) = SeekBar(this).apply {
            this.max = max
            progressTintList = android.content.res.ColorStateList.valueOf(FilmStock.INK)
            progressBackgroundTintList =
                android.content.res.ColorStateList.valueOf(Color.parseColor("#4A4A4B"))
            thumbTintList = android.content.res.ColorStateList.valueOf(FilmStock.RED)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser && !syncingSliders) { onChange(progress); showOverlay() }
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) { saveCinema() }
            })
        }
        zoomSlider = slider(200) { zoom = 1f + it / 100f; ensureCinema(); applySurface() }
        panYSlider = slider(200) { panY = it / 100f - 1f; ensureCinema(); applySurface() }
        panXSlider = slider(200) { panX = it / 100f - 1f; ensureCinema(); applySurface() }
        fun row(label: String, bar: SeekBar): LinearLayout {
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            }
            r.addView(TextView(this).apply {
                text = label; textSize = 11f; setTextColor(FilmStock.DIM)
            }, LinearLayout.LayoutParams(52.dp(), ViewGroup.LayoutParams.WRAP_CONTENT))
            r.addView(bar, LinearLayout.LayoutParams(0, 36.dp(), 1f))
            return r
        }
        val panel = FrameLayout(this).apply { visibility = View.GONE }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = FilmSurfaceDrawable(Color.parseColor("#232324"),
                Color.parseColor("#101011"), 18.dp().toFloat())
            elevation = 10.dp().toFloat()
            setPadding(16.dp(), 8.dp(), 16.dp(), 8.dp())
        }
        box.addView(row("Zoom", zoomSlider))
        box.addView(row("Pan \u2194", panXSlider))
        box.addView(row("Pan \u2195", panYSlider))
        panel.addView(box, FrameLayout.LayoutParams(440.dp(),
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = 92.dp() })
        return panel
    }

    private fun ensureCinema() {
        if (!cinemaOn) {
            cinemaOn = true; syncCinemaAudio(); refreshCinemaButtons()
            applySurface()
        }
    }

    private fun syncSliders() {
        if (!::zoomSlider.isInitialized) return
        syncingSliders = true
        zoomSlider.progress = ((zoom - 1f) * 100).toInt().coerceIn(0, 200)
        panXSlider.progress = ((panX + 1f) * 100).toInt().coerceIn(0, 200)
        panYSlider.progress = ((panY + 1f) * 100).toInt().coerceIn(0, 200)
        syncingSliders = false
    }

    // ---- Cinema sheet: preset, Night, Bubble Glass ----

    private fun cinemaSheet() {
        val u = uri?.toString() ?: return
        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20.dp(), 8.dp(), 20.dp(), 4.dp())
        }
        fun label(text: String, size: Float = 14f) = TextView(this).apply {
            this.text = text; textSize = size; setTextColor(FilmStock.INK)
        }
        fun switchRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit): View {
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 6.dp(), 0, 6.dp())
            }
            r.addView(label(text), LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(Switch(this).apply {
                isChecked = checked
                setOnCheckedChangeListener { _, v -> onChange(v) }
            })
            return r
        }
        val presetBtn = Button(this).apply {
            text = "Preset: ${cinemaState.presetFor(u).label}"
            isAllCaps = false; setTextColor(FilmStock.INK)
            background = FilmStock.raised(this@PlayerActivity)
            setOnClickListener { presetDialog(); }
        }
        box.addView(presetBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 42.dp()))
        box.addView(switchRow("Night (peak taming + dialogue lift)",
            cinemaState.nightFor(u)) { v ->
            val per = cinemaState.forVideo(u).copy(night = v)
            cinemaState = cinemaState.withVideo(per)
            CinemaStore.save(this, cinemaState)
            syncCinemaAudio(); showOverlay()
        })
        box.addView(switchRow("Bubble Glass (curved tube glass)", bubbleOn) { v ->
            bubbleOn = v; saveCinema(); showOverlay()
            if (bubbleOn != configuredBubble) rebuildPlayer()
        })
        box.addView(label("Bubble Glass intensity", 13f).apply {
            setPadding(0, 6.dp(), 0, 2.dp())
        })
        box.addView(SeekBar(this).apply {
            max = 100
            progress = (cinemaState.settings.bubbleIntensity * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        cinemaState = cinemaState.copy(settings = cinemaState.settings
                            .copy(bubbleIntensity = p / 100f))
                        // Live: the running effect reads this value
                        // each frame; no pipeline rebuild needed.
                        bubbleEffect?.intensity = p / 100f
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {
                    CinemaStore.save(this@PlayerActivity, cinemaState)
                }
            })
        })
        AlertDialog.Builder(this)
            .setTitle("Cinema")
            .setView(box)
            .setPositiveButton("Done") { _, _ -> showOverlay() }
            .show()
    }

    private fun installGestures(root: View) {
        val scaleDetector = ScaleGestureDetector(this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(d: ScaleGestureDetector): Boolean {
                    if (!zoomEnabled) return false
                    zoom = (zoom * d.scaleFactor).coerceIn(1f, 3f)
                    if (!cinemaOn) { cinemaOn = true; syncCinemaAudio(); refreshCinemaButtons() }
                    applySurface(); syncSliders()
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
                        if (videoW > 0 && textureView.width > 0) {
                            if (!cinemaOn) { cinemaOn = true
                                syncCinemaAudio(); refreshCinemaButtons() }
                            val (dw, dh) = SurfaceGeometry.displaySize(
                                videoW, videoH, videoRotation)
                            val (dpx, dpy) = CinemaLayout.panDelta(dx, dy,
                                textureView.width, textureView.height,
                                dw, dh, currentCrop(), zoom)
                            panX = (panX + dpx).coerceIn(-1f, 1f)
                            panY = (panY + dpy).coerceIn(-1f, 1f)
                            applySurface(); syncSliders()
                        }
                    }
                    lastX = ev.x; lastY = ev.y
                }
                MotionEvent.ACTION_POINTER_UP -> if (zoomEnabled) saveCinema()
                MotionEvent.ACTION_UP -> {
                    val quick = System.currentTimeMillis() - downAt < 300
                    if (quick && moved < 24f) {
                        if (overlay.visibility == View.VISIBLE) hideOverlay()
                        else showOverlay()
                    } else if (zoomEnabled) { saveCinema() }
                }
            }
            true
        }
    }

    companion object {
        const val EXTRA_TITLE = "title"
        const val EXTRA_QUEUE_URIS = "queue_uris"
        const val EXTRA_QUEUE_TITLES = "queue_titles"
    }
}
