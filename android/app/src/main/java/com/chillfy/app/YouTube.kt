package com.chillfy.app

import android.net.Uri
import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * YouTube's own app API, called straight from the app: the song search YouTube Music uses, and the
 * player's audio addresses as Apple's visionOS app asks for them (no JavaScript puzzle, no sign-in).
 * Each answers in about a second, where yt-dlp spends ten or more just starting Python on a phone.
 * A bot check gets a few fresh visitor ids first; whatever this still can't handle goes to yt-dlp,
 * which keeps up with YouTube through its updates.
 */
class YouTubeApi(dir: File) {
    class Song(val videoId: String, val title: String, val artists: String, val album: String, val duration: Int)
    class Audio(val url: String, val headers: Map<String, String>, val expires: Long, val mime: String, val size: Long)

    private val visitorFile = File(dir, "youtube_visitor.txt")
    @Volatile private var visitor: String? = null

    @Volatile private var warmedAt = 0L

    /**
     * Opens the connections to YouTube (and gets a visitor id) ahead of the first song, so it doesn't
     * pay for the handshakes: a second or two on a phone. Connections stay open about five minutes.
     */
    fun warmUp() {
        val now = System.currentTimeMillis()
        if (now - warmedAt < 4 * 60_000) return
        warmedAt = now
        for (u in listOf("https://www.youtube.com/generate_204", "$MUSIC_ORIGIN/generate_204")) {
            try {
                val c = Http.open(u, Http.DESKTOP_UA, 8_000)
                try {
                    c.responseCode
                } finally {
                    c.disconnect()
                }
            } catch (_: Exception) {
            }
        }
        try {
            if (savedVisitor() == null) freshVisitor()
        } catch (_: Exception) {
        }
    }

    /** Songs on YouTube Music for [query], in YouTube's own order. */
    fun search(query: String): List<Song> {
        val v = savedVisitor()
        val o = post("$MUSIC/search?prettyPrint=false", JSONObject().put("context", musicContext(v)).put("query", query).put("params", SONGS), musicHeaders(v))
        if (v == null) o.optJSONObject("responseContext")?.optString("visitorData")?.takeIf { it.isNotEmpty() }?.let { remember(it) }
        val rows = ArrayList<JSONObject>()
        collect(o, rows)
        return rows.mapNotNull { song(it) }
    }

    /** The song's audio: a direct address, with no signature or throttling puzzle left to solve. */
    fun audio(videoId: String): Audio {
        var o = player(videoId, savedVisitor() ?: freshVisitor())
        // YouTube turns some visitor ids away as bots and lets the next new one straight through:
        // a new id costs a second, where handing the song to yt-dlp costs twenty and meets the same check
        var tries = 1
        while (botCheck(o) && tries < BOT_TRIES) {
            Log.i(TAG, "bot check on $videoId (try $tries), asking for a new visitor id")
            o = player(videoId, freshVisitor())
            tries++
        }
        val ps = o.optJSONObject("playabilityStatus")
        val status = ps?.optString("status").orEmpty()
        if (status != "OK") throw IOException(ps?.optString("reason").orEmpty().ifEmpty { status.ifEmpty { "YouTube sent nothing playable" } })
        val sd = o.optJSONObject("streamingData") ?: throw IOException("YouTube sent no audio")
        val formats = sd.optJSONArray("adaptiveFormats").objects()
            .filter { it.optString("mimeType").startsWith("audio/") && it.optString("url").startsWith("http") }
        // 140 is the 128 kbps AAC every phone plays (and what downloads are saved as)
        val f = formats.firstOrNull { it.optInt("itag") == 140 }
            ?: formats.filter { it.optString("mimeType").startsWith("audio/mp4") }.maxByOrNull { it.optInt("bitrate") }
            ?: formats.maxByOrNull { it.optInt("bitrate") }
            ?: throw IOException("YouTube sent no direct audio")
        val url = f.optString("url")
        val expire = Uri.parse(url).getQueryParameter("expire")?.toLongOrNull()
        val expires = if (expire != null) expire * 1000 - 10 * 60_000
        else System.currentTimeMillis() + (sd.optString("expiresInSeconds").toLongOrNull() ?: 7200L).minus(600).coerceAtLeast(300) * 1000
        return Audio(url, mapOf("User-Agent" to VISION_UA), expires, f.optString("mimeType"), f.optString("contentLength").toLongOrNull() ?: -1L)
    }

    private fun player(videoId: String, v: String): JSONObject {
        val client = JSONObject()
            .put("clientName", "VISIONOS").put("clientVersion", VISION_VERSION)
            .put("deviceMake", "Apple").put("deviceModel", "RealityDevice17,1")
            .put("userAgent", VISION_UA).put("osName", "visionOS").put("osVersion", "26.5.23O471")
            .put("hl", "en").put("gl", region()).put("visitorData", v)
        val body = JSONObject()
            .put("context", JSONObject().put("client", client))
            .put("videoId", videoId)
            .put("playbackContext", JSONObject().put("contentPlaybackContext", JSONObject().put("html5Preference", "HTML5_PREF_WANTS")))
            .put("contentCheckOk", true)
            .put("racyCheckOk", true)
        return post(
            "https://www.youtube.com/youtubei/v1/player?prettyPrint=false", body,
            mapOf(
                "User-Agent" to VISION_UA, "Origin" to "https://www.youtube.com", "X-Goog-Visitor-Id" to v,
                "X-YouTube-Client-Name" to "101", "X-YouTube-Client-Version" to VISION_VERSION,
            ),
        )
    }

    private fun botCheck(o: JSONObject): Boolean {
        val ps = o.optJSONObject("playabilityStatus") ?: return false
        return ps.optString("status") == "LOGIN_REQUIRED" && "bot" in ps.optString("reason").lowercase()
    }

    /** YouTube treats requests without a visitor id as bots; one id lasts for weeks. */
    private fun savedVisitor(): String? {
        visitor?.let { return it }
        synchronized(this) {
            visitor?.let { return it }
            try {
                if (visitorFile.exists() && System.currentTimeMillis() - visitorFile.lastModified() < VISITOR_MAX_AGE) {
                    visitorFile.readText().trim().takeIf { it.isNotEmpty() }?.let { visitor = it }
                }
            } catch (_: Exception) {
            }
            return visitor
        }
    }

    @Synchronized
    private fun freshVisitor(): String {
        val o = post("$MUSIC/visitor_id?prettyPrint=false", JSONObject().put("context", musicContext(null)), musicHeaders(null))
        val v = o.optJSONObject("responseContext")?.optString("visitorData").orEmpty()
        if (v.isEmpty()) throw IOException("YouTube gave no visitor id")
        remember(v)
        return v
    }

    private fun remember(v: String) {
        visitor = v
        try {
            visitorFile.writeText(v)
        } catch (_: Exception) {
        }
    }

    private fun musicContext(v: String?) = JSONObject().put(
        "client",
        JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", musicVersion()).put("hl", "en").put("gl", region())
            .apply { if (v != null) put("visitorData", v) },
    )

    private fun musicHeaders(v: String?) = buildMap {
        put("User-Agent", Http.DESKTOP_UA)
        put("Origin", MUSIC_ORIGIN)
        put("Referer", "$MUSIC_ORIGIN/")
        put("X-YouTube-Client-Name", "67")
        put("X-YouTube-Client-Version", musicVersion())
        if (v != null) put("X-Goog-Visitor-Id", v)
    }

    private fun post(url: String, body: JSONObject, headers: Map<String, String>): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 10_000
            c.readTimeout = 15_000
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Accept-Language", "en")
            for ((k, value) in headers) c.setRequestProperty(k, value)
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            if (code !in 200..299) throw Http.HttpError(code)
            return JSONObject(c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) })
        } catch (e: JSONException) {
            throw IOException("YouTube sent an answer this app can't read")
        } finally {
            c.disconnect()
        }
    }

    /** Every song row in a YouTube Music answer, wherever it sits. */
    private fun collect(x: Any?, out: MutableList<JSONObject>) {
        when (x) {
            is JSONObject -> {
                x.optJSONObject("musicResponsiveListItemRenderer")?.let {
                    out.add(it)
                    return
                }
                val keys = x.keys()
                while (keys.hasNext()) collect(x.opt(keys.next()), out)
            }
            is JSONArray -> for (i in 0 until x.length()) collect(x.opt(i), out)
        }
    }

    /** A row reads "title" over "artists • album • 3:45". */
    private fun song(r: JSONObject): Song? {
        val id = r.optJSONObject("playlistItemData")?.optString("videoId").orEmpty().ifEmpty {
            r.optJSONObject("overlay")?.optJSONObject("musicItemThumbnailOverlayRenderer")?.optJSONObject("content")
                ?.optJSONObject("musicPlayButtonRenderer")?.optJSONObject("playNavigationEndpoint")
                ?.optJSONObject("watchEndpoint")?.optString("videoId").orEmpty()
        }
        if (id.length != 11) return null
        val cols = r.optJSONArray("flexColumns").objects().map { c ->
            c.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")?.optJSONArray("runs").objects()
                .joinToString("") { it.optString("text") }
        }
        val title = cols.getOrNull(0).orEmpty()
        if (title.isEmpty()) return null
        var parts = cols.getOrNull(1).orEmpty().split(" • ").map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.firstOrNull() in setOf("Song", "Video")) parts = parts.drop(1)
        val duration = parts.lastOrNull()?.let { clock(it) } ?: 0
        if (duration > 0) parts = parts.dropLast(1)
        return Song(id, title, parts.getOrNull(0).orEmpty(), parts.getOrNull(1).orEmpty(), duration)
    }

    companion object {
        private const val TAG = "ChillFy.YouTube"
        private const val MUSIC = "https://music.youtube.com/youtubei/v1"
        private const val MUSIC_ORIGIN = "https://music.youtube.com"
        /** YouTube Music's "Songs" filter: official album tracks, not videos or covers. */
        private const val SONGS = "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"
        private const val VISION_VERSION = "1.02"
        const val VISION_UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"
        private const val VISITOR_MAX_AGE = 14L * 24 * 60 * 60 * 1000
        /** Player requests per song before a bot check counts as a refusal. */
        private const val BOT_TRIES = 4

        /** The web app's version is its build date, which YouTube accepts for today's. */
        private fun musicVersion(): String =
            "1." + SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date()) + ".01.00"

        private fun region(): String = Locale.getDefault().country.takeIf { it.length == 2 }?.uppercase(Locale.US) ?: "US"

        /** "3:45" or "1:02:03" in seconds; null for anything else. */
        fun clock(s: String): Int? {
            val bits = s.split(':')
            if (bits.size !in 2..3) return null
            var total = 0
            for (b in bits) total = total * 60 + (b.toIntOrNull() ?: return null)
            return total
        }
    }
}
