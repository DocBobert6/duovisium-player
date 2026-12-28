package app.duovisium.player

import android.content.Context

/**
 * Library catalogue state/policy (Laghu state pattern, spec decision 2/9:
 * state held as immutable values in the Kotlin host, mirrored in
 * state/library.laghu; no compiled Laghu module is claimed).
 * Filename parsing and poster-cache policy are pure functions here.
 * A native Rust module was assessed for this build and not adopted:
 * it would add a per-ABI .so and a load at startup to do string parsing
 * that costs microseconds in-process, against the lightness guardrails.
 */

data class LibraryEntry(
    val uri: String,
    val fileName: String,
    val title: String,
    val year: Int,
    val folderUri: String,
    val folderName: String,
    val sidecarUri: String,
)

data class LibraryState(
    val folders: List<String> = emptyList(),
    val entries: List<LibraryEntry> = emptyList(),
    val streams: List<String> = emptyList(),
) {
    fun withFolder(treeUri: String): LibraryState =
        if (treeUri in folders) this else copy(folders = folders + treeUri)

    fun withScan(folderUri: String, found: List<LibraryEntry>): LibraryState =
        copy(entries = (entries.filter { it.folderUri != folderUri } + found)
            .sortedWith(compareBy({ it.folderName.lowercase() }, { it.title.lowercase() })))

    fun withStream(url: String): LibraryState =
        copy(streams = (listOf(url) + streams.filter { it != url }).take(20))

    /** Folders granted but no entries: catalogue was lost (grant or
     *  store), rescan from persisted grants rather than showing empty. */
    fun needsRescan(): Boolean = folders.isNotEmpty() && entries.isEmpty()
    fun folderEntries(folderUri: String): List<LibraryEntry> =
        entries.filter { it.folderUri == folderUri }
}

object FilenameParse {
    private val ext = Regex("""\.(mkv|mp4|m4v|mov|avi|webm|ts|m2ts|wmv|flv|mpg|mpeg|3gp)$""", RegexOption.IGNORE_CASE)
    private val yearRe = Regex("""[\s._\-(\[]((?:19|20)\d{2})[\s._\-)\]]""")
    private val junk = Regex(
        """(?i)\b(2160p|1080p|720p|480p|4k|uhd|hdr10\+?|hdr|dv|dolby[ .]?vision|bluray|blu-ray|bdrip|brrip|webrip|web-dl|webdl|hdtv|dvdrip|x264|x265|h\.?264|h\.?265|hevc|avc|aac|ac3|eac3|dts(?:-hd)?|truehd|atmos|remux|proper|repack|extended|unrated|directors[ .]?cut|multi|subs?|amzn|nf|dsnp|hmax|atvp)\b.*$"""
    )
    private val episode = Regex("""(?i)[\s._\-]s(\d{1,2})e(\d{1,3})\b""")

    /** "The.Movie.2024.1080p.BluRay.x265.mkv" -> ("The Movie", 2024).
     *  "Show S02E05 Title.mkv" -> ("Show S02E05 Title", 0). */
    fun parse(fileName: String): Pair<String, Int> {
        var name = fileName.replace(ext, "")
        val year = yearRe.find("$name ")?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val ep = episode.find(name)
        if (ep != null) {
            val head = name.substring(0, ep.range.first)
            val tail = name.substring(ep.range.last + 1).replace(junk, "")
            val clean = (head + " " + ep.value.trim() + " " + tail)
            return tidy(clean) to 0
        }
        name = name.replace(junk, "")
        if (year > 0) name = name.replace(Regex("""[\s._\-(\[]$year[\s._\-)\]]?"""), " ")
        val title = tidy(name)
        return (title.ifEmpty { tidy(fileName.replace(ext, "")) }) to year
    }

    private fun tidy(s: String): String =
        s.replace(Regex("""[._]+"""), " ").replace(Regex("""\s+"""), " ")
            .trim(' ', '-', '(', ')', '[', ']')
}

object PosterCachePolicy {
    const val MAX_POSTER_BYTES = 40 * 1024
    const val MAX_TOTAL_BYTES = 20L * 1024 * 1024
    const val MAX_POSTERS = 500

    /** Given (name, sizeBytes, lastModified) return names to evict, oldest
     *  first, until both caps hold. Pure; host applies deletions. */
    fun evictions(files: List<Triple<String, Long, Long>>): List<String> {
        val sorted = files.sortedBy { it.third }
        var total = files.sumOf { it.second }
        var count = files.size
        val out = mutableListOf<String>()
        for (f in sorted) {
            if (count <= MAX_POSTERS && total <= MAX_TOTAL_BYTES) break
            out += f.first; total -= f.second; count--
        }
        return out
    }
}

object LibraryStore {
    private const val PREFS = "duovisium_state"
    private const val SEP = "\u001F"
    private const val REC = "\u001E"

    fun load(ctx: Context): LibraryState {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val folders = (p.getString("lib_folders", "") ?: "").split(REC).filter { it.isNotEmpty() }
        val streams = (p.getString("lib_streams", "") ?: "").split(REC).filter { it.isNotEmpty() }
        val entries = (p.getString("lib_entries", "") ?: "").split(REC).filter { it.isNotEmpty() }
            .mapNotNull { rec ->
                val f = rec.split(SEP)
                if (f.size != 7) null else LibraryEntry(
                    f[0], f[1], f[2], f[3].toIntOrNull() ?: 0, f[4], f[5], f[6])
            }
        return LibraryState(folders, entries, streams)
    }

    fun save(ctx: Context, s: LibraryState) {
        fun clean(v: String) = v.replace(SEP, " ").replace(REC, " ")
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("lib_folders", s.folders.joinToString(REC))
            .putString("lib_streams", s.streams.joinToString(REC))
            .putString("lib_entries", s.entries.joinToString(REC) { e ->
                listOf(e.uri, clean(e.fileName), clean(e.title), e.year.toString(),
                    e.folderUri, clean(e.folderName), e.sidecarUri).joinToString(SEP)
            }).apply()
    }
}
