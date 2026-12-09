package com.chillfy.app

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlin.math.abs

sealed interface Engine {
    data object Idle : Engine
    data class Working(val what: String) : Engine
    data class Ready(val version: String?) : Engine
    data class Failed(val message: String) : Engine
}

/**
 * yt-dlp (with its own Python, ffmpeg and QuickJS, from youtubedl-android). Set up once per run and
 * updated once a day, since YouTube changes often. Every call here blocks: use a background thread.
 */
class YtEngine(private val app: ChillFyApp) {
    private val setup = Any()
    private val rw = ReentrantReadWriteLock()   // updates wait for running commands to finish
    @Volatile private var ready = false
    private val _state = MutableStateFlow<Engine>(Engine.Idle)
    val state: StateFlow<Engine> = _state
    val cacheDir: String get() = File(app.cacheDir, "yt-dlp").apply { mkdirs() }.absolutePath

    fun ensure() {
        if (ready) return
        synchronized(setup) {
            if (ready) return
            try {
                _state.value = Engine.Working("Getting the player ready…")
                YoutubeDL.getInstance().init(app)
                FFmpeg.getInstance().init(app)
                if (System.currentTimeMillis() - app.prefs.ytdlpCheckedAt > DAY_MS) {
                    _state.value = Engine.Working("Updating yt-dlp…")
                    try {
                        YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel._STABLE)
                        app.prefs.ytdlpCheckedAt = System.currentTimeMillis()
                    } catch (e: Exception) {
                        Log.w(TAG, "yt-dlp update failed, using the current one: ${e.message}")
                    }
                }
                ready = true
                _state.value = Engine.Ready(YoutubeDL.getInstance().version(app))
            } catch (e: Exception) {
                _state.value = Engine.Failed(e.message ?: e.javaClass.simpleName)
                throw IOException("The player couldn't start: ${e.message}")
            }
        }
    }

    /** Runs yt-dlp and returns what it printed. */
    fun run(req: YoutubeDLRequest, pid: String, progress: ((Float) -> Unit)? = null): String {
        ensure()
        req.addOption("--cache-dir", cacheDir)
        return rw.read {
            val res = if (progress == null) YoutubeDL.getInstance().execute(req, pid)
            else YoutubeDL.getInstance().execute(req, pid) { p, _, _ -> progress(p) }
            res.out
        }
    }

    fun cancel(pid: String) {
        try {
            YoutubeDL.getInstance().destroyProcessById(pid)
        } catch (_: Exception) {
        }
    }

    fun updateNow() {
        try {
            ensure()
        } catch (_: Exception) {
            return
        }
        rw.write {
            try {
                _state.value = Engine.Working("Updating yt-dlp…")
                YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel._STABLE)
                app.prefs.ytdlpCheckedAt = System.currentTimeMillis()
                _state.value = Engine.Ready(YoutubeDL.getInstance().version(app))
            } catch (e: Exception) {
                _state.value = Engine.Failed("Update failed: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    companion object {
        private const val TAG = "ChillFy.Engine"
        const val DAY_MS = 24L * 60 * 60 * 1000
    }
}

/**
 * Finds each song on YouTube and turns it into something ExoPlayer can play. The search result is
 * remembered for good (so a song always plays the same upload, and downloads match what you
 * streamed); the audio address is remembered until YouTube expires it.
 */
class Streams(private val app: ChillFyApp) {
    data class Resolved(val url: String, val headers: Map<String, String>, val expires: Long)

    /** The next songs, looked up in the background. */
    private val pool = Executors.newFixedThreadPool(2)
    /** The song you asked for: never queued behind the prefetches. */
    private val urgent = Executors.newCachedThreadPool()
    private val inflight = HashMap<String, Future<Resolved>>()
    private val urls = ConcurrentHashMap<String, Resolved>()
    private val idFile = File(app.filesDir, "youtube_ids.json")
    private val ids: MutableMap<String, String> = loadIds()
    private val idWriter = Executors.newSingleThreadExecutor()
    private val searching = HashMap<String, Future<String>>()
    val yt = YouTubeApi(app.filesDir)

    /** The downloaded copy, if there is one. */
    fun localFile(trackId: String): File? = app.library.download(trackId)?.let { d -> File(d.path).takeIf { it.exists() && it.length() > 0 } }

    /** Blocks until the song's audio address is known (or fails). Interruptible. */
    fun resolve(t: Track): Resolved {
        urls[t.id]?.let { if (it.expires > System.currentTimeMillis()) return it }
        val f = synchronized(inflight) {
            inflight[t.id]?.takeIf { !it.isDone } ?: urgent.submit(Callable { fetchStream(t) }).also { inflight[t.id] = it }
        }
        return await(f, "Couldn't load ${t.title}")
    }

    /** Starts looking a song up the moment it's tapped, ahead of the player asking for it. */
    fun warm(t: Track) {
        if (localFile(t.id) != null) return
        urls[t.id]?.let { if (it.expires > System.currentTimeMillis()) return }
        synchronized(inflight) {
            if (inflight[t.id]?.isDone == false) return
            inflight[t.id] = urgent.submit(Callable { fetchStream(t) })
        }
    }

    /** Gets the next songs ready in the background so they start without a wait. */
    fun prefetch(t: Track) {
        if (localFile(t.id) != null) return
        urls[t.id]?.let { if (it.expires > System.currentTimeMillis() + 10 * 60_000) return }
        synchronized(inflight) {
            if (inflight[t.id]?.isDone == false) return
            inflight[t.id] = pool.submit(Callable { fetchStream(t) })
        }
    }

    /** Forgets the audio address (after a playback error); with [wrongVideo], the search result too. */
    fun invalidate(trackId: String, wrongVideo: Boolean = false) {
        urls.remove(trackId)
        if (wrongVideo) synchronized(ids) {
            ids.remove(trackId)
            saveIds()
        }
    }

    /** The YouTube video for a song: remembered, or searched for by artist, title and length. Blocking. */
    fun videoId(t: Track, avoid: String? = null): String {
        if (avoid == null) synchronized(ids) { ids[t.id] }?.let { return it }
        // searched on the calling thread (a pool thread waiting on a search queued behind it would
        // deadlock); a second caller for the same song waits for the first one's answer
        var mine: FutureTask<String>? = null
        val f = synchronized(searching) {
            searching[t.id]?.takeIf { !it.isDone && avoid == null }
                ?: FutureTask { search(t, avoid) }.also {
                    searching[t.id] = it
                    mine = it
                }
        }
        mine?.run()
        return await(f, "No match found for ${t.title}")
    }

    private fun <T> await(f: Future<T>, fallback: String): T {
        try {
            return f.get(100, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            val c = e.cause
            throw if (c is IOException) c else IOException(c?.message ?: fallback)
        } catch (e: TimeoutException) {
            throw IOException("YouTube took too long to answer")
        }
    }

    private fun fetchStream(t: Track): Resolved {
        var vid = videoId(t)
        val r = try {
            streamOf(vid)
        } catch (e: IOException) {
            val m = e.message.orEmpty().lowercase()
            if (!isGone(m)) throw e
            // the remembered upload went away: find another one
            Log.i(TAG, "video $vid for ${t.title} is gone ($m), searching again")
            vid = videoId(t, avoid = vid)
            streamOf(vid)
        }
        urls[t.id] = r
        return r
    }

    /**
     * Whether yt-dlp can skip YouTube's JavaScript challenge. The bundled JS engine (QuickJS) takes a
     * minute or more to solve it on a phone, while the clients that need no JS answer in seconds;
     * the slow way is only the fallback.
     */
    @Volatile
    var fastOk = true
        private set

    /** Adds the fast-path switch: as a raw command it lands after the library's own --js-runtimes. */
    fun fast(req: YoutubeDLRequest) {
        req.addCommands(listOf("--no-js-runtimes"))
    }

    /** Runs [block] the fast way first, then the slow way if that failed for any reason but a vanished video. */
    fun <T> fastFirst(what: String, block: (fast: Boolean) -> T): T {
        if (fastOk) {
            try {
                return block(true)
            } catch (e: IOException) {
                val m = e.message.orEmpty().lowercase()
                if ("no such option" in m) fastOk = false
                if (isGone(m) || m == "cancelled") throw e
                Log.i(TAG, "$what: the fast way failed ($m), trying with the JS engine")
            }
        }
        return block(false)
    }

    /** YouTube's own API first (about a second), yt-dlp when that's refused. */
    private fun streamOf(vid: String): Resolved {
        val started = SystemClock.elapsedRealtime()
        try {
            val a = yt.audio(vid)
            Log.i(TAG, "stream $vid (direct) took ${SystemClock.elapsedRealtime() - started} ms")
            return Resolved(a.url, a.headers, a.expires)
        } catch (e: IOException) {
            if (isGone(e.message.orEmpty())) throw e
            Log.i(TAG, "direct stream for $vid failed (${e.message}), asking yt-dlp")
        }
        return fastFirst("stream $vid") { streamOf(vid, it) }
    }

    /** The direct audio address of a YouTube video, for downloads. */
    fun directAudio(vid: String): YouTubeApi.Audio = yt.audio(vid)

    private fun streamOf(vid: String, fast: Boolean): Resolved {
        val started = SystemClock.elapsedRealtime()
        val req = YoutubeDLRequest("https://www.youtube.com/watch?v=$vid")
        req.addOption("-J")
        // the fast way takes audio-only formats or nothing, so a miss falls back to the full player
        req.addOption("-f", if (fast) "bestaudio[ext=m4a]/bestaudio" else "bestaudio[ext=m4a]/bestaudio/best")
        req.addOption("--no-playlist")
        req.addOption("--no-warnings")
        req.addOption("--socket-timeout", "15")
        if (fast) fast(req)
        val out = ytdlp(req, "st-$vid")
        Log.i(TAG, "stream $vid (${if (fast) "fast" else "js"}) took ${SystemClock.elapsedRealtime() - started} ms")
        val o = try {
            JSONObject(out.substring(out.indexOf('{')))
        } catch (e: Exception) {
            throw IOException("YouTube sent nothing playable")
        }
        val fmt = o.takeIf { it.optString("url").startsWith("http") }
            ?: o.optJSONArray("requested_downloads").objects().firstOrNull { it.optString("url").startsWith("http") }
            ?: o.optJSONArray("requested_formats").objects().firstOrNull { it.optString("url").startsWith("http") }
            ?: throw IOException("YouTube sent no audio for this song")
        val url = fmt.optString("url")
        val headers = HashMap<String, String>()
        fmt.optJSONObject("http_headers")?.let { h -> h.keys().forEach { k -> headers[k] = h.optString(k) } }
        if (headers.keys.none { it.equals("User-Agent", true) }) headers["User-Agent"] = Http.DESKTOP_UA
        val expire = Uri.parse(url).getQueryParameter("expire")?.toLongOrNull()
        val expires = if (expire != null) expire * 1000 - 10 * 60_000 else System.currentTimeMillis() + 2 * 60 * 60_000
        return Resolved(url, headers, expires)
    }

    private fun search(t: Track, avoid: String?): String {
        val started = SystemClock.elapsedRealtime()
        val music = try {
            searchMusic(t, avoid)
        } catch (e: IOException) {
            Log.i(TAG, "YouTube Music search for ${t.title} failed (${e.message})")
            null
        }
        val id = music ?: searchVideos(t, avoid)
        Log.i(TAG, "search for ${t.title} took ${SystemClock.elapsedRealtime() - started} ms (${if (music != null) "music" else "yt-dlp"})")
        synchronized(ids) {
            ids[t.id] = id
            saveIds()
        }
        return id
    }

    /** YouTube Music's song search: the official album track, matched by length, title and artist. */
    private fun searchMusic(t: Track, avoid: String?): String? {
        val who = t.mainArtist
        val songs = yt.search(if (who.isNotEmpty()) "$who ${t.title}" else t.title)
        val best = songs.withIndex()
            .filter { (_, s) -> s.videoId != avoid }
            .maxByOrNull { (i, s) -> scoreSong(t, s, i) }?.value ?: return null
        // no title or artist in common: probably the wrong song, so let the wider video search try
        return best.videoId.takeIf { sameTitle(t, best.title) || sameArtist(t, best.artists) }
    }

    /** yt-dlp's search of all of YouTube: slower, but finds uploads that aren't on YouTube Music. */
    private fun searchVideos(t: Track, avoid: String?): String {
        val who = t.mainArtist
        val query = if (who.isNotEmpty()) "$who - ${t.title}" else t.title
        val req = YoutubeDLRequest("ytsearch8:$query")
        req.addOption("-J")
        req.addOption("--flat-playlist")
        req.addOption("--no-warnings")
        req.addOption("--socket-timeout", "15")
        if (fastOk) fast(req)
        val out = ytdlp(req, "se-${md5(t.id).take(10)}")
        val entries = try {
            JSONObject(out.substring(out.indexOf('{'))).optJSONArray("entries").objects()
        } catch (e: Exception) {
            emptyList()
        }
        val best = entries.withIndex()
            .filter { (_, e) -> e.optString("id").length == 11 && e.optString("id") != avoid }
            .maxByOrNull { (i, e) -> score(t, e, i) }?.value
            ?: throw IOException("No match found on YouTube")
        return best.optString("id")
    }

    private fun ytdlp(req: YoutubeDLRequest, pid: String): String {
        val id = "$pid-${System.nanoTime()}"
        try {
            return app.engine.run(req, id)
        } catch (e: InterruptedException) {
            app.engine.cancel(id)
            Thread.currentThread().interrupt()
            throw IOException("Cancelled")
        } catch (e: YoutubeDL.CanceledException) {
            throw IOException("Cancelled")
        } catch (e: YoutubeDLException) {
            val msg = e.message.orEmpty()
            val line = msg.lines().lastOrNull { it.contains("ERROR") } ?: msg.lines().lastOrNull { it.isNotBlank() }
            throw IOException(line?.substringAfter("ERROR: ")?.take(200) ?: "yt-dlp failed")
        }
    }

    private fun loadIds(): MutableMap<String, String> {
        val map = HashMap<String, String>()
        try {
            if (idFile.exists()) {
                val o = JSONObject(idFile.readText())
                o.keys().forEach { k -> map[k] = o.optString(k) }
            }
        } catch (_: Exception) {
        }
        return map
    }

    private fun saveIds() {   // call holding ids
        val text = JSONObject(ids as Map<*, *>).toString()
        idWriter.execute {
            try {
                val tmp = File(idFile.parentFile, idFile.name + ".tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(idFile)) {
                    idFile.delete()
                    tmp.renameTo(idFile)
                }
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        private const val TAG = "ChillFy.Streams"
        private val GONE = listOf(
            "unavailable", "private", "removed", "terminated", "confirm your age", "age-restricted", "age restricted",
            "inappropriate", "blocked", "copyright", "not available", "no longer available",
        )

        /**
         * YouTube's words for a video that can't be played at all, so another upload is needed. A bot
         * check is not one of them (the same video plays another way), nor is a server hiccup.
         */
        fun isGone(message: String): Boolean {
            val m = message.lowercase()
            if ("not a bot" in m || "service unavailable" in m || "temporarily unavailable" in m) return false
            return GONE.any { it in m }
        }

        private fun lengthScore(diff: Int) = when {
            diff <= 2 -> 30.0
            diff <= 5 -> 22.0
            diff <= 10 -> 14.0
            diff <= 20 -> 5.0
            diff <= 45 -> -6.0
            else -> -30.0
        }

        private fun plain(s: String) = s.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), "")

        private fun sameTitle(t: Track, title: String): Boolean {
            val name = core(t.title)
            return name.isNotEmpty() && title.lowercase().contains(name)
        }

        private fun sameArtist(t: Track, artists: String): Boolean {
            val who = plain(t.mainArtist)
            val theirs = plain(artists)
            return who.isNotEmpty() && theirs.isNotEmpty() && (theirs.contains(who) || who.contains(plain(artists.substringBefore(","))))
        }

        /** How well a YouTube Music song fits the catalogue's: length first, then title, artist and album. */
        fun scoreSong(t: Track, s: YouTubeApi.Song, index: Int): Double {
            var sc = (10 - index).coerceAtLeast(0) * 0.6
            if (t.duration > 0 && s.duration > 0) sc += lengthScore(abs(s.duration - t.duration))
            if (sameTitle(t, s.title)) sc += 10
            if (plain(s.title) == plain(t.title)) sc += 4
            if (sameArtist(t, s.artists)) sc += 12
            if (t.album.isNotEmpty() && s.album.isNotEmpty() && plain(s.album) == plain(t.album)) sc += 6
            val title = s.title.lowercase()
            val mine = (t.title + " " + t.album).lowercase()
            for ((word, re) in UNWANTED) if (re.containsMatchIn(title) && word !in mine) sc -= 15
            return sc
        }
        private val UNWANTED = listOf(
            "live", "cover", "karaoke", "instrumental", "remix", "sped up", "slowed", "reverb", "8d", "nightcore",
            "acoustic", "piano", "reaction", "1 hour", "loop", "extended", "bass boosted", "tutorial", "lesson", "mashup",
        ).map { it to Regex("""\b${Regex.escape(it)}\b""") }

        private fun core(s: String) = s.lowercase()
            .replace(Regex("""\s*[(\[](feat\.|ft\.|with )[^)\]]*[)\]]"""), "")
            .substringBefore(" - ").trim()

        /** How well a search result fits the song: length first, then the official upload, then words. */
        fun score(t: Track, e: JSONObject, index: Int): Double {
            val title = e.optString("title").lowercase()
            val channel = (e.optString("channel").ifEmpty { e.optString("uploader") }).lowercase()
            val dur = e.optDouble("duration", 0.0).toInt()
            var s = (8 - index) * 0.8
            if (t.duration > 0 && dur > 0) s += lengthScore(abs(dur - t.duration))
            if (e.optString("live_status") == "is_live") s -= 50
            if (channel.endsWith(" - topic")) s += 12
            val artist = t.mainArtist.lowercase()
            val ch = channel.removeSuffix(" - topic").removeSuffix("vevo").replace(" ", "")
            if (artist.isNotEmpty() && ch.isNotEmpty() && (ch.contains(artist.replace(" ", "")) || artist.replace(" ", "").contains(ch))) s += 8
            val name = core(t.title)
            if (name.isNotEmpty() && title.contains(name)) s += 10
            if (artist.isNotEmpty() && title.contains(artist)) s += 3
            if ("official audio" in title) s += 4
            val mine = (t.title + " " + t.album).lowercase()
            for ((word, re) in UNWANTED) if (re.containsMatchIn(title) && word !in mine) s -= 15
            return s
        }
    }
}

/** Plays "chillfy://track/…" items: the downloaded file when there is one, otherwise the YouTube stream. */
@UnstableApi
class TrackResolver(private val app: ChillFyApp) : ResolvingDataSource.Resolver {
    override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
        val uri = dataSpec.uri
        if (uri.scheme != "chillfy") return dataSpec
        val t = Track.fromPlayUri(uri) ?: throw IOException("Unknown song")
        app.streams.localFile(t.id)?.let { return dataSpec.withUri(Uri.fromFile(it)) }
        if (dataSpec.position == 0L) Log.i("ChillFy.Player", "opening ${t.title} [${t.id}] on ${Thread.currentThread().name}")
        val r = app.streams.resolve(t)
        return dataSpec.buildUpon()
            .setUri(Uri.parse(r.url))
            .setHttpRequestHeaders(dataSpec.httpRequestHeaders + r.headers)
            .build()
    }
}
