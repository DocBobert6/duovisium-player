package app.duovisium.player

import android.content.Context

/**
 * Resume state, held as a value (Laghu state/policy pattern, spec
 * decision 2: Laghu where proven = state brain, Kotlin host).
 * The policy is mirrored in state/resume.laghu. State is an immutable
 * snapshot; every change produces a new value which the host persists.
 * No database, no background work.
 */
data class ResumeEntry(val uri: String, val title: String, val positionMs: Long, val durationMs: Long, val updatedAt: Long)

data class ResumeState(val entries: List<ResumeEntry> = emptyList()) {
    fun withPosition(e: ResumeEntry): ResumeState {
        // Finished (or barely started) videos leave the resume list.
        val keep = e.positionMs > 5_000 && (e.durationMs <= 0 || e.positionMs < e.durationMs - 10_000)
        val rest = entries.filter { it.uri != e.uri }
        val next = if (keep) listOf(e) + rest else rest
        return ResumeState(next.sortedByDescending { it.updatedAt }.take(MAX_ENTRIES))
    }
    fun positionFor(uri: String): Long = entries.firstOrNull { it.uri == uri }?.positionMs ?: 0L
    companion object { const val MAX_ENTRIES = 50 }
}

object ResumeStore {
    private const val PREFS = "duovisium_state"
    private const val KEY = "resume_v1"
    private const val SEP = "\u001F"
    private const val REC = "\u001E"

    fun load(ctx: Context): ResumeState {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "") ?: ""
        if (raw.isEmpty()) return ResumeState()
        val entries = raw.split(REC).mapNotNull { rec ->
            val p = rec.split(SEP)
            if (p.size != 5) null else ResumeEntry(p[0], p[1], p[2].toLongOrNull() ?: 0, p[3].toLongOrNull() ?: 0, p[4].toLongOrNull() ?: 0)
        }
        return ResumeState(entries)
    }

    fun save(ctx: Context, state: ResumeState) {
        val raw = state.entries.joinToString(REC) { e ->
            listOf(e.uri, e.title.replace(SEP, " ").replace(REC, " "), e.positionMs, e.durationMs, e.updatedAt).joinToString(SEP)
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, raw).apply()
    }
}
