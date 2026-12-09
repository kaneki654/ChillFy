@file:OptIn(ExperimentalFoundationApi::class)

package com.chillfy.app

import android.content.ClipboardManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

// ---------------------------------------------------------------- settings

@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val app = context.chill
    val ui = app.ui
    val look = LocalLook.current
    val lib = libState()
    val dl = dlState()
    val engine by app.engine.state.collectAsState()
    val themeId by app.prefs.theme.collectAsState()
    val used = remember(lib.downloads) { lib.downloads.values.sumOf { it.size } }
    var cache by remember { mutableLongStateOf(-1L) }
    var cacheRound by remember { mutableStateOf(0) }
    LaunchedEffect(cacheRound) {
        cache = withContext(Dispatchers.IO) { dirSize(context.cacheDir) }
    }
    val version = remember {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        } catch (e: Exception) {
            null
        }
    }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        BackBar("Settings")
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = LocalBottom.current)) {
            item { SettingsHeader("Appearance") }
            item { SettingsRow("Theme", themeById(themeId).name) { ui.open(Ref("themes", "themes", "Themes")) } }
            item { ThemeOptions() }

            item { SettingsHeader("Storage") }
            item { SettingsRow("Downloads", "${songsLabel(lib.downloads.size)} • ${formatBytes(used)}") { ui.open(Ref.DOWNLOADS) } }
            item {
                SettingsRow("Remove all downloads", "Deletes every downloaded song from this phone", enabled = lib.downloads.isNotEmpty() || dl.active > 0) {
                    app.confirmRemoveAllDownloads(context)
                }
            }
            item {
                SettingsRow("Clear cache", if (cache >= 0) "${formatBytes(cache)} of covers and pages, downloaded again when needed" else "Measuring…") {
                    thread(name = "clear-cache") {
                        Images.clearCache()
                        File(context.cacheDir, "catalog").listFiles()?.forEach { it.delete() }
                        File(context.cacheDir, "yt-dlp").deleteRecursively()
                        cacheRound++
                    }
                    Memo.map.evictAll()
                    ui.toast("Cache cleared")
                }
            }

            item { SettingsHeader("Downloads") }
            if (dl.active > 0 || lib.failed.isNotEmpty()) item { DownloadStatus(dl, lib.failed.size) }
            item {
                val (title, line) = when (val e = engine) {
                    is Engine.Ready -> "Audio engine ready" to "yt-dlp ${e.version.orEmpty()}".trim()
                    is Engine.Working -> "Audio engine" to e.what
                    is Engine.Failed -> "Audio engine problem" to e.message
                    Engine.Idle -> "Audio engine" to "Starts when you play something"
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(title, style = look.body(15.sp, FontWeight.Medium, if (engine is Engine.Failed) look.error else look.theme.text))
                        Text(line, style = look.body(12.sp, color = look.theme.sub), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            "The backup for finding and fetching songs when YouTube's own API says no. It updates itself once a day, since YouTube changes often.",
                            style = look.body(12.sp, color = look.theme.sub),
                        )
                    }
                    PillButton("Update", primary = false, small = true, enabled = engine !is Engine.Working) {
                        thread(name = "yt-dlp-update") {
                            try {
                                app.engine.updateNow()
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
            }

            item { SettingsHeader("Library") }
            item { SettingsRow("Import from Spotify", "Turn a Spotify link into a ChillFy playlist") { ui.open(Ref("import", "import", "Import")) } }
            item {
                SettingsRow("Clear listening history", "Recently played and the home shortcuts", enabled = lib.history.isNotEmpty()) {
                    ui.dialog = Dialog.Confirm("Clear listening history?", "Recently played and your home shortcuts start over.", "Clear") { app.library.clearHistory() }
                }
            }
            item {
                SettingsRow("Clear recent searches", null, enabled = lib.searches.isNotEmpty()) {
                    app.library.clearSearches()
                    ui.toast("Recent searches cleared")
                }
            }

            item { SettingsHeader("About") }
            item { SettingsRow("Version", "ChillFy ${version.orEmpty()} for Android", enabled = false) {} }
            item {
                Text(
                    "The catalogue, covers and charts come from Deezer's public API. Songs play from YouTube through yt-dlp, " +
                        "and lyrics come from LRCLIB. ChillFy has no ads and no account, and isn't made by Spotify, Deezer or YouTube.",
                    style = look.body(12.sp, color = look.theme.sub), modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
}

private fun dirSize(f: File): Long = if (f.isFile) f.length() else f.listFiles()?.sumOf { dirSize(it) } ?: 0L

@Composable
private fun SettingsHeader(text: String) {
    val look = LocalLook.current
    Text(
        if (look.terminal) "> ${text.lowercase()}" else text, style = look.display(18.sp),
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 6.dp),
    )
}

@Composable
private fun SettingsRow(title: String, subtitle: String?, enabled: Boolean = true, onClick: () -> Unit) {
    val look = LocalLook.current
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = look.body(15.sp, FontWeight.Medium, if (enabled) look.theme.text else look.theme.sub))
            if (!subtitle.isNullOrEmpty()) Text(subtitle, style = look.body(12.sp, color = look.theme.sub), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (enabled) Icon(ChillIcons.ChevronRight, null, Modifier.size(20.dp), tint = look.theme.sub)
    }
}

/** The switches that go with the current theme. */
@Composable
private fun ThemeOptions() {
    val app = LocalContext.current.chill
    val look = LocalLook.current
    val t = look.theme
    val calm by app.prefs.calm.collectAsState()
    val artOn by app.prefs.art.collectAsState()
    val dynOn by app.prefs.dyn.collectAsState()
    val liquidOn by app.prefs.liquid.collectAsState()
    Column {
        OptionRow("Reduce motion & effects", "Stills the rain, stars, grid and liquid swirl", calm) { app.prefs.setOption("calm", it) }
        if (t.art) OptionRow("Album-art backdrop", "Paints the current cover behind the app", artOn) { app.prefs.setOption("art", it) }
        if (t.dyn) OptionRow("Colours from the album art", "The accent follows each song's cover", dynOn) { app.prefs.setOption("dyn", it) }
        if (t.liquid && artOn) OptionRow("Liquid motion", "The cover swirls behind the glass, with a splash on every new song", liquidOn) { app.prefs.setOption("liquid", it) }
    }
}

// ---------------------------------------------------------------- themes

@Composable
fun ThemesScreen() {
    val app = LocalContext.current.chill
    val look = LocalLook.current
    val t = look.theme
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        BackBar("Themes")
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = LocalBottom.current)) {
            item {
                Text(
                    "Pick a look. The backgrounds, cards, player and covers all change with it.",
                    style = look.body(13.sp, color = t.sub), modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
                )
            }
            items(THEMES.chunked(2)) { row ->
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { th -> ThemeCard(th, th.id == t.id, Modifier.weight(1f)) { app.prefs.setTheme(th.id) } }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            item { SettingsHeader("Options") }
            item { ThemeOptions() }
        }
    }
}

@Composable
private fun ThemeCard(th: ChillTheme, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val look = LocalLook.current
    val shape = RoundedCornerShape(if (look.terminal) 0.dp else 10.dp)
    Column(
        modifier.clip(shape).clickable(onClick = onClick).background(look.cardBg)
            .border(if (selected) 2.dp else 1.dp, if (selected) look.accent else look.theme.line, shape).padding(8.dp),
    ) {
        Box {
            ThemePreview(th, Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(if (look.terminal) 0.dp else 6.dp)))
            if (selected) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp).clip(CircleShape).background(look.accent),
                    contentAlignment = Alignment.Center,
                ) { Icon(ChillIcons.Check, "Selected", Modifier.size(14.dp), tint = look.theme.ink) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(th.name, style = TextStyle(fontFamily = th.display, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = look.theme.text))
        Text(th.tagline, style = look.body(11.sp, color = look.theme.sub), maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

// ---------------------------------------------------------------- import from spotify

private class Importer {
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var preview by mutableStateOf<SpotifyCollection?>(null)
    var progress by mutableStateOf<Pair<Int, Int>?>(null)
    var job: Job? = null
}

@Composable
fun ImportScreen() {
    val context = LocalContext.current
    val app = context.chill
    val ui = app.ui
    val look = LocalLook.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val st = remember { Importer() }

    fun lookUp() {
        val text = ui.importText.trim()
        if (text.isEmpty()) return
        focus.clearFocus()
        st.job?.cancel()
        st.error = null
        st.preview = null
        st.busy = true
        st.job = scope.launch {
            try {
                val ref = Spotify.resolve(text) ?: throw IOException("That doesn't look like a Spotify link")
                st.preview = Spotify.load(ref)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                st.error = e.message ?: "Couldn't read that link"
            } finally {
                st.busy = false
            }
        }
    }

    /** Matches the songs to the catalogue (this keeps going if you leave the page), then [done]. */
    fun match(done: suspend (SpotifyCollection, List<Track>) -> Unit) {
        val col = st.preview ?: return
        if (st.progress != null) return
        st.progress = 0 to col.tracks.size
        ui.scope.launch {
            try {
                val tracks = SpotifyImport.tracks(app, col) { i, n -> st.progress = i to n }
                if (tracks.isEmpty()) throw IOException("No songs in that link")
                done(col, tracks)
                ui.importText = ""
                st.preview = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                st.error = e.message ?: "Import failed"
            } finally {
                st.progress = null
            }
        }
    }

    fun asPlaylist(download: Boolean) = match { col, tracks ->
        val p = app.library.createPlaylist(col.name, tracks, col.subtitle, col.artUrl.orEmpty(), source = col.ref.uri)
        if (download) {
            app.library.setPlaylistDownload(p.id, true)
            app.downloads.sync(context)
        }
        ui.toast("Imported ${col.name}")
        ui.open(p.ref())
    }

    fun asAlbum(download: Boolean) = match { col, tracks ->
        val albumId = tracks.filter { it.albumId > 0 }.groupBy { it.albumId }.maxByOrNull { it.value.size }?.key
        val album = albumId?.let {
            try {
                app.catalog.album(it)
            } catch (e: Exception) {
                null
            }
        }
        if (album != null) {
            if (download) app.library.setAlbumDownload(album, true) else app.library.setAlbumSaved(album, true)
            if (download) app.downloads.sync(context)
            ui.toast("Added ${album.title} to Your Library")
            ui.open(album.ref())
        } else {
            val p = app.library.createPlaylist(col.name, tracks, col.subtitle, col.artUrl.orEmpty(), source = col.ref.uri)
            if (download) {
                app.library.setPlaylistDownload(p.id, true)
                app.downloads.sync(context)
            }
            ui.toast("Imported ${col.name}")
            ui.open(p.ref())
        }
    }

    LaunchedEffect(Unit) { if (ui.importText.isNotBlank() && st.preview == null && !st.busy) lookUp() }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        BackBar("Import from Spotify")
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = LocalBottom.current)) {
            item {
                Text("Paste a Spotify link", style = look.display(22.sp), modifier = Modifier.padding(top = 6.dp))
                Text(
                    "Playlists, albums, artists or songs. You can also share a link from the Spotify app straight to ChillFy. " +
                        "Each song is matched to the ChillFy catalogue.",
                    style = look.body(13.sp, color = look.theme.sub), modifier = Modifier.padding(top = 4.dp, bottom = 14.dp),
                )
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SearchField(
                        ui.importText, "open.spotify.com/playlist/…", Modifier.weight(1f), keyboard = KeyboardType.Uri, icon = ChillIcons.Link,
                        onDone = { lookUp() },
                    ) {
                        ui.importText = it
                        st.error = null
                    }
                    Spacer(Modifier.width(4.dp))
                    IconBtn(ChillIcons.Paste, "Paste") {
                        val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                        val pasted = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
                        if (pasted.isNullOrEmpty()) {
                            st.error = "The clipboard is empty"
                        } else {
                            ui.importText = Regex("""https?://\S+""").find(pasted)?.value ?: pasted
                            lookUp()
                        }
                    }
                }
            }
            item {
                val p = st.preview
                when {
                    st.busy -> Row(Modifier.padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                        Spinner(Modifier.size(18.dp), look.accent, 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("Reading the link…", style = look.body(14.sp, color = look.theme.sub))
                    }
                    st.error != null -> Text(st.error.orEmpty(), style = look.body(13.sp, color = look.error), modifier = Modifier.padding(top = 12.dp))
                    p != null -> ImportPreview(
                        p, st.progress,
                        onPlaylist = { asPlaylist(it) },
                        onAlbum = { asAlbum(it) },
                        onArtist = {
                            ui.scope.launch {
                                val a = try {
                                    app.catalog.searchArtist(p.name)
                                } catch (e: Exception) {
                                    null
                                }
                                if (a != null) {
                                    ui.importText = ""
                                    st.preview = null
                                    ui.open(a.ref())
                                } else {
                                    st.error = "Couldn't find ${p.name} in the catalogue"
                                }
                            }
                        },
                        onSong = { download ->
                            match { _, tracks ->
                                val t = tracks.first()
                                if (download) app.downloadTrack(context, t) else app.play(tracks, 0, Ref("track", t.id, t.title))
                            }
                        },
                    )
                    ui.importText.isNotBlank() -> Box(Modifier.padding(top = 14.dp)) { PillButton("Look up", small = true) { lookUp() } }
                }
            }
        }
    }
}

@Composable
private fun ImportPreview(
    p: SpotifyCollection,
    progress: Pair<Int, Int>?,
    onPlaylist: (Boolean) -> Unit,
    onAlbum: (Boolean) -> Unit,
    onArtist: () -> Unit,
    onSong: (Boolean) -> Unit,
) {
    val look = LocalLook.current
    val kind = when (p.type) {
        "album" -> "Album"
        "artist" -> "Artist"
        "track" -> "Song"
        else -> "Playlist"
    }
    Column(Modifier.padding(top = 18.dp).fillMaxWidth().clip(RoundedCornerShape(if (look.terminal) 0.dp else 8.dp)).background(look.cardBg).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Art(p.artUrl, Modifier.size(72.dp), if (p.type == "artist") CircleShape else RoundedCornerShape(4.dp), 300)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(p.name, style = look.body(16.sp, FontWeight.Bold), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    listOf(kind, p.subtitle, if (p.type == "track") formatTime(p.tracks.firstOrNull()?.durationMs ?: 0) else songsLabel(p.tracks.size))
                        .filter { it.isNotBlank() }.joinToString(" • "),
                    style = look.body(13.sp, color = look.theme.sub), maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        if (progress != null) {
            val (done, total) = progress
            Text("Matching songs… $done of $total", style = look.body(13.sp, color = look.theme.sub))
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(look.chipBg)) {
                Box(Modifier.fillMaxWidth(if (total > 0) done / total.toFloat() else 0f).height(4.dp).background(look.accent))
            }
            return@Column
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            when (p.type) {
                "artist" -> PillButton("Open artist", small = true, onClick = onArtist)
                "track" -> {
                    PillButton("Play", icon = ChillIcons.Play, small = true) { onSong(false) }
                    PillButton("Download", icon = ChillIcons.Download, primary = false, small = true) { onSong(true) }
                }
                "album" -> {
                    PillButton("Add album", small = true) { onAlbum(false) }
                    PillButton("Add & download", icon = ChillIcons.Download, primary = false, small = true) { onAlbum(true) }
                }
                else -> {
                    PillButton("Import", small = true) { onPlaylist(false) }
                    PillButton("Import & download", icon = ChillIcons.Download, primary = false, small = true) { onPlaylist(true) }
                }
            }
        }
        if (p.type == "playlist" && p.tracks.size >= 100) {
            Text(
                "Spotify shares the first 100 songs of a playlist through a link.", style = look.body(12.sp, color = look.theme.sub),
                modifier = Modifier.padding(top = 10.dp), textAlign = TextAlign.Start,
            )
        }
    }
}
