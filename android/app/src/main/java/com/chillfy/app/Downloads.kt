package com.chillfy.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.UUID

@Immutable
data class JobInfo(val track: Track, val running: Boolean, val progress: Float, val single: Boolean)

@Immutable
data class DownloadState(val jobs: List<JobInfo> = emptyList()) {
    val active get() = jobs.size
    private val byId: Map<String, JobInfo> by lazy { jobs.associateBy { it.track.id } }
    fun job(trackId: String) = byId[trackId]
    fun pending(tracks: List<Track>) = tracks.count { byId.containsKey(it.id) }
}

/**
 * Saves songs on the phone as m4a, from the same YouTube upload the player streams (the library
 * keeps the catalogue's title, artist and album for them; files that come through yt-dlp are tagged
 * too). Collections marked for download stay in sync: songs added to them are fetched, songs
 * nothing wants any more are deleted.
 */
class Downloads(private val app: ChillFyApp) {
    private class Job(val track: Track, @Volatile var single: Boolean) {
        @Volatile var running = false
        @Volatile var progress = 0f
        @Volatile var processId: String? = null
        @Volatile var cancelled = false
    }

    private val lock = Any()
    private val pending = ArrayDeque<Job>()
    private val running = LinkedHashMap<String, Job>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val library get() = app.library
    @Volatile private var lastProgress = 0L

    private val _state = MutableStateFlow(DownloadState())
    val state: StateFlow<DownloadState> = _state

    /** Downloads one song on its own (it stays even if no playlist wants it). */
    fun single(context: Context, t: Track) {
        if (library.download(t.id) != null) {
            library.markSingle(t.id, true)
            return
        }
        library.clearFailed(listOf(t.id))
        synchronized(lock) { enqueue(t, single = true) }
        pump()
        start(context)
    }

    /** Takes a song off the phone, unless a downloaded playlist or album still has it. */
    fun remove(t: Track): Boolean {
        synchronized(lock) {
            pending.removeAll { it.track.id == t.id && it.single }
            running[t.id]?.let { if (it.single && t.id !in library.state.value.wanted) cancelJob(it) }
        }
        val kept = t.id in library.state.value.wanted
        if (kept) library.markSingle(t.id, false) else library.removeDownload(t.id)
        publish()
        return !kept
    }

    /** Brings the downloads in line with the library: queues what's missing, drops what isn't wanted. */
    fun sync(context: Context? = null) {
        val st = library.state.value
        val wanted = st.wanted
        synchronized(lock) {
            pending.removeAll { !it.single && it.track.id !in wanted }
            for (job in running.values) if (!job.single && job.track.id !in wanted) cancelJob(job)
            for ((id, t) in wanted) if (!st.isDownloaded(id) && id !in st.failed) enqueue(t, single = false)
        }
        scope.launch { library.prune() }
        pump()
        if (context != null) start(context)
    }

    fun retryFailed(context: Context, ids: Collection<String>? = null) {
        library.clearFailed(ids)
        sync(context)
    }

    fun cancelAll() {
        synchronized(lock) {
            pending.clear()
            running.values.forEach { cancelJob(it) }
        }
        publish()
    }

    /** Keeps ChillFy running with a progress notification while songs download. Call it while the app is open. */
    fun start(context: Context) {
        if (_state.value.active == 0) return
        try {
            ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
        } catch (e: Exception) {
            Log.w(TAG, "can't start the download service right now: ${e.message}")
        }
    }

    private fun cancelJob(job: Job) {   // call under lock
        job.cancelled = true
        job.processId?.let { app.engine.cancel(it) }
    }

    private fun enqueue(t: Track, single: Boolean) {   // call under lock
        val job = running[t.id] ?: pending.find { it.track.id == t.id }
        if (job != null) {
            if (single) job.single = true
        } else {
            pending.addLast(Job(t, single))
        }
    }

    private fun pump() {
        synchronized(lock) {
            while (running.size < CONCURRENCY && pending.isNotEmpty()) {
                val job = pending.removeFirst()
                job.running = true
                running[job.track.id] = job
                scope.launch {
                    try {
                        run(job)
                    } finally {
                        synchronized(lock) { running.remove(job.track.id) }
                        pump()
                    }
                }
            }
        }
        publish()
    }

    private fun publish() {
        _state.value = synchronized(lock) {
            DownloadState((running.values + pending).filter { !it.cancelled }.map { JobInfo(it.track, it.running, it.progress, it.single) })
        }
    }

    private fun run(job: Job) {
        val t = job.track
        try {
            if (library.download(t.id) != null) {
                if (job.single) library.markSingle(t.id, true)
                return
            }
            val file = fetch(job)
            if (job.cancelled) {
                file.delete()
                return
            }
            library.addDownload(Download(t, file.absolutePath, file.length(), System.currentTimeMillis(), job.single))
            Images.keep(t.cover)          // so the cover shows offline too
            Images.keep(t.coverSmall)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (job.cancelled) return
            Log.w(TAG, "${t.artist} - ${t.title}: ${e.message}")
            library.markFailed(t.id)
        }
    }

    private fun fetch(job: Job): File {
        val t = job.track
        var vid = app.streams.videoId(t)
        val dir = File(app.cacheDir, "incoming").apply { mkdirs() }
        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        fun get(v: String): File {
            if (job.cancelled) throw IOException("cancelled")
            try {
                return direct(job, dir, id, v)
            } catch (e: IOException) {
                if (job.cancelled) throw IOException("cancelled")
                if (Streams.isGone(e.message.orEmpty())) throw e
                Log.i(TAG, "direct download of $v failed (${e.message}), asking yt-dlp")
            }
            return app.streams.fastFirst("download $v") { fast ->
                if (job.cancelled) throw IOException("cancelled")
                ytdlp(job, dir, id, v, fast)
            }
        }
        val file = try {
            get(vid)
        } catch (e: IOException) {
            if (job.cancelled || !Streams.isGone(e.message.orEmpty())) throw e
            vid = app.streams.videoId(t, avoid = vid)
            get(vid)
        }
        val dest = File(library.musicDir, "${safeName(t.mainArtist)} - ${safeName(t.title)} [$vid].${file.extension}")
        if (!file.renameTo(dest)) {
            file.copyTo(dest, overwrite = true)
            file.delete()
        }
        return dest
    }

    /**
     * Fetches the audio file straight from YouTube's servers (the address the player streams), in
     * 10 MB pieces as yt-dlp does, so no single request is throttled. Seconds, not a minute.
     */
    private fun direct(job: Job, dir: File, id: String, vid: String): File {
        dir.listFiles { f -> f.name.startsWith(id) }?.forEach { it.delete() }
        val a = app.streams.directAudio(vid)
        val out = File(dir, "$id.${if ("webm" in a.mime) "webm" else "m4a"}")
        var total = a.size
        var done = 0L
        try {
            out.outputStream().buffered().use { os ->
                val buf = ByteArray(64 * 1024)
                while (total < 0 || done < total) {
                    if (job.cancelled) throw IOException("cancelled")
                    val end = (if (total > 0) minOf(done + CHUNK, total) else done + CHUNK) - 1
                    val c = Http.open(a.url, a.headers["User-Agent"] ?: Http.DESKTOP_UA, 20_000)
                    try {
                        c.setRequestProperty("Range", "bytes=$done-$end")
                        val code = c.responseCode
                        if (code == 416 && total < 0 && done > 0) break   // past the end of a file of unknown size
                        if (code !in 200..299) throw Http.HttpError(code)
                        if (total < 0) {
                            total = c.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                                ?: if (code == 200) c.contentLengthLong else -1L
                        }
                        var got = 0L
                        c.inputStream.use { input ->
                            while (true) {
                                if (job.cancelled) throw IOException("cancelled")
                                val n = input.read(buf)
                                if (n < 0) break
                                os.write(buf, 0, n)
                                got += n
                                done += n
                                if (total > 0) progress(job, done.toFloat() / total)
                            }
                        }
                        if (code == 200) break   // the server sent the whole file at once
                        if (got == 0L) throw IOException("The download stopped")
                    } finally {
                        c.disconnect()
                    }
                }
            }
        } catch (e: IOException) {
            out.delete()
            throw e
        }
        if (done == 0L) {
            out.delete()
            throw IOException("The download came out empty")
        }
        return out
    }

    private fun progress(job: Job, p: Float) {
        job.progress = p.coerceIn(0f, 1f)
        val now = SystemClock.elapsedRealtime()
        if (now - lastProgress > 300) {
            lastProgress = now
            publish()
        }
    }

    private fun ytdlp(job: Job, dir: File, id: String, vid: String, fast: Boolean): File {
        dir.listFiles { f -> f.name.startsWith(id) }?.forEach { it.delete() }
        val t = job.track
        val req = YoutubeDLRequest("https://www.youtube.com/watch?v=$vid")
        req.addOption("-f", if (fast) "bestaudio[ext=m4a]/bestaudio" else "bestaudio[ext=m4a]/bestaudio/best")
        if (fast) app.streams.fast(req)
        req.addOption("-x")
        req.addOption("--audio-format", "m4a")
        req.addOption("--no-playlist")
        req.addOption("--no-part")
        req.addOption("--no-mtime")
        req.addOption("--newline")
        req.addOption("--socket-timeout", "20")
        req.addOption("--retries", "3")
        req.addOption("--embed-metadata")
        // the catalogue's names in the file's tags, not YouTube's: "@@value" is a literal yt-dlp template
        // (a bare word would be read as a field name), split off again by the regex after the colon.
        for ((key, value) in listOf("title" to t.title, "artist" to t.artist, "album" to t.album)) {
            val v = value.trim().trimEnd('\\')
            if (v.isNotEmpty()) req.addOption("--parse-metadata", "@@" + v.replace("%", "%%").replace(":", "\\:") + ":@@(?P<meta_$key>.+)")
        }
        req.addOption("-o", File(dir, "$id.%(ext)s").absolutePath)
        val pid = "dl-$id-${System.nanoTime()}"
        job.processId = pid
        try {
            app.engine.run(req, pid) { p -> progress(job, p / 100f) }
        } catch (e: YoutubeDL.CanceledException) {
            throw IOException("cancelled")
        } catch (e: InterruptedException) {
            throw IOException("cancelled")
        } catch (e: YoutubeDLException) {
            if (job.cancelled) throw IOException("cancelled")
            output(dir, id)?.let { return it }
            val msg = e.message.orEmpty()
            val line = msg.lines().lastOrNull { it.contains("ERROR") } ?: msg.lines().lastOrNull { it.isNotBlank() }
            throw IOException(line?.substringAfter("ERROR: ")?.take(200) ?: "yt-dlp failed")
        } finally {
            job.processId = null
        }
        return output(dir, id) ?: throw IOException("The download came out empty")
    }

    private fun output(dir: File, id: String): File? =
        dir.listFiles { f -> f.name.startsWith(id) && f.length() > 0 && f.extension.lowercase() in AUDIO }?.maxByOrNull { it.length() }

    companion object {
        private const val TAG = "ChillFy.Downloads"
        private const val CONCURRENCY = 2
        private const val CHUNK = 10L * 1024 * 1024
        private val AUDIO = setOf("m4a", "mp3", "opus", "ogg", "webm", "aac", "mp4")
    }
}

/** Keeps the app alive in the foreground, with a progress notification, while the queue has songs. */
class DownloadService : Service() {
    private val scope = MainScope()
    private var watching = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val downloads = chill.downloads
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, build(downloads.state.value),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        if (!watching) {
            watching = true
            scope.launch {
                var last = 0L
                downloads.state.collect { s ->
                    if (s.active == 0) {
                        ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        val now = SystemClock.elapsedRealtime()
                        if (now - last > 700) {
                            last = now
                            show(s)
                        }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    // Android 15 limits background data syncs to 6 hours a day
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    @SuppressLint("MissingPermission")
    private fun show(s: DownloadState) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, build(s))
    }

    private fun build(s: DownloadState): Notification {
        val current = s.jobs.firstOrNull { it.running }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val left = s.active
        return NotificationCompat.Builder(this, ChillFyApp.CH_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_stat_chillfy)
            .setContentTitle(if (left <= 1) "Downloading 1 song" else "Downloading $left songs")
            .setContentText(current?.let { "${it.track.artist} – ${it.track.title}" } ?: "Getting ready…")
            .setProgress(100, ((current?.progress ?: 0f) * 100).toInt(), current == null || current.progress <= 0f)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val NOTIFICATION_ID = 7
    }
}
