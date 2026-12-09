package com.chillfy.app

import android.content.Context
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import kotlin.math.abs

data class SearchResult(
    val tracks: List<Track> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val albums: List<Album> = emptyList(),
    val playlists: List<CatPlaylist> = emptyList(),
) {
    val empty get() = tracks.isEmpty() && artists.isEmpty() && albums.isEmpty() && playlists.isEmpty()
}

data class HomeFeed(
    val tracks: List<Track> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val playlists: List<CatPlaylist> = emptyList(),
    val genreShelves: List<Pair<String, List<CatPlaylist>>> = emptyList(),
)

data class GenreFeed(
    val playlists: List<CatPlaylist> = emptyList(),
    val tracks: List<Track> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
)

data class ArtistPage(
    val artist: Artist,
    val top: List<Track>,
    val albums: List<Album>,
    val related: List<Artist>,
)

/**
 * The music catalogue: Deezer's public API (no account or key), cached in memory and on disk.
 * When the phone is offline the last copy of each page is used, so visited pages still open.
 */
class Catalog(context: Context) {
    private class DeezerError(msg: String) : IOException(msg)

    private val mem = LruCache<String, Pair<Long, JSONObject>>(200)
    private val dir = File(context.cacheDir, "catalog").apply { mkdirs() }

    private suspend fun get(path: String, ttl: Long = HOUR): JSONObject = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        mem.get(path)?.let { (at, o) -> if (now - at < ttl) return@withContext o }
        val file = File(dir, md5(path) + ".json")
        if (file.exists() && now - file.lastModified() < ttl) {
            try {
                return@withContext JSONObject(file.readText()).also { mem.put(path, file.lastModified() to it) }
            } catch (_: Exception) {
            }
        }
        var failure: Exception? = null
        for (attempt in 0..1) {
            try {
                val text = Http.text("https://api.deezer.com/$path", Http.APP_UA, 12000)
                val o = JSONObject(text)
                val err = o.optJSONObject("error")
                if (err != null) {
                    if (err.optInt("code") == 4 && attempt == 0) {     // too many requests: wait a moment
                        delay(1300)
                        continue
                    }
                    throw DeezerError(err.optString("message").ifEmpty { "Not found" })
                }
                file.writeText(text)
                mem.put(path, now to o)
                return@withContext o
            } catch (e: CancellationException) {
                throw e
            } catch (e: DeezerError) {
                failure = e
                break
            } catch (e: Exception) {
                failure = e
                if (attempt == 0) delay(500)
            }
        }
        // offline or failing: an old copy beats nothing
        if (file.exists()) {
            try {
                return@withContext JSONObject(file.readText()).also { mem.put(path, now - ttl + 60_000 to it) }
            } catch (_: Exception) {
            }
        }
        throw if (failure is DeezerError) failure else IOException("No internet connection")
    }

    private fun JSONObject.data() = optJSONArray("data").objects()

    // ------------------------------------------------------------------ parsing

    private fun track(o: JSONObject, album: Album? = null): Track? {
        val id = o.optLong("id")
        if (id == 0L || o.optString("type", "track") != "track") return null
        val a = o.optJSONObject("artist")
        val al = o.optJSONObject("album")
        val md5 = o.optString("md5_image")
        return Track(
            id = "dz:$id",
            title = o.optString("title").trim(),
            artist = a?.optString("name").orEmpty().ifEmpty { album?.artist.orEmpty() },
            artistId = a?.optLong("id")?.takeIf { it != 0L } ?: album?.artistId ?: 0L,
            album = al?.optString("title").orEmpty().ifEmpty { album?.title.orEmpty() },
            albumId = al?.optLong("id")?.takeIf { it != 0L } ?: album?.id ?: 0L,
            cover = al?.optString("cover_big").orEmpty().ifEmpty { album?.cover ?: coverUrl(md5, 500) },
            coverSmall = al?.optString("cover_medium").orEmpty().ifEmpty { album?.coverSmall ?: coverUrl(md5, 250) },
            duration = o.optInt("duration"),
            explicit = o.optBoolean("explicit_lyrics"),
        )
    }

    private fun album(o: JSONObject, artistName: String = "", artistId: Long = 0): Album? {
        val id = o.optLong("id")
        if (id == 0L) return null
        val a = o.optJSONObject("artist")
        val base = Album(
            id = id,
            title = o.optString("title").trim(),
            artist = a?.optString("name").orEmpty().ifEmpty { artistName },
            artistId = a?.optLong("id")?.takeIf { it != 0L } ?: artistId,
            artistPicture = a?.optString("picture_medium").orEmpty(),
            cover = o.optString("cover_big"),
            coverSmall = o.optString("cover_medium"),
            releaseDate = o.optString("release_date"),
            type = o.optString("record_type", "album"),
            nbTracks = o.optInt("nb_tracks"),
            duration = o.optInt("duration"),
            label = o.optString("label"),
        )
        val tracks = o.optJSONObject("tracks")?.data()?.mapNotNull { track(it, base) }.orEmpty()
        return if (tracks.isEmpty()) base else base.copy(tracks = tracks, nbTracks = maxOf(base.nbTracks, tracks.size))
    }

    private fun artist(o: JSONObject): Artist? {
        val id = o.optLong("id")
        if (id == 0L) return null
        return Artist(id, o.optString("name").trim(), o.optString("picture_big"), o.optString("picture_medium"), o.optInt("nb_fan"), o.optInt("nb_album"))
    }

    private fun playlist(o: JSONObject): CatPlaylist? {
        val id = o.optLong("id")
        if (id == 0L) return null
        val creator = (o.optJSONObject("creator") ?: o.optJSONObject("user"))?.optString("name").orEmpty()
        return CatPlaylist(
            id = id,
            title = o.optString("title").trim(),
            description = o.optString("description").trim(),
            picture = o.optString("picture_big"),
            pictureSmall = o.optString("picture_medium"),
            creator = creator,
            nbTracks = o.optInt("nb_tracks"),
            duration = o.optInt("duration"),
            fans = o.optInt("fans"),
            tracks = o.optJSONObject("tracks")?.data()?.mapNotNull { track(it) }.orEmpty(),
        )
    }

    private fun coverUrl(md5: String, size: Int) =
        if (md5.isEmpty()) "" else "https://cdn-images.dzcdn.net/images/cover/$md5/${size}x$size-000000-80-0-0.jpg"

    // ------------------------------------------------------------------ the catalogue

    suspend fun chartTracks(genre: Long = 0, limit: Int = 50) = get("chart/$genre/tracks?limit=$limit").data().mapNotNull { track(it) }
    suspend fun chartAlbums(genre: Long = 0, limit: Int = 25) = get("chart/$genre/albums?limit=$limit").data().mapNotNull { album(it) }
    suspend fun chartArtists(genre: Long = 0, limit: Int = 25) = get("chart/$genre/artists?limit=$limit").data().mapNotNull { artist(it) }
    suspend fun chartPlaylists(genre: Long = 0, limit: Int = 25) = get("chart/$genre/playlists?limit=$limit").data().mapNotNull { playlist(it) }

    suspend fun genres(): List<Genre> = get("genre", WEEK).data().mapNotNull { o ->
        val id = o.optLong("id")
        if (id == 0L) null else Genre(id, o.optString("name"), o.optString("picture_medium"))
    }

    suspend fun genre(id: Long): GenreFeed = supervisorScope {
        val p = async { runCatching { chartPlaylists(id, 20) }.getOrDefault(emptyList()) }
        val t = async { runCatching { chartTracks(id, 50) }.getOrDefault(emptyList()) }
        val al = async { runCatching { chartAlbums(id, 20) }.getOrDefault(emptyList()) }
        val ar = async { runCatching { get("genre/$id/artists", DAY).data().mapNotNull { artist(it) }.take(20) }.getOrDefault(emptyList()) }
        val feed = GenreFeed(p.await(), t.await(), al.await(), ar.await())
        if (feed.playlists.isEmpty() && feed.tracks.isEmpty() && feed.albums.isEmpty()) throw IOException("No internet connection")
        feed
    }

    suspend fun home(): HomeFeed = supervisorScope {
        val t = async { runCatching { chartTracks(0, 50) }.getOrDefault(emptyList()) }
        val al = async { runCatching { chartAlbums(0, 20) }.getOrDefault(emptyList()) }
        val ar = async { runCatching { chartArtists(0, 20) }.getOrDefault(emptyList()) }
        val pl = async { runCatching { chartPlaylists(0, 20) }.getOrDefault(emptyList()) }
        val shelves = HOME_GENRES.map { (name, id) -> async { name to runCatching { chartPlaylists(id, 12) }.getOrDefault(emptyList()) } }
        val feed = HomeFeed(t.await(), al.await(), ar.await(), pl.await(), shelves.map { it.await() }.filter { it.second.isNotEmpty() })
        if (feed.tracks.isEmpty() && feed.albums.isEmpty() && feed.playlists.isEmpty()) throw IOException("No internet connection")
        feed
    }

    suspend fun artist(id: Long): Artist = artist(get("artist/$id", DAY)) ?: throw IOException("Artist not found")

    suspend fun artistPage(id: Long): ArtistPage = supervisorScope {
        val a = async { artist(id) }
        val top = async { runCatching { get("artist/$id/top?limit=10").data().mapNotNull { track(it) } }.getOrDefault(emptyList()) }
        val rel = async { runCatching { related(id) }.getOrDefault(emptyList()) }
        val artist = a.await()
        val albums = runCatching { artistAlbums(artist) }.getOrDefault(emptyList())
        ArtistPage(artist, top.await(), albums, rel.await())
    }

    suspend fun artistAlbums(a: Artist, limit: Int = 100): List<Album> =
        get("artist/${a.id}/albums?limit=$limit", DAY).data().mapNotNull { album(it, a.name, a.id) }
            .distinctBy { it.title.lowercase() + "|" + it.type }

    suspend fun related(id: Long, limit: Int = 20) = get("artist/$id/related?limit=$limit", DAY).data().mapNotNull { artist(it) }

    suspend fun artistRadio(id: Long, limit: Int = 40) = get("artist/$id/radio?limit=$limit", 20 * MINUTE).data().mapNotNull { track(it) }

    suspend fun album(id: Long): Album = album(get("album/$id", DAY)) ?: throw IOException("Album not found")

    suspend fun playlist(id: Long): CatPlaylist {
        val first = playlist(get("playlist/$id")) ?: throw IOException("Playlist not found")
        if (first.tracks.size >= first.nbTracks || first.tracks.isEmpty()) return first
        // long playlists arrive in pages
        val all = ArrayList(first.tracks)
        while (all.size < first.nbTracks && all.size < 600) {
            val page = runCatching { get("playlist/$id/tracks?index=${all.size}&limit=100").data().mapNotNull { track(it) } }.getOrDefault(emptyList())
            if (page.isEmpty()) break
            all.addAll(page)
        }
        return first.copy(tracks = all)
    }

    suspend fun search(q: String): SearchResult = supervisorScope {
        val e = enc(q)
        val t = async { runCatching { get("search/track?q=$e&limit=30", 10 * MINUTE).data().mapNotNull { track(it) } } }
        val ar = async { runCatching { get("search/artist?q=$e&limit=10", 10 * MINUTE).data().mapNotNull { artist(it) } } }
        val al = async { runCatching { get("search/album?q=$e&limit=15", 10 * MINUTE).data().mapNotNull { album(it) } } }
        val pl = async { runCatching { get("search/playlist?q=$e&limit=15", 10 * MINUTE).data().mapNotNull { playlist(it) } } }
        val parts = listOf(t.await(), ar.await(), al.await(), pl.await())
        if (parts.all { it.isFailure }) throw parts.first().exceptionOrNull() ?: IOException("Search failed")
        @Suppress("UNCHECKED_CAST")
        SearchResult(
            (parts[0].getOrNull() as? List<Track>).orEmpty(),
            (parts[1].getOrNull() as? List<Artist>).orEmpty(),
            (parts[2].getOrNull() as? List<Album>).orEmpty(),
            (parts[3].getOrNull() as? List<CatPlaylist>).orEmpty(),
        )
    }

    suspend fun searchArtist(name: String): Artist? =
        runCatching { get("search/artist?q=${enc(name)}&limit=1", DAY).data().firstNotNullOfOrNull { artist(it) } }.getOrNull()

    /** The catalogue's copy of a song known by title, artist and length (used for Spotify links). */
    suspend fun match(title: String, artist: String, duration: Int): Track? {
        val clean = title.replace(Regex("""\s*[(\[](feat\.|ft\.|with )[^)\]]*[)\]]""", RegexOption.IGNORE_CASE), "").trim()
        val q = "artist:\"${artist.replace("\"", "")}\" track:\"${clean.replace("\"", "")}\""
        val strict = runCatching { get("search/track?q=${enc(q)}&limit=6", WEEK).data().mapNotNull { track(it) } }.getOrDefault(emptyList())
        fun fits(t: Track) = duration <= 0 || t.duration <= 0 || abs(t.duration - duration) <= 7
        strict.firstOrNull { fits(it) }?.let { return it }
        val loose = runCatching { get("search/track?q=${enc("$artist $clean")}&limit=6", WEEK).data().mapNotNull { track(it) } }.getOrDefault(emptyList())
        return loose.firstOrNull { fits(it) && it.title.lowercase().contains(clean.lowercase().take(12)) }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        const val DAY = 24 * HOUR
        const val WEEK = 7 * DAY
        private val HOME_GENRES = listOf("Pop" to 132L, "Hip-Hop" to 116L, "R&B" to 165L, "Dance" to 113L)
    }
}
