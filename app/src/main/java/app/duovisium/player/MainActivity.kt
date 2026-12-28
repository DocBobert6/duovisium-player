package app.duovisium.player

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import java.io.File
import java.io.FileOutputStream
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Home surface (Phase 1): open a video, resume recent videos.
 * Depthform: Film Stock: film-black matte metal, projector white, signal red sparingly, hero card, compact supporting rows.
 * The full poster library arrives in Phase 2.
 */
class MainActivity : Activity() {

    private lateinit var recentBox: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28.dp(), 20.dp(), 28.dp(), 16.dp())
        }

        root.addView(TextView(this).apply {
            text = "DuoVisium Player"
            textSize = 26f
            typeface = Typeface.create("sans", Typeface.BOLD)
            setTextColor(Color.parseColor("#F5F4F0"))
        })
        root.addView(TextView(this).apply {
            text = "A light player for your films. Every aspect ratio, as it was made."
            textSize = 15f
            setTextColor(Color.parseColor("#B8B7B2"))
            setPadding(0, 6.dp(), 0, 20.dp())
        })

        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = getDrawable(R.drawable.card_depth)
            setPadding(20.dp(), 20.dp(), 20.dp(), 20.dp())
        }
        hero.addView(TextView(this).apply {
            text = "Open a video"
            textSize = 19f
            typeface = Typeface.create("sans", Typeface.BOLD)
            setTextColor(Color.parseColor("#F5F4F0"))
        })
        hero.addView(TextView(this).apply {
            text = "Local files play with hardware video decoding. Audio your phone " +
                "cannot decode itself (DTS, TrueHD, AC3 and friends) is handled by " +
                "the bundled FFmpeg decoder. Baked-in black bars are detected and cropped."
            textSize = 14f
            setTextColor(Color.parseColor("#B8B7B2"))
            setPadding(0, 8.dp(), 0, 16.dp())
        })
        hero.addView(Button(this).apply {
            text = "Choose video"
            textSize = 16f
            setTextColor(Color.parseColor("#111111"))
            background = getDrawable(R.drawable.btn_depth)
            setPadding(24.dp(), 12.dp(), 24.dp(), 12.dp())
            setOnClickListener { pickVideo() }
        })
        root.addView(hero, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(TextView(this).apply {
            text = "Continue watching"
            textSize = 17f
            typeface = Typeface.create("sans", Typeface.BOLD)
            setTextColor(Color.parseColor("#F5F4F0"))
            setPadding(2.dp(), 24.dp(), 0, 10.dp())
        })
        recentBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(recentBox)

        root.addView(TextView(this).apply {
            text = "Nothing runs in the background. No account, no sync, no tracking."
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#8E8D89"))
            setPadding(0, 24.dp(), 0, 0)
        })

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        refreshRecent()
    }

    private fun refreshRecent() {
        if (!::recentBox.isInitialized) return
        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()
        recentBox.removeAllViews()
        val state = ResumeStore.load(this)
        if (state.entries.isEmpty()) {
            recentBox.addView(TextView(this).apply {
                text = "Videos you pause will wait for you here."
                textSize = 14f
                setTextColor(Color.parseColor("#8E8D89"))
            })
            return
        }
        for (e in state.entries.take(10)) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = getDrawable(R.drawable.card_depth)
                setPadding(12.dp(), 10.dp(), 16.dp(), 10.dp())
                isClickable = true
                setOnClickListener { play(Uri.parse(e.uri), e.title) }
            }
            val thumb = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.parseColor("#1A1A1A"))
            }
            row.addView(thumb, LinearLayout.LayoutParams(144.dp(), 81.dp()))
            loadThumb(e, thumb)
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(14.dp(), 0, 0, 0)
            }
            texts.addView(TextView(this).apply {
                text = e.title.ifEmpty { "Video" }
                textSize = 15f
                setTextColor(Color.parseColor("#F5F4F0"))
                maxLines = 1
            })
            texts.addView(TextView(this).apply {
                text = "Resume at ${formatTime(e.positionMs)}" +
                    if (e.durationMs > 0) " of ${formatTime(e.durationMs)}" else ""
                textSize = 13f
                setTextColor(Color.parseColor("#B8B7B2"))
            })
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = 10.dp()
            recentBox.addView(row, lp)
        }
    }

    /** Frame at the resume position, hardware-decoded, cached under a hard
     *  cap (decision 9 discipline): at most 20 thumbs, oldest evicted. */
    private fun loadThumb(e: ResumeEntry, view: ImageView) {
        val dir = File(cacheDir, "thumbs").apply { mkdirs() }
        val file = File(dir, (e.uri.hashCode().toString() + "_" + e.positionMs / 1000) + ".webp")
        if (file.exists()) {
            BitmapFactory.decodeFile(file.path)?.let { view.setImageBitmap(it); return }
        }
        Thread {
            var bmp: Bitmap? = null
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(this, Uri.parse(e.uri))
                bmp = r.getFrameAtTime(e.positionMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } catch (_: Exception) { } finally { try { r.release() } catch (_: Exception) { } }
            val frame = bmp ?: return@Thread
            val scaled = Bitmap.createScaledBitmap(frame, 320, 180, true)
            try {
                FileOutputStream(file).use { scaled.compress(Bitmap.CompressFormat.WEBP, 80, it) }
                dir.listFiles()?.sortedBy { it.lastModified() }?.let { files ->
                    files.dropLast(20).forEach { it.delete() }
                }
            } catch (_: Exception) { }
            runOnUiThread { if (view.isAttachedToWindow) view.setImageBitmap(scaled) }
        }.start()
    }

    private fun pickVideo() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQ_PICK)
    }

    @Deprecated("Phase 1 host simplicity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) { }
        play(uri, displayName(uri))
    }

    private fun play(uri: Uri, title: String) {
        startActivity(Intent(this, PlayerActivity::class.java).apply {
            data = uri
            putExtra(PlayerActivity.EXTRA_TITLE, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0) ?: "Video"
        }
        return uri.lastPathSegment ?: "Video"
    }

    companion object {
        private const val REQ_PICK = 41
        fun formatTime(ms: Long): String {
            val s = ms / 1000
            return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
            else "%d:%02d".format(s / 60, s % 60)
        }
    }
}
