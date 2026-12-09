package com.chillfy.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException

data class SpotifyRef(val type: String, val id: String) {
    val uri get() = "spotify:$type:$id"
}

/** A song as Spotify's page lists it. */
data class SpTrack(
    val uri: String,
    val title: String,
    val artists: List<String>,
    val album: String?,
    val durationMs: Long,
    val artwork: String?,
) {
    val artist get() = artists.joinToString(", ")
}

/** What a Spotify link points at: a playlist, album, artist's top songs, or one song. */
data class SpotifyCollection(
    val ref: SpotifyRef,
    val name: String,
    val subtitle: String,
    val artUrl: String?,
    val tracks: List<SpTrack>,
) {
    val type get() = ref.type
}

/** Turns a Spotify collection into ChillFy songs: each one matched to the catalogue by title, artist and length. */
object SpotifyImport {
    suspend fun tracks(app: ChillFyApp, col: SpotifyCollection, onProgress: (Int, Int) -> Unit): List<Track> {
        val out = ArrayList<Track>(col.tracks.size)
        col.tracks.forEachIndexed { i, s ->
            val secs = (s.durationMs / 1000).toInt()
            val m = s.artists.firstOrNull()?.let { app.catalog.match(s.title, it, secs) }
            out += m ?: Track(
                id = "sp:" + s.uri.substringAfterLast(':'), title = s.title, artist = s.artist, album = s.album.orEmpty(),
                cover = s.artwork ?: col.artUrl.orEmpty(), coverSmall = s.artwork ?: col.artUrl.orEmpty(), duration = secs,
            )
            onProgress(i + 1, col.tracks.size)
        }
        return out.distinctBy { it.id }
    }
}

/**
 * Reads Spotify links through Spotify's public embed pages (the player that sites embed).
 * No account or key: the page carries the title, cover and track list as JSON.
 * Playlists come with up to 100 songs that way, artists with their top 10.
 */
object Spotify {
    private val LINK = Regex("""open\.spotify\.com/(?:intl-[\w-]+/)?(?:embed/)?(track|album|playlist|artist)/([A-Za-z0-9]{22})""")
    private val URI = Regex("""spotify:(track|album|playlist|artist):([A-Za-z0-9]{22})""")
    private val SHORT = Regex("""https?://(?:spotify\.link|spoti\.fi)/[^\s"'<>]+""")
    private val NEXT_DATA = Regex("""<script id="__NEXT_DATA__" type="application/json">(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)

    fun parse(text: String?): SpotifyRef? {
        if (text.isNullOrEmpty()) return null
        val m = LINK.find(text) ?: URI.find(text) ?: return null
        return SpotifyRef(m.groupValues[1], m.groupValues[2])
    }

    fun looksLikeLink(text: String) = parse(text) != null || SHORT.containsMatchIn(text)

    /** The link in a shared or pasted text, following spotify.link short links. */
    suspend fun resolve(text: String): SpotifyRef? = withContext(Dispatchers.IO) {
        parse(text) ?: SHORT.find(text)?.value?.let { expand(it) }
    }

    private fun expand(url: String): SpotifyRef? {
        var next = url
        for (hop in 0 until 6) {
            val c = Http.open(next, Http.DESKTOP_UA, 10000)
            c.instanceFollowRedirects = false
            try {
                val location = c.getHeaderField("Location")
                parse(location)?.let { return it }
                if (location != null && location.startsWith("http")) {
                    next = location
                    continue
                }
                val body = try {
                    c.inputStream.bufferedReader().use { it.readText() }
                } catch (e: IOException) {
                    ""
                }
                return parse(body)
            } finally {
                c.disconnect()
            }
        }
        return null
    }

    suspend fun load(ref: SpotifyRef): SpotifyCollection = withContext(Dispatchers.IO) {
        val e = entity(ref)
        val name = clean(e.optString("name").ifEmpty { e.optString("title") })
        val art = bestImage(e)
        if (ref.type == "track") {
            val artists = e.optJSONArray("artists").objects().map { clean(it.optString("name")) }.filter { it.isNotEmpty() }
            val t = SpTrack(ref.uri, name, artists.ifEmpty { listOf("Unknown artist") }, null, e.optLong("duration"), art)
            SpotifyCollection(ref, name, t.artist, art, listOf(t))
        } else {
            val isAlbum = ref.type == "album"
            val tracks = e.optJSONArray("trackList").objects().mapIndexedNotNull { i, j ->
                val uri = j.optString("uri")
                if (!uri.startsWith("spotify:track:")) return@mapIndexedNotNull null   // podcast episodes and the like
                SpTrack(
                    uri = uri,
                    title = clean(j.optString("title")),
                    artists = splitArtists(j.optString("subtitle")).ifEmpty { listOf(clean(e.optString("subtitle"))) },
                    album = if (isAlbum) name else null,
                    durationMs = j.optLong("duration"),
                    artwork = if (isAlbum) art else null,
                )
            }
            if (tracks.isEmpty()) throw IOException("That ${ref.type} has no songs ChillFy can read")
            val subtitle = clean(e.optString("subtitle"))
            SpotifyCollection(ref, if (ref.type == "artist") "$name · Top songs" else name, subtitle, art, tracks)
        }
    }

    /** A song's artists and cover (playlists list neither in full). */
    fun trackInfo(trackUri: String): Pair<List<String>, String?>? = try {
        val e = entity(SpotifyRef("track", trackUri.substringAfterLast(':')))
        e.optJSONArray("artists").objects().map { clean(it.optString("name")) }.filter { it.isNotEmpty() } to bestImage(e)
    } catch (e: Exception) {
        null
    }

    private fun entity(ref: SpotifyRef): JSONObject {
        val html = try {
            Http.text("https://open.spotify.com/embed/${ref.type}/${ref.id}")
        } catch (e: Http.HttpError) {
            throw IOException(if (e.code == 404) "Spotify says that ${ref.type} doesn't exist (or it's private)" else "Spotify answered ${e.code}")
        }
        val json = NEXT_DATA.find(html)?.groupValues?.get(1) ?: throw IOException("Spotify didn't send the ${ref.type}'s details")
        return try {
            JSONObject(json).getJSONObject("props").getJSONObject("pageProps")
                .getJSONObject("state").getJSONObject("data").getJSONObject("entity")
        } catch (e: Exception) {
            throw IOException("That ${ref.type} isn't public, or Spotify changed its page")
        }
    }

    private fun bestImage(e: JSONObject): String? {
        val vi = e.optJSONObject("visualIdentity")?.optJSONArray("image").objects()
            .map { it.optString("url") to it.optInt("maxWidth") }.filter { it.first.isNotEmpty() }
        vi.maxByOrNull { it.second }?.let { return it.first }
        return e.optJSONObject("coverArt")?.optJSONArray("sources").objects()
            .map { it.optString("url") to it.optInt("width") }.filter { it.first.isNotEmpty() }
            .maxByOrNull { it.second }?.first
    }

    private fun splitArtists(s: String) = clean(s).split(",").map { it.trim() }.filter { it.isNotEmpty() }
    private fun clean(s: String) = s.replace(' ', ' ').trim()
}
