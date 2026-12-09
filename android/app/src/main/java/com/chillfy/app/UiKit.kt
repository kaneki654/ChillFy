@file:OptIn(ExperimentalFoundationApi::class)

package com.chillfy.app

import android.util.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import java.text.NumberFormat
import kotlin.math.abs

// ---------------------------------------------------------------- look helpers

val LocalBottom = compositionLocalOf { 0.dp }
val NAV_H = 62.dp
val MINI_H = 56.dp

val Look.error get() = if (theme.light) Color(0xFFC0392B) else Color(0xFFFF7373)
val Look.terminal get() = theme.fx == Fx.TERMINAL
val Look.midnight get() = theme.fx == Fx.MIDNIGHT
val Look.chipBg get() = if (theme.light) Color.Black.copy(alpha = 0.07f) else Color.White.copy(alpha = 0.1f)
val Look.cardBg get() = if (theme.light) Color.Black.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.07f)
val Look.bg get() = theme.sky[1]
/** The "on" colour for Spotify's white controls (play circle, search bar…), themed. */
val Look.strong get() = if (theme.fx == Fx.MIDNIGHT) Color.White else theme.text
/** Behind pinned headers and the status bar, so scrolled content doesn't run under the clock. */
val Look.headerBg get() = bg.copy(alpha = if (theme.fx == Fx.MIDNIGHT) 1f else 0.94f)

@Composable
fun StatusScrim(modifier: Modifier = Modifier) {
    val look = LocalLook.current
    Box(modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars).background(look.headerBg))
}

val GENRE_COLORS = listOf(
    0xFFDC148C, 0xFF006450, 0xFF8400E7, 0xFF1E3264, 0xFFE8115B, 0xFF148A08, 0xFFBC5900, 0xFF509BF5,
    0xFF477D95, 0xFFAF2896, 0xFF27856A, 0xFFE91429, 0xFF8C1932, 0xFF7358FF, 0xFF0D73EC, 0xFFBA5D07,
    0xFF608108, 0xFFE1118C, 0xFF777777, 0xFF503750, 0xFF2D46B9, 0xFFD84000,
).map { Color(it) }

fun genreColor(id: Long) = GENRE_COLORS[(abs(id * 7 + 3) % GENRE_COLORS.size).toInt()]

private val CHART_COLORS = mapOf(
    0L to Color(0xFF7358FF), 132L to Color(0xFFE8115B), 116L to Color(0xFF0D73EC), 152L to Color(0xFFBA5D07),
    113L to Color(0xFF148A08), 165L to Color(0xFFAF2896), 197L to Color(0xFF27856A),
)

/** The colour of a chart's cover: fixed for the main genres, so neighbouring charts never match. */
fun chartColor(genreId: Long) = CHART_COLORS[genreId] ?: genreColor(genreId + 5)

fun songsLabel(n: Int) = if (n == 1) "1 song" else "${NumberFormat.getIntegerInstance().format(n)} songs"

fun formatCount(n: Int): String = NumberFormat.getIntegerInstance().format(n)

/** "1 hr 12 min", "45 min 3 sec": the way Spotify sums up a playlist. */
fun totalLength(secs: Int): String {
    val h = secs / 3600
    val m = secs / 60 % 60
    return when {
        h > 0 -> "$h hr $m min"
        m > 0 -> "$m min ${secs % 60} sec"
        else -> "${secs % 60} sec"
    }
}

fun formatBytes(b: Long): String = when {
    b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> "${b / (1L shl 20)} MB"
    else -> "${b / 1024} KB"
}

fun releaseDate(s: String): String {
    val p = s.split("-")
    if (p.size != 3) return s
    val months = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
    val m = p[1].toIntOrNull()?.takeIf { it in 1..12 } ?: return s
    return "${months[m - 1]} ${p[2].trimStart('0')}, ${p[0]}"
}

// ---------------------------------------------------------------- loading

object Memo {
    val map = LruCache<String, Any>(80)
}

class Load<T>(val value: T?, val error: String?, val retry: () -> Unit) {
    val loading get() = value == null && error == null
}

/** Loads something for a screen; the last result shows at once when you come back. */
@Composable
fun <T : Any> rememberLoad(key: String, block: suspend () -> T): Load<T> {
    var attempt by remember(key) { mutableIntStateOf(0) }
    @Suppress("UNCHECKED_CAST")
    val initial = remember(key) { Memo.map.get(key) as T? }
    val state by produceState<Pair<T?, String?>>(initial to null, key, attempt) {
        if (value.second != null) value = null to null
        try {
            val v = block()
            Memo.map.put(key, v)
            value = v to null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (value.first == null) value = null to (e.message ?: "Something went wrong")
        }
    }
    return Load(state.first, state.second) { attempt++ }
}

@Composable
fun LoadingBlock(modifier: Modifier = Modifier) {
    val look = LocalLook.current
    Box(modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
        Spinner(Modifier.size(32.dp), look.accent)
    }
}

@Composable
fun ErrorBlock(message: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val look = LocalLook.current
    Column(modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Couldn't load this", style = look.display(20.sp), textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(message, style = look.body(14.sp, color = look.theme.sub), textAlign = TextAlign.Center)
        Spacer(Modifier.height(18.dp))
        PillButton("Try again", primary = false, onClick = onRetry)
    }
}

@Composable
fun EmptyBlock(title: String, text: String, button: String? = null, modifier: Modifier = Modifier, onButton: () -> Unit = {}) {
    val look = LocalLook.current
    Column(modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, style = look.display(20.sp), textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(text, style = look.body(14.sp, color = look.theme.sub), textAlign = TextAlign.Center)
        if (button != null) {
            Spacer(Modifier.height(20.dp))
            PillButton(button, primary = true, onClick = onButton)
        }
    }
}

/** An indeterminate ring, drawn here so it looks the same in every theme. */
@Composable
fun Spinner(modifier: Modifier = Modifier, color: Color = LocalLook.current.accent, stroke: Dp = 3.dp) {
    val tr = rememberInfiniteTransition(label = "spin")
    val angle by tr.animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = androidx.compose.animation.core.LinearEasing)), label = "angle")
    Canvas(modifier) {
        val w = stroke.toPx()
        drawArc(color, angle, 270f, false, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), style = Stroke(w, cap = StrokeCap.Round))
    }
}

// ---------------------------------------------------------------- art

/** A cover from a URL or file, with a quiet placeholder while it loads. */
@Composable
fun Art(src: String?, modifier: Modifier = Modifier, shape: Shape = RectangleShape, maxPx: Int = 300, icon: ImageVector = ChillIcons.Note) {
    val look = LocalLook.current
    val img = rememberImage(src?.takeIf { it.isNotEmpty() }, maxPx)
    Box(modifier.clip(shape).background(look.theme.solid), contentAlignment = Alignment.Center) {
        if (img != null) {
            Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Icon(icon, null, Modifier.fillMaxSize(0.4f), tint = look.theme.sub.copy(alpha = 0.6f))
        }
    }
}

/** Your playlists' cover: the first four album covers in a grid (or the one cover). */
@Composable
fun Mosaic(covers: List<String>, modifier: Modifier = Modifier, shape: Shape = RectangleShape, maxPx: Int = 300) {
    val look = LocalLook.current
    when {
        covers.size >= 4 -> Column(modifier.clip(shape)) {
            Row(Modifier.weight(1f)) {
                Art(covers[0], Modifier.weight(1f).fillMaxSize(), maxPx = maxPx / 2)
                Art(covers[1], Modifier.weight(1f).fillMaxSize(), maxPx = maxPx / 2)
            }
            Row(Modifier.weight(1f)) {
                Art(covers[2], Modifier.weight(1f).fillMaxSize(), maxPx = maxPx / 2)
                Art(covers[3], Modifier.weight(1f).fillMaxSize(), maxPx = maxPx / 2)
            }
        }
        covers.isNotEmpty() -> Art(covers[0], modifier, shape, maxPx)
        else -> Box(modifier.clip(shape).background(look.theme.solid), contentAlignment = Alignment.Center) {
            Icon(ChillIcons.Note, null, Modifier.fillMaxSize(0.42f), tint = look.theme.sub)
        }
    }
}

@Composable
fun GradientArt(colors: List<Color>, icon: ImageVector, modifier: Modifier = Modifier, shape: Shape = RectangleShape) {
    Box(modifier.clip(shape).background(Brush.linearGradient(colors)), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.fillMaxSize(0.38f), tint = Color.White)
    }
}

val LIKED_COLORS = listOf(Color(0xFF450AF5), Color(0xFF8E8EE5), Color(0xFFC4EFD9))
val DOWNLOAD_COLORS = listOf(Color(0xFF0B6E4F), Color(0xFF1DB954), Color(0xFF9BE8B4))

@Composable
fun LikedArt(modifier: Modifier = Modifier, shape: Shape = RectangleShape) = GradientArt(LIKED_COLORS, ChillIcons.Heart, modifier, shape)

@Composable
fun DownloadsArt(modifier: Modifier = Modifier, shape: Shape = RectangleShape) = GradientArt(DOWNLOAD_COLORS, ChillIcons.ArrowDown, modifier, shape)

/** A made-up cover with words on it, for charts ("Top Songs") and mixes. */
@Composable
fun TextCover(big: String, small: String, color: Color, modifier: Modifier = Modifier, shape: Shape = RectangleShape, image: String? = null) {
    BoxWithConstraints(modifier.clip(shape).background(Brush.linearGradient(listOf(color, color.copy(alpha = 0.55f).compositeOver(Color.Black))))) {
        if (image != null) Art(image, Modifier.fillMaxSize().alpha(0.55f), maxPx = 300)
        // the type is sized to the cover, so a shortcut tile shows the same cover in miniature
        val k = if (maxWidth == Dp.Infinity) 1f else (maxWidth / 150.dp).coerceIn(0.3f, 1.6f)
        Column(Modifier.align(Alignment.BottomStart).padding(10.dp * k)) {
            Text(
                small.uppercase(), maxLines = 1, overflow = TextOverflow.Clip,
                style = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = (9 * k).sp, fontWeight = FontWeight.Bold, letterSpacing = (1 * k).sp),
            )
            Text(
                big, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = (20 * k).sp, fontWeight = FontWeight.Black, lineHeight = (21 * k).sp),
            )
        }
    }
}

private fun Color.compositeOver(bg: Color): Color {
    val a = alpha
    return Color(red * a + bg.red * (1 - a), green * a + bg.green * (1 - a), blue * a + bg.blue * (1 - a), 1f)
}

/** An artist mix cover: their picture with a coloured band and the mix's name, Spotify-style. */
@Composable
fun MixArt(picture: String, name: String, color: Color, modifier: Modifier = Modifier, shape: Shape = RectangleShape) {
    Box(modifier.clip(shape)) {
        Art(picture, Modifier.fillMaxSize(), maxPx = 400, icon = ChillIcons.Person)
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(color).padding(horizontal = 8.dp, vertical = 5.dp)) {
            Text(name, style = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.align(Alignment.TopStart).padding(6.dp).size(14.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
            Icon(ChillIcons.Note, null, Modifier.size(9.dp), tint = Color.White)
        }
    }
}

/** The right cover for anything you can open. */
@Composable
fun RefArt(ref: Ref, lib: LibState, modifier: Modifier = Modifier, shape: Shape = RectangleShape, maxPx: Int = 300) {
    when (ref.type) {
        "liked" -> LikedArt(modifier, shape)
        "downloads" -> DownloadsArt(modifier, shape)
        "user" -> {
            val p = lib.playlist(ref.id)
            if (p != null && p.covers.size >= 4) Mosaic(p.covers, modifier, shape, maxPx)
            else Art(p?.covers?.firstOrNull() ?: p?.image ?: ref.image, modifier, shape, maxPx)
        }
        "artist" -> Art(ref.image, modifier.clip(CircleShape), CircleShape, maxPx, ChillIcons.Person)
        "mix" -> MixArt(ref.image, ref.title, genreColor(ref.id.toLongOrNull() ?: 0), modifier, shape)
        "chart" -> TextCover("Top Songs", ref.title.removePrefix("Top ").takeIf { it != "Songs" } ?: "Global", chartColor(ref.id.toLongOrNull() ?: 0), modifier, shape)
        else -> Art(ref.image, modifier, shape, maxPx)
    }
}

// ---------------------------------------------------------------- small bits

@Composable
fun ExplicitBadge() {
    val look = LocalLook.current
    Box(
        Modifier.padding(end = 5.dp).size(15.dp).clip(RoundedCornerShape(2.dp)).background(look.theme.sub.copy(alpha = 0.85f)),
        contentAlignment = Alignment.Center,
    ) { Text("E", style = androidx.compose.ui.text.TextStyle(color = look.bg, fontSize = 9.sp, fontWeight = FontWeight.Bold)) }
}

/** The little green arrow Spotify shows next to downloaded songs. */
@Composable
fun DownloadedMark() {
    val look = LocalLook.current
    Box(Modifier.padding(end = 5.dp).size(14.dp).clip(CircleShape).background(look.accent), contentAlignment = Alignment.Center) {
        Icon(ChillIcons.ArrowDown, "Downloaded", Modifier.size(10.dp), tint = look.theme.ink)
    }
}

/** Bouncing bars in place of the cover/number on the song that's playing. */
@Composable
fun Equalizer(playing: Boolean, modifier: Modifier = Modifier, color: Color = LocalLook.current.accent) {
    val tr = rememberInfiniteTransition(label = "eq")
    val a by tr.animateFloat(0.25f, 1f, infiniteRepeatable(tween(420), RepeatMode.Reverse), label = "a")
    val b by tr.animateFloat(1f, 0.3f, infiniteRepeatable(tween(530), RepeatMode.Reverse), label = "b")
    val c by tr.animateFloat(0.45f, 0.95f, infiniteRepeatable(tween(360), RepeatMode.Reverse), label = "c")
    Canvas(modifier.size(14.dp)) {
        val bars = if (playing) listOf(a, b, c) else listOf(0.3f, 0.3f, 0.3f)
        val w = size.width / 5
        bars.forEachIndexed { i, h ->
            val bh = size.height * h
            drawRect(color, Offset(i * 2 * w, size.height - bh), Size(w, bh))
        }
    }
}

@Composable
fun IconBtn(icon: ImageVector, desc: String?, modifier: Modifier = Modifier, tint: Color = LocalLook.current.theme.text, size: Dp = 24.dp, box: Dp = 44.dp, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier.size(box).clip(CircleShape).clickable(enabled = enabled, onClick = onClick).alpha(if (enabled) 1f else 0.4f),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, desc, Modifier.size(size), tint = tint) }
}

/** ⊕ / green ✓: "save to your library", as Spotify draws it. */
@Composable
fun SaveButton(saved: Boolean, modifier: Modifier = Modifier, size: Dp = 26.dp, box: Dp = 44.dp, onClick: () -> Unit) {
    val look = LocalLook.current
    Box(modifier.size(box).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        if (saved) {
            Box(Modifier.size(size - 2.dp).clip(CircleShape).background(look.accent), contentAlignment = Alignment.Center) {
                Icon(ChillIcons.Check, "Saved", Modifier.size(size * 0.62f), tint = look.theme.ink)
            }
        } else {
            Icon(ChillIcons.AddCircle, "Save", Modifier.size(size), tint = look.theme.sub)
        }
    }
}

enum class DlMode { NONE, WORKING, DONE }

/** The download toggle: an outlined arrow, a progress ring while it works, filled green when done. */
@Composable
fun DownloadButton(mode: DlMode, progress: Float, modifier: Modifier = Modifier, size: Dp = 26.dp, box: Dp = 44.dp, onClick: () -> Unit) {
    val look = LocalLook.current
    Box(modifier.size(box).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        when (mode) {
            DlMode.NONE -> Icon(ChillIcons.DownloadCircle, "Download", Modifier.size(size), tint = look.theme.sub)
            DlMode.DONE -> Box(Modifier.size(size - 2.dp).clip(CircleShape).background(look.accent), contentAlignment = Alignment.Center) {
                Icon(ChillIcons.ArrowDown, "Downloaded", Modifier.size(size * 0.62f), tint = look.theme.ink)
            }
            DlMode.WORKING -> Box(Modifier.size(size), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val w = 2.dp.toPx()
                    val area = this.size
                    drawCircle(look.theme.sub.copy(alpha = 0.35f), area.minDimension / 2 - w / 2, style = Stroke(w))
                    drawArc(look.accent, -90f, 360f * progress.coerceIn(0.03f, 1f), false, Offset(w / 2, w / 2), Size(area.width - w, area.height - w), style = Stroke(w, cap = StrokeCap.Round))
                }
                Icon(ChillIcons.ArrowDown, "Downloading", Modifier.size(size * 0.5f), tint = look.accent)
            }
        }
    }
}

/** The big round play button. */
@Composable
fun PlayButton(playing: Boolean, modifier: Modifier = Modifier, size: Dp = 56.dp, loading: Boolean = false, onClick: () -> Unit) {
    val look = LocalLook.current
    Box(
        modifier.size(size).clip(if (look.terminal) RectangleShape else CircleShape).background(look.accent).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (loading) Spinner(Modifier.size(size * 0.42f), look.theme.ink, 2.5.dp)
        else Icon(if (playing) ChillIcons.Pause else ChillIcons.Play, if (playing) "Pause" else "Play", Modifier.size(size * 0.5f), tint = look.theme.ink)
    }
}

@Composable
fun ShuffleToggle(on: Boolean, modifier: Modifier = Modifier, size: Dp = 26.dp, onClick: () -> Unit) {
    val look = LocalLook.current
    Box(modifier.size(44.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(ChillIcons.Shuffle, "Shuffle", Modifier.size(size), tint = if (on) look.accent else look.theme.sub)
        if (on) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).size(4.dp).clip(CircleShape).background(look.accent))
    }
}

@Composable
fun Chip(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val look = LocalLook.current
    val t = look.theme
    val bg by animateColorAsState(if (selected) look.accent else look.chipBg, tween(160), label = "chip")
    Box(
        modifier.height(32.dp).clip(if (look.terminal) RectangleShape else RoundedCornerShape(50)).background(bg).clickable(onClick = onClick).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = look.body(13.sp, FontWeight.Medium, if (selected) t.ink else t.text), maxLines = 1) }
}

@Composable
fun PillButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    primary: Boolean = true,
    small: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val look = LocalLook.current
    val t = look.theme
    val shape = if (look.terminal) RectangleShape else RoundedCornerShape(50)
    val fg = if (primary) t.ink else t.text
    Row(
        modifier.height(if (small) 32.dp else 46.dp).alpha(if (enabled) 1f else 0.45f).clip(shape)
            .then(if (primary) Modifier.background(look.accent) else Modifier.border(1.dp, t.sub.copy(alpha = 0.6f), shape))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = if (small) 14.dp else 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(if (small) 16.dp else 18.dp), tint = fg)
            Spacer(Modifier.width(6.dp))
        }
        Text(
            if (look.terminal) "[ ${text.lowercase()} ]" else text,
            style = look.body(if (small) 13.sp else 15.sp, FontWeight.Bold, fg), maxLines = 1,
        )
    }
}

@Composable
fun OptionRow(title: String, desc: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    val look = LocalLook.current
    val t = look.theme
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = look.body(15.sp, FontWeight.Medium))
            if (desc != null) Text(desc, style = look.body(12.sp, color = t.sub))
        }
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = t.ink, checkedTrackColor = look.accent, checkedBorderColor = look.accent,
                uncheckedThumbColor = t.sub, uncheckedTrackColor = Color.Transparent, uncheckedBorderColor = t.sub.copy(alpha = 0.6f),
            ),
        )
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, action: String? = null, onAction: (() -> Unit)? = null) {
    val look = LocalLook.current
    Row(modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 26.dp, bottom = 12.dp), verticalAlignment = Alignment.Bottom) {
        Text(if (look.terminal) "> ${text.lowercase()}" else text, style = look.display(22.sp), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (action != null && onAction != null) {
            Text(action, style = look.body(13.sp, FontWeight.Bold, look.theme.sub), modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable(onClick = onAction).padding(4.dp))
        }
    }
}

/** A titled horizontal row of cards. */
@Composable
fun <T> Shelf(title: String, items: List<T>, key: ((T) -> Any)? = null, action: String? = null, onAction: (() -> Unit)? = null, card: @Composable (T) -> Unit) {
    if (items.isEmpty()) return
    SectionTitle(title, action = action, onAction = onAction)
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(items.size, key = if (key != null) { i -> key(items[i]) } else null) { i -> card(items[i]) }
    }
}

/** A cover with a title and a line under it, as on Spotify's home shelves. */
@Composable
fun CardItem(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    width: Dp = 150.dp,
    circle: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
    art: @Composable (Modifier) -> Unit,
) {
    val look = LocalLook.current
    Column(
        modifier.width(width).clip(RoundedCornerShape(6.dp)).combinedClickable(onLongClick = onLongClick, onClick = onClick),
        horizontalAlignment = if (circle) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        art(Modifier.fillMaxWidth().aspectRatio(1f).then(if (circle) Modifier.clip(CircleShape) else Modifier.clip(RoundedCornerShape(if (look.terminal) 0.dp else 4.dp))))
        Spacer(Modifier.height(8.dp))
        Text(
            title, style = look.body(13.sp, FontWeight.SemiBold), maxLines = if (subtitle.isEmpty()) 2 else 1, overflow = TextOverflow.Ellipsis,
            textAlign = if (circle) TextAlign.Center else TextAlign.Start,
        )
        if (subtitle.isNotEmpty()) {
            Text(
                subtitle, style = look.body(13.sp, color = look.theme.sub), maxLines = 2, overflow = TextOverflow.Ellipsis,
                textAlign = if (circle) TextAlign.Center else TextAlign.Start,
            )
        }
    }
}

/** One line in a list of albums, artists or playlists (library, search, history). */
@Composable
fun ListRow(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    highlight: Boolean = false,
    pinned: Boolean = false,
    downloaded: Boolean = false,
    artSize: Dp = 56.dp,
    circle: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
    art: @Composable (Modifier) -> Unit,
) {
    val look = LocalLook.current
    Row(
        modifier.fillMaxWidth().combinedClickable(onLongClick = onLongClick, onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        art(Modifier.size(artSize).clip(if (circle) CircleShape else RoundedCornerShape(if (look.terminal) 0.dp else 4.dp)))
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
            Text(title, style = look.body(15.sp, FontWeight.Medium, if (highlight) look.accent else look.theme.text), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (pinned) Icon(ChillIcons.Pin, "Pinned", Modifier.padding(end = 5.dp).size(13.dp), tint = look.accent)
                if (downloaded) DownloadedMark()
                Text(subtitle, style = look.body(13.sp, color = look.theme.sub), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        trailing?.invoke()
    }
}

/** A song in a list: cover (optional), title, explicit/downloaded marks, artist and a ⋮ menu. */
@Composable
fun TrackRow(
    t: Track,
    current: Boolean,
    playing: Boolean,
    downloaded: Boolean,
    job: JobInfo?,
    modifier: Modifier = Modifier,
    showArt: Boolean = true,
    number: Int? = null,
    unavailable: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    onMore: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val look = LocalLook.current
    val t2 = look.theme
    Row(
        modifier.fillMaxWidth().combinedClickable(onLongClick = onMore, onClick = onClick)
            .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp).alpha(if (unavailable) 0.45f else 1f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (number != null) {
            Box(Modifier.widthIn(min = 22.dp).padding(end = 12.dp), contentAlignment = Alignment.Center) {
                if (current) Equalizer(playing) else Text("$number", style = look.body(15.sp, color = t2.sub))
            }
        }
        if (showArt) {
            Box(Modifier.size(48.dp)) {
                Art(t.thumb, Modifier.fillMaxSize(), RoundedCornerShape(if (look.terminal) 0.dp else 3.dp), maxPx = 150)
                if (current && number == null) {
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) { Equalizer(playing) }
                }
            }
            Spacer(Modifier.width(12.dp))
        } else if (current && number == null) {
            Equalizer(playing, Modifier.padding(end = 10.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(t.title, style = look.body(16.sp, FontWeight.Normal, if (current) look.accent else t2.text), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (downloaded) DownloadedMark()
                else if (job != null) {
                    if (job.running) Spinner(Modifier.padding(end = 5.dp).size(13.dp), look.accent, 2.dp)
                    else Icon(ChillIcons.Clock, "Waiting to download", Modifier.padding(end = 5.dp).size(14.dp), tint = t2.sub)
                }
                if (t.explicit) ExplicitBadge()
                Text(t.artist, style = look.body(13.sp, color = t2.sub), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        trailing?.invoke()
        if (onMore != null) IconBtn(ChillIcons.More, "More options for ${t.title}", tint = t2.sub, size = 20.dp, onClick = onMore)
    }
}

@Composable
fun Avatar(size: Dp = 34.dp, onClick: () -> Unit) {
    val look = LocalLook.current
    Box(
        Modifier.size(size).clip(CircleShape).background(if (look.midnight) Color(0xFFF59B23) else look.accent).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text("C", style = look.body((size.value * 0.45f).sp, FontWeight.Bold, if (look.midnight) Color.Black else look.theme.ink)) }
}

@Composable
fun Divider(modifier: Modifier = Modifier) {
    val look = LocalLook.current
    Box(modifier.fillMaxWidth().height(1.dp).background(look.theme.line))
}

@Composable
fun libState(): LibState = LocalContext.current.chill.library.state.collectAsState().value

@Composable
fun playState(): PlayState = LocalContext.current.chill.hub.state.collectAsState().value

@Composable
fun dlState(): DownloadState = LocalContext.current.chill.downloads.state.collectAsState().value
