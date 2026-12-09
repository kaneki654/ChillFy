package com.chillfy.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow

class ChillFyApp : Application() {
    lateinit var prefs: Prefs
        private set
    lateinit var library: Library
        private set
    lateinit var catalog: Catalog
        private set
    lateinit var engine: YtEngine
        private set
    lateinit var streams: Streams
        private set
    lateinit var downloads: Downloads
        private set
    lateinit var hub: PlayerHub
        private set
    lateinit var ui: UiState
        private set

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        Images.init(this)
        library = Library(this)
        catalog = Catalog(this)
        engine = YtEngine(this)
        streams = Streams(this)
        downloads = Downloads(this)
        hub = PlayerHub(this)
        ui = UiState()
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CH_DOWNLOADS, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shows progress while ChillFy downloads songs"
                    setShowBadge(false)
                }
            )
        }
        // songs still missing from downloaded playlists get queued again; they start once the app is open
        downloads.sync()
        warmUp()
        // gets yt-dlp ready in the background, so the first song starts sooner
        Thread {
            try {
                engine.ensure()
            } catch (_: Exception) {
            }
            Images.trim()
        }.apply { priority = Thread.MIN_PRIORITY }.start()
    }

    /** Gets the connections to YouTube ready, so the next song you tap starts sooner. */
    fun warmUp() {
        Thread { streams.yt.warmUp() }.start()
    }

    companion object {
        const val CH_DOWNLOADS = "downloads"
    }
}

val Context.chill: ChillFyApp get() = applicationContext as ChillFyApp

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("chillfy", Context.MODE_PRIVATE)

    val theme = MutableStateFlow((sp.getString("theme", "midnight") ?: "midnight").let { if (it == "spotify") "midnight" else it })
    val calm = MutableStateFlow(sp.getBoolean("calm", false))     // reduce motion & effects
    val art = MutableStateFlow(sp.getBoolean("art", true))        // album-art backdrop
    val dyn = MutableStateFlow(sp.getBoolean("dyn", true))        // accent from the album art
    val liquid = MutableStateFlow(sp.getBoolean("liquid", true))  // Glossy's liquid motion
    val libraryGrid = MutableStateFlow(sp.getBoolean("libraryGrid", false))
    val librarySort = MutableStateFlow(sp.getString("librarySort", "recents") ?: "recents")

    fun setTheme(id: String) {
        theme.value = id
        sp.edit().putString("theme", id).apply()
    }

    fun setOption(key: String, on: Boolean) {
        when (key) {
            "calm" -> calm.value = on
            "art" -> art.value = on
            "dyn" -> dyn.value = on
            "liquid" -> liquid.value = on
            "libraryGrid" -> libraryGrid.value = on
            else -> return
        }
        sp.edit().putBoolean(key, on).apply()
    }

    fun setLibrarySort(s: String) {
        librarySort.value = s
        sp.edit().putString("librarySort", s).apply()
    }

    var ytdlpCheckedAt: Long
        get() = sp.getLong("ytdlpCheckedAt", 0)
        set(v) = sp.edit().putLong("ytdlpCheckedAt", v).apply()
}
