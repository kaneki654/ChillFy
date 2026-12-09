@file:OptIn(UnstableApi::class)

package com.chillfy.app

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.util.LruCache
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.exoplayer.util.EventLogger
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import kotlin.random.Random

private const val K_TRACK = "chillfy.track"
private const val K_CTX = "chillfy.ctx"
private const val K_QUEUED = "chillfy.queued"
private const val K_UID = "chillfy.uid"

private fun newUid() = java.lang.Long.toString(Random.nextLong() and Long.MAX_VALUE, 36)

fun Track.toMediaItem(ctx: Ref?, queued: Boolean = false): MediaItem {
    val uri = playUri()
    val uid = newUid()
    val extras = Bundle().apply {
        putString(K_TRACK, toJson().toString())
        if (ctx != null) putString(K_CTX, ctx.toJson().toString())
        putBoolean(K_QUEUED, queued)
        putString(K_UID, uid)
    }
    return MediaItem.Builder()
        .setMediaId("$id|$uid")
        .setUri(uri)
        // the URI travels to the service as request metadata (local configuration isn't passed along)
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album.ifEmpty { null })
                .setArtworkUri(cover.takeIf { it.isNotEmpty() }?.let { if (it.startsWith("http")) Uri.parse(it) else Uri.fromFile(File(it)) })
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .setExtras(extras)
                .build()
        )
        .build()
}

private val parsedTracks = LruCache<String, Track>(800)

fun MediaItem.track(): Track? {
    val json = mediaMetadata.extras?.getString(K_TRACK)
        ?: return (requestMetadata.mediaUri ?: localConfiguration?.uri)?.let { Track.fromPlayUri(it) }
    parsedTracks.get(json)?.let { return it }
    return try {
        Track.fromJson(JSONObject(json))?.also { parsedTracks.put(json, it) }
    } catch (e: Exception) {
        null
    }
}

fun MediaItem.context(): Ref? = mediaMetadata.extras?.getString(K_CTX)?.let {
    try {
        Ref.fromJson(JSONObject(it))
    } catch (e: Exception) {
        null
    }
}

fun MediaItem.queued(): Boolean = mediaMetadata.extras?.getBoolean(K_QUEUED) == true
fun MediaItem.uid(): String = mediaMetadata.extras?.getString(K_UID) ?: mediaId

private fun MediaItem.withUri(): MediaItem =
    if (localConfiguration != null || requestMetadata.mediaUri == null) this else buildUpon().setUri(requestMetadata.mediaUri).build()

/** The songs in the order they'll play, shuffle included. */
fun Player.playOrder(): List<Int> {
    val tl = currentTimeline
    if (tl.isEmpty) return emptyList()
    val out = ArrayList<Int>(tl.windowCount)
    var i = tl.getFirstWindowIndex(shuffleModeEnabled)
    while (i != C.INDEX_UNSET && out.size < tl.windowCount) {
        out.add(i)
        i = tl.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, shuffleModeEnabled)
    }
    return out
}

/**
 * Spotify-style shuffle on top of ExoPlayer: the song you picked plays first and the rest follow in
 * a random order; songs added to the queue play right after the current one.
 */
private class ChillPlayer(private val exo: ExoPlayer) : ForwardingPlayer(exo) {
    private fun order(indices: List<Int>) {
        if (indices.size != exo.mediaItemCount || indices.isEmpty()) return
        exo.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(indices.toIntArray(), Random.nextLong()))
    }

    private fun reshuffle(first: Int) {
        val n = exo.mediaItemCount
        if (n == 0) return
        val rest = (0 until n).filter { it != first }.shuffled()
        order(if (first in 0 until n) listOf(first) + rest else rest)
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long) {
        super.setMediaItems(mediaItems, startIndex, startPositionMs)
        if (exo.shuffleModeEnabled) reshuffle(startIndex)
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) {
        super.setMediaItems(mediaItems, resetPosition)
        if (exo.shuffleModeEnabled) reshuffle(if (resetPosition) 0 else exo.currentMediaItemIndex)
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>) {
        super.setMediaItems(mediaItems)
        if (exo.shuffleModeEnabled) reshuffle(0)
    }

    override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
        if (shuffleModeEnabled && !exo.shuffleModeEnabled) reshuffle(exo.currentMediaItemIndex)
        super.setShuffleModeEnabled(shuffleModeEnabled)
    }

    override fun addMediaItems(index: Int, mediaItems: MutableList<MediaItem>) {
        val before = if (exo.shuffleModeEnabled) exo.playOrder() else emptyList()
        super.addMediaItems(index, mediaItems)
        if (!exo.shuffleModeEnabled || before.isEmpty()) return
        val at0 = index.coerceIn(0, exo.mediaItemCount)
        val n = mediaItems.size
        val shifted = before.map { if (it >= at0) it + n else it }.toMutableList()
        var at = shifted.indexOf(exo.currentMediaItemIndex) + 1
        while (at in 1 until shifted.size && exo.getMediaItemAt(shifted[at]).queued()) at++
        shifted.addAll(at.coerceIn(0, shifted.size), (at0 until at0 + n).toList())
        order(shifted)
    }

    override fun addMediaItems(mediaItems: MutableList<MediaItem>) = addMediaItems(exo.mediaItemCount, mediaItems)
    override fun addMediaItem(index: Int, mediaItem: MediaItem) = addMediaItems(index, mutableListOf(mediaItem))
    override fun addMediaItem(mediaItem: MediaItem) = addMediaItems(exo.mediaItemCount, mutableListOf(mediaItem))
}

/** Plays in the background with lock-screen and notification controls; remembers the queue. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val saver = Executors.newSingleThreadExecutor()
    private val queueFile by lazy { File(filesDir, "queue.json") }
    private var retried: String? = null
    private var failures = 0

    override fun onCreate() {
        super.onCreate()
        val app = chill
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        val data = ResolvingDataSource.Factory(DefaultDataSource.Factory(this, http), TrackResolver(app))
        // start after well under a second of audio (ExoPlayer waits for 2.5 s by default), then keep
        // filling up to five minutes ahead so a weak signal doesn't stop the song
        val buffering = DefaultLoadControl.Builder()
            .setBufferDurationsMs(60_000, 300_000, 600, 1_500)
            .build()
        val exo = ExoPlayer.Builder(this)
            .setLoadControl(buffering)
            .setMediaSourceFactory(DefaultMediaSourceFactory(data))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        // debug builds log every player event with its time (tag EventLogger), for tuning the start
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) exo.addAnalyticsListener(EventLogger())
        val player = ChillPlayer(exo)
        restore(player)
        exo.addListener(object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                if (events.containsAny(
                        Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED, Player.EVENT_IS_PLAYING_CHANGED,
                        Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED,
                    )
                ) persist(p)
                // the next songs are looked up once this one plays, so they don't slow its start
                if (p.playbackState == Player.STATE_READY && events.containsAny(
                        Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_TIMELINE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                    )
                ) prefetch(p)
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) failures = 0
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) Log.i("ChillFy.Player", "playing ${exo.currentMediaItem?.mediaMetadata?.title}")
            }

            override fun onPlayerError(error: PlaybackException) = recover(exo, error)
        })
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(open)
            .setCallback(object : MediaSession.Callback {
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> =
                    Futures.immediateFuture(mediaItems.map { it.withUri() }.toMutableList())
            })
            .build()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_stat_chillfy) })
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0 || p.playbackState == Player.STATE_ENDED) stopSelf()
    }

    override fun onDestroy() {
        session?.let {
            persist(it.player)
            it.player.release()
            it.release()
        }
        session = null
        super.onDestroy()
    }

    /** Gets the next two songs ready while this one plays. */
    private fun prefetch(p: Player) {
        val tl = p.currentTimeline
        if (tl.isEmpty) return
        var i = p.currentMediaItemIndex
        val repeat = if (p.repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else p.repeatMode
        repeat(2) {
            i = tl.getNextWindowIndex(i, repeat, p.shuffleModeEnabled)
            if (i == C.INDEX_UNSET || i >= p.mediaItemCount) return
            p.getMediaItemAt(i).track()?.let { chill.streams.prefetch(it) }
        }
    }

    /** A song that won't play gets one more try with a fresh address, then the player moves on. */
    private fun recover(p: ExoPlayer, error: PlaybackException) {
        val item = p.currentMediaItem ?: return
        val t = item.track()
        val msg = generateSequence(error as Throwable) { it.cause }.mapNotNull { it.message }.joinToString(" | ")
        Log.w(TAG, "can't play ${t?.title}: $msg")
        if (t != null) chill.streams.invalidate(t.id)
        val offline = listOf("Unable to download", "urlopen error", "Errno", "timed out", "No address", "Network is unreachable", "No internet")
            .any { msg.contains(it, true) } ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
        val uid = item.uid()
        if (retried != uid) {
            retried = uid
            p.prepare()
            return
        }
        retried = null
        if (offline) return      // stays paused with the error showing; skipping would fail the same way
        failures++
        if (failures < 4 && p.hasNextMediaItem()) {
            p.seekToNextMediaItem()
            p.prepare()
        }
    }

    private fun persist(p: Player) {
        if (p.mediaItemCount == 0) {
            saver.execute { queueFile.delete() }
            return
        }
        val items = StringBuilder("[")
        for (i in 0 until p.mediaItemCount) {
            val e = p.getMediaItemAt(i).mediaMetadata.extras ?: continue
            val t = e.getString(K_TRACK) ?: continue
            if (items.length > 1) items.append(',')
            items.append("{\"t\":").append(t)
            e.getString(K_CTX)?.let { items.append(",\"c\":").append(it) }
            if (e.getBoolean(K_QUEUED)) items.append(",\"q\":true")
            items.append('}')
        }
        items.append(']')
        val text = "{\"items\":$items,\"index\":${p.currentMediaItemIndex},\"pos\":${p.currentPosition},\"shuffle\":${p.shuffleModeEnabled},\"repeat\":${p.repeatMode}}"
        saver.execute {
            try {
                val tmp = File(queueFile.parentFile, queueFile.name + ".tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(queueFile)) {
                    queueFile.delete()
                    tmp.renameTo(queueFile)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun restore(p: Player) {
        try {
            if (!queueFile.exists()) return
            val o = JSONObject(queueFile.readText())
            val items = o.optJSONArray("items").objects().mapNotNull { j ->
                val t = Track.fromJson(j.optJSONObject("t")) ?: return@mapNotNull null
                t.toMediaItem(Ref.fromJson(j.optJSONObject("c")), j.optBoolean("q")).withUri()
            }
            if (items.isEmpty()) return
            val index = o.optInt("index").coerceIn(0, items.size - 1)
            p.shuffleModeEnabled = false
            p.setMediaItems(items, index, o.optLong("pos").coerceAtLeast(0))
            p.repeatMode = o.optInt("repeat", Player.REPEAT_MODE_OFF)
            if (o.optBoolean("shuffle")) p.shuffleModeEnabled = true
        } catch (e: Exception) {
            Log.w(TAG, "couldn't restore the queue", e)
        }
    }

    companion object {
        private const val TAG = "ChillFy.Playback"
    }
}

@Immutable
data class QItem(val track: Track, val uid: String, val index: Int, val queued: Boolean)

@Immutable
data class PlayState(
    val track: Track? = null,
    val uid: String? = null,
    val context: Ref? = null,
    val playing: Boolean = false,
    val loading: Boolean = false,
    val durationMs: Long = 0,
    val shuffle: Boolean = false,
    val repeat: Int = Player.REPEAT_MODE_OFF,
    val index: Int = -1,
    val upNext: List<QItem> = emptyList(),     // in play order, after the current song
    val count: Int = 0,
    val error: String? = null,
)

/** The UI's handle on the playback service. */
class PlayerHub(private val context: Context) {
    private var future: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private val waiting = ArrayList<(MediaController) -> Unit>()
    private val _state = MutableStateFlow(PlayState())
    val state: StateFlow<PlayState> = _state

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = sync()
    }

    fun connect() {
        if (future != null) return
        val f = MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        future = f
        f.addListener({
            val c = try {
                f.get()
            } catch (e: Exception) {
                null
            } ?: return@addListener
            controller = c
            c.addListener(listener)
            sync()
            val todo = ArrayList(waiting)
            waiting.clear()
            todo.forEach { it(c) }
        }, ContextCompat.getMainExecutor(context))
    }

    fun release() {
        controller?.removeListener(listener)
        future?.let { MediaController.releaseFuture(it) }
        future = null
        controller = null
    }

    private fun withController(block: (MediaController) -> Unit) {
        val c = controller
        if (c != null) block(c) else {
            waiting.add(block)
            connect()
        }
    }

    private fun sync() {
        val c = controller ?: return
        val item = c.currentMediaItem
        val err = c.playerError
        val order = c.playOrder()
        val pos = order.indexOf(c.currentMediaItemIndex)
        val next = if (pos < 0) emptyList() else order.subList(pos + 1, order.size).take(150).mapNotNull { i ->
            val mi = c.getMediaItemAt(i)
            mi.track()?.let { t -> QItem(t, mi.uid(), i, mi.queued()) }
        }
        _state.value = PlayState(
            track = item?.track(),
            uid = item?.uid(),
            context = item?.context(),
            playing = c.isPlaying,
            loading = c.playWhenReady && c.playbackState == Player.STATE_BUFFERING,
            durationMs = c.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: ((item?.track()?.duration ?: 0) * 1000L),
            shuffle = c.shuffleModeEnabled,
            repeat = c.repeatMode,
            index = c.currentMediaItemIndex,
            upNext = next,
            count = c.mediaItemCount,
            error = err?.let { e -> generateSequence(e as Throwable) { it.cause }.mapNotNull { it.message }.lastOrNull() ?: "Couldn't play this song" },
        )
    }

    fun position(): Long = controller?.currentPosition ?: 0L

    /** Plays [tracks] from [start]; with [shuffle] the shuffle mode is set too (random start when start < 0). */
    fun play(tracks: List<Track>, start: Int = 0, ctx: Ref? = null, shuffle: Boolean? = null) {
        if (tracks.isEmpty()) return
        val first = if (start < 0) tracks.indices.random() else start.coerceIn(0, tracks.size - 1)
        // the lookup starts with the tap, while the player is still being handed the queue
        context.chill.streams.warm(tracks[first])
        withController { c ->
            if (shuffle != null) c.shuffleModeEnabled = shuffle
            c.setMediaItems(tracks.map { it.toMediaItem(ctx) }, first, 0L)
            c.prepare()
            c.play()
        }
    }

    fun toggle() = withController { c ->
        if (c.isPlaying) {
            c.pause()
        } else {
            if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition(0)
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            c.play()
        }
    }

    fun next() = withController { if (it.hasNextMediaItem()) it.seekToNextMediaItem() }
    fun previous() = withController { it.seekToPrevious() }
    fun seek(ms: Long) = withController { it.seekTo(ms) }
    fun skipTo(index: Int) = withController { c ->
        if (index in 0 until c.mediaItemCount) {
            c.seekToDefaultPosition(index)
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            c.play()
        }
    }

    fun toggleShuffle() = withController { it.shuffleModeEnabled = !it.shuffleModeEnabled }

    fun cycleRepeat() = withController {
        it.repeatMode = when (it.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    /** "Add to queue": plays after the current song and anything queued before. */
    fun addToQueue(tracks: List<Track>) = withController { c ->
        if (c.mediaItemCount == 0) {
            play(tracks, 0, null)
            return@withController
        }
        val ctx = c.currentMediaItem?.context()
        var at = c.currentMediaItemIndex + 1
        while (at < c.mediaItemCount && c.getMediaItemAt(at).queued()) at++
        c.addMediaItems(at, tracks.map { it.toMediaItem(ctx, queued = true) })
    }

    /**
     * Adds songs after everything that's lined up, as part of what's playing (autoplay after a single
     * song) — only while the song that asked for them is still the one playing.
     */
    fun continueWith(afterTrackId: String, tracks: List<Track>) = withController { c ->
        if (tracks.isEmpty() || c.currentMediaItem?.track()?.id != afterTrackId) return@withController
        val ctx = c.currentMediaItem?.context()
        c.addMediaItems(c.mediaItemCount, tracks.map { it.toMediaItem(ctx) })
    }

    fun removeAt(index: Int) = withController { c -> if (index in 0 until c.mediaItemCount && index != c.currentMediaItemIndex) c.removeMediaItem(index) }

    fun removeAll(indices: List<Int>) = withController { c ->
        for (i in indices.distinct().sortedDescending()) if (i in 0 until c.mediaItemCount && i != c.currentMediaItemIndex) c.removeMediaItem(i)
    }

    fun pause() = withController { it.pause() }

    fun clearUpNext() = withController { c ->
        val keep = c.currentMediaItemIndex
        if (keep < 0) return@withController
        if (keep + 1 < c.mediaItemCount) c.removeMediaItems(keep + 1, c.mediaItemCount)
        if (keep > 0) c.removeMediaItems(0, keep)
    }

    /** Takes songs out of the queue (e.g. a deleted download's). */
    fun forget(trackIds: Set<String>) = withController { c ->
        for (i in c.mediaItemCount - 1 downTo 0) {
            if (i != c.currentMediaItemIndex && c.getMediaItemAt(i).track()?.id in trackIds) c.removeMediaItem(i)
        }
    }

    fun stop() = withController { it.stop() }
}
