@file:OptIn(ExperimentalFoundationApi::class)

package com.chillfy.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private val LIB_CHIPS = listOf("playlists" to "Playlists", "albums" to "Albums", "artists" to "Artists", "downloaded" to "Downloaded")
val SORT_LABELS = mapOf("recents" to "Recents", "added" to "Recently added", "alpha" to "Alphabetical")

/** One thing in Your Library. [pinned]: 2 for Liked Songs, 1 for Downloaded songs, 0 for the rest. */
private data class LibItem(val ref: Ref, val kind: String, val added: Long, val pinned: Int = 0, val downloaded: Boolean = false)

private fun libItems(lib: LibState): List<LibItem> = buildList {
    add(LibItem(Ref.LIKED.copy(subtitle = "Playlist • ${songsLabel(lib.liked.size)}"), "playlist", 0, pinned = 2, downloaded = lib.likedDownload))
    if (lib.downloads.isNotEmpty()) {
        add(LibItem(Ref.DOWNLOADS.copy(subtitle = "Playlist • ${songsLabel(lib.downloads.size)}"), "playlist", 0, pinned = 1, downloaded = true))
    }
    lib.playlists.forEach { add(LibItem(it.ref(), "playlist", it.created, downloaded = it.download)) }
    lib.albums.forEach { add(LibItem(it.album.ref(), "album", it.at, downloaded = it.download)) }
    lib.saved.forEach { add(LibItem(it.playlist.ref(), "playlist", it.at, downloaded = it.download)) }
    lib.artists.forEach { add(LibItem(it.artist.ref(), "artist", it.at)) }
}

/** The ⋮ menu for something in your library, with what the library knows about it. */
fun menuFor(r: Ref, lib: LibState): Sheet.Menu = when (r.type) {
    "album" -> lib.savedAlbum(r.id.toLongOrNull() ?: 0)?.let { Sheet.Menu(r, it.album.tracks, album = it.album) } ?: Sheet.Menu(r)
    "playlist" -> lib.savedPlaylist(r.id.toLongOrNull() ?: 0)?.let { Sheet.Menu(r, it.playlist.tracks, playlist = it.playlist) } ?: Sheet.Menu(r)
    "user" -> Sheet.Menu(r, lib.playlist(r.id)?.tracks.orEmpty())
    "liked" -> Sheet.Menu(r, lib.likedTracks)
    "downloads" -> Sheet.Menu(r, lib.downloads.values.sortedByDescending { it.at }.map { it.track })
    "artist" -> lib.artists.find { it.artist.id.toString() == r.id }?.let { Sheet.Menu(r, artist = it.artist) } ?: Sheet.Menu(r)
    else -> Sheet.Menu(r)
}

// ---------------------------------------------------------------- your library

@Composable
fun LibraryScreen() {
    val app = LocalContext.current.chill
    val ui = app.ui
    val look = LocalLook.current
    val lib = libState()
    val play = playState()
    val grid by app.prefs.libraryGrid.collectAsState()
    val sort by app.prefs.librarySort.collectAsState()
    var filtering by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf("") }
    val chip = ui.libChip
    val shown = remember(lib, chip, sort, filter) {
        val q = filter.trim().lowercase()
        val order = when (sort) {
            "alpha" -> compareBy<LibItem> { it.ref.title.lowercase() }
            "added" -> compareByDescending<LibItem> { it.added }
            else -> compareByDescending<LibItem> { maxOf(lib.played[it.ref.key] ?: 0L, it.added) }
        }
        libItems(lib).filter { i ->
            val kind = when (chip) {
                "playlists" -> i.kind == "playlist"
                "albums" -> i.kind == "album"
                "artists" -> i.kind == "artist"
                "downloaded" -> i.downloaded
                else -> true
            }
            kind && (q.isEmpty() || i.ref.title.lowercase().contains(q) || i.ref.subtitle.lowercase().contains(q))
        }.sortedWith(compareByDescending<LibItem> { it.pinned }.then(order))
    }
    val list = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val start = remember { ui.reselect }
    LaunchedEffect(ui.reselect) {
        if (ui.reselect != start) {
            if (grid) gridState.animateScrollToItem(0) else list.animateScrollToItem(0)
        }
    }
    val extras = chip == null && filter.isBlank()
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar { ui.drawer = true }
            Spacer(Modifier.width(12.dp))
            Text(if (look.terminal) "~/library" else "Your Library", style = look.display(22.sp), modifier = Modifier.weight(1f), maxLines = 1)
            IconBtn(ChillIcons.Search, "Search Your Library") {
                filtering = !filtering
                if (!filtering) filter = ""
            }
            IconBtn(ChillIcons.Add, "Create", size = 28.dp) { ui.sheet = Sheet.Create }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            if (chip != null) {
                Box(Modifier.size(32.dp).clip(CircleShape).background(look.chipBg).clickable { ui.libChip = null }, contentAlignment = Alignment.Center) {
                    Icon(ChillIcons.Close, "Clear filter", Modifier.size(16.dp), tint = look.theme.text)
                }
            }
            for ((key, label) in LIB_CHIPS) {
                if (chip == null || chip == key) Chip(label, chip == key) { ui.libChip = if (chip == key) null else key }
            }
        }
        if (filtering) {
            SearchField(filter, "Search Your Library", Modifier.padding(horizontal = 16.dp, vertical = 6.dp), autoFocus = true) { filter = it }
        } else {
            Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.clip(RoundedCornerShape(50)).clickable { ui.sheet = Sheet.LibrarySort }.padding(horizontal = 6.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(ChillIcons.Sort, null, Modifier.size(16.dp), tint = look.theme.text)
                    Spacer(Modifier.width(6.dp))
                    Text(SORT_LABELS[sort] ?: "Recents", style = look.body(13.sp, FontWeight.Medium))
                }
                Spacer(Modifier.weight(1f))
                IconBtn(if (grid) ChillIcons.ListView else ChillIcons.Grid, if (grid) "Show as list" else "Show as grid", size = 18.dp) {
                    app.prefs.setOption("libraryGrid", !grid)
                }
            }
        }
        val bottom = LocalBottom.current
        if (grid) {
            LazyVerticalGrid(
                GridCells.Fixed(3), Modifier.weight(1f), state = gridState,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = bottom),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(shown.size, key = { shown[it].ref.key }) { i -> LibCell(shown[i], lib, play) }
                if (shown.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { NoMatch(filter) }
                if (extras) {
                    item(key = "addArtists") { LibActionCell(ChillIcons.Add, "Add artists", true) { ui.select(Tab.SEARCH) } }
                    item(key = "import") { LibActionCell(ChillIcons.Link, "Import from Spotify", false) { ui.open(Ref("import", "import", "Import")) } }
                }
            }
        } else {
            LazyColumn(Modifier.weight(1f), state = list, contentPadding = PaddingValues(top = 4.dp, bottom = bottom)) {
                items(shown.size, key = { shown[it].ref.key }) { i -> LibRow(shown[i], lib, play) }
                if (shown.isEmpty()) item { NoMatch(filter) }
                if (extras) {
                    item(key = "addArtists") { LibAction(ChillIcons.Add, "Add artists", true) { ui.select(Tab.SEARCH) } }
                    item(key = "import") { LibAction(ChillIcons.Link, "Import from Spotify", false) { ui.open(Ref("import", "import", "Import")) } }
                }
            }
        }
    }
}

@Composable
private fun NoMatch(filter: String) {
    if (filter.isNotBlank()) EmptyBlock("Couldn't find “${filter.trim()}”", "Try searching again using a different spelling or keyword.")
    else EmptyBlock("Nothing here yet", "Save albums and playlists, follow artists, or download music to see them here.")
}

@Composable
private fun LibRow(i: LibItem, lib: LibState, play: PlayState) {
    val app = LocalContext.current.chill
    val r = i.ref
    ListRow(
        r.title, r.subtitle, highlight = play.context?.key == r.key && play.track != null, pinned = i.pinned > 0, downloaded = i.downloaded,
        artSize = 64.dp, circle = r.type == "artist",
        onLongClick = { app.ui.sheet = menuFor(r, lib) }, onClick = { app.ui.open(r) },
    ) { RefArt(r, lib, it, maxPx = 200) }
}

@Composable
private fun LibCell(i: LibItem, lib: LibState, play: PlayState) {
    val app = LocalContext.current.chill
    val look = LocalLook.current
    val r = i.ref
    val circle = r.type == "artist"
    val current = play.context?.key == r.key && play.track != null
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).combinedClickable(onLongClick = { app.ui.sheet = menuFor(r, lib) }, onClick = { app.ui.open(r) }),
        horizontalAlignment = if (circle) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        RefArt(r, lib, Modifier.fillMaxWidth().aspectRatio(1f).clip(if (circle) CircleShape else RoundedCornerShape(if (look.terminal) 0.dp else 4.dp)))
        Spacer(Modifier.height(6.dp))
        Text(r.title, style = look.body(13.sp, FontWeight.SemiBold, if (current) look.accent else look.theme.text), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (i.pinned > 0) Icon(ChillIcons.Pin, "Pinned", Modifier.padding(end = 4.dp).size(11.dp), tint = look.accent)
            if (i.downloaded) DownloadedMark()
            Text(r.subtitle.substringBefore(" • ").takeIf { circle || r.subtitle.isEmpty() } ?: r.subtitle, style = look.body(12.sp, color = look.theme.sub), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun LibAction(icon: ImageVector, label: String, circle: Boolean, onClick: () -> Unit) {
    val look = LocalLook.current
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(64.dp).clip(if (circle) CircleShape else RoundedCornerShape(4.dp)).background(look.chipBg), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(28.dp), tint = look.theme.sub)
        }
        Text(label, style = look.body(15.sp, FontWeight.Medium), modifier = Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun LibActionCell(icon: ImageVector, label: String, circle: Boolean, onClick: () -> Unit) {
    val look = LocalLook.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f).clip(if (circle) CircleShape else RoundedCornerShape(4.dp)).background(look.chipBg),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, Modifier.size(32.dp), tint = look.theme.sub) }
        Spacer(Modifier.height(6.dp))
        Text(label, style = look.body(13.sp, FontWeight.SemiBold), maxLines = 2)
    }
}

/** The grey search box used in Your Library, "Add to this playlist" and the importer. */
@Composable
fun SearchField(
    value: String,
    placeholder: String,
    modifier: Modifier = Modifier,
    autoFocus: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    icon: ImageVector? = ChillIcons.Search,
    onDone: () -> Unit = {},
    onChange: (String) -> Unit,
) {
    val look = LocalLook.current
    val focus = remember { FocusRequester() }
    val keys = LocalSoftwareKeyboardController.current
    if (autoFocus) {
        LaunchedEffect(Unit) {
            delay(150)
            try {
                focus.requestFocus()
            } catch (_: Exception) {
            }
        }
    }
    Row(
        modifier.fillMaxWidth().height(42.dp).clip(RoundedCornerShape(if (look.terminal) 0.dp else 6.dp)).background(look.chipBg).padding(start = 10.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(20.dp), tint = look.theme.sub)
            Spacer(Modifier.width(8.dp))
        }
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = look.body(14.sp),
            cursorBrush = SolidColor(look.accent),
            keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                keys?.hide()
                onDone()
            }),
            modifier = Modifier.weight(1f).focusRequester(focus),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text(placeholder, style = look.body(14.sp, color = look.theme.sub), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    inner()
                }
            },
        )
        if (value.isNotEmpty()) IconBtn(ChillIcons.Close, "Clear", size = 16.dp, box = 36.dp) { onChange("") }
    }
}

// ---------------------------------------------------------------- liked songs and downloads

@Composable
fun LikedScreen() {
    val context = LocalContext.current
    val app = context.chill
    val lib = libState()
    val dl = dlState()
    val tracks = lib.likedTracks
    val (mode, progress) = dlMode(lib.likedDownload, tracks, lib, dl)
    CollectionPage(
        title = "Liked Songs", ctx = Ref.LIKED, tracks = tracks, coverSrc = null, fixedColor = Color(0xFF5038A0),
        cover = { LikedArt(it) },
        info = { MetaLine(songsLabel(tracks.size)) },
        actions = {
            DownloadButton(mode, progress) { app.setCollectionDownload(context, Ref.LIKED, mode == DlMode.NONE) }
            IconBtn(ChillIcons.More, "More options", tint = LocalLook.current.theme.sub) { app.ui.sheet = Sheet.Menu(Ref.LIKED, tracks) }
        },
        empty = {
            EmptyBlock("Songs you like will appear here", "Save songs by tapping the heart icon.", "Find songs") { app.ui.select(Tab.SEARCH) }
        },
    )
}

@Composable
fun DownloadsScreen() {
    val app = LocalContext.current.chill
    val lib = libState()
    val dl = dlState()
    val tracks = remember(lib.downloads) { lib.downloads.values.sortedByDescending { it.at }.map { it.track } }
    val bytes = remember(lib.downloads) { lib.downloads.values.sumOf { it.size } }
    CollectionPage(
        title = "Downloaded songs", ctx = Ref.DOWNLOADS, tracks = tracks, coverSrc = null, fixedColor = Color(0xFF0B6E4F),
        cover = { DownloadsArt(it) },
        info = { MetaLine("${songsLabel(tracks.size)} • ${formatBytes(bytes)} on this phone") },
        actions = {
            IconBtn(ChillIcons.More, "More options", tint = LocalLook.current.theme.sub) { app.ui.sheet = Sheet.Menu(Ref.DOWNLOADS, tracks) }
        },
        belowActions = {
            if (dl.active > 0 || lib.failed.isNotEmpty()) item(key = "status") { DownloadStatus(dl, lib.failed.size) }
        },
        empty = {
            EmptyBlock("No downloads yet", "Tap the download button on a playlist, album or song to keep it on this phone: offline, no ads.")
        },
    )
}

@Composable
fun DownloadStatus(dl: DownloadState, failed: Int) {
    val context = LocalContext.current
    val app = context.chill
    val look = LocalLook.current
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        if (dl.active > 0) {
            val cur = dl.jobs.firstOrNull { it.running }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spinner(Modifier.size(18.dp), look.accent, 2.dp)
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text("Downloading ${songsLabel(dl.active)}", style = look.body(14.sp, FontWeight.Bold))
                    if (cur != null) {
                        Text(
                            "${cur.track.title} • ${(cur.progress * 100).toInt()}%", style = look.body(12.sp, color = look.theme.sub),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(
                    "Stop", style = look.body(13.sp, FontWeight.Bold, look.theme.sub),
                    modifier = Modifier.clip(RoundedCornerShape(50)).clickable { app.downloads.cancelAll() }.padding(10.dp),
                )
            }
        }
        if (failed > 0) {
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(ChillIcons.Warning, null, Modifier.size(18.dp), tint = look.error)
                Text(
                    "${songsLabel(failed)} couldn't be found on YouTube", style = look.body(13.sp, color = look.theme.sub),
                    modifier = Modifier.weight(1f).padding(start = 12.dp),
                )
                Text(
                    "Retry", style = look.body(13.sp, FontWeight.Bold, look.accent),
                    modifier = Modifier.clip(RoundedCornerShape(50)).clickable { app.downloads.retryFailed(context) }.padding(10.dp),
                )
            }
        }
    }
}

// ---------------------------------------------------------------- your playlists

@Composable
fun UserPlaylistScreen(id: String) {
    val context = LocalContext.current
    val app = context.chill
    val look = LocalLook.current
    val lib = libState()
    val dl = dlState()
    val p = lib.playlist(id)
    if (p == null) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            BackBar("")
            EmptyBlock("Playlist not found", "It may have been deleted.")
        }
        return
    }
    val ref = p.ref()
    val (mode, progress) = dlMode(p.download, p.tracks, lib, dl)
    val addSongs = { app.ui.open(Ref("addsongs", p.id, "Add to this playlist")) }
    val coverSrc = p.covers.firstOrNull() ?: p.image.ifEmpty { null }
    CollectionPage(
        title = p.name, ctx = ref, tracks = p.tracks, coverSrc = coverSrc, playlistId = p.id,
        fixedColor = if (coverSrc == null) Color(0xFF535353) else null,
        cover = { if (p.covers.size >= 4) Mosaic(p.covers, it, maxPx = 600) else Art(coverSrc, it, maxPx = 600) },
        info = {
            if (p.description.isNotEmpty()) MetaLine(p.description)
            Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(24.dp) { app.ui.drawer = true }
                Spacer(Modifier.width(8.dp))
                Text("You", style = look.body(14.sp, FontWeight.Bold))
            }
            if (p.tracks.isNotEmpty()) MetaLine("${songsLabel(p.tracks.size)} • ${totalLength(p.tracks.sumOf { it.duration })}")
        },
        actions = {
            DownloadButton(mode, progress) { app.setCollectionDownload(context, ref, mode == DlMode.NONE) }
            IconBtn(ChillIcons.More, "More options", tint = look.theme.sub) { app.ui.sheet = Sheet.Menu(ref, p.tracks) }
        },
        belowActions = {
            item(key = "pills") {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton("Add", icon = ChillIcons.Add, primary = false, small = true) { addSongs() }
                    PillButton("Edit", icon = ChillIcons.Edit, primary = false, small = true) { app.ui.dialog = Dialog.EditPlaylist(p.id) }
                }
            }
        },
        empty = { EmptyBlock("Let's start building your playlist", "Find songs you love and add them here.", "Add to this playlist") { addSongs() } },
        footer = { item(key = "recs") { Recommended(p) } },
    )
}

/** Spotify's "Recommended songs" under your playlist, from the radio of its most common artist. */
@Composable
private fun Recommended(p: UserPlaylist) {
    val app = LocalContext.current.chill
    val look = LocalLook.current
    val lib = libState()
    val play = playState()
    val dl = dlState()
    var round by rememberSaveable { mutableIntStateOf(0) }
    val seeds = remember(p.tracks) {
        p.tracks.filter { it.artistId > 0 }.groupBy { it.artistId }.entries.sortedByDescending { it.value.size }.map { it.key }.take(5)
    }
    val seed = if (seeds.isNotEmpty()) seeds[round % seeds.size] else lib.liked.firstOrNull { it.track.artistId > 0 }?.track?.artistId
    val load = rememberLoad(if (seed != null) "mix:$seed" else "chart:0") {
        if (seed != null) app.catalog.artistRadio(seed, 50) else app.catalog.chartTracks(0, 100)
    }
    val have = remember(p.tracks) { p.tracks.mapTo(HashSet()) { it.id } }
    val recs = remember(load.value, have, round) {
        load.value.orEmpty().filter { it.id !in have }.let { all -> if (seeds.size <= 1 && all.size > 10) all.drop((round * 10) % (all.size - 9)) else all }.take(10)
    }
    if (recs.isEmpty()) return
    val ctx = Ref("recs", p.id, "Recommended for ${p.name}")
    Column(Modifier.padding(top = 18.dp)) {
        Text("Recommended songs", style = look.display(19.sp), modifier = Modifier.padding(horizontal = 16.dp))
        Text("Based on what's in this playlist", style = look.body(13.sp, color = look.theme.sub), modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
        recs.forEachIndexed { i, t ->
            TrackRow(
                t, current = play.track?.id == t.id, playing = play.playing, downloaded = lib.isDownloaded(t.id), job = dl.job(t.id),
                trailing = {
                    IconBtn(ChillIcons.AddCircle, "Add ${t.title} to ${p.name}", tint = look.theme.sub) {
                        app.library.addToPlaylist(p.id, listOf(t))
                        if (p.download) app.downloads.sync(app)
                        app.ui.toast("Added to ${p.name}")
                    }
                },
            ) { app.play(recs, i, ctx) }
        }
        Box(Modifier.fillMaxWidth().padding(top = 10.dp), contentAlignment = Alignment.Center) {
            PillButton("Refresh", primary = false, small = true) { round++ }
        }
    }
}

/** "Add to this playlist": search the catalogue, or pick from your liked songs. */
@Composable
fun AddSongsScreen(id: String) {
    val app = LocalContext.current.chill
    val look = LocalLook.current
    val lib = libState()
    val play = playState()
    val dl = dlState()
    val p = lib.playlist(id)
    var q by rememberSaveable { mutableStateOf("") }
    val query = q.trim()
    val found by produceState<List<Track>?>(null, query) {
        value = null
        if (query.isEmpty()) return@produceState
        delay(300)
        value = try {
            app.catalog.search(query).tracks
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }
    val chart = rememberLoad("chart:0") { app.catalog.chartTracks(0, 100) }
    val mine = remember(lib.liked, lib.downloads) { (lib.likedTracks + lib.downloads.values.map { it.track }).distinctBy { it.id }.take(60) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        BackBar("Add to this playlist")
        if (p == null) {
            EmptyBlock("Playlist not found", "It may have been deleted.")
            return@Column
        }
        SearchField(q, "Search", Modifier.padding(horizontal = 16.dp, vertical = 6.dp), autoFocus = mine.isEmpty()) { q = it }
        val have = p.tracks.mapTo(HashSet()) { it.id }
        val list: List<Track>?
        val label: String
        when {
            query.isNotEmpty() -> {
                list = found
                label = ""
            }
            mine.isNotEmpty() -> {
                list = mine
                label = "From your Liked Songs and downloads"
            }
            else -> {
                list = chart.value
                label = "Trending songs"
            }
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = LocalBottom.current)) {
            if (label.isNotEmpty()) item { Text(label, style = look.body(15.sp, FontWeight.Bold), modifier = Modifier.padding(16.dp)) }
            when {
                list == null -> item { LoadingBlock() }
                list.isEmpty() -> item { EmptyBlock("No songs found", "Try a different spelling or keyword.") }
                else -> items(list.size, key = { list[it].id }) { i ->
                    val t = list[i]
                    val added = t.id in have
                    val add = {
                        if (!added) {
                            app.library.addToPlaylist(p.id, listOf(t))
                            if (p.download) app.downloads.sync(app)
                            app.ui.toast("Added to ${p.name}")
                        }
                    }
                    TrackRow(
                        t, current = play.track?.id == t.id, playing = play.playing, downloaded = lib.isDownloaded(t.id), job = dl.job(t.id),
                        trailing = {
                            if (added) {
                                Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                                    Box(Modifier.size(24.dp).clip(CircleShape).background(look.accent), contentAlignment = Alignment.Center) {
                                        Icon(ChillIcons.Check, "Added", Modifier.size(15.dp), tint = look.theme.ink)
                                    }
                                }
                            } else {
                                IconBtn(ChillIcons.AddCircle, "Add ${t.title}", tint = look.theme.sub) { add() }
                            }
                        },
                    ) { add() }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- recents

@Composable
fun RecentsScreen() {
    val app = LocalContext.current.chill
    val look = LocalLook.current
    val lib = libState()
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        BackBar("Recents") {
            if (lib.history.isNotEmpty()) {
                Text(
                    "Clear", style = look.body(14.sp, FontWeight.Bold, look.theme.sub),
                    modifier = Modifier.clip(RoundedCornerShape(50)).clickable {
                        app.ui.dialog = Dialog.Confirm("Clear recents?", "Your listening history on this phone will be cleared.", "Clear") { app.library.clearHistory() }
                    }.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
        if (lib.history.isEmpty()) {
            EmptyBlock("Nothing played yet", "Albums, playlists and artists you play show up here.")
            return@Column
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = LocalBottom.current)) {
            items(lib.history.size, key = { lib.history[it].key }) { i ->
                val r = lib.history[i]
                ListRow(
                    r.title, r.subtitle.ifEmpty { kindLabel(r) }, circle = r.type == "artist", artSize = 56.dp,
                    onLongClick = { app.ui.sheet = menuFor(r, lib) }, onClick = { app.ui.open(r) },
                ) { RefArt(r, lib, it) }
            }
        }
    }
}

fun kindLabel(r: Ref): String = when (r.type) {
    "album" -> "Album"
    "artist" -> "Artist"
    "mix" -> "Mix"
    "chart" -> "Chart"
    "track" -> "Song"
    else -> "Playlist"
}
