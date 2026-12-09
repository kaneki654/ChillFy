@file:OptIn(ExperimentalFoundationApi::class)

package com.chillfy.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Spotify's album/playlist page: a cover-coloured gradient, the big cover, title and details, the
 * action row (save, download, more, shuffle, play) and the songs; a bar with the title slides in
 * once you scroll past it.
 */
@Composable
fun CollectionPage(
    title: String,
    ctx: Ref,
    tracks: List<Track>,
    coverSrc: String?,
    cover: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    fixedColor: Color? = null,
    showArt: Boolean = true,
    playlistId: String? = null,
    info: @Composable ColumnScope.() -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    belowActions: LazyListScope.() -> Unit = {},
    empty: (@Composable () -> Unit)? = null,
    footer: LazyListScope.() -> Unit = {},
) {
    val app = LocalContext.current.chill
    val look = LocalLook.current
    val play = playState()
    val lib = libState()
    val dl = dlState()
    val img = rememberImage(coverSrc?.takeIf { it.isNotEmpty() }, 300)
    val base = fixedColor ?: img?.let { ArtColors.header(it, coverSrc) } ?: Color(0xFF535353)
    val color by animateColorAsState(base, tween(400), label = "header")
    val list = rememberLazyListState()
    val density = LocalDensity.current
    val fadePx = with(density) { 260.dp.toPx() }
    val collapsed by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > fadePx } }
    val isCurrent = play.context?.key == ctx.key && play.track != null
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // the bar's play button takes over only once the big one has slid up under the bar
    val barPx = with(density) { (statusTop + 56.dp).toPx() }
    val tailPx = with(density) { 32.dp.toPx() }
    val playUnderBar by remember(barPx) { derivedStateOf { list.passed(0, barPx, tailPx) } }
    Box(modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = LocalBottom.current)) {
            item(key = "header") {
                Column(
                    Modifier.fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(color.copy(alpha = if (look.theme.light) 0.5f else 0.95f), color.copy(alpha = 0f))))
                        .padding(top = statusTop + 52.dp),
                ) {
                    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        val size = (maxWidth * 0.62f).coerceAtMost(280.dp)
                        Box(
                            Modifier.size(size).graphicsLayer {
                                val off = if (list.firstVisibleItemIndex == 0) list.firstVisibleItemScrollOffset.toFloat() else fadePx
                                val f = (off / fadePx).coerceIn(0f, 1f)
                                scaleX = 1f - 0.25f * f
                                scaleY = 1f - 0.25f * f
                                alpha = 1f - f
                                translationY = off * 0.5f
                            }.shadow(24.dp, RoundedCornerShape(if (look.terminal) 0.dp else 4.dp)),
                        ) { cover(Modifier.fillMaxSize()) }
                    }
                    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp)) {
                        Text(title, style = look.display(24.sp), maxLines = 3, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(6.dp))
                        info()
                    }
                    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        actions()
                        Spacer(Modifier.weight(1f))
                        if (tracks.isNotEmpty()) {
                            ShuffleToggle(play.shuffle) { app.hub.toggleShuffle() }
                            Spacer(Modifier.width(8.dp))
                            PlayButton(isCurrent && play.playing, loading = isCurrent && play.loading) { app.playCollection(tracks, ctx, play) }
                        }
                    }
                }
            }
            belowActions()
            if (tracks.isEmpty() && empty != null) item(key = "empty") { empty() }
            itemsIndexed(tracks, key = { i, t -> "$i:${t.id}" }) { i, t ->
                TrackRow(
                    t, current = play.track?.id == t.id, playing = play.playing,
                    downloaded = lib.isDownloaded(t.id), job = dl.job(t.id), showArt = showArt,
                    onMore = { app.trackMenu(t, playlistId) },
                ) { app.play(tracks, i, ctx) }
            }
            footer()
        }
        // the bar that takes over from the header once it scrolls away
        val barAlpha = if (collapsed) 1f else 0f
        Box(
            Modifier.fillMaxWidth().graphicsLayer { alpha = barAlpha }
                .background(if (look.midnight) color.copy(alpha = 1f).let { Color(it.red * 0.7f, it.green * 0.7f, it.blue * 0.7f) } else look.theme.solid),
        ) {
            Row(Modifier.statusBarsPadding().fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(44.dp))
                Text(title, style = look.body(16.sp, FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                if (tracks.isNotEmpty() && playUnderBar) PlayButton(isCurrent && play.playing, size = 42.dp) { app.playCollection(tracks, ctx, play) }
                Spacer(Modifier.width(8.dp))
            }
        }
        Box(Modifier.statusBarsPadding().padding(4.dp)) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(if (collapsed) Color.Transparent else Color.Black.copy(alpha = 0.25f))) {
                IconBtn(ChillIcons.Back, "Back") { app.ui.back() }
            }
        }
    }
}

/** Whether the item at [index] has scrolled up under a bar [barPx] tall, all but its last [tailPx]. */
private fun LazyListState.passed(index: Int, barPx: Float, tailPx: Float): Boolean {
    if (firstVisibleItemIndex > index) return true
    val info = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return false
    return info.offset + info.size - tailPx < barPx
}

/** A small round picture with a bold name, under the title (artist on albums, owner on playlists). */
@Composable
fun OwnerLine(name: String, image: String?, circleIcon: Boolean = true, onClick: (() -> Unit)? = null) {
    val look = LocalLook.current
    Row(
        Modifier.clip(RoundedCornerShape(4.dp)).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (image != null) {
            Art(image, Modifier.size(24.dp), CircleShape, 100, if (circleIcon) ChillIcons.Person else ChillIcons.Note)
            Spacer(Modifier.width(8.dp))
        }
        Text(name, style = look.body(14.sp, FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun MetaLine(text: String) {
    val look = LocalLook.current
    Text(text, style = look.body(13.sp, color = look.theme.sub), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
}

/** The state of a collection's download toggle. */
fun dlMode(enabled: Boolean, tracks: List<Track>, lib: LibState, dl: DownloadState): Pair<DlMode, Float> {
    if (!enabled) return DlMode.NONE to 0f
    val total = tracks.size.coerceAtLeast(1)
    val have = lib.downloadedCount(tracks)
    val failed = tracks.count { it.id in lib.failed }
    return if (have + failed >= tracks.size || dl.pending(tracks) == 0) DlMode.DONE to 1f else DlMode.WORKING to have / total.toFloat()
}

// ---------------------------------------------------------------- album

@Composable
fun AlbumScreen(id: Long) {
    val context = LocalContext.current
    val app = context.chill
    val lib = libState()
    val dl = dlState()
    val load = rememberLoad("album:$id") { app.catalog.album(id) }
    val a = load.value
    if (a == null) {
        LoadingOrError(load)
        return
    }
    val ref = a.ref()
    val saved = lib.savedAlbum(id)
    val (mode, progress) = dlMode(saved?.download == true, a.tracks, lib, dl)
    CollectionPage(
        title = a.title, ctx = ref, tracks = a.tracks, coverSrc = a.coverSmall.ifEmpty { a.cover }, showArt = false,
        cover = { Art(a.cover, it, maxPx = 700, icon = ChillIcons.Album) },
        info = {
            OwnerLine(a.artist, a.artistPicture.ifEmpty { null }) { app.openArtist(a.artistId, a.artist) }
            MetaLine(listOf(a.kind, a.year).filter { it.isNotEmpty() }.joinToString(" • "))
        },
        actions = {
            SaveButton(saved != null) {
                app.library.setAlbumSaved(a, saved == null)
                app.ui.toast(if (saved == null) "Added to Your Library" else "Removed from Your Library")
                if (saved?.download == true) app.downloads.sync(context)
            }
            DownloadButton(mode, progress) { app.setCollectionDownload(context, ref, mode == DlMode.NONE, album = a) }
            IconBtn(ChillIcons.More, "More options", tint = LocalLook.current.theme.sub) { app.ui.sheet = Sheet.Menu(ref, a.tracks, album = a) }
        },
        footer = {
            item(key = "facts") {
                val look = LocalLook.current
                Column(Modifier.padding(16.dp)) {
                    if (a.releaseDate.isNotEmpty()) Text(releaseDate(a.releaseDate), style = look.body(14.sp, FontWeight.Medium))
                    Text("${songsLabel(a.tracks.size)} • ${totalLength(a.tracks.sumOf { it.duration })}", style = look.body(13.sp, color = look.theme.sub))
                    if (a.label.isNotEmpty()) Text("© ${a.label}", style = look.body(12.sp, color = look.theme.sub), modifier = Modifier.padding(top = 10.dp))
                }
            }
            item(key = "more") { MoreBy(a) }
        },
    )
}

@Composable
private fun MoreBy(a: Album) {
    if (a.artistId <= 0) return
    val app = LocalContext.current.chill
    val load = rememberLoad("artistAlbums:${a.artistId}") { app.catalog.artistAlbums(Artist(a.artistId, a.artist)) }
    val others = load.value?.filter { it.id != a.id }?.take(12).orEmpty()
    Shelf("More by ${a.artist}", others, key = { it.id }, action = "See discography", onAction = {
        app.ui.open(Ref("discography", a.artistId.toString(), a.artist))
    }) { al ->
        CardItem(al.title, al.year, width = 140.dp, onClick = { app.ui.open(al.ref()) }) { Art(al.coverSmall.ifEmpty { al.cover }, it) }
    }
}

@Composable
fun LoadingOrError(load: Load<*>) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        BackBar("")
        if (load.error != null) ErrorBlock(load.error, load.retry) else LoadingBlock()
    }
}

// ---------------------------------------------------------------- catalogue playlist

@Composable
fun CatPlaylistScreen(id: Long) {
    val context = LocalContext.current
    val app = context.chill
    val lib = libState()
    val dl = dlState()
    val load = rememberLoad("playlist:$id") { app.catalog.playlist(id) }
    val p = load.value
    if (p == null) {
        LoadingOrError(load)
        return
    }
    val ref = p.ref()
    val saved = lib.savedPlaylist(id)
    val (mode, progress) = dlMode(saved?.download == true, saved?.playlist?.tracks ?: p.tracks, lib, dl)
    CollectionPage(
        title = p.title, ctx = ref, tracks = p.tracks, coverSrc = p.pictureSmall.ifEmpty { p.picture },
        cover = { Art(p.picture, it, maxPx = 700) },
        info = {
            if (p.description.isNotEmpty()) MetaLine(p.description)
            OwnerLine(p.creator.ifEmpty { "ChillFy" }, "", circleIcon = false)
            MetaLine(listOfNotNull(if (p.fans > 0) "${formatCount(p.fans)} saves" else null, totalLength(p.tracks.sumOf { it.duration })).joinToString(" • "))
        },
        actions = {
            SaveButton(saved != null) {
                app.library.setPlaylistSaved(p, saved == null)
                app.ui.toast(if (saved == null) "Added to Your Library" else "Removed from Your Library")
                if (saved?.download == true) app.downloads.sync(context)
            }
            DownloadButton(mode, progress) { app.setCollectionDownload(context, ref, mode == DlMode.NONE, playlist = p) }
            IconBtn(ChillIcons.More, "More options", tint = LocalLook.current.theme.sub) { app.ui.sheet = Sheet.Menu(ref, p.tracks, playlist = p) }
        },
    )
}

// ---------------------------------------------------------------- charts and mixes

@Composable
fun ChartScreen(ref: Ref) {
    val app = LocalContext.current.chill
    val genre = ref.id.toLongOrNull() ?: 0
    val load = rememberLoad("chart:$genre") { app.catalog.chartTracks(genre, 100) }
    val tracks = load.value
    if (tracks == null) {
        LoadingOrError(load)
        return
    }
    val color = chartColor(genre)
    CollectionPage(
        title = ref.title.ifEmpty { "Top Songs" }, ctx = ref, tracks = tracks, coverSrc = null, fixedColor = color,
        cover = { RefArt(ref, libState(), it) },
        info = {
            MetaLine("The most played songs right now, updated every day.")
            OwnerLine("ChillFy", "", circleIcon = false)
            MetaLine("${songsLabel(tracks.size)} • ${totalLength(tracks.sumOf { it.duration })}")
        },
        actions = {
            IconBtn(ChillIcons.More, "More options", tint = LocalLook.current.theme.sub) { app.ui.sheet = Sheet.Menu(ref, tracks) }
        },
    )
}

@Composable
fun MixScreen(ref: Ref) {
    val app = LocalContext.current.chill
    val id = ref.id.toLongOrNull() ?: 0
    val artist = rememberLoad("artist:$id") { app.catalog.artist(id) }
    val load = rememberLoad("mix:$id") { app.catalog.artistRadio(id, 50) }
    val tracks = load.value
    if (tracks == null) {
        LoadingOrError(load)
        return
    }
    val a = artist.value
    val name = a?.name ?: ref.title.removeSuffix(" Mix").removeSuffix(" Radio")
    val color = genreColor(id)
    val full = Ref("mix", ref.id, ref.title.ifEmpty { "$name Mix" }, "$name and more", a?.picture ?: ref.image)
    CollectionPage(
        title = full.title, ctx = full, tracks = tracks, coverSrc = a?.pictureSmall, fixedColor = if (a == null) color else null,
        cover = { MixArt(a?.picture ?: ref.image, full.title, color, it) },
        info = {
            MetaLine("Songs like $name's and more, picked fresh every time you open it.")
            OwnerLine("ChillFy", "", circleIcon = false)
            MetaLine("${songsLabel(tracks.size)} • ${totalLength(tracks.sumOf { it.duration })}")
        },
        actions = {
            IconBtn(ChillIcons.More, "More options", tint = LocalLook.current.theme.sub) { app.ui.sheet = Sheet.Menu(full, tracks) }
        },
    )
}

// ---------------------------------------------------------------- artist

@Composable
fun ArtistScreen(id: Long) {
    val app = LocalContext.current.chill
    val look = LocalLook.current
    val play = playState()
    val lib = libState()
    val dl = dlState()
    val load = rememberLoad("artistPage:$id") { app.catalog.artistPage(id) }
    val page = load.value
    if (page == null) {
        LoadingOrError(load)
        return
    }
    val a = page.artist
    val ref = a.ref()
    val list = rememberLazyListState()
    val density = LocalDensity.current
    val headerPx = with(density) { 300.dp.toPx() }
    val collapsed by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > headerPx } }
    val barPx = with(density) { (WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 56.dp).toPx() }
    val tailPx = with(density) { 32.dp.toPx() }
    val playUnderBar by remember(barPx) { derivedStateOf { list.passed(1, barPx, tailPx) } }
    var showAll by rememberSaveable { mutableStateOf(false) }
    val isCurrent = play.context?.key == ref.key && play.track != null
    val img = rememberImage(a.pictureSmall.ifEmpty { a.picture }, 300)
    val color = img?.let { ArtColors.header(it, a.pictureSmall) } ?: Color(0xFF404040)
    val popular = page.top.take(if (showAll) 10 else 5)
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = LocalBottom.current)) {
            item(key = "hero") {
                Box(Modifier.fillMaxWidth().height(360.dp)) {
                    Art(a.picture, Modifier.fillMaxSize().graphicsLayer {
                        val off = if (list.firstVisibleItemIndex == 0) list.firstVisibleItemScrollOffset.toFloat() else headerPx
                        translationY = off * 0.4f
                        alpha = 1f - (off / headerPx).coerceIn(0f, 0.8f)
                    }, maxPx = 900, icon = ChillIcons.Person)
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent, look.bg.copy(alpha = 0.85f), look.bg))))
                    Text(
                        a.name, style = look.display(42.sp, FontWeight.Black, Color.White), maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.BottomStart).padding(16.dp),
                    )
                }
            }
            item(key = "actions") {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Text("${formatCount(a.fans)} followers", style = look.body(13.sp, color = look.theme.sub))
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(48.dp, 64.dp).clip(RoundedCornerShape(4.dp))) { Art(a.pictureSmall, Modifier.fillMaxSize(), maxPx = 150) }
                        Spacer(Modifier.width(12.dp))
                        FollowButton(lib.following(id)) {
                            val on = !lib.following(id)
                            app.library.setFollowing(a, on)
                            app.ui.toast(if (on) "Following ${a.name}" else "Unfollowed ${a.name}")
                        }
                        IconBtn(ChillIcons.More, "More options", tint = look.theme.sub) { app.ui.sheet = Sheet.Menu(ref, page.top, artist = a) }
                        Spacer(Modifier.weight(1f))
                        ShuffleToggle(play.shuffle) { app.hub.toggleShuffle() }
                        Spacer(Modifier.width(8.dp))
                        PlayButton(isCurrent && play.playing, loading = isCurrent && play.loading) { app.playCollection(page.top, ref, play) }
                    }
                }
            }
            if (popular.isNotEmpty()) {
                item(key = "popTitle") { SectionTitle("Popular") }
                itemsIndexed(popular, key = { _, t -> "pop:" + t.id }) { i, t ->
                    TrackRow(
                        t, current = play.track?.id == t.id, playing = play.playing, downloaded = lib.isDownloaded(t.id), job = dl.job(t.id),
                        number = i + 1, onMore = { app.trackMenu(t) },
                    ) { app.play(page.top, i, ref) }
                }
                if (page.top.size > 5) item(key = "seeMore") {
                    Text(
                        if (showAll) "Show less" else "See more", style = look.body(14.sp, FontWeight.Bold, look.theme.sub),
                        modifier = Modifier.padding(16.dp).clip(RoundedCornerShape(50)).clickable { showAll = !showAll }.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
            item(key = "mix") {
                SectionTitle("Artist mix")
                Row(
                    Modifier.fillMaxWidth().clickable { app.ui.open(mixRef(a)) }.padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MixArt(a.picture, "${a.name} Mix", genreColor(a.id), Modifier.size(64.dp), RoundedCornerShape(4.dp))
                    Column(Modifier.padding(start = 12.dp)) {
                        Text("${a.name} Mix", style = look.body(15.sp, FontWeight.Medium))
                        Text("Songs like theirs, picked fresh every time", style = look.body(13.sp, color = look.theme.sub))
                    }
                }
            }
            val releases = page.albums.take(6)
            if (releases.isNotEmpty()) {
                item(key = "relTitle") { SectionTitle("Popular releases") }
                releases.forEach { al ->
                    item(key = "rel:${al.id}") {
                        ListRow(al.title, listOf(al.year, al.kind).filter { it.isNotEmpty() }.joinToString(" • "), artSize = 72.dp, onClick = { app.ui.open(al.ref()) }) {
                            Art(al.coverSmall.ifEmpty { al.cover }, it)
                        }
                    }
                }
                item(key = "disco") {
                    Box(Modifier.fillMaxWidth().padding(top = 12.dp), contentAlignment = Alignment.Center) {
                        PillButton("See discography", primary = false, small = true) { app.ui.open(Ref("discography", a.id.toString(), a.name)) }
                    }
                }
            }
            if (page.related.isNotEmpty()) item(key = "related") {
                Shelf("Fans also like", page.related, key = { it.id }) { r ->
                    CardItem(r.name, "", width = 130.dp, circle = true, onClick = { app.ui.open(r.ref()) }) { Art(r.pictureSmall.ifEmpty { r.picture }, it, CircleShape, icon = ChillIcons.Person) }
                }
            }
        }
        Box(
            Modifier.fillMaxWidth().graphicsLayer { alpha = if (collapsed) 1f else 0f }
                .background(if (look.midnight) Color(color.red * 0.7f, color.green * 0.7f, color.blue * 0.7f) else look.theme.solid),
        ) {
            Row(Modifier.statusBarsPadding().fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(44.dp))
                Text(a.name, style = look.body(16.sp, FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                if (playUnderBar) PlayButton(isCurrent && play.playing, size = 42.dp) { app.playCollection(page.top, ref, play) }
                Spacer(Modifier.width(8.dp))
            }
        }
        Box(Modifier.statusBarsPadding().padding(4.dp)) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(if (collapsed) Color.Transparent else Color.Black.copy(alpha = 0.3f))) {
                IconBtn(ChillIcons.Back, "Back", tint = Color.White) { app.ui.back() }
            }
        }
    }
}

@Composable
fun DiscographyScreen(ref: Ref) {
    val app = LocalContext.current.chill
    val look = LocalLook.current
    val id = ref.id.toLongOrNull() ?: 0
    val load = rememberLoad("artistAlbums:$id") { app.catalog.artistAlbums(Artist(id, ref.title)) }
    var filter by rememberSaveable { mutableStateOf("all") }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        BackBar(ref.title.ifEmpty { "Discography" })
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Albums", filter == "album") { filter = if (filter == "album") "all" else "album" }
            Chip("Singles and EPs", filter == "single") { filter = if (filter == "single") "all" else "single" }
            Chip("Compilations", filter == "compile") { filter = if (filter == "compile") "all" else "compile" }
        }
        val albums = load.value
        when {
            albums == null && load.error != null -> ErrorBlock(load.error, load.retry)
            albums == null -> LoadingBlock()
            else -> {
                val shown = albums.filter {
                    when (filter) {
                        "album" -> it.type == "album"
                        "single" -> it.type == "single" || it.type == "ep"
                        "compile" -> it.type == "compile"
                        else -> true
                    }
                }.sortedByDescending { it.releaseDate }
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = LocalBottom.current, top = 8.dp)) {
                    items(shown.size, key = { shown[it].id }) { i ->
                        val al = shown[i]
                        ListRow(al.title, listOf(al.year, al.kind).filter { it.isNotEmpty() }.joinToString(" • "), artSize = 72.dp, onClick = { app.ui.open(al.ref()) }) {
                            Art(al.coverSmall.ifEmpty { al.cover }, it)
                        }
                    }
                    if (shown.isEmpty()) item { Text("Nothing here.", style = look.body(14.sp, color = look.theme.sub), modifier = Modifier.padding(16.dp)) }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- genre

@Composable
fun GenreScreen(ref: Ref) {
    val app = LocalContext.current.chill
    val look = LocalLook.current
    val id = ref.id.toLongOrNull() ?: 0
    val load = rememberLoad("genre:$id") { app.catalog.genre(id) }
    val color = genreColor(id)
    Box(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalBottom.current)) {
        item {
            Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(color, color.copy(alpha = 0f)))).statusBarsPadding()) {
                BackBar("")
                Text(ref.title, style = look.display(40.sp, FontWeight.Black, Color.White), modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 32.dp))
            }
        }
        val g = load.value
        when {
            g == null && load.error != null -> item { ErrorBlock(load.error, load.retry) }
            g == null -> item { LoadingBlock() }
            else -> {
                if (g.tracks.isNotEmpty()) item {
                    val chart = chartRef(id, ref.title)
                    SectionTitle("Top songs")
                    Row(Modifier.fillMaxWidth().clickable { app.ui.open(chart) }.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        RefArt(chart, libState(), Modifier.size(72.dp).clip(RoundedCornerShape(4.dp)))
                        Column(Modifier.padding(start = 12.dp).weight(1f)) {
                            Text(chart.title, style = look.body(15.sp, FontWeight.Medium))
                            Text(g.tracks.take(3).joinToString(", ") { it.mainArtist }, style = look.body(13.sp, color = look.theme.sub), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                item {
                    Shelf("Popular playlists", g.playlists, key = { it.id }) { p ->
                        CardItem(p.title, p.description.ifEmpty { p.creator }, onClick = { app.ui.open(p.ref()) }) { Art(p.pictureSmall.ifEmpty { p.picture }, it) }
                    }
                }
                item {
                    Shelf("Popular albums", g.albums, key = { it.id }) { al ->
                        CardItem(al.title, al.artist, onClick = { app.ui.open(al.ref()) }) { Art(al.coverSmall.ifEmpty { al.cover }, it) }
                    }
                }
                item {
                    Shelf("Popular artists", g.artists, key = { it.id }) { a ->
                        CardItem(a.name, "Artist", width = 130.dp, circle = true, onClick = { app.ui.open(a.ref()) }) { Art(a.pictureSmall.ifEmpty { a.picture }, it, CircleShape, icon = ChillIcons.Person) }
                    }
                }
            }
        }
    }
    StatusScrim()
    }
}
