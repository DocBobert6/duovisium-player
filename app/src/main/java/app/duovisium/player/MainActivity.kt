package app.duovisium.player

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * Home + library (Phase 2), landscape-first.
 * Film Stock / Depthform: film-black matte metal, projector white,
 * signal red sparingly. Layout: fixed left rail (title, actions),
 * right column scrolls Continue watching + poster library.
 * Surfaces are sized shape drawables with elevation shadows — never
 * bitmap backgrounds, whose intrinsic size stretched the 0.1.x UI.
 */
class MainActivity : Activity() {

    private lateinit var recentBox: LinearLayout
    private lateinit var libraryBox: LinearLayout
    private var library = LibraryState()
    private var rescanning = false
    private val posterExecutor = java.util.concurrent.Executors.newFixedThreadPool(2)

    private val ink = Color.parseColor("#F5F4F0")
    private val dim = Color.parseColor("#B8B7B2")
    private val faint = Color.parseColor("#8E8D89")
    private val red = Color.parseColor("#D8232A")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        library = LibraryStore.load(this)
        setContentView(buildRoot())
        Immersive.apply(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) Immersive.apply(this)
    }

    override fun onResume() {
        super.onResume()
        Immersive.apply(this)
        library = LibraryStore.load(this)
        refreshRecent()
        refreshLibrary()
        if (library.needsRescan() && !rescanning) {
            // Catalogue lost but folder grants persist: rebuild it
            // instead of showing an empty library (0.4.0 gate).
            rescanning = true
            val folders = library.folders
            Thread {
                for (f in folders) {
                    val found = scanFolder(Uri.parse(f))
                    library = LibraryStore.load(this).withScan(f, found)
                    LibraryStore.save(this, library)
                }
                runOnUiThread { rescanning = false; refreshLibrary() }
            }.start()
        }
    }

    // ---------- layout ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun surface(top: String, bottom: String, radius: Int = 14) =
        FilmSurfaceDrawable(Color.parseColor(top), Color.parseColor(bottom),
            dp(radius).toFloat())

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = FilmStock.card(this@MainActivity)
        elevation = dp(6).toFloat()
        setPadding(dp(16), dp(14), dp(16), dp(14))
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color)
            if (bold) typeface = Typeface.create("sans", Typeface.BOLD)
        }

    private fun actionButton(text: String, primary: Boolean, onClick: () -> Unit) =
        Button(this).apply {
            this.text = text; textSize = 14f
            isAllCaps = false
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            setTextColor(if (primary) Color.parseColor("#111111") else ink)
            background = if (primary) FilmStock.primary(this@MainActivity)
                         else FilmStock.raised(this@MainActivity)
            elevation = dp(4).toFloat()
            setPadding(dp(16), 0, dp(16), 0)
            setOnClickListener { onClick() }
        }

    private fun buildRoot(): View {
        // Mockup parity (Build 4a): film-frame room with perforation
        // strips top and bottom, fixed left rail (icon + title, hero
        // card, library rows), right column Continue + Library.
        // Everything primary fits on screen, legible, no scroll; only
        // the library grid scrolls internally past the first row.
        val frame = FrameLayout(this).apply { background = FilmStock.room(this@MainActivity) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        // ---- left rail ----
        val rail = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher_foreground)
            background = FilmStock.raised(this@MainActivity, 8)
            elevation = dp(4).toFloat(); clipToOutline = true
        }, LinearLayout.LayoutParams(dp(38), dp(38)))
        val titleTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, 0, 0)
        }
        titleTexts.addView(label("DuoVisium Player", 20f, ink, bold = true))
        titleTexts.addView(label("A light player for your films.", 11.5f, dim))
        titleRow.addView(titleTexts, LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        rail.addView(titleRow)

        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = FilmStock.card(this@MainActivity, 16)
            elevation = dp(8).toFloat()
            setPadding(dp(6), dp(12), dp(14), dp(12))
        }
        hero.addView(PerforationView(this, vertical = true),
            LinearLayout.LayoutParams(dp(18), ViewGroup.LayoutParams.MATCH_PARENT))
        val heroTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(8), 0, 0, 0)
        }
        heroTexts.addView(label("Y O U R   V I D E O S", 10f, faint))
        heroTexts.addView(label("Ready when you are.", 19f, ink, bold = true).apply {
            setPadding(0, dp(4), 0, dp(2))
        })
        heroTexts.addView(label("Local playback. No clutter.", 11.5f, dim).apply {
            setPadding(0, 0, 0, dp(10))
        })
        heroTexts.addView(actionButton("\u25CF  CHOOSE VIDEO  \u2192", primary = true) { pickVideo() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38)))
        hero.addView(heroTexts, LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        rail.addView(hero, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        })

        val src = card().apply { setPadding(dp(14), dp(10), dp(14), dp(10)) }
        src.addView(label("L I B R A R Y", 10f, faint).apply { setPadding(0, 0, 0, dp(8)) })
        fun libRow(icon: String, text: String, onClick: () -> Unit): View {
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = FilmStock.raised(this@MainActivity)
                elevation = dp(3).toFloat()
                setPadding(dp(12), 0, dp(12), 0)
                isClickable = true; setOnClickListener { onClick() }
            }
            r.addView(label(icon, 14f, dim))
            r.addView(label(text, 13.5f, ink).apply { setPadding(dp(10), 0, 0, 0) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(label("\u203A", 16f, faint))
            return r
        }
        src.addView(libRow("\u25A3", "Add folder") { pickFolder() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))
        src.addView(libRow("\u2197", "Stream URL") { streamDialog() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)).apply {
                topMargin = dp(6)
            })
        src.addView(libRow("\u2699", "Cinema settings") { cinemaSettingsDialog() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)).apply {
                topMargin = dp(6)
            })
        rail.addView(src, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })
        root.addView(rail, LinearLayout.LayoutParams(dp(300), ViewGroup.LayoutParams.MATCH_PARENT))

        // ---- right column ----
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, 0, 0)
        }
        right.addView(label("Continue watching", 15f, ink, bold = true).apply {
            setPadding(0, dp(2), 0, dp(8))
        })
        recentBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        right.addView(recentBox)
        right.addView(label("Library", 15f, ink, bold = true).apply {
            setPadding(0, dp(10), 0, dp(6))
        })
        libraryBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        right.addView(ScrollView(this).apply {
            isFillViewport = true
            addView(libraryBox)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

        frame.addView(root, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        frame.addView(PerforationView(this, vertical = false), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(14), Gravity.TOP))
        frame.addView(PerforationView(this, vertical = false), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(14), Gravity.BOTTOM))
        return frame
    }

    /** Global Cinema defaults (decisions 12,23,24): default on/off,
     *  preset, Night, intensity. Per-video choices override these. */
    private fun cinemaSettingsDialog() {
        var state = CinemaStore.load(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        fun row(text: String, checked: Boolean, onChange: (Boolean) -> Unit): View {
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }
            r.addView(label(text, 14f, ink),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(Switch(this).apply {
                isChecked = checked
                setOnCheckedChangeListener { _, v -> onChange(v) }
            })
            return r
        }
        box.addView(row("Cinema Mode by default", state.settings.defaultOn) { v ->
            state = state.copy(settings = state.settings.copy(defaultOn = v))
            CinemaStore.save(this, state)
        })
        box.addView(row("Night (peak taming + dialogue lift)", state.settings.night) { v ->
            state = state.copy(settings = state.settings.copy(night = v))
            CinemaStore.save(this, state)
        })
        val presetBtn = actionButton("Preset: ${state.settings.preset.label}", primary = false) { }
        presetBtn.setOnClickListener {
            val names = CinemaPreset.entries.map { it.label }.toTypedArray()
            AlertDialog.Builder(this).setTitle("Cinema preset")
                .setItems(names) { _, which ->
                    val p = CinemaPreset.entries[which]
                    state = state.copy(settings = state.settings.copy(preset = p))
                    CinemaStore.save(this, state)
                    presetBtn.text = "Preset: ${p.label}"
                }.show()
        }
        box.addView(presetBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(40)).apply { topMargin = dp(8) })
        box.addView(label("Cinema intensity", 13f, dim).apply {
            setPadding(0, dp(12), 0, dp(2))
        })
        box.addView(SeekBar(this).apply {
            max = 100
            progress = (state.settings.intensity * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        state = state.copy(settings =
                            state.settings.copy(intensity = p / 100f))
                        CinemaStore.save(this@MainActivity, state)
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {}
            })
        })
        box.addView(row("Bubble Glass (curved tube glass)", state.settings.bubbleOn) { v ->
            state = state.copy(settings = state.settings.copy(bubbleOn = v))
            CinemaStore.save(this, state)
        })
        box.addView(label("Bubble Glass intensity", 13f, dim).apply {
            setPadding(0, dp(6), 0, dp(2))
        })
        box.addView(SeekBar(this).apply {
            max = 100
            progress = (state.settings.bubbleIntensity * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        state = state.copy(settings =
                            state.settings.copy(bubbleIntensity = p / 100f))
                        CinemaStore.save(this@MainActivity, state)
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {}
            })
        })
        AlertDialog.Builder(this)
            .setTitle("Cinema settings")
            .setMessage("2:1 framing and cinema audio, one toggle in the player. " +
                "Choices are remembered per video and override these defaults.")
            .setView(box)
            .setPositiveButton("Done", null)
            .show()
    }

    // ---------- continue watching ----------

    private fun refreshRecent() {
        if (!::recentBox.isInitialized) return
        recentBox.removeAllViews()
        val state = ResumeStore.load(this)
        if (state.entries.isEmpty()) {
            recentBox.addView(label("Videos you pause will wait for you here.", 13f, faint))
            return
        }
        for (e in state.entries.take(1)) {
            // Wide mockup tile: frame image with perforation edge,
            // title + time left + progress line with red tip.
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = FilmStock.card(this@MainActivity, 14)
                elevation = dp(7).toFloat()
                setPadding(dp(10), dp(10), dp(12), dp(10))
                isClickable = true
                setOnClickListener { playSingle(Uri.parse(e.uri), e.title) }
            }
            val imgRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            imgRow.addView(PerforationView(this, vertical = true),
                LinearLayout.LayoutParams(dp(16), dp(110)))
            val thumb = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = FilmStock.raised(this@MainActivity, 10)
                clipToOutline = true
            }
            imgRow.addView(thumb, LinearLayout.LayoutParams(dp(240), dp(110)))
            loadResumeThumb(e, thumb)
            row.addView(imgRow)
            val meta = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), dp(8), 0, dp(4))
            }
            meta.addView(label(e.title.ifEmpty { "Video" }, 14f, ink).apply { maxLines = 1 },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val leftMs = if (e.durationMs > 0) e.durationMs - e.positionMs else 0
            meta.addView(label(
                if (leftMs > 0) "${formatTime(leftMs)} left" else formatTime(e.positionMs),
                11.5f, dim))
            row.addView(meta)
            row.addView(FilmProgressView(this,
                if (e.durationMs > 0) e.positionMs.toFloat() / e.durationMs else 0f),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)))
            recentBox.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun loadResumeThumb(e: ResumeEntry, view: ImageView) {
        val dir = File(cacheDir, "thumbs").apply { mkdirs() }
        val file = File(dir, (e.uri.hashCode().toString() + "_" + e.positionMs / 1000) + ".webp")
        if (file.exists()) {
            BitmapFactory.decodeFile(file.path)?.let { view.setImageBitmap(it); return }
        }
        posterExecutor.execute {
            val frame = frameAt(e.uri, e.positionMs) ?: return@execute
            val scaled = Bitmap.createScaledBitmap(frame, 320, 180, true)
            try {
                FileOutputStream(file).use { scaled.compress(Bitmap.CompressFormat.WEBP, 80, it) }
                dir.listFiles()?.sortedBy { it.lastModified() }?.let { files ->
                    files.dropLast(20).forEach { it.delete() }
                }
            } catch (_: Exception) { }
            runOnUiThread { if (view.isAttachedToWindow) view.setImageBitmap(scaled) }
        }
    }

    // ---------- library ----------

    private fun refreshLibrary() {
        if (!::libraryBox.isInitialized) return
        libraryBox.removeAllViews()
        if (library.entries.isEmpty() && library.streams.isEmpty()) {
            libraryBox.addView(label(
                "Add a folder and its films will appear here with posters. " +
                "Each folder is a playlist.", 13f, faint))
            return
        }
        // Streams first (small, honest rows).
        for (url in library.streams) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = FilmStock.card(this@MainActivity)
                elevation = dp(4).toFloat()
                setPadding(dp(14), dp(10), dp(14), dp(10))
                isClickable = true
                setOnClickListener { playSingle(Uri.parse(url), streamTitle(url)) }
            }
            row.addView(label("●", 10f, red))
            row.addView(label(streamTitle(url), 13.5f, ink).apply {
                maxLines = 1; setPadding(dp(10), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(label("STREAM", 10.5f, faint))
            libraryBox.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            })
        }
        // One section per folder: header + Play folder + poster grid.
        val byFolder = library.entries.groupBy { it.folderUri }
        for ((folderUri, items) in byFolder) {
            val head = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(8))
            }
            head.addView(label(items.first().folderName, 14.5f, ink, bold = true),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(actionButton("▶ Play folder", primary = false) { playFolder(items) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)))
            libraryBox.addView(head)

            val grid = GridLayout(this).apply { columnCount = 3 }
            for (item in items) grid.addView(posterTile(item))
            libraryBox.addView(grid)
        }
    }

    private fun posterTile(item: LibraryEntry): View {
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = FilmStock.card(this@MainActivity, 12)
            elevation = dp(6).toFloat()
            setPadding(dp(6), dp(6), dp(8), dp(7))
            isClickable = true
            setOnClickListener { playSingle(Uri.parse(item.uri), displayTitle(item)) }
        }
        val imgRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        imgRow.addView(PerforationView(this, vertical = true),
            LinearLayout.LayoutParams(dp(14), dp(86)))
        val poster = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = FilmStock.raised(this@MainActivity, 9)
            clipToOutline = true
        }
        imgRow.addView(poster, LinearLayout.LayoutParams(0, dp(86), 1f))
        loadPoster(item, poster)
        tile.addView(imgRow)
        // Title lives inside the tile: it can ellipsise, never be cut
        // off by the screen edge (0.3.0 defect).
        tile.addView(label(displayTitle(item), 12f, ink).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(2), dp(6), dp(2), 0)
        })
        if (item.year > 0) tile.addView(label(item.year.toString(), 11f, faint).apply {
            setPadding(dp(2), 0, 0, 0)
        })
        tile.layoutParams = GridLayout.LayoutParams().apply {
            width = dp(184); height = ViewGroup.LayoutParams.WRAP_CONTENT
            setMargins(0, 0, dp(10), dp(10))
        }
        return tile
    }

    private fun displayTitle(item: LibraryEntry): String =
        if (item.year > 0) item.title else item.title

    /** Poster order (decision 9): embedded cover art, sidecar poster.jpg,
     *  frame-from-film. Downscaled once to grid size, hard-capped cache. */
    private fun loadPoster(item: LibraryEntry, view: ImageView) {
        val dir = File(filesDir, "posters").apply { mkdirs() }
        val file = File(dir, item.uri.hashCode().toString() + "_wide.webp")
        if (file.exists()) {
            file.setLastModified(System.currentTimeMillis())
            BitmapFactory.decodeFile(file.path)?.let { view.setImageBitmap(it); return }
        }
        posterExecutor.execute {
            var bmp: Bitmap? = embeddedArt(item.uri)
            if (bmp == null && item.sidecarUri.isNotEmpty()) {
                bmp = try {
                    contentResolver.openInputStream(Uri.parse(item.sidecarUri))?.use {
                        BitmapFactory.decodeStream(it)
                    }
                } catch (_: Exception) { null }
            }
            if (bmp == null) bmp = frameAt(item.uri, 60_000)
            val src = bmp ?: return@execute
            val scaled = cropScale(src, 384, 216)
            writeCapped(file, scaled)
            evictPosters(dir)
            runOnUiThread { if (view.isAttachedToWindow) view.setImageBitmap(scaled) }
        }
    }

    private fun cropScale(src: Bitmap, w: Int, h: Int): Bitmap {
        val scale = maxOf(w.toFloat() / src.width, h.toFloat() / src.height)
        val sw = (src.width * scale).toInt().coerceAtLeast(w)
        val sh = (src.height * scale).toInt().coerceAtLeast(h)
        val big = Bitmap.createScaledBitmap(src, sw, sh, true)
        return Bitmap.createBitmap(big, (sw - w) / 2, (sh - h) / 2, w, h)
    }

    private fun writeCapped(file: File, bmp: Bitmap) {
        var quality = 78
        while (true) {
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.WEBP, quality, out)
            if (out.size() <= PosterCachePolicy.MAX_POSTER_BYTES || quality <= 30) {
                try { FileOutputStream(file).use { it.write(out.toByteArray()) } }
                catch (_: Exception) { }
                return
            }
            quality -= 16
        }
    }

    private fun evictPosters(dir: File) {
        val files = dir.listFiles()?.map { Triple(it.name, it.length(), it.lastModified()) }
            ?: return
        val dead = PosterCachePolicy.evictions(files).toSet()
        dir.listFiles()?.filter { it.name in dead }?.forEach { it.delete() }
    }

    private fun embeddedArt(uri: String): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(this, Uri.parse(uri))
            r.embeddedPicture?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        } catch (_: Exception) { null } finally { try { r.release() } catch (_: Exception) { } }
    }

    private fun frameAt(uri: String, positionMs: Long): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(this, Uri.parse(uri))
            r.getFrameAtTime(positionMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: r.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } catch (_: Exception) { null } finally { try { r.release() } catch (_: Exception) { } }
    }

    // ---------- sources ----------

    private fun pickVideo() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQ_PICK)
    }

    private fun pickFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQ_TREE)
    }

    private fun streamDialog() {
        val input = EditText(this).apply {
            hint = "https://example.com/film.m3u8"
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("Open stream URL")
            .setMessage("A direct stream address (.m3u8, .mp4 and friends). No network shares.")
            .setView(input)
            .setPositiveButton("Play") { _, _ ->
                val url = input.text.toString().trim()
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    library = library.withStream(url)
                    LibraryStore.save(this, library)
                    playSingle(Uri.parse(url), streamTitle(url))
                } else {
                    Toast.makeText(this, "That does not look like a stream URL.",
                        Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun streamTitle(url: String): String =
        Uri.parse(url).lastPathSegment?.substringBeforeLast('.')?.ifEmpty { url } ?: url

    @Deprecated("Host simplicity; results are one-shot")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) { }
        when (requestCode) {
            REQ_PICK -> playSingle(uri, displayName(uri))
            REQ_TREE -> {
                library = library.withFolder(uri.toString())
                LibraryStore.save(this, library)
                Toast.makeText(this, "Scanning folder…", Toast.LENGTH_SHORT).show()
                Thread {
                    val found = scanFolder(uri)
                    library = LibraryStore.load(this).withFolder(uri.toString())
                        .withScan(uri.toString(), found)
                    LibraryStore.save(this, library)
                    runOnUiThread {
                        refreshLibrary()
                        Toast.makeText(this,
                            if (found.isEmpty()) "No videos found in that folder."
                            else "${found.size} videos added to your library.",
                            Toast.LENGTH_LONG).show()
                    }
                }.start()
            }
        }
    }

    /** Recursive SAF scan via DocumentsContract (no DocumentFile overhead).
     *  Sidecar poster.jpg/png in a folder applies to its videos. */
    private fun scanFolder(treeUri: Uri): List<LibraryEntry> {
        val out = mutableListOf<LibraryEntry>()
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val folderName = docName(treeUri, rootId)
        fun walk(docId: String, depth: Int) {
            if (depth > 6 || out.size > 2000) return
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val videos = mutableListOf<Pair<String, String>>() // docId, name
            var sidecar = ""
            try {
                contentResolver.query(childrenUri, arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0) ?: continue
                        val name = c.getString(1) ?: continue
                        val mime = c.getString(2) ?: ""
                        when {
                            mime == DocumentsContract.Document.MIME_TYPE_DIR -> walk(id, depth + 1)
                            name.equals("poster.jpg", true) || name.equals("poster.png", true) ->
                                sidecar = DocumentsContract
                                    .buildDocumentUriUsingTree(treeUri, id).toString()
                            mime.startsWith("video/") || isVideoName(name) -> videos += id to name
                        }
                    }
                }
            } catch (_: Exception) { }
            for ((id, name) in videos) {
                val (title, year) = FilenameParse.parse(name)
                out += LibraryEntry(
                    DocumentsContract.buildDocumentUriUsingTree(treeUri, id).toString(),
                    name, title, year, treeUri.toString(), folderName, sidecar)
            }
        }
        walk(rootId, 0)
        return out.sortedBy { it.title.lowercase() }
    }

    private fun isVideoName(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in
            setOf("mkv", "mp4", "m4v", "mov", "avi", "webm", "ts", "m2ts", "wmv", "mpg", "mpeg")

    private fun docName(treeUri: Uri, docId: String): String {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0) ?: "Folder"
        }
        return "Folder"
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0) ?: "Video"
        }
        return uri.lastPathSegment ?: "Video"
    }

    // ---------- playback entry points (decision 27) ----------

    private fun playSingle(uri: Uri, title: String) {
        startActivity(Intent(this, PlayerActivity::class.java).apply {
            data = uri
            putExtra(PlayerActivity.EXTRA_TITLE, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
    }

    private fun playFolder(items: List<LibraryEntry>) {
        if (items.isEmpty()) return
        startActivity(Intent(this, PlayerActivity::class.java).apply {
            data = Uri.parse(items.first().uri)
            putExtra(PlayerActivity.EXTRA_TITLE, displayTitle(items.first()))
            putExtra(PlayerActivity.EXTRA_QUEUE_URIS, items.map { it.uri }.toTypedArray())
            putExtra(PlayerActivity.EXTRA_QUEUE_TITLES,
                items.map { displayTitle(it) }.toTypedArray())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
    }

    companion object {
        private const val REQ_PICK = 41
        private const val REQ_TREE = 42
        fun formatTime(ms: Long): String {
            val s = ms / 1000
            return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
            else "%d:%02d".format(s / 60, s % 60)
        }
    }
}
