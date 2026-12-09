package com.chillfy.app

import android.content.Context
import android.os.Environment
import android.util.Log
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

@Immutable
data class Liked(val track: Track, val at: Long)

/** A playlist you made (or imported from a Spotify link). */
@Immutable
data class UserPlaylist(
    val id: String,
    val name: String,
    val description: String = "",
    val tracks: List<Track> = emptyList(),
    val created: Long = System.currentTimeMillis(),
    val modified: Long = created,
    val download: Boolean = false,
    val image: String = "",
    val source: String = "",
) {
    fun ref() = Ref("user", id, name, "Playlist • You", tracks.firstOrNull()?.cover ?: image)
    val covers: List<String> get() = tracks.map { it.cover }.filter { it.isNotEmpty() }.distinct().take(4)
}

@Immutable
data class SavedAlbum(val album: Album, val at: Long, val download: Boolean = false)

@Immutable
data class SavedPlaylist(val playlist: CatPlaylist, val at: Long, val download: Boolean = false)

@Immutable
data class FollowedArtist(val artist: Artist, val at: Long)

/** A song saved on the phone. [single]: downloaded on its own, so it stays when playlists change. */
@Immutable
data class Download(val track: Track, val path: String, val size: Long, val at: Long, val single: Boolean)

@Immutable
data class LibState(
    val liked: List<Liked> = emptyList(),            // newest first
    val likedDownload: Boolean = false,
    val playlists: List<UserPlaylist> = emptyList(),
    val albums: List<SavedAlbum> = emptyList(),
    val saved: List<SavedPlaylist> = emptyList(),
    val artists: List<FollowedArtist> = emptyList(),
    val downloads: Map<String, Download> = emptyMap(),
    val failed: Set<String> = emptySet(),            // songs no YouTube match was found for
    val history: List<Ref> = emptyList(),            // what you played from, newest first
    val played: Map<String, Long> = emptyMap(),      // ref key -> when it was last played
    val searches: List<Ref> = emptyList(),
) {
    private val likedIds: Set<String> by lazy { liked.mapTo(HashSet()) { it.track.id } }
    fun isLiked(id: String) = id in likedIds
    fun isDownloaded(id: String) = downloads.containsKey(id)
    fun albumSaved(id: Long) = albums.any { it.album.id == id }
    fun savedAlbum(id: Long) = albums.find { it.album.id == id }
    fun playlistSaved(id: Long) = saved.any { it.playlist.id == id }
    fun savedPlaylist(id: Long) = saved.find { it.playlist.id == id }
    fun following(id: Long) = artists.any { it.artist.id == id }
    fun playlist(id: String) = playlists.find { it.id == id }
    val likedTracks: List<Track> get() = liked.map { it.track }

    /** Every song a download-enabled collection wants on the phone. */
    val wanted: Map<String, Track> by lazy {
        val m = LinkedHashMap<String, Track>()
        if (likedDownload) liked.forEach { m[it.track.id] = it.track }
        playlists.filter { it.download }.forEach { p -> p.tracks.forEach { m[it.id] = it } }
        albums.filter { it.download }.forEach { a -> a.album.tracks.forEach { m[it.id] = it } }
        saved.filter { it.download }.forEach { p -> p.playlist.tracks.forEach { m[it.id] = it } }
        m
    }

    fun downloadedCount(tracks: List<Track>) = tracks.count { downloads.containsKey(it.id) }
}

/** Your library (likes, playlists, saved albums, artists, downloads, history) in chillfy_library.json. */
class Library(private val context: Context) {
    private val file = File(context.filesDir, "chillfy_library.json")
    val musicDir: File = (context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: File(context.filesDir, "music")).apply { mkdirs() }
    private val writer = Executors.newSingleThreadExecutor()
    private val _state = MutableStateFlow(load())
    val state: StateFlow<LibState> = _state

    fun download(id: String): Download? = _state.value.downloads[id]

    private fun update(change: (LibState) -> LibState) {
        val snapshot = synchronized(this) {
            val next = change(_state.value)
            if (next === _state.value) return
            _state.value = next
            next
        }
        writer.execute { save(snapshot) }
    }

    private val now get() = System.currentTimeMillis()

    // ------------------------------------------------------------------ liked songs

    fun setLiked(t: Track, on: Boolean) = update { st ->
        if (on == st.isLiked(t.id)) st
        else if (on) st.copy(liked = listOf(Liked(t, now)) + st.liked)
        else st.copy(liked = st.liked.filterNot { it.track.id == t.id })
    }

    fun setLikedDownload(on: Boolean) = update { it.copy(likedDownload = on) }

    // ------------------------------------------------------------------ your playlists

    fun createPlaylist(name: String, tracks: List<Track> = emptyList(), description: String = "", image: String = "", source: String = ""): UserPlaylist {
        var made: UserPlaylist? = null
        update { st ->
            val existing = if (source.isNotEmpty()) st.playlists.find { it.source == source } else null
            if (existing != null) {
                val p = existing.copy(name = name, tracks = tracks.distinctBy { it.id }, image = image.ifEmpty { existing.image }, modified = now)
                made = p
                st.copy(playlists = st.playlists.map { if (it.id == p.id) p else it })
            } else {
                val p = UserPlaylist("p" + now.toString(36) + (0..999).random(), name.trim().ifEmpty { "My playlist" }, description, tracks.distinctBy { it.id }, image = image, source = source)
                made = p
                st.copy(playlists = listOf(p) + st.playlists)
            }
        }
        return made ?: UserPlaylist("none", name)
    }

    fun nextPlaylistName(): String {
        val names = _state.value.playlists.map { it.name }.toSet()
        var n = _state.value.playlists.size + 1
        while ("My playlist #$n" in names) n++
        return "My playlist #$n"
    }

    fun editPlaylist(id: String, name: String, description: String) = update { st ->
        st.copy(playlists = st.playlists.map { if (it.id == id) it.copy(name = name.trim().ifEmpty { it.name }, description = description.trim(), modified = now) else it })
    }

    fun deletePlaylist(id: String) = update { st -> st.copy(playlists = st.playlists.filterNot { it.id == id }, history = st.history.filterNot { it.type == "user" && it.id == id }) }

    /** Adds songs not already in the playlist; returns how many were added. */
    fun addToPlaylist(id: String, tracks: List<Track>): Int {
        var added = 0
        update { st ->
            st.copy(playlists = st.playlists.map { p ->
                if (p.id != id) p else {
                    val have = p.tracks.mapTo(HashSet()) { it.id }
                    val fresh = tracks.filter { have.add(it.id) }
                    added = fresh.size
                    if (fresh.isEmpty()) p else p.copy(tracks = p.tracks + fresh, modified = now)
                }
            })
        }
        return added
    }

    fun removeFromPlaylist(id: String, trackId: String) = update { st ->
        st.copy(playlists = st.playlists.map { p -> if (p.id == id) p.copy(tracks = p.tracks.filterNot { it.id == trackId }, modified = now) else p })
    }

    fun setPlaylistDownload(id: String, on: Boolean) = update { st ->
        st.copy(playlists = st.playlists.map { if (it.id == id) it.copy(download = on) else it })
    }

    // ------------------------------------------------------------------ albums, playlists, artists

    fun setAlbumSaved(a: Album, on: Boolean) = update { st ->
        if (on) {
            if (st.albumSaved(a.id)) st else st.copy(albums = listOf(SavedAlbum(a, now)) + st.albums)
        } else st.copy(albums = st.albums.filterNot { it.album.id == a.id })
    }

    /** Downloading an album also saves it, the way Spotify does. */
    fun setAlbumDownload(a: Album, on: Boolean) = update { st ->
        val old = st.savedAlbum(a.id)
        when {
            old != null -> st.copy(albums = st.albums.map { if (it.album.id == a.id) it.copy(album = if (a.tracks.isNotEmpty()) a else it.album, download = on) else it })
            on -> st.copy(albums = listOf(SavedAlbum(a, now, true)) + st.albums)
            else -> st
        }
    }

    fun setPlaylistSaved(p: CatPlaylist, on: Boolean) = update { st ->
        if (on) {
            if (st.playlistSaved(p.id)) st else st.copy(saved = listOf(SavedPlaylist(p, now)) + st.saved)
        } else st.copy(saved = st.saved.filterNot { it.playlist.id == p.id })
    }

    fun setSavedPlaylistDownload(p: CatPlaylist, on: Boolean) = update { st ->
        val old = st.savedPlaylist(p.id)
        when {
            old != null -> st.copy(saved = st.saved.map { if (it.playlist.id == p.id) it.copy(playlist = if (p.tracks.isNotEmpty()) p else it.playlist, download = on) else it })
            on -> st.copy(saved = listOf(SavedPlaylist(p, now, true)) + st.saved)
            else -> st
        }
    }

    fun setFollowing(a: Artist, on: Boolean) = update { st ->
        if (on) {
            if (st.following(a.id)) st else st.copy(artists = listOf(FollowedArtist(a, now)) + st.artists)
        } else st.copy(artists = st.artists.filterNot { it.artist.id == a.id })
    }

    // ------------------------------------------------------------------ downloads

    fun addDownload(d: Download) = update { st ->
        val old = st.downloads[d.track.id]
        st.copy(downloads = st.downloads + (d.track.id to d.copy(single = d.single || old?.single == true)), failed = st.failed - d.track.id)
    }

    fun markSingle(id: String, single: Boolean) = update { st ->
        val d = st.downloads[id] ?: return@update st
        st.copy(downloads = st.downloads + (id to d.copy(single = single)))
    }

    fun removeDownload(id: String) {
        val d = download(id) ?: return
        update { st -> st.copy(downloads = st.downloads - id) }
        File(d.path).delete()
    }

    /** Deletes downloads nothing wants any more (not wanted by a collection, not saved on their own). */
    fun prune(): Int {
        var doomed = emptyList<Download>()
        update { st ->
            val wanted = st.wanted
            doomed = st.downloads.values.filter { !it.single && it.track.id !in wanted }
            if (doomed.isEmpty()) st else st.copy(downloads = st.downloads - doomed.map { it.track.id }.toSet())
        }
        doomed.forEach { File(it.path).delete() }
        return doomed.size
    }

    fun removeAllDownloads() {
        val all = _state.value.downloads.values.toList()
        update { st ->
            st.copy(
                downloads = emptyMap(), likedDownload = false,
                playlists = st.playlists.map { it.copy(download = false) },
                albums = st.albums.map { it.copy(download = false) },
                saved = st.saved.map { it.copy(download = false) },
            )
        }
        all.forEach { File(it.path).delete() }
    }

    fun markFailed(id: String) = update { st -> st.copy(failed = st.failed + id) }
    fun clearFailed(ids: Collection<String>? = null) = update { st -> st.copy(failed = if (ids == null) emptySet() else st.failed - ids.toSet()) }

    val usedBytes: Long get() = _state.value.downloads.values.sumOf { it.size }

    // ------------------------------------------------------------------ history and searches

    fun played(ref: Ref) = update { st ->
        val r = ref.copy(subtitle = ref.subtitle)
        val played = (st.played + (r.key to now)).entries.sortedByDescending { it.value }.take(300).associate { it.key to it.value }
        st.copy(history = (listOf(r) + st.history.filterNot { it.key == r.key }).take(50), played = played)
    }

    fun clearHistory() = update { it.copy(history = emptyList(), played = emptyMap()) }

    fun addSearch(ref: Ref) = update { st -> st.copy(searches = (listOf(ref) + st.searches.filterNot { it.key == ref.key }).take(20)) }
    fun removeSearch(key: String) = update { st -> st.copy(searches = st.searches.filterNot { it.key == key }) }
    fun clearSearches() = update { it.copy(searches = emptyList()) }

    // ------------------------------------------------------------------ storage

    private fun load(): LibState {
        try {
            if (file.exists()) return parse(JSONObject(file.readText()))
        } catch (e: Exception) {
            Log.e(TAG, "library unreadable, starting empty", e)
            file.copyTo(File(file.parentFile, "chillfy_library.broken.json"), overwrite = true)
            return LibState()
        }
        return migrate()
    }

    private fun parse(o: JSONObject): LibState {
        fun refs(a: JSONArray?) = a.objects().mapNotNull { Ref.fromJson(it) }
        val played = HashMap<String, Long>()
        o.optJSONObject("played")?.let { p -> p.keys().forEach { k -> played[k] = p.optLong(k) } }
        return LibState(
            liked = o.optJSONArray("liked").objects().mapNotNull { j -> Track.fromJson(j.optJSONObject("t"))?.let { Liked(it, j.optLong("at")) } },
            likedDownload = o.optBoolean("likedDl"),
            playlists = o.optJSONArray("playlists").objects().map { j ->
                UserPlaylist(
                    id = j.optString("id"), name = j.optString("n"), description = j.optString("d"),
                    tracks = j.optJSONArray("tr").objects().mapNotNull { Track.fromJson(it) },
                    created = j.optLong("c"), modified = j.optLong("m"), download = j.optBoolean("dl"),
                    image = j.optString("img"), source = j.optString("src"),
                )
            }.filter { it.id.isNotEmpty() },
            albums = o.optJSONArray("albums").objects().mapNotNull { j -> Album.fromJson(j.optJSONObject("a"))?.let { SavedAlbum(it, j.optLong("at"), j.optBoolean("dl")) } },
            saved = o.optJSONArray("saved").objects().mapNotNull { j -> CatPlaylist.fromJson(j.optJSONObject("p"))?.let { SavedPlaylist(it, j.optLong("at"), j.optBoolean("dl")) } },
            artists = o.optJSONArray("artists").objects().mapNotNull { j -> Artist.fromJson(j.optJSONObject("a"))?.let { FollowedArtist(it, j.optLong("at")) } },
            downloads = o.optJSONArray("downloads").objects().mapNotNull { j ->
                val t = Track.fromJson(j.optJSONObject("t")) ?: return@mapNotNull null
                val path = j.optString("p")
                if (!File(path).exists()) null else Download(t, path, j.optLong("s"), j.optLong("at"), j.optBoolean("single"))
            }.associateBy { it.track.id },
            failed = o.optJSONArray("failed").strings().toSet(),
            history = refs(o.optJSONArray("history")),
            played = played,
            searches = refs(o.optJSONArray("searches")),
        )
    }

    private fun save(st: LibState) {
        try {
            val o = JSONObject()
                .put("v", 2)
                .put("liked", JSONArray(st.liked.map { JSONObject().put("t", it.track.toJson()).put("at", it.at) }))
                .put("likedDl", st.likedDownload)
                .put("playlists", JSONArray(st.playlists.map { p ->
                    JSONObject().put("id", p.id).put("n", p.name).put("d", p.description)
                        .put("tr", JSONArray(p.tracks.map { it.toJson() })).put("c", p.created).put("m", p.modified)
                        .put("dl", p.download).put("img", p.image).put("src", p.source)
                }))
                .put("albums", JSONArray(st.albums.map { JSONObject().put("a", it.album.toJson()).put("at", it.at).put("dl", it.download) }))
                .put("saved", JSONArray(st.saved.map { JSONObject().put("p", it.playlist.toJson()).put("at", it.at).put("dl", it.download) }))
                .put("artists", JSONArray(st.artists.map { JSONObject().put("a", it.artist.toJson()).put("at", it.at) }))
                .put("downloads", JSONArray(st.downloads.values.map { d ->
                    JSONObject().put("t", d.track.toJson()).put("p", d.path).put("s", d.size).put("at", d.at).put("single", d.single)
                }))
                .put("failed", JSONArray(st.failed.toList()))
                .put("history", JSONArray(st.history.map { it.toJson() }))
                .put("played", JSONObject(st.played as Map<*, *>))
                .put("searches", JSONArray(st.searches.map { it.toJson() }))
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        } catch (e: Exception) {
            Log.e(TAG, "couldn't save the library", e)
        }
    }

    /** ChillFy 1.x kept downloaded songs and Spotify playlists in library.json: carry them over. */
    private fun migrate(): LibState {
        val old = File(context.filesDir, "library.json")
        if (!old.exists()) return LibState()
        return try {
            val o = JSONObject(old.readText())
            fun spTrack(uri: String, title: String, artist: String, album: String, ms: Long, cover: String) =
                Track("sp:" + uri.substringAfterLast(':'), title, artist, album = album, cover = cover, coverSmall = cover, duration = (ms / 1000).toInt())
            val downloads = o.optJSONArray("songs").objects().mapNotNull { j ->
                val path = j.optString("file")
                if (!File(path).exists()) return@mapNotNull null
                val t = spTrack(j.optString("uri"), j.optString("title"), j.optString("artist"), j.optString("album"), j.optLong("durationMs"), j.optString("art"))
                Download(t, path, File(path).length(), j.optLong("addedAt"), true)
            }.associateBy { it.track.id }
            val playlists = o.optJSONArray("collections").objects().map { j ->
                val cover = j.optString("art").ifEmpty { j.optString("artUrl") }
                UserPlaylist(
                    id = "p" + md5(j.optString("uri")).take(10), name = j.optString("name"), description = j.optString("subtitle"),
                    tracks = j.optJSONArray("tracks").objects().map { t ->
                        spTrack(t.optString("uri"), t.optString("title"), t.optJSONArray("artists").strings().joinToString(", "), t.optString("album"), t.optLong("durationMs"), t.optString("artwork").ifEmpty { cover })
                    },
                    created = j.optLong("addedAt"), image = cover, source = j.optString("uri"),
                )
            }
            LibState(playlists = playlists, downloads = downloads).also { save(it) }
        } catch (e: Exception) {
            Log.w(TAG, "couldn't carry over the old library", e)
            LibState()
        }
    }

    companion object {
        private const val TAG = "ChillFy.Library"
    }
}
