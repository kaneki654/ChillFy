package com.chillfy.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import kotlin.math.abs

/**
 * Lyrics for the Now Playing card, from LRCLIB (lrclib.net): a free, open lyrics database
 * with time-synced lines. Results (and "none found") are cached per song.
 */
object Lyrics {
    data class Line(val ms: Long, val text: String)
    data class Result(val lines: List<Line>, val plain: String?, val instrumental: Boolean) {
        val synced get() = lines.isNotEmpty()
        val empty get() = lines.isEmpty() && plain.isNullOrBlank() && !instrumental
    }

    private val memory = HashMap<String, Result>()
    private val STAMP = Regex("""\[(\d{1,3}):(\d{1,2}(?:\.\d{1,3})?)]""")

    suspend fun get(context: Context, song: Track): Result? = withContext(Dispatchers.IO) {
        synchronized(memory) { memory[song.id] }?.let { return@withContext it }
        val dir = File(context.filesDir, "lyrics").apply { mkdirs() }
        val cached = File(dir, md5(song.id) + ".json")
        val json = if (cached.exists()) cached.readText() else {
            val fetched = fetch(song) ?: return@withContext null      // offline: try again next time
            cached.writeText(fetched)
            fetched
        }
        val o = JSONObject(json)
        val result = Result(
            lines = parse(o.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }),
            plain = o.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" },
            instrumental = o.optBoolean("instrumental"),
        )
        synchronized(memory) { memory[song.id] = result }
        result
    }

    /** The best LRCLIB match as JSON, "{}" when there is none, null when the request failed. */
    private fun fetch(song: Track): String? {
        val title = cleanTitle(song.title)
        val artist = song.mainArtist
        val url = "https://lrclib.net/api/search?track_name=${enc(title)}&artist_name=${enc(artist)}"
        val list = try {
            JSONArray(Http.text(url, Http.APP_UA))
        } catch (e: Exception) {
            return null
        }
        val secs = song.duration.toDouble()
        val candidates = list.objects()
        fun close(o: JSONObject, tolerance: Double) = secs <= 0 || abs(o.optDouble("duration", 0.0) - secs) <= tolerance
        val best = candidates.firstOrNull { close(it, 4.0) && it.optString("syncedLyrics").let { s -> s.isNotBlank() && s != "null" } }
            ?: candidates.firstOrNull { close(it, 4.0) && (it.optBoolean("instrumental") || it.optString("plainLyrics").let { s -> s.isNotBlank() && s != "null" }) }
            ?: candidates.firstOrNull { close(it, 10.0) && it.optString("syncedLyrics").let { s -> s.isNotBlank() && s != "null" } }
        return best?.toString() ?: "{}"
    }

    private fun parse(lrc: String?): List<Line> {
        if (lrc == null) return emptyList()
        val out = ArrayList<Line>()
        for (raw in lrc.lines()) {
            val stamps = STAMP.findAll(raw).toList()
            if (stamps.isEmpty()) continue
            val text = raw.substring(stamps.last().range.last + 1).trim()
            for (m in stamps) {
                val ms = m.groupValues[1].toLong() * 60_000 + (m.groupValues[2].toDouble() * 1000).toLong()
                out.add(Line(ms, text))
            }
        }
        return out.sortedBy { it.ms }
    }

    /** "Song (feat. X) - Remastered 2011" -> "Song": the part lyrics sites file it under. */
    private fun cleanTitle(t: String): String =
        t.replace(Regex("""\s*[(\[](feat\.|ft\.|with |from |remaster|live|bonus)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE), "")
            .substringBefore(" - ").trim().ifEmpty { t }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
