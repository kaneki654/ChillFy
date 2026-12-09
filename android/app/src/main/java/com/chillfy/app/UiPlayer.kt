@file:OptIn(ExperimentalFoundationApi::class)

package com.chillfy.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import kotlinx.coroutines.delay

/** The playback position, refreshed while it's on screen. */
@Composable
fun rememberPosition(play: PlayState): State<Long> {
    val hub = LocalContext.current.chill.hub
    return produceState(hub.position(), play.uid, play.playing) {
        while (true) {
            value = hub.position()
            delay(if (play.playing) 250L else 700L)
        }
    }
}

private fun Color.darker(f: Float) = Color(red * f, green * f, blue * f, 1f)

// ---------------------------------------------------------------- mini player

@Composable
fun MiniPlayer(play: PlayState) {
    val app = LocalContext.current.chill
    val look = LocalLook.current
    val t = play.track ?: return
    val lib = libState()
    val img = rememberImage(t.cover, 640)
    val base = img?.let { ArtColors.header(it, t.cover) }
    val bg by animateColorAsState(if (look.midnight) (base?.darker(0.85f) ?: Color(0xFF3A3A3A)) else look.theme.solid, tween(500), label = "mini")
    val fg = if (look.midnight) Color.White else look.theme.text
    val fg2 = if (look.midnight) Color.White.copy(alpha = 0.72f) else look.theme.sub
    val pos by rememberPosition(play)
    var drag by remember { mutableFloatStateOf(0f) }
    Box(
        Modifier.padding(horizontal = 8.dp).fillMaxWidth().height(MINI_H)
            .graphicsLayer { translationX = drag * 0.35f }
            .clip(RoundedCornerShape(if (look.terminal) 0.dp else 7.dp)).background(bg)
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        if (drag > 180f) app.hub.previous() else if (drag < -180f) app.hub.next()
                        drag = 0f
                    },
                    onDragCancel = { drag = 0f },
                ) { _, d -> drag += d }
            }
            .clickable {
                app.ui.npView = NpView.PLAYER
                app.ui.nowPlaying = true
            },
    ) {
        Row(Modifier.fillMaxSize().padding(start = 8.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Art(t.thumb, Modifier.size(40.dp), RoundedCornerShape(4.dp), 150)
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(t.title, style = look.body(13.sp, FontWeight.Bold, fg), maxLines = 1, modifier = Modifier.basicMarquee())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (lib.isDownloaded(t.id)) DownloadedMark()
                    Text(
                        play.error ?: t.artist, style = look.body(12.sp, color = if (play.error != null) look.error else fg2),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            SaveButton(lib.isLiked(t.id), size = 22.dp, box = 40.dp) { app.toggleLike(t) }
            Box(Modifier.size(44.dp).clip(CircleShape).clickable { app.hub.toggle() }, contentAlignment = Alignment.Center) {
                if (play.loading) Spinner(Modifier.size(20.dp), fg, 2.dp)
                else Icon(if (play.playing) ChillIcons.Pause else ChillIcons.Play, if (play.playing) "Pause" else "Play", Modifier.size(28.dp), tint = fg)
            }
        }
        val frac = if (play.durationMs > 0) (pos.toFloat() / play.durationMs).coerceIn(0f, 1f) else 0f
        Box(Modifier.align(Alignment.BottomStart).padding(horizontal = 8.dp).fillMaxWidth().height(2.dp).clip(RoundedCornerShape(1.dp)).background(fg.copy(alpha = 0.25f))) {
            Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(fg))
        }
    }
}

// ---------------------------------------------------------------- now playing

@Composable
fun NowPlaying(play: PlayState, art: ImageBitmap?, colors: List<Color>) {
    val app = LocalContext.current.chill
    val look = LocalLook.current
    val t = play.track ?: return
    val base = art?.let { ArtColors.header(it, t.cover) } ?: Color(0xFF404040)
    val top by animateColorAsState(base, tween(600), label = "np")
    Box(Modifier.fillMaxSize().background(look.bg)) {
        if (look.midnight) Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(top, top.darker(0.42f), Color(0xFF121212)))))
        else Backdrop(look, art, colors, t.id)
        when (app.ui.npView) {
            NpView.PLAYER -> PlayerView(play, t, art, top)
            NpView.QUEUE -> QueueView(play)
            NpView.LYRICS -> LyricsFullView(play, t, top)
        }
    }
}

@Composable
private fun PlayerView(play: PlayState, t: Track, art: ImageBitmap?, top: Color) {
    val context = LocalContext.current
    val app = context.chill
    val ui = app.ui
    val look = LocalLook.current
    val lib = libState()
    val pos by rememberPosition(play)
    val fg = if (look.midnight) Color.White else look.theme.text
    val fg2 = if (look.midnight) Color.White.copy(alpha = 0.7f) else look.theme.sub
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    var swipe by remember { mutableFloatStateOf(0f) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val screen = maxHeight
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Column(Modifier.height(screen).statusBarsPadding().navigationBarsPadding().padding(horizontal = 22.dp)) {
                Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconBtn(ChillIcons.Collapse, "Close", tint = fg, size = 30.dp) { ui.nowPlaying = false }
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            "PLAYING FROM ${ctxKind(play.context)}",
                            style = look.body(10.sp, FontWeight.Medium, fg2).copy(letterSpacing = 1.sp), maxLines = 1,
                        )
                        Text(
                            play.context?.title?.ifEmpty { null } ?: "ChillFy", style = look.body(13.sp, FontWeight.Bold, fg), maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable(enabled = play.context?.type in OPENABLE) { play.context?.let { ui.open(it) } },
                        )
                    }
                    IconBtn(ChillIcons.More, "More", tint = fg) { app.trackMenu(t) }
                }
                Spacer(Modifier.weight(1f))
                Box(
                    Modifier.fillMaxWidth().aspectRatio(1f)
                        .graphicsLayer { translationX = swipe * 0.4f; alpha = 1f - (kotlin.math.abs(swipe) / 1400f).coerceIn(0f, 0.5f) }
                        .pointerInput(Unit) {
                            detectHorizontalDragGestures(
                                onDragEnd = {
                                    if (swipe > 200f) app.hub.previous() else if (swipe < -200f) app.hub.next()
                                    swipe = 0f
                                },
                                onDragCancel = { swipe = 0f },
                            ) { _, d -> swipe += d }
                        },
                ) {
                    Cover(art, look, Modifier.fillMaxSize(), big = true, spin = true, playing = play.playing)
                }
                Spacer(Modifier.weight(1f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(t.title, style = look.display(22.sp, FontWeight.Bold, fg), maxLines = 1, modifier = Modifier.basicMarquee())
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (t.explicit) ExplicitBadge()
                            Text(
                                t.artist, style = look.body(16.sp, color = fg2), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.clickable { app.goArtist(t) },
                            )
                        }
                    }
                    SaveButton(lib.isLiked(t.id), size = 28.dp) { app.toggleLike(t) }
                }
                Spacer(Modifier.height(12.dp))
                SeekBar(pos, play.durationMs, look, onSeek = { app.hub.seek(it) }, tint = if (look.midnight) Color.White else null)
                Row(Modifier.fillMaxWidth()) {
                    Text(formatTime(pos), style = look.body(11.sp, color = fg2))
                    Spacer(Modifier.weight(1f))
                    Text(formatTime(play.durationMs), style = look.body(11.sp, color = fg2))
                }
                if (play.error != null) {
                    Text(play.error, style = look.body(12.sp, color = look.error), maxLines = 2, modifier = Modifier.padding(top = 4.dp))
                }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    ShuffleIcon(play.shuffle, fg) { app.hub.toggleShuffle() }
                    IconBtn(ChillIcons.Previous, "Previous", tint = fg, size = 38.dp, box = 56.dp) { app.hub.previous() }
                    Box(
                        Modifier.size(68.dp).clip(if (look.terminal) RoundedCornerShape(0.dp) else CircleShape).background(look.strong).clickable { app.hub.toggle() },
                        contentAlignment = Alignment.Center,
                    ) {
                        val ink = if (look.midnight) Color.Black else look.bg
                        if (play.loading) Spinner(Modifier.size(28.dp), ink, 3.dp)
                        else Icon(if (play.playing) ChillIcons.Pause else ChillIcons.Play, if (play.playing) "Pause" else "Play", Modifier.size(34.dp), tint = ink)
                    }
                    IconBtn(ChillIcons.Next, "Next", tint = fg, size = 38.dp, box = 56.dp) { app.hub.next() }
                    RepeatIcon(play.repeat, fg) { app.hub.cycleRepeat() }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBtn(ChillIcons.Timer, "Sleep timer", tint = if (ui.sleepAt > 0) look.accent else fg2, size = 21.dp) { ui.sheet = Sheet.Sleep }
                    Spacer(Modifier.weight(1f))
                    IconBtn(ChillIcons.Share, "Share", tint = fg2, size = 21.dp) { app.share(context, shareText(t)) }
                    IconBtn(ChillIcons.Queue, "Queue", tint = fg2, size = 23.dp) { ui.npView = NpView.QUEUE }
                }
                Spacer(Modifier.height(8.dp))
            }
            LyricsCard(play, t, pos, top) { ui.npView = NpView.LYRICS }
            ArtistCard(t, top)
            Spacer(Modifier.height(navBottom + 28.dp))
        }
    }
}

private val OPENABLE = setOf("album", "artist", "playlist", "user", "liked", "downloads", "chart", "mix")

@Composable
private fun ShuffleIcon(on: Boolean, off: Color, onClick: () -> Unit) {
    val look = LocalLook.current
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(ChillIcons.Shuffle, if (on) "Shuffle on" else "Shuffle off", Modifier.size(26.dp), tint = if (on) look.accent else off)
        if (on) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp).size(4.dp).clip(CircleShape).background(look.accent))
    }
}

@Composable
private fun RepeatIcon(mode: Int, off: Color, onClick: () -> Unit) {
    val look = LocalLook.current
    val on = mode != Player.REPEAT_MODE_OFF
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(
            if (mode == Player.REPEAT_MODE_ONE) ChillIcons.RepeatOne else ChillIcons.Repeat,
            when (mode) {
                Player.REPEAT_MODE_ONE -> "Repeat one"
                Player.REPEAT_MODE_ALL -> "Repeat all"
                else -> "Repeat off"
            },
            Modifier.size(26.dp), tint = if (on) look.accent else off,
        )
        if (on) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp).size(4.dp).clip(CircleShape).background(look.accent))
    }
}

// ---------------------------------------------------------------- lyrics

@Composable
private fun rememberLyrics(t: Track): Pair<Boolean, Lyrics.Result?> {
    val context = LocalContext.current
    val state by produceState<Pair<Boolean, Lyrics.Result?>>(false to null, t.id) {
        val r = try {
            Lyrics.get(context, t)
        } catch (e: Exception) {
            null
        }
        value = true to r
    }
    return state
}

@Composable
private fun LyricsCard(play: PlayState, t: Track, pos: Long, color: Color, onExpand: () -> Unit) {
    val app = LocalContext.current.chill
    val look = LocalLook.current
    val (done, lyrics) = rememberLyrics(t)
    val card = if (look.midnight) color.darker(0.8f) else look.theme.solid
    val fg = if (look.midnight) Color.White else look.theme.text
    Column(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(if (look.terminal) 0.dp else 12.dp))
            .background(card).clickable(enabled = lyrics != null && !lyrics.empty, onClick = onExpand).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Lyrics", style = look.body(16.sp, FontWeight.Bold, fg), modifier = Modifier.weight(1f))
            if (lyrics != null && !lyrics.empty) {
                Box(Modifier.clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.3f)).clickable(onClick = onExpand).padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Text("Show", style = look.body(12.sp, FontWeight.Bold, fg))
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        when {
            !done -> Spinner(Modifier.size(22.dp), fg, 2.dp)
            lyrics == null -> Text("Lyrics need an internet connection.", style = look.body(15.sp, color = fg.copy(alpha = 0.7f)))
            lyrics.instrumental -> Text("This song is instrumental.", style = look.body(18.sp, FontWeight.Bold, fg))
            lyrics.synced -> SyncedLines(lyrics.lines, pos, fg, Modifier.height(300.dp), 20.sp) { app.hub.seek(it) }
            !lyrics.plain.isNullOrBlank() -> Text(
                lyrics.plain.lines().take(10).joinToString("\n"), style = look.body(18.sp, FontWeight.Bold, fg).copy(lineHeight = 26.sp),
                maxLines = 10, overflow = TextOverflow.Ellipsis,
            )
            else -> Text("No lyrics found for this song.", style = look.body(15.sp, color = fg.copy(alpha = 0.7f)))
        }
        Spacer(Modifier.height(10.dp))
        Text("Lyrics from LRCLIB", style = look.body(11.sp, color = fg.copy(alpha = 0.55f)))
    }
}

@Composable
private fun SyncedLines(lines: List<Lyrics.Line>, pos: Long, fg: Color, modifier: Modifier, size: androidx.compose.ui.unit.TextUnit, onSeek: (Long) -> Unit) {
    val look = LocalLook.current
    val current = lines.indexOfLast { it.ms <= pos + 300 }
    val list = rememberLazyListState()
    LaunchedEffect(current) { if (current >= 0) list.animateScrollToItem((current - 2).coerceAtLeast(0)) }
    LazyColumn(modifier.fillMaxWidth(), state = list, contentPadding = PaddingValues(vertical = 8.dp)) {
        itemsIndexed(lines) { i, l ->
            val color = when {
                i == current -> fg
                look.midnight -> Color.Black.copy(alpha = 0.5f)
                else -> fg.copy(alpha = 0.4f)
            }
            Text(
                l.text.ifEmpty { "♪" }, style = look.body(size, FontWeight.Bold, color).copy(lineHeight = size * 1.3f),
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable { onSeek(l.ms) }.padding(vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun LyricsFullView(play: PlayState, t: Track, color: Color) {
    val app = LocalContext.current.chill
    val look = LocalLook.current
    val (done, lyrics) = rememberLyrics(t)
    val pos by rememberPosition(play)
    val fg = if (look.midnight) Color.White else look.theme.text
    Column(
        Modifier.fillMaxSize().then(if (look.midnight) Modifier.background(color.darker(0.8f)) else Modifier)
            .statusBarsPadding().navigationBarsPadding(),
    ) {
        Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(ChillIcons.Collapse, "Back to the player", tint = fg, size = 30.dp) { app.ui.npView = NpView.PLAYER }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(t.title, style = look.body(14.sp, FontWeight.Bold, fg), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(t.artist, style = look.body(12.sp, color = fg.copy(alpha = 0.7f)), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(44.dp))
        }
        Box(Modifier.weight(1f).padding(horizontal = 24.dp)) {
            when {
                !done -> Spinner(Modifier.size(30.dp).align(Alignment.Center), fg)
                lyrics == null || lyrics.empty -> Text("No lyrics for this song.", style = look.body(18.sp, FontWeight.Bold, fg), modifier = Modifier.align(Alignment.Center))
                lyrics.instrumental -> Text("This song is instrumental.", style = look.body(20.sp, FontWeight.Bold, fg), modifier = Modifier.align(Alignment.Center))
                lyrics.synced -> SyncedLines(lyrics.lines, pos, fg, Modifier.fillMaxSize(), 26.sp) { app.hub.seek(it) }
                else -> Text(
                    lyrics.plain.orEmpty(), style = look.body(22.sp, FontWeight.Bold, fg).copy(lineHeight = 32.sp),
                    modifier = Modifier.verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                )
            }
        }
        Column(Modifier.padding(horizontal = 22.dp, vertical = 8.dp)) {
            SeekBar(pos, play.durationMs, look, onSeek = { app.hub.seek(it) }, tint = if (look.midnight) Color.White else null)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(formatTime(pos), style = look.body(11.sp, color = fg.copy(alpha = 0.7f)))
                Spacer(Modifier.weight(1f))
                Box(Modifier.size(56.dp).clip(CircleShape).background(look.strong).clickable { app.hub.toggle() }, contentAlignment = Alignment.Center) {
                    Icon(if (play.playing) ChillIcons.Pause else ChillIcons.Play, null, Modifier.size(28.dp), tint = if (look.midnight) Color.Black else look.bg)
                }
                Spacer(Modifier.weight(1f))
                Text(formatTime(play.durationMs), style = look.body(11.sp, color = fg.copy(alpha = 0.7f)))
            }
        }
    }
}

@Composable
private fun ArtistCard(t: Track, color: Color) {
    if (t.artistId <= 0) return
    val app = LocalContext.current.chill
    val look = LocalLook.current
    val lib = libState()
    val load = rememberLoad("artist:${t.artistId}") { app.catalog.artist(t.artistId) }
    val a = load.value ?: return
    val fg = if (look.midnight) Color.White else look.theme.text
    Column(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(if (look.terminal) 0.dp else 12.dp))
            .background(if (look.midnight) color.darker(0.6f) else look.theme.solid).clickable { app.ui.open(a.ref()) },
    ) {
        Box(Modifier.fillMaxWidth().height(200.dp)) {
            Art(a.picture, Modifier.fillMaxSize(), maxPx = 700, icon = ChillIcons.Person)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Transparent), endY = 260f)))
            Text("About the artist", style = look.body(16.sp, FontWeight.Bold, Color.White), modifier = Modifier.padding(16.dp))
        }
        Column(Modifier.padding(16.dp)) {
            Text(a.name, style = look.body(18.sp, FontWeight.Bold, fg))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${formatCount(a.fans)} followers", style = look.body(14.sp, color = fg.copy(alpha = 0.7f)), modifier = Modifier.weight(1f))
                FollowButton(lib.following(a.id)) { app.library.setFollowing(a, !lib.following(a.id)) }
            }
        }
    }
}

@Composable
fun FollowButton(following: Boolean, onClick: () -> Unit) {
    val look = LocalLook.current
    val fg = look.theme.text
    val shape = if (look.terminal) RoundedCornerShape(0.dp) else RoundedCornerShape(50)
    Box(
        Modifier.height(32.dp).clip(shape).border(1.dp, if (following) fg else look.theme.sub, shape)
            .clickable(onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(if (following) "Following" else "Follow", style = look.body(13.sp, FontWeight.Bold, fg))
    }
}

// ---------------------------------------------------------------- queue

@Composable
private fun QueueView(play: PlayState) {
    val app = LocalContext.current.chill
    val look = LocalLook.current
    val lib = libState()
    val dl = dlState()
    val t = play.track ?: return
    val queued = play.upNext.takeWhile { it.queued }
    val rest = play.upNext.drop(queued.size)
    val fg = if (look.midnight) Color.White else look.theme.text
    Column(
        Modifier.fillMaxSize().then(if (look.midnight) Modifier.background(Color(0xFF121212)) else Modifier).statusBarsPadding().navigationBarsPadding(),
    ) {
        Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(ChillIcons.Collapse, "Back to the player", tint = fg, size = 30.dp) { app.ui.npView = NpView.PLAYER }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("PLAYING FROM ${ctxKind(play.context)}", style = look.body(10.sp, FontWeight.Medium, look.theme.sub).copy(letterSpacing = 1.sp), maxLines = 1)
                Text(play.context?.title?.ifEmpty { null } ?: "ChillFy", style = look.body(13.sp, FontWeight.Bold, fg), maxLines = 1)
            }
            Spacer(Modifier.width(44.dp))
        }
        LazyColumn(Modifier.weight(1f)) {
            item { QueueLabel("Now playing") }
            item {
                TrackRow(t, current = true, playing = play.playing, downloaded = lib.isDownloaded(t.id), job = dl.job(t.id)) { app.hub.toggle() }
            }
            if (queued.isNotEmpty()) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        QueueLabel("Next in queue", Modifier.weight(1f))
                        Text(
                            "Clear queue", style = look.body(13.sp, FontWeight.Bold, look.theme.sub),
                            modifier = Modifier.padding(end = 12.dp).clip(RoundedCornerShape(50)).clickable { app.hub.removeAll(queued.map { it.index }) }.padding(8.dp),
                        )
                    }
                }
                items(queued.size, key = { "q" + queued[it].uid }) { i ->
                    val q = queued[i]
                    TrackRow(
                        q.track, current = false, playing = false, downloaded = lib.isDownloaded(q.track.id), job = dl.job(q.track.id),
                        trailing = { IconBtn(ChillIcons.RemoveCircle, "Remove from queue", tint = look.theme.sub, size = 22.dp) { app.hub.removeAt(q.index) } },
                    ) { app.hub.skipTo(q.index) }
                }
            }
            if (rest.isNotEmpty()) {
                item { QueueLabel("Next from: ${play.context?.title?.ifEmpty { null } ?: "your queue"}") }
                items(rest.size, key = { "r" + rest[it].uid }) { i ->
                    val q = rest[i]
                    TrackRow(
                        q.track, current = false, playing = false, downloaded = lib.isDownloaded(q.track.id), job = dl.job(q.track.id),
                        onMore = { app.trackMenu(q.track, queueIndex = q.index) },
                    ) { app.hub.skipTo(q.index) }
                }
            }
            if (play.upNext.isEmpty()) item {
                Text("Nothing up next. Add songs with “Add to queue”.", style = look.body(14.sp, color = look.theme.sub), modifier = Modifier.padding(16.dp))
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            ShuffleIcon(play.shuffle, fg) { app.hub.toggleShuffle() }
            IconBtn(ChillIcons.Previous, "Previous", tint = fg, size = 32.dp, box = 52.dp) { app.hub.previous() }
            Box(Modifier.size(60.dp).clip(CircleShape).background(look.strong).clickable { app.hub.toggle() }, contentAlignment = Alignment.Center) {
                Icon(if (play.playing) ChillIcons.Pause else ChillIcons.Play, null, Modifier.size(30.dp), tint = if (look.midnight) Color.Black else look.bg)
            }
            IconBtn(ChillIcons.Next, "Next", tint = fg, size = 32.dp, box = 52.dp) { app.hub.next() }
            RepeatIcon(play.repeat, fg) { app.hub.cycleRepeat() }
        }
    }
}

@Composable
private fun QueueLabel(text: String, modifier: Modifier = Modifier) {
    val look = LocalLook.current
    Text(text, style = look.body(16.sp, FontWeight.Bold), modifier = modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
}
