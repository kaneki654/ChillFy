@file:OptIn(ExperimentalFoundationApi::class)

package com.chillfy.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class Tab(val label: String, val root: Ref) {
    HOME("Home", Ref("home", "home")),
    SEARCH("Search", Ref("search", "search")),
    LIBRARY("Your Library", Ref("library", "library")),
}

enum class NpView { PLAYER, QUEUE, LYRICS }

sealed interface Sheet {
    data class TrackMenu(val track: Track, val playlistId: String? = null, val queueIndex: Int? = null) : Sheet
    data class AddTo(val tracks: List<Track>) : Sheet
    data class Menu(val ref: Ref, val tracks: List<Track> = emptyList(), val album: Album? = null, val playlist: CatPlaylist? = null, val artist: Artist? = null) : Sheet
    data object Create : Sheet
    data object LibrarySort : Sheet
    data class Artists(val track: Track) : Sheet
    data object Sleep : Sheet
}

sealed interface Dialog {
    data class Confirm(val title: String, val text: String, val confirm: String, val action: () -> Unit) : Dialog
    data class EditPlaylist(val id: String) : Dialog
}

/** Where you are in the app: tabs with their own back stacks (Spotify-style), plus what's open on top. */
class UiState {
    var tab by mutableStateOf(Tab.HOME)
    val stacks: Map<Tab, SnapshotStateList<Ref>> = Tab.entries.associateWith { mutableStateListOf() }
    var nowPlaying by mutableStateOf(false)
    var npView by mutableStateOf(NpView.PLAYER)
    var sheet by mutableStateOf<Sheet?>(null)
    var dialog by mutableStateOf<Dialog?>(null)
    var drawer by mutableStateOf(false)
    var naming by mutableStateOf<List<Track>?>(null)
    var toast by mutableStateOf<String?>(null)
    var toastId by mutableIntStateOf(0)
    var reselect by mutableIntStateOf(0)
    var homeChip by mutableStateOf("all")
    var libChip by mutableStateOf<String?>(null)
    var findText by mutableStateOf("")
    var findChip by mutableStateOf<String?>(null)
    var importText by mutableStateOf("")
    var sleepAt by mutableLongStateOf(0L)
    val scope = MainScope()
    private val handler = Handler(Looper.getMainLooper())
    private var sleeper: Runnable? = null

    val current: Ref get() = stacks.getValue(tab).lastOrNull() ?: tab.root

    fun open(ref: Ref) {
        sheet = null
        drawer = false
        nowPlaying = false
        val stack = stacks.getValue(tab)
        if (stack.lastOrNull()?.key == ref.key) return
        stack.add(ref)
    }

    fun select(t: Tab) {
        nowPlaying = false
        drawer = false
        if (t == tab) {
            val s = stacks.getValue(t)
            if (s.isNotEmpty()) s.clear() else reselect++
        } else {
            tab = t
        }
    }

    val canGoBack: Boolean
        get() = dialog != null || sheet != null || naming != null || drawer || nowPlaying || stacks.getValue(tab).isNotEmpty() || tab != Tab.HOME

    /** One step back; false when there's nothing left to close. */
    fun back(): Boolean {
        val stack = stacks.getValue(tab)
        when {
            dialog != null -> dialog = null
            sheet != null -> sheet = null
            naming != null -> naming = null
            drawer -> drawer = false
            nowPlaying && npView != NpView.PLAYER -> npView = NpView.PLAYER
            nowPlaying -> nowPlaying = false
            stack.isNotEmpty() -> stack.removeAt(stack.lastIndex)
            tab != Tab.HOME -> tab = Tab.HOME
            else -> return false
        }
        return true
    }

    fun toast(msg: String) {
        toast = msg
        toastId++
    }

    /** A link shared to ChillFy (or opened with it) goes to the importer. */
    fun incoming(text: String) {
        importText = Regex("""https?://\S+""").find(text)?.value ?: text.trim()
        open(Ref("import", "import", "Import"))
    }

    /** Pauses the music after [ms]; 0 turns the timer off. */
    fun setSleep(ms: Long, onFire: () -> Unit = {}) {
        sleeper?.let { handler.removeCallbacks(it) }
        sleeper = null
        if (ms <= 0) {
            sleepAt = 0
            return
        }
        sleepAt = System.currentTimeMillis() + ms
        val r = Runnable {
            sleepAt = 0
            onFire()
        }
        sleeper = r
        handler.postDelayed(r, ms)
    }
}

// ---------------------------------------------------------------- actions

fun ChillFyApp.play(tracks: List<Track>, start: Int, ctx: Ref?, shuffle: Boolean? = null) {
    if (tracks.isEmpty()) return
    hub.play(tracks, start, ctx, shuffle)
    if (ctx != null && ctx.type !in setOf("track", "search", "queue", "recs")) library.played(ctx)
}

/**
 * One song on its own (from search): it plays, then similar songs follow, as Spotify's autoplay does,
 * instead of the rest of the results (covers and karaoke versions of the same song).
 */
fun ChillFyApp.playSong(t: Track, ctx: Ref) {
    play(listOf(t), 0, ctx)
    ui.scope.launch {
        try {
            val artistId = if (t.artistId > 0) t.artistId else catalog.searchArtist(t.mainArtist)?.id ?: return@launch
            val same = t.title.lowercase().substringBefore(" (")
            val more = catalog.artistRadio(artistId).filter { it.id != t.id && it.title.lowercase().substringBefore(" (") != same }
            hub.continueWith(t.id, more)
        } catch (_: Exception) {
        }
    }
}

/** A collection's play button: pause or resume when it's what's playing, else start it. */
fun ChillFyApp.playCollection(tracks: List<Track>, ctx: Ref, state: PlayState) {
    if (tracks.isEmpty()) return
    if (state.context?.key == ctx.key && state.track != null) {
        hub.toggle()
        return
    }
    play(tracks, if (state.shuffle) -1 else 0, ctx)
}

fun ChillFyApp.toggleLike(t: Track) {
    val on = !library.state.value.isLiked(t.id)
    library.setLiked(t, on)
    ui.toast(if (on) "Added to Liked Songs" else "Removed from Liked Songs")
    if (library.state.value.likedDownload) downloads.sync(this)
}

fun ChillFyApp.trackMenu(t: Track, playlistId: String? = null, queueIndex: Int? = null) {
    ui.sheet = Sheet.TrackMenu(t, playlistId, queueIndex)
}

fun ChillFyApp.goArtist(t: Track) {
    val names = t.artist.split(", ").filter { it.isNotBlank() }
    if (names.size > 1) ui.sheet = Sheet.Artists(t) else openArtist(t.artistId, t.mainArtist)
}

fun ChillFyApp.openArtist(id: Long, name: String) {
    if (id > 0) {
        ui.open(Ref("artist", id.toString(), name))
        return
    }
    ui.sheet = null
    ui.scope.launch {
        val a = catalog.searchArtist(name)
        if (a != null) ui.open(a.ref()) else ui.toast("Couldn't find $name")
    }
}

fun ChillFyApp.goAlbum(t: Track) {
    if (t.albumId > 0) ui.open(Ref("album", t.albumId.toString(), t.album)) else ui.toast("This song's album isn't in the catalogue")
}

fun ChillFyApp.radio(t: Track) {
    if (t.artistId > 0) ui.open(Ref("mix", t.artistId.toString(), "${t.mainArtist} Radio", "", ""))
    else ui.scope.launch {
        val a = catalog.searchArtist(t.mainArtist)
        if (a != null) ui.open(mixRef(a)) else ui.toast("No radio for this song")
    }
}

fun ChillFyApp.share(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

fun shareText(t: Track) = "${t.title} – ${t.artist}" + if (t.id.startsWith("dz:")) "\nhttps://www.deezer.com/track/${t.id.removePrefix("dz:")}" else ""

fun shareText(r: Ref): String = when (r.type) {
    "album" -> "${r.title}\nhttps://www.deezer.com/album/${r.id}"
    "artist" -> "${r.title}\nhttps://www.deezer.com/artist/${r.id}"
    "playlist" -> "${r.title}\nhttps://www.deezer.com/playlist/${r.id}"
    else -> r.title
}

fun ChillFyApp.downloadTrack(context: Context, t: Track) {
    downloads.single(context, t)
    ui.toast("Downloading ${t.title}")
}

fun ChillFyApp.removeTrackDownload(t: Track) {
    if (downloads.remove(t)) ui.toast("Removed from your downloads") else ui.toast("Kept: a downloaded playlist or album has this song")
}

/** Download on/off for a collection; turning it off asks first, as Spotify does. */
fun ChillFyApp.setCollectionDownload(context: Context, ref: Ref, on: Boolean, album: Album? = null, playlist: CatPlaylist? = null) {
    val doIt = {
        when (ref.type) {
            "liked" -> library.setLikedDownload(on)
            "user" -> library.setPlaylistDownload(ref.id, on)
            "album" -> if (album != null) library.setAlbumDownload(album, on)
            "playlist" -> if (playlist != null) library.setSavedPlaylistDownload(playlist, on)
        }
        downloads.sync(context)
        ui.toast(if (on) "Downloading ${ref.title}" else "Removed from your downloads")
    }
    if (on) doIt() else ui.dialog = Dialog.Confirm("Remove from Downloads?", "You won't be able to play ${ref.title} offline any more.", "Remove") { doIt() }
}

/** What "PLAYING FROM …" says for a context. */
fun ctxKind(r: Ref?): String = when (r?.type) {
    null -> "YOUR LIBRARY"
    "album" -> "ALBUM"
    "artist" -> "ARTIST"
    "search" -> "SEARCH"
    "downloads" -> "YOUR DOWNLOADS"
    "track" -> "SONG"
    "mix" -> "RADIO"
    "chart" -> "CHART"
    "recs" -> "RECOMMENDATIONS"
    else -> "PLAYLIST"
}

// ---------------------------------------------------------------- the app

@Composable
fun AppRoot() {
    val app = LocalContext.current.chill
    val ui = app.ui
    val themeId by app.prefs.theme.collectAsState()
    val calm by app.prefs.calm.collectAsState()
    val artOn by app.prefs.art.collectAsState()
    val dynOn by app.prefs.dyn.collectAsState()
    val liquidOn by app.prefs.liquid.collectAsState()
    val play by app.hub.state.collectAsState()
    val track = play.track
    val art = rememberImage(track?.cover, 640)
    val colors = remember(art) { art?.let { ArtColors.palette(it) } ?: emptyList() }
    val theme = themeById(themeId)
    val wanted = if (theme.dyn && dynOn) ArtColors.accent(colors, theme.light) ?: theme.accent else theme.accent
    val accent by animateColorAsState(wanted, tween(700), label = "accent")
    val look = Look(theme, accent, calm, artOn, liquidOn)

    val view = LocalView.current
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = theme.light
            isAppearanceLightNavigationBars = theme.light
        }
    }

    val holder = rememberSaveableStateHolder()
    val npState = remember { MutableTransitionState(false) }
    npState.targetState = ui.nowPlaying && track != null
    val covered = npState.currentState && npState.targetState && npState.isIdle
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottom = navBottom + NAV_H + (if (track != null) MINI_H else 0.dp) + 30.dp

    ChillMaterial(look) {
        Box(Modifier.fillMaxSize().background(look.bg)) {
            if (!covered) {
                Backdrop(look, art, colors, track?.id)
                CompositionLocalProvider(LocalBottom provides bottom) { TabHost(ui, holder) }
                // Spotify's bottom area: a fade into a near-solid bar behind the mini player and the tabs
                val base = if (look.midnight) Color.Black else look.theme.sky[2]
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .background(Brush.verticalGradient(0f to base.copy(alpha = 0f), 0.28f to base.copy(alpha = 0.9f), 0.6f to base, 1f to base)),
                ) {
                    Spacer(Modifier.height(18.dp))
                    if (track != null) MiniPlayer(play)
                    BottomNav(ui)
                }
            }
            AnimatedVisibility(npState, enter = slideInVertically(tween(320)) { it }, exit = slideOutVertically(tween(260)) { it }) {
                NowPlaying(play, art, colors)
            }
            ToastHost(ui, Modifier.align(Alignment.BottomCenter).padding(bottom = if (covered) navBottom + 20.dp else bottom - 8.dp))
            DrawerHost(ui)
            SheetHost(ui)
            NamingHost(ui)
            DialogHost(ui)
        }
        BackHandler(enabled = ui.canGoBack) { ui.back() }
    }
}

private data class Entry(val tab: Tab, val depth: Int, val ref: Ref) {
    val key: String get() = "${tab.name}/$depth/${ref.key}"
}

@Composable
private fun TabHost(ui: UiState, holder: SaveableStateHolder) {
    val stack = ui.stacks.getValue(ui.tab)
    val entry = Entry(ui.tab, stack.size, ui.current)
    AnimatedContent(
        targetState = entry,
        transitionSpec = {
            when {
                targetState.tab != initialState.tab -> fadeIn(tween(160)) togetherWith fadeOut(tween(120))
                targetState.depth > initialState.depth -> (slideInHorizontally(tween(280)) { it / 3 } + fadeIn(tween(220))) togetherWith fadeOut(tween(180))
                else -> fadeIn(tween(220)) togetherWith (slideOutHorizontally(tween(250)) { it / 3 } + fadeOut(tween(200)))
            }
        },
        contentKey = { it.key },
        label = "nav",
    ) { e ->
        holder.SaveableStateProvider(e.key) {
            Box(Modifier.fillMaxSize()) { Screen(e.ref) }
        }
    }
    // forget the scroll positions of screens that were closed
    val live = buildSet {
        for (t in Tab.entries) {
            add("${t.name}/0/${t.root.key}")
            ui.stacks.getValue(t).forEachIndexed { i, r -> add("${t.name}/${i + 1}/${r.key}") }
        }
    }
    val seen = remember { mutableSetOf<String>() }
    seen.add(entry.key)
    LaunchedEffect(live) {
        seen.filter { it !in live }.forEach {
            holder.removeState(it)
            seen.remove(it)
        }
    }
}

@Composable
private fun Screen(ref: Ref) {
    when (ref.type) {
        "home" -> HomeScreen()
        "search" -> SearchScreen()
        "find" -> FindScreen()
        "library" -> LibraryScreen()
        "album" -> AlbumScreen(ref.id.toLongOrNull() ?: 0)
        "artist" -> ArtistScreen(ref.id.toLongOrNull() ?: 0)
        "playlist" -> CatPlaylistScreen(ref.id.toLongOrNull() ?: 0)
        "user" -> UserPlaylistScreen(ref.id)
        "liked" -> LikedScreen()
        "downloads" -> DownloadsScreen()
        "chart" -> ChartScreen(ref)
        "mix" -> MixScreen(ref)
        "genre" -> GenreScreen(ref)
        "discography" -> DiscographyScreen(ref)
        "recents" -> RecentsScreen()
        "settings" -> SettingsScreen()
        "themes" -> ThemesScreen()
        "import" -> ImportScreen()
        "addsongs" -> AddSongsScreen(ref.id)
        else -> Column(Modifier.statusBarsPadding()) {
            BackBar("")
            EmptyBlock("Nothing here", "This page doesn't exist.")
        }
    }
}

/** A plain top bar with a back arrow, for pages without a big header. */
@Composable
fun BackBar(title: String, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    val app = LocalContext.current.chill
    val look = LocalLook.current
    Row(modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconBtn(ChillIcons.Back, "Back") { app.ui.back() }
        Text(title, style = look.body(17.sp, FontWeight.Bold), modifier = Modifier.weight(1f).padding(start = 4.dp), maxLines = 1)
        actions()
    }
}

@Composable
private fun BottomNav(ui: UiState) {
    Row(Modifier.fillMaxWidth().navigationBarsPadding().height(NAV_H).padding(top = 8.dp)) {
        NavItem(if (ui.tab == Tab.HOME) ChillIcons.Home else ChillIcons.HomeOutline, "Home", ui.tab == Tab.HOME) { ui.select(Tab.HOME) }
        NavItem(ChillIcons.Search, "Search", ui.tab == Tab.SEARCH) { ui.select(Tab.SEARCH) }
        NavItem(ChillIcons.Library, "Your Library", ui.tab == Tab.LIBRARY) { ui.select(Tab.LIBRARY) }
        NavItem(ChillIcons.Add, "Create", false) { ui.sheet = Sheet.Create }
    }
}

@Composable
private fun RowScope.NavItem(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    val look = LocalLook.current
    val color = if (selected) look.theme.text else look.theme.sub
    Column(
        Modifier.weight(1f).fillMaxHeight().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(25.dp), tint = color)
        Spacer(Modifier.height(4.dp))
        Text(if (look.terminal) label.lowercase() else label, style = look.body(10.sp, FontWeight.Medium, color), maxLines = 1)
    }
}

@Composable
private fun ToastHost(ui: UiState, modifier: Modifier) {
    val look = LocalLook.current
    val id = ui.toastId
    val text = remember(id) { ui.toast.orEmpty() }
    LaunchedEffect(id) {
        if (ui.toast != null) {
            delay(2600)
            ui.toast = null
        }
    }
    AnimatedVisibility(ui.toast != null, modifier, enter = fadeIn(tween(150)) + slideInVertically(tween(200)) { it / 2 }, exit = fadeOut(tween(200))) {
        Box(
            Modifier.padding(horizontal = 12.dp).fillMaxWidth().clip(RoundedCornerShape(if (look.terminal) 0.dp else 8.dp)).background(look.strong)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Text(text, style = look.body(14.sp, FontWeight.SemiBold, if (look.midnight) Color.Black else look.bg), maxLines = 2)
        }
    }
}

@Composable
private fun DrawerHost(ui: UiState) {
    val look = LocalLook.current
    AnimatedVisibility(ui.drawer, enter = fadeIn(tween(200)), exit = fadeOut(tween(200))) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { ui.drawer = false },
        )
    }
    AnimatedVisibility(ui.drawer, enter = slideInHorizontally(tween(260)) { -it }, exit = slideOutHorizontally(tween(220)) { -it }) {
        Column(
            Modifier.fillMaxHeight().fillMaxWidth(0.84f).background(if (look.midnight) Color(0xFF1F1F1F) else look.theme.solid)
                .statusBarsPadding().navigationBarsPadding(),
        ) {
            Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(52.dp) {}
                Column(Modifier.padding(start = 14.dp)) {
                    Text("ChillFy", style = look.display(20.sp))
                    Text("No ads. Your themes. Your downloads.", style = look.body(12.sp, color = look.theme.sub))
                }
            }
            Divider()
            Spacer(Modifier.height(8.dp))
            DrawerItem(ChillIcons.History, "Recents") { ui.open(Ref("recents", "recents", "Recents")) }
            DrawerItem(ChillIcons.DownloadCircle, "Your downloads") { ui.open(Ref.DOWNLOADS) }
            DrawerItem(ChillIcons.Palette, "Themes") { ui.open(Ref("themes", "themes", "Themes")) }
            DrawerItem(ChillIcons.Link, "Import from Spotify") { ui.open(Ref("import", "import", "Import")) }
            DrawerItem(ChillIcons.Settings, "Settings") { ui.open(Ref("settings", "settings", "Settings")) }
        }
    }
}

@Composable
private fun DrawerItem(icon: ImageVector, label: String, onClick: () -> Unit) {
    val look = LocalLook.current
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(24.dp), tint = look.theme.text)
        Spacer(Modifier.width(18.dp))
        Text(label, style = look.body(16.sp, FontWeight.Medium))
    }
}

@Composable
private fun SheetHost(ui: UiState) {
    val look = LocalLook.current
    val sheet = ui.sheet
    val last = remember { arrayOfNulls<Sheet>(1) }
    if (sheet != null) last[0] = sheet
    val maxH = LocalConfiguration.current.screenHeightDp.dp * 0.88f
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(sheet != null, enter = fadeIn(tween(180)), exit = fadeOut(tween(200))) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.62f))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { ui.sheet = null },
            )
        }
        AnimatedVisibility(
            sheet != null, Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(260)) { it }, exit = slideOutVertically(tween(220)) { it },
        ) {
            var drag by remember { mutableFloatStateOf(0f) }
            Column(
                Modifier.fillMaxWidth().heightIn(max = maxH).graphicsLayer { translationY = drag.coerceAtLeast(0f) }
                    .clip(RoundedCornerShape(topStart = if (look.terminal) 0.dp else 14.dp, topEnd = if (look.terminal) 0.dp else 14.dp))
                    .background(if (look.midnight) Color(0xFF282828) else look.theme.solid)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                    .navigationBarsPadding(),
            ) {
                Box(
                    Modifier.fillMaxWidth().height(26.dp).pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragEnd = {
                                if (drag > 140f) ui.sheet = null
                                drag = 0f
                            },
                            onDragCancel = { drag = 0f },
                        ) { _, d -> drag += d }
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(36.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(look.theme.sub.copy(alpha = 0.5f)))
                }
                Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
                    last[0]?.let { SheetContent(it) }
                }
            }
        }
    }
}

@Composable
private fun NamingHost(ui: UiState) {
    val tracks = ui.naming
    val last = remember { arrayOfNulls<List<Track>>(1) }
    if (tracks != null) last[0] = tracks
    AnimatedVisibility(tracks != null, enter = fadeIn(tween(200)), exit = fadeOut(tween(160))) {
        NamingScreen(last[0] ?: emptyList())
    }
}

@Composable
private fun DialogHost(ui: UiState) {
    when (val d = ui.dialog) {
        is Dialog.Confirm -> ConfirmDialog(d.title, d.text, d.confirm, onConfirm = {
            ui.dialog = null
            d.action()
        }, onDismiss = { ui.dialog = null })
        is Dialog.EditPlaylist -> EditPlaylistDialog(d.id) { ui.dialog = null }
        null -> {}
    }
}

@Composable
fun SheetTitle(text: String) {
    val look = LocalLook.current
    Text(text, style = look.display(17.sp), modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp))
}
