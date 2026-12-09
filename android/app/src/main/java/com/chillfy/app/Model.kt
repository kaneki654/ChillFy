package com.chillfy.app

import android.net.Uri
import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject

/**
 * A song. [id] is "dz:<n>" for Deezer's catalogue or "sp:<id>" for a Spotify link that had no
 * catalogue match. The audio itself comes from a download or, failing that, a YouTube stream.
 */
@Immutable
data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val artistId: Long = 0,
    val album: String = "",
    val albumId: Long = 0,
    val cover: String = "",
    val coverSmall: String = "",
    val duration: Int = 0,          // seconds
    val explicit: Boolean = false,
) {
    val thumb: String get() = coverSmall.ifEmpty { cover }
    val mainArtist: String get() = artist.split(", ").first().trim()

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("t", title).put("a", artist).put("ai", artistId)
        .put("al", album).put("ali", albumId).put("c", cover).put("cs", coverSmall)
        .put("d", duration).put("e", explicit)

    /** What the player is handed: the resolver turns it into the downloaded file or a YouTube stream. */
    fun playUri(): Uri = Uri.Builder().scheme("chillfy").authority("track").appendPath(id)
        .appendQueryParameter("t", title).appendQueryParameter("a", artist)
        .appendQueryParameter("d", duration.toString()).build()

    companion object {
        fun fromJson(o: JSONObject?): Track? {
            if (o == null) return null
            val id = o.optString("id")
            if (id.isEmpty()) return null
            return Track(
                id, o.optString("t"), o.optString("a"), o.optLong("ai"), o.optString("al"), o.optLong("ali"),
                o.optString("c"), o.optString("cs"), o.optInt("d"), o.optBoolean("e"),
            )
        }

        fun fromPlayUri(uri: Uri): Track? {
            if (uri.scheme != "chillfy") return null
            val id = uri.lastPathSegment ?: return null
            return Track(
                id, uri.getQueryParameter("t").orEmpty(), uri.getQueryParameter("a").orEmpty(),
                duration = uri.getQueryParameter("d")?.toIntOrNull() ?: 0,
            )
        }
    }
}

@Immutable
data class Album(
    val id: Long,
    val title: String,
    val artist: String,
    val artistId: Long,
    val artistPicture: String = "",
    val cover: String = "",
    val coverSmall: String = "",
    val releaseDate: String = "",   // yyyy-mm-dd
    val type: String = "album",     // album, single, ep, compile
    val nbTracks: Int = 0,
    val duration: Int = 0,
    val label: String = "",
    val tracks: List<Track> = emptyList(),
) {
    val year: String get() = releaseDate.take(4)
    val kind: String
        get() = when (type) {
            "single" -> "Single"
            "ep" -> "EP"
            "compile" -> "Compilation"
            else -> "Album"
        }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("t", title).put("a", artist).put("ai", artistId).put("ap", artistPicture)
        .put("c", cover).put("cs", coverSmall).put("r", releaseDate).put("ty", type).put("n", nbTracks)
        .put("d", duration).put("l", label).put("tr", JSONArray(tracks.map { it.toJson() }))

    companion object {
        fun fromJson(o: JSONObject?): Album? {
            if (o == null || o.optLong("id") == 0L) return null
            return Album(
                o.optLong("id"), o.optString("t"), o.optString("a"), o.optLong("ai"), o.optString("ap"),
                o.optString("c"), o.optString("cs"), o.optString("r"), o.optString("ty", "album"), o.optInt("n"),
                o.optInt("d"), o.optString("l"), o.optJSONArray("tr").objects().mapNotNull { Track.fromJson(it) },
            )
        }
    }
}

@Immutable
data class Artist(
    val id: Long,
    val name: String,
    val picture: String = "",
    val pictureSmall: String = "",
    val fans: Int = 0,
    val nbAlbum: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("n", name).put("p", picture).put("ps", pictureSmall)
        .put("f", fans).put("na", nbAlbum)

    companion object {
        fun fromJson(o: JSONObject?): Artist? {
            if (o == null || o.optLong("id") == 0L) return null
            return Artist(o.optLong("id"), o.optString("n"), o.optString("p"), o.optString("ps"), o.optInt("f"), o.optInt("na"))
        }
    }
}

/** A playlist from the catalogue (editors' and charts playlists). */
@Immutable
data class CatPlaylist(
    val id: Long,
    val title: String,
    val description: String = "",
    val picture: String = "",
    val pictureSmall: String = "",
    val creator: String = "",
    val nbTracks: Int = 0,
    val duration: Int = 0,
    val fans: Int = 0,
    val tracks: List<Track> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("t", title).put("de", description).put("p", picture).put("ps", pictureSmall)
        .put("cr", creator).put("n", nbTracks).put("d", duration).put("f", fans)
        .put("tr", JSONArray(tracks.map { it.toJson() }))

    companion object {
        fun fromJson(o: JSONObject?): CatPlaylist? {
            if (o == null || o.optLong("id") == 0L) return null
            return CatPlaylist(
                o.optLong("id"), o.optString("t"), o.optString("de"), o.optString("p"), o.optString("ps"),
                o.optString("cr"), o.optInt("n"), o.optInt("d"), o.optInt("f"),
                o.optJSONArray("tr").objects().mapNotNull { Track.fromJson(it) },
            )
        }
    }
}

@Immutable
data class Genre(val id: Long, val name: String, val picture: String)

/**
 * Something to open or play from: an album, artist, playlist… Used for navigation, the
 * "recently played" history, the home shortcuts and the player's "playing from".
 *
 * Types: album, artist, playlist (catalogue), user (your playlist), liked, chart (genre top songs),
 * mix (an artist's radio), genre, downloads, track; plus the screens home, search, library, find,
 * settings, themes, recents, discography, import, addsongs.
 */
@Immutable
data class Ref(
    val type: String,
    val id: String,
    val title: String = "",
    val subtitle: String = "",
    val image: String = "",
) {
    val key: String get() = "$type:$id"

    fun toJson(): JSONObject = JSONObject().put("ty", type).put("id", id).put("t", title).put("s", subtitle).put("i", image)

    companion object {
        fun fromJson(o: JSONObject?): Ref? {
            if (o == null) return null
            val type = o.optString("ty")
            if (type.isEmpty()) return null
            return Ref(type, o.optString("id"), o.optString("t"), o.optString("s"), o.optString("i"))
        }

        val LIKED = Ref("liked", "liked", "Liked Songs")
        val DOWNLOADS = Ref("downloads", "downloads", "Downloaded songs")
    }
}

fun Album.ref() = Ref("album", id.toString(), title, "Album • $artist", cover)
fun Artist.ref() = Ref("artist", id.toString(), name, "Artist", picture)
fun CatPlaylist.ref() = Ref("playlist", id.toString(), title, "Playlist • ${creator.ifEmpty { "ChillFy" }}", picture)
fun Track.ref() = Ref("track", id, title, "Song • $artist", cover)
fun mixRef(a: Artist) = Ref("mix", a.id.toString(), "${a.name} Mix", "${a.name} and more", a.picture)
fun chartRef(genreId: Long = 0, name: String = "") =
    Ref("chart", genreId.toString(), if (genreId == 0L) "Top Songs" else "Top $name", "The most played songs right now", "")

/** A larger copy of a Deezer image (their URLs carry the size); other URLs come back unchanged. */
fun bigImage(url: String): String = url.replace(Regex("""/(\d{2,4})x\1-"""), "/1000x1000-")
