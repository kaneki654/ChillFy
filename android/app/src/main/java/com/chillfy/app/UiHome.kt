@file:OptIn(ExperimentalFoundationApi::class)

package com.chillfy.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private val CHARTS = listOf(0L to "Global", 132L to "Pop", 116L to "Hip-Hop", 152L to "Rock", 113L to "Dance", 165L to "R&B", 197L to "Latin")

/** A song kept in "recent searches" comes back as a playable song. */
fun Ref.asTrack(): Track? = if (type != "track") null else Track(id, title, subtitle.removePrefix("Song • "), cover = image, coverSmall = image)

/** Opens (or, for a song, plays) something from a list of mixed results. */
fun ChillFyApp.openRef(r: Ref) {
    if (r.type == "track") r.asTrack()?.let { play(listOf(it), 0, r) } else ui.open(r)
}

// ---------------------------------------------------------------- home

@Composable
fun HomeScreen() {
    val app = LocalContext.current.chill
    val ui = app.ui
    val look = LocalLook.current
    val lib = libState()
    val feed = rememberLoad("home") { app.catalog.home() }
    val list = rememberLazyListState()
    val start = remember { ui.reselect }
    LaunchedEffect(ui.reselect) { if (ui.reselect != start) list.animateScrollToItem(0) }
    val chip = ui.homeChip
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = LocalBottom.current)) {
        stickyHeader(key = "top") {
            Row(
                Modifier.fillMaxWidth().background(look.headerBg).statusBarsPadding().horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Avatar { ui.drawer = true }
                Spacer(Modifier.width(2.dp))
                Chip("All", chip == "all") { ui.homeChip = "all" }
                Chip("Music", chip == "music") { ui.homeChip = if (chip == "music") "all" else "music" }
                Chip("Downloaded", chip == "downloaded") { ui.homeChip = if (chip == "downloaded") "all" else "downloaded" }
            }
        }
        if (chip == "downloaded") {
            downloadedHome(app, lib)
            return@LazyColumn
        }
        val f = feed.value
        if (chip == "all") {
            item(key = "grid") { ShortcutGrid(lib, f) }
            if (lib.history.isNotEmpty()) item(key = "recent") {
                Shelf("Recently played", lib.history.take(12), key = { it.key }) { r ->
                    CardItem(r.title, r.subtitle, width = 128.dp, circle = r.type == "artist", onClick = { app.openRef(r) }) { RefArt(r, lib, it) }
                }
            }
        }
        when {
            f == null && feed.error != null -> item(key = "err") { ErrorBlock(feed.error, feed.retry) }
            f == null -> item(key = "load") { LoadingBlock() }
            else -> {
                if (chip == "all") item(key = "mixes") {
                    val artists = (lib.artists.map { it.artist } + f.artists).distinctBy { it.id }.take(8)
                    Shelf("Your top mixes", artists, key = { it.id }) { a ->
                        CardItem("${a.name} Mix", "${a.name} and more", onClick = { app.ui.open(mixRef(a)) }) {
                            MixArt(a.picture, "${a.name} Mix", genreColor(a.id), it)
                        }
                    }
                }
                item(key = "trending") {
                    val chart = chartRef()
                    Shelf("Trending songs", f.tracks.take(15), key = { it.id }) { t ->
                        CardItem(t.title, t.artist, width = 140.dp, onLongClick = { app.trackMenu(t) }, onClick = { app.play(f.tracks, f.tracks.indexOf(t), chart) }) {
                            Art(t.thumb, it)
                        }
                    }
                }
                item(key = "charts") {
                    Shelf("Charts", CHARTS, key = { it.first }) { (id, name) ->
                        val r = chartRef(id, if (id == 0L) "" else name)
                        CardItem(r.title, if (id == 0L) "The most played songs worldwide" else "The most played $name songs", onClick = { app.ui.open(r) }) {
                            TextCover("Top Songs", name, chartColor(id), it)
                        }
                    }
                }
                item(key = "albums") {
                    Shelf("Popular albums", f.albums, key = { it.id }) { a ->
                        CardItem(a.title, a.artist, onClick = { app.ui.open(a.ref()) }) { Art(a.coverSmall.ifEmpty { a.cover }, it) }
                    }
                }
                item(key = "artists") {
                    Shelf("Popular artists", f.artists, key = { it.id }) { a ->
                        CardItem(a.name, "Artist", width = 132.dp, circle = true, onClick = { app.ui.open(a.ref()) }) {
                            Art(a.pictureSmall.ifEmpty { a.picture }, it, CircleShape, icon = ChillIcons.Person)
                        }
                    }
                }
                item(key = "playlists") {
                    Shelf("Popular playlists", f.playlists, key = { it.id }) { p ->
                        CardItem(p.title, p.creator.ifEmpty { "Playlist" }, onClick = { app.ui.open(p.ref()) }) { Art(p.pictureSmall.ifEmpty { p.picture }, it) }
                    }
                }
                f.genreShelves.forEach { (name, pls) ->
                    item(key = "genre:$name") {
                        Shelf("Best of $name", pls, key = { it.id }) { p ->
                            CardItem(p.title, p.creator.ifEmpty { "Playlist" }, onClick = { app.ui.open(p.ref()) }) { Art(p.pictureSmall.ifEmpty { p.picture }, it) }
                        }
                    }
                }
                item(key = "credit") {
                    val look = LocalLook.current
                    Text(
                        "Catalogue by Deezer • Audio from YouTube • Lyrics from LRCLIB", style = look.body(11.sp, color = look.theme.sub.copy(alpha = 0.7f)),
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                    )
                }
            }
        }
    }
}

/** Spotify's 2×4 grid of shortcuts at the top of Home. */
@Composable
private fun ShortcutGrid(lib: LibState, feed: HomeFeed?) {
    val app = LocalContext.current.chill
    val look = LocalLook.current
    val play = playState()
    val refs = buildList {
        add(Ref.LIKED)
        addAll(lib.history)
        lib.playlists.forEach { add(it.ref()) }
        lib.albums.forEach { add(it.album.ref()) }
        feed?.playlists?.forEach { add(it.ref()) }
    }.filter { it.type != "track" }.distinctBy { it.key }.take(8)
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        refs.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { r ->
                    val playingHere = play.context?.key == r.key && play.track != null
                    Row(
                        Modifier.weight(1f).height(56.dp).clip(RoundedCornerShape(if (look.terminal) 0.dp else 4.dp)).background(look.chipBg)
                            .clickable { app.ui.open(r) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RefArt(r, lib, Modifier.size(56.dp), maxPx = 160)
                        Text(
                            r.title, style = look.body(13.sp, FontWeight.Bold, if (playingHere) look.accent else look.theme.text), maxLines = 2,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                        )
                        if (playingHere) Equalizer(play.playing, Modifier.padding(end = 10.dp))
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

private fun LazyListScope.downloadedHome(app: ChillFyApp, lib: LibState) {
    val songs = lib.downloads.values.sortedByDescending { it.at }.map { it.track }
    val collections = buildList {
        if (lib.likedDownload) add(Ref.LIKED.copy(subtitle = "Playlist • ${songsLabel(lib.liked.size)}"))
        lib.playlists.filter { it.download }.forEach { add(it.ref()) }
        lib.albums.filter { it.download }.forEach { add(it.album.ref()) }
        lib.saved.filter { it.download }.forEach { add(it.playlist.ref()) }
    }
    if (songs.isEmpty() && collections.isEmpty()) {
        item(key = "none") {
            EmptyBlock("Nothing downloaded yet", "Tap the download button on a playlist, album or song to keep it on your phone, ad-free and offline.")
        }
        return
    }
    item(key = "dlAll") {
        ListRow("Downloaded songs", "Playlist • ${songsLabel(songs.size)}", downloaded = true, onClick = { app.ui.open(Ref.DOWNLOADS) }) { DownloadsArt(it) }
    }
    collections.forEach { r ->
        item(key = "dl:" + r.key) {
            ListRow(r.title, r.subtitle, downloaded = true, onClick = { app.ui.open(r) }) { RefArt(r, lib, it) }
        }
    }
    item(key = "recentDl") { SectionTitle("Recently downloaded") }
    songs.take(30).forEachIndexed { i, t ->
        item(key = "song:" + t.id) {
            val play = playState()
            TrackRow(
                t, current = play.track?.id == t.id, playing = play.playing, downloaded = true, job = null,
                onMore = { app.trackMenu(t) },
            ) { app.play(songs, i, Ref.DOWNLOADS) }
        }
    }
}

// ---------------------------------------------------------------- search (browse)

@Composable
fun SearchScreen() {
    val app = LocalContext.current.chill
    val ui = app.ui
    val look = LocalLook.current
    val genres = rememberLoad("genres") { app.catalog.genres() }
    val grid = rememberLazyGridState()
    val start = remember { ui.reselect }
    LaunchedEffect(ui.reselect) { if (ui.reselect != start) grid.animateScrollToItem(0) }
    Box(Modifier.fillMaxSize()) {
    LazyVerticalGrid(
        GridCells.Fixed(2), Modifier.fillMaxSize(), state = grid,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = LocalBottom.current),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.statusBarsPadding().padding(top = 10.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar { ui.drawer = true }
                Spacer(Modifier.width(12.dp))
                Text(if (look.terminal) "~/search" else "Search", style = look.display(24.sp))
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(
                Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(if (look.terminal) 0.dp else 6.dp)).background(look.strong)
                    .clickable { ui.open(Ref("find", "find", "Search")) }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val ink = if (look.midnight) Color(0xFF121212) else look.bg
                Icon(ChillIcons.Search, null, Modifier.size(26.dp), tint = ink)
                Spacer(Modifier.width(10.dp))
                Text("What do you want to listen to?", style = look.body(15.sp, FontWeight.Medium, ink.copy(alpha = 0.75f)), maxLines = 1)
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text("Browse all", style = look.body(16.sp, FontWeight.Bold), modifier = Modifier.padding(top = 14.dp, bottom = 2.dp))
        }
        val list = genres.value?.filter { it.id != 0L }
        if (list == null) {
            item(span = { GridItemSpan(maxLineSpan) }) { if (genres.error != null) ErrorBlock(genres.error, genres.retry) else LoadingBlock() }
        } else {
            items(list.size, key = { list[it].id }) { i ->
                val g = list[i]
                GenreTile(g) { ui.open(Ref("genre", g.id.toString(), g.name)) }
            }
        }
    }
    StatusScrim()
    }
}

@Composable
private fun GenreTile(g: Genre, onClick: () -> Unit) {
    val look = LocalLook.current
    Box(
        Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(if (look.terminal) 0.dp else 6.dp)).background(genreColor(g.id)).clickable(onClick = onClick),
    ) {
        Text(
            g.name, style = TextStyle(color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = look.theme.display),
            modifier = Modifier.padding(12.dp).fillMaxWidth(0.72f), maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        Art(
            g.picture, Modifier.size(70.dp).align(Alignment.BottomEnd).offset(x = 16.dp, y = 6.dp).rotate(25f).shadow(8.dp, RoundedCornerShape(4.dp)),
            RoundedCornerShape(4.dp), 200,
        )
    }
}

// ---------------------------------------------------------------- search (typing)

private class Found(val query: String, val result: SearchResult?, val error: String?)

@Composable
fun FindScreen() {
    val app = LocalContext.current.chill
    val ui = app.ui
    val look = LocalLook.current
    val lib = libState()
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        if (ui.findText.isEmpty()) {
            delay(200)
            try {
                focus.requestFocus()
            } catch (_: Exception) {
            }
        }
    }
    val q = ui.findText.trim()
    val found by produceState(Found("", null, null), q) {
        if (q.isEmpty()) {
            value = Found("", null, null)
            return@produceState
        }
        delay(300)
        value = try {
            Found(q, app.catalog.search(q), null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Found(q, null, e.message ?: "Search failed")
        }
    }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().background(if (look.midnight) Color(0xFF242424) else look.chipBg).padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBtn(ChillIcons.Back, "Back") { ui.back() }
            BasicTextField(
                value = ui.findText,
                onValueChange = { ui.findText = it },
                singleLine = true,
                textStyle = look.body(16.sp, FontWeight.Medium),
                cursorBrush = SolidColor(look.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp).focusRequester(focus),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (ui.findText.isEmpty()) Text("What do you want to listen to?", style = look.body(16.sp, color = look.theme.sub), maxLines = 1)
                        inner()
                    }
                },
            )
            if (ui.findText.isNotEmpty()) IconBtn(ChillIcons.Close, "Clear", size = 20.dp) { ui.findText = "" }
        }
        if (q.isEmpty()) {
            RecentSearches(lib)
            return@Column
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((key, label) in listOf("songs" to "Songs", "artists" to "Artists", "albums" to "Albums", "playlists" to "Playlists")) {
                Chip(label, ui.findChip == key) { ui.findChip = if (ui.findChip == key) null else key }
            }
        }
        val r = found.result
        when {
            found.query != q || (r == null && found.error == null) -> LoadingBlock()
            r == null -> ErrorBlock(found.error ?: "Search failed", { ui.findText = ui.findText + "" })
            r.empty -> EmptyBlock("Couldn't find “$q”", "Try searching again using a different spelling or keyword.")
            else -> Results(q, r, ui.findChip)
        }
    }
}

@Composable
private fun RecentSearches(lib: LibState) {
    val app = LocalContext.current.chill
    val look = LocalLook.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalBottom.current)) {
        if (lib.searches.isEmpty()) {
            item { EmptyBlock("Play what you love", "Search for artists, songs, albums and playlists.") }
            return@LazyColumn
        }
        item { Text("Recent searches", style = look.body(16.sp, FontWeight.Bold), modifier = Modifier.padding(16.dp)) }
        items(lib.searches.size, key = { lib.searches[it].key }) { i ->
            val r = lib.searches[i]
            ListRow(
                r.title, r.subtitle, circle = r.type == "artist", artSize = 52.dp,
                trailing = { IconBtn(ChillIcons.Close, "Remove ${r.title}", tint = look.theme.sub, size = 18.dp) { app.library.removeSearch(r.key) } },
                onClick = { app.openRef(r) },
            ) { RefArt(r, lib, it) }
        }
        item {
            Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                PillButton("Clear recent searches", primary = false, small = true) { app.library.clearSearches() }
            }
        }
    }
}

@Composable
private fun Results(q: String, r: SearchResult, chip: String?) {
    val app = LocalContext.current.chill
    val look = LocalLook.current
    val lib = libState()
    val play = playState()
    val dl = dlState()
    val ctx = Ref("search", q, "“$q” in Search")
    fun remember(ref: Ref) = app.library.addSearch(ref)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalBottom.current)) {
        val top = r.artists.firstOrNull { it.name.equals(q, ignoreCase = true) }
        if (chip == null && top != null) item(key = "top") {
            ListRow(top.name, "Artist", circle = true, artSize = 64.dp, onClick = {
                remember(top.ref())
                app.ui.open(top.ref())
            }) { Art(top.pictureSmall.ifEmpty { top.picture }, it, CircleShape, icon = ChillIcons.Person) }
        }
        if (chip == null || chip == "songs") {
            val songs = if (chip == null) r.tracks.take(6) else r.tracks
            items(songs.size, key = { "t:" + songs[it].id }) { i ->
                val t = songs[i]
                TrackRow(
                    t, current = play.track?.id == t.id, playing = play.playing, downloaded = lib.isDownloaded(t.id), job = dl.job(t.id),
                    onMore = { app.trackMenu(t) },
                ) {
                    remember(t.ref())
                    app.playSong(t, ctx)
                }
            }
        }
        if (chip == null || chip == "artists") {
            val artists = (if (chip == null) r.artists.filter { it.id != top?.id }.take(3) else r.artists)
            items(artists.size, key = { "a:" + artists[it].id }) { i ->
                val a = artists[i]
                ListRow(a.name, "Artist", circle = true, onClick = {
                    remember(a.ref())
                    app.ui.open(a.ref())
                }) { Art(a.pictureSmall.ifEmpty { a.picture }, it, CircleShape, icon = ChillIcons.Person) }
            }
        }
        if (chip == null || chip == "albums") {
            val albums = if (chip == null) r.albums.take(4) else r.albums
            items(albums.size, key = { "al:" + albums[it].id }) { i ->
                val a = albums[i]
                ListRow(a.title, "${a.kind} • ${a.artist}", onClick = {
                    remember(a.ref())
                    app.ui.open(a.ref())
                }) { Art(a.coverSmall.ifEmpty { a.cover }, it) }
            }
        }
        if (chip == null || chip == "playlists") {
            val pls = if (chip == null) r.playlists.take(4) else r.playlists
            items(pls.size, key = { "p:" + pls[it].id }) { i ->
                val p = pls[i]
                ListRow(p.title, "Playlist • ${p.creator.ifEmpty { "ChillFy" }}", onClick = {
                    remember(p.ref())
                    app.ui.open(p.ref())
                }) { Art(p.pictureSmall.ifEmpty { p.picture }, it) }
            }
        }
        if (chip == null) item {
            Text("Catalogue by Deezer", style = look.body(11.sp, color = look.theme.sub.copy(alpha = 0.6f)), modifier = Modifier.padding(16.dp))
        }
    }
}
