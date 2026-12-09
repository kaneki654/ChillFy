package com.chillfy.app

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

enum class Fx { LOFI, GLOSSY, CRIMSON, NEON, TERMINAL, VINYL, PAPER, MIDNIGHT }

/** One ChillFy theme: the desktop Theme Studio's palettes, reworked for the phone. */
@Immutable
data class ChillTheme(
    val id: String,
    val name: String,
    val tagline: String,
    val fx: Fx,
    val sky: List<Color>,       // backdrop, top to bottom
    val panel: Color,
    val solid: Color,           // menus and dialogs (never see-through)
    val line: Color,
    val accent: Color,
    val accent2: Color,
    val ink: Color,             // text on the accent
    val text: Color,
    val sub: Color,
    val radius: Dp,
    val light: Boolean = false,
    val body: FontFamily = FontFamily.Default,
    val display: FontFamily = FontFamily.Default,
    val art: Boolean = false,   // offers the album-art backdrop
    val dyn: Boolean = false,   // offers the accent from the album art
    val liquid: Boolean = false,
)

val THEMES = listOf(
    ChillTheme(
        "midnight", "Midnight", "Near-black with a bright green accent", Fx.MIDNIGHT,
        sky = listOf(Color(0xFF121212), Color(0xFF121212), Color(0xFF121212)),
        panel = Color(0xFF1F1F1F), solid = Color(0xFF282828), line = Color(0x1AFFFFFF),
        accent = Color(0xFF1ED760), accent2 = Color(0xFF1DB954), ink = Color.Black,
        text = Color.White, sub = Color(0xFFB3B3B3), radius = 8.dp,
    ),
    ChillTheme(
        "lofi", "Lofi", "Dusk sky, soft rain, spinning vinyl", Fx.LOFI,
        sky = listOf(Color(0xFF1B1533), Color(0xFF120F22), Color(0xFF0B0914)),
        panel = Color(0xA6161224), solid = Color(0xFF1D1830), line = Color(0x14FFFFFF),
        accent = Color(0xFFB3A6FF), accent2 = Color(0xFFFF8A5B), ink = Color(0xFF120F1E),
        text = Color(0xFFEEEAF9), sub = Color(0xFFA39CC8), radius = 12.dp,
    ),
    ChillTheme(
        "glossy", "Glossy", "Liquid glass over your album art", Fx.GLOSSY,
        sky = listOf(Color(0xFF1A1033), Color(0xFF0C0E1E), Color(0xFF070912)),
        panel = Color(0x24FFFFFF), solid = Color(0xFF1C1E36), line = Color(0x2EFFFFFF),
        accent = Color(0xFF8EC5FF), accent2 = Color(0xFFFF7AE5), ink = Color(0xFF06101F),
        text = Color.White, sub = Color(0xBFFFFFFF), radius = 22.dp, art = true, dyn = true, liquid = true,
    ),
    ChillTheme(
        "crimson", "Crimson", "Frosted dark with a ruby accent", Fx.CRIMSON,
        sky = listOf(Color(0xFF29292B), Color(0xFF1F1F1F), Color(0xFF19191A)),
        panel = Color(0xE6232325), solid = Color(0xFF2A2A2C), line = Color(0x17FFFFFF),
        accent = Color(0xFFFA2D48), accent2 = Color(0xFFFF6B81), ink = Color.White,
        text = Color(0xEBFFFFFF), sub = Color(0x99EBEBF5), radius = 12.dp, art = true,
    ),
    ChillTheme(
        "neon", "Neon", "Synthwave sunset, everything glows", Fx.NEON,
        sky = listOf(Color(0xFF0B0014), Color(0xFF1C0533), Color(0xFF4A0D5E)),
        panel = Color(0xD6140224), solid = Color(0xFF1A0530), line = Color(0x66FF2BD6),
        accent = Color(0xFFFF2BD6), accent2 = Color(0xFF00F0FF), ink = Color(0xFF14001F),
        text = Color(0xFFFBEAFF), sub = Color(0xFFC39AD9), radius = 4.dp,
    ),
    ChillTheme(
        "terminal", "Terminal", "Phosphor green, scanlines, CRT glow", Fx.TERMINAL,
        sky = listOf(Color(0xFF020A05), Color(0xFF020A05), Color(0xFF010603)),
        panel = Color(0xF203110A), solid = Color(0xFF03110A), line = Color(0x664DFF88),
        accent = Color(0xFF4DFF88), accent2 = Color(0xFF1F7A43), ink = Color(0xFF00140A),
        text = Color(0xFFB9FFD2), sub = Color(0xFF45C574), radius = 0.dp,
        body = FontFamily.Monospace, display = FontFamily.Monospace,
    ),
    ChillTheme(
        "vinyl", "Vinyl", "Warm hi-fi with a spinning turntable", Fx.VINYL,
        sky = listOf(Color(0xFF2A1A0F), Color(0xFF1C120B), Color(0xFF120C08)),
        panel = Color(0xEB281A10), solid = Color(0xFF2A1B10), line = Color(0x38E8A85A),
        accent = Color(0xFFE8A85A), accent2 = Color(0xFF8A4B1F), ink = Color(0xFF24160A),
        text = Color(0xFFF4E7D1), sub = Color(0xFFC7B092), radius = 6.dp,
        display = FontFamily.Serif, art = true,
    ),
    ChillTheme(
        "paper", "Paper", "Light, editorial and calm", Fx.PAPER,
        sky = listOf(Color(0xFFFBF9F4), Color(0xFFF6F3EE), Color(0xFFF1ECE3)),
        panel = Color(0xFFFFFDF8), solid = Color(0xFFFFFDF8), line = Color(0xFFE1D9CB),
        accent = Color(0xFFD9480F), accent2 = Color(0xFF1D1B18), ink = Color.White,
        text = Color(0xFF1D1B18), sub = Color(0xFF6C665C), radius = 4.dp, light = true, display = FontFamily.Serif,
    ),
)

fun themeById(id: String) = THEMES.find { it.id == id } ?: THEMES[0]

/** The theme as the user set it up: accent after "colors from the album art", and the options. */
@Immutable
data class Look(val theme: ChillTheme, val accent: Color, val calm: Boolean, val artOn: Boolean, val liquidOn: Boolean) {
    val shape: Shape get() = RoundedCornerShape(theme.radius)
    fun body(size: TextUnit = 15.sp, weight: FontWeight = FontWeight.Normal, color: Color = theme.text) =
        TextStyle(fontFamily = theme.body, fontSize = size, fontWeight = weight, color = color)

    fun display(size: TextUnit = 24.sp, weight: FontWeight = FontWeight.Bold, color: Color = theme.text) =
        TextStyle(fontFamily = theme.display, fontSize = size, fontWeight = weight, color = color, letterSpacing = if (theme.fx == Fx.TERMINAL) 0.sp else (-0.3).sp)
}

val LocalLook = staticCompositionLocalOf { Look(THEMES[0], THEMES[0].accent, calm = false, artOn = true, liquidOn = true) }

@Composable
fun ChillMaterial(look: Look, content: @Composable () -> Unit) {
    val t = look.theme
    val scheme = if (t.light) {
        lightColorScheme(
            primary = look.accent, onPrimary = t.ink, secondary = t.accent2, background = t.sky[1], onBackground = t.text,
            surface = t.solid, onSurface = t.text, surfaceVariant = t.solid, onSurfaceVariant = t.sub, outline = t.line,
            surfaceContainer = t.solid, surfaceContainerHigh = t.solid, surfaceContainerHighest = t.solid,
        )
    } else {
        darkColorScheme(
            primary = look.accent, onPrimary = t.ink, secondary = t.accent2, background = t.sky[1], onBackground = t.text,
            surface = t.solid, onSurface = t.text, surfaceVariant = t.solid, onSurfaceVariant = t.sub, outline = t.line,
            surfaceContainer = t.solid, surfaceContainerHigh = t.solid, surfaceContainerHighest = t.solid,
        )
    }
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(LocalLook provides look, content = content)
    }
}

/** A themed card: glass for Glossy, a framed pane for Terminal, a paper sheet for Paper... */
fun Modifier.panel(look: Look, shape: Shape = look.shape): Modifier {
    val t = look.theme
    return when (t.fx) {
        Fx.GLOSSY -> this.clip(shape)
            .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.17f), Color.White.copy(alpha = 0.06f))))
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.42f), Color.White.copy(alpha = 0.10f))), shape)
        else -> this.clip(shape).background(t.panel).border(1.dp, t.line, shape)
    }
}

/** Seconds since the backdrop started moving; frozen when motion is off. */
@Composable
fun rememberClock(running: Boolean): State<Float> {
    val time = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        val base = time.floatValue
        val start = withFrameNanos { it }
        while (true) withFrameNanos { now -> time.floatValue = base + (now - start) / 1_000_000_000f }
    }
    return time
}

private val MOVING = setOf(Fx.LOFI, Fx.GLOSSY, Fx.NEON, Fx.TERMINAL)

private fun softened(art: ImageBitmap): ImageBitmap {
    // blurred on Android 12+; below that a tiny copy stretched smooth does the blurring
    val px = if (Build.VERSION.SDK_INT >= 31) 64 else 20
    return Bitmap.createScaledBitmap(art.asAndroidBitmap(), px, px, true).asImageBitmap()
}

/** The full-screen theme background, behind every screen. */
@Composable
fun Backdrop(look: Look, art: ImageBitmap?, colors: List<Color>, songKey: String?) {
    val t = look.theme
    // only the themes that move get a frame clock; the others draw once
    val time = rememberClock(!look.calm && t.fx in MOVING)
    val splash = remember { Animatable(1f) }
    LaunchedEffect(songKey) {
        if (songKey != null && !look.calm && t.fx == Fx.GLOSSY && look.liquidOn) {
            splash.snapTo(0f)
            splash.animateTo(1f, tween(1800, easing = FastOutSlowInEasing))
        }
    }
    val showArt = art != null && look.artOn && t.art && t.fx != Fx.MIDNIGHT
    val soft = remember(art) { art?.let { softened(it) } }
    Box(Modifier.fillMaxSize().background(t.sky[1])) {
        Canvas(Modifier.fillMaxSize()) { drawSky(look, time.value, colors) }
        if (showArt && soft != null) {
            val liquid = t.fx == Fx.GLOSSY && look.liquidOn && !look.calm
            Image(
                soft, null,
                Modifier.fillMaxSize()
                    .then(if (Build.VERSION.SDK_INT >= 31) Modifier.blur(36.dp) else Modifier)
                    .graphicsLayer {
                        val s = time.value
                        alpha = when (t.fx) {
                            Fx.GLOSSY -> 0.95f
                            Fx.CRIMSON -> 0.6f
                            else -> 0.32f
                        }
                        val pop = 0.18f * (1f - splash.value)
                        if (liquid) {
                            rotationZ = 8f * sin(s * 0.09f)
                            val sc = 1.45f + 0.08f * sin(s * 0.17f) + pop
                            scaleX = sc
                            scaleY = sc * (1f + 0.06f * cos(s * 0.13f))
                            translationX = size.width * 0.05f * sin(s * 0.07f)
                            translationY = size.height * 0.03f * cos(s * 0.05f)
                        } else {
                            scaleX = 1.25f + pop
                            scaleY = 1.25f + pop
                        }
                    },
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.Low,
            )
        }
        Canvas(Modifier.fillMaxSize()) { drawOver(look, time.value, colors, showArt, splash.value) }
    }
}

private fun DrawScope.glow(color: Color, center: Offset, radius: Float) {
    if (radius <= 0f) return
    drawCircle(Brush.radialGradient(listOf(color, Color.Transparent), center, radius), radius, center)
}

private fun DrawScope.drawSky(look: Look, s: Float, colors: List<Color>) {
    val t = look.theme
    val w = size.width
    val h = size.height
    when (t.fx) {
        Fx.LOFI -> {
            drawRect(Brush.verticalGradient(t.sky))
            glow(Color(0x40FF8A5B), Offset(w * 0.12f, h * 1.02f), w * 1.0f)
            glow(Color(0x1F5ED3C2), Offset(w * 1.0f, h * 0.38f), w * 0.75f)
            glow(Color(0x1FB3A6FF), Offset(w * 0.3f, h * 0.05f), w * 0.8f)
            for (i in 0 until 48) {
                val x = hash01(i, 1) * w
                val y = hash01(i, 2) * h * 0.55f
                val twinkle = 0.35f + 0.65f * (0.5f + 0.5f * sin(s * (0.6f + hash01(i, 4)) + i))
                val fade = 1f - y / (h * 0.55f)
                drawCircle(Color.White.copy(alpha = (0.75f * twinkle * fade).coerceIn(0f, 1f)), (0.7f + hash01(i, 3) * 1.4f) * density, Offset(x, y))
            }
        }
        Fx.GLOSSY -> {
            drawRect(Brush.verticalGradient(t.sky))
            val blobs = if (colors.isNotEmpty() && look.artOn) colors else listOf(t.accent, t.accent2, Color(0xFF6A5CFF), Color(0xFF2DD4BF))
            blobs.take(4).forEachIndexed { i, c ->
                val ph = i * 1.7f
                val cx = w * (0.5f + 0.42f * sin(s * 0.13f + ph))
                val cy = h * (0.42f + 0.36f * cos(s * 0.11f + ph * 1.3f))
                glow(c.copy(alpha = 0.55f), Offset(cx, cy), w * (0.75f + 0.18f * sin(s * 0.21f + ph)))
            }
        }
        Fx.CRIMSON -> {
            drawRect(Brush.verticalGradient(t.sky))
            glow(look.accent.copy(alpha = 0.10f), Offset(w * 0.5f, 0f), w * 0.9f)
        }
        Fx.NEON -> drawNeon(look, s)
        Fx.TERMINAL -> {
            drawRect(t.sky[0])
            glow(Color(0x1A4DFF88), Offset(w / 2, h * 0.45f), max(w, h) * 0.75f)
        }
        Fx.VINYL -> {
            drawRect(Brush.verticalGradient(t.sky))
            glow(Color(0x33FFB347), Offset(w * 0.88f, h * 0.06f), w * 0.85f)
            glow(Color(0x1A8A4B1F), Offset(w * 0.1f, h * 0.9f), w * 0.9f)
        }
        Fx.PAPER -> drawRect(Brush.verticalGradient(t.sky))
        Fx.MIDNIGHT -> drawRect(t.sky[1])     // pages paint their own cover-coloured headers
    }
}

private fun DrawScope.drawNeon(look: Look, s: Float) {
    val w = size.width
    val h = size.height
    val horizon = h * 0.6f
    drawRect(Brush.verticalGradient(look.theme.sky, endY = horizon))
    val r = w * 0.3f
    val sun = Offset(w / 2, horizon - r * 0.3f)
    glow(Color(0x55FF2BD6), sun, r * 2.4f)
    clipRect(bottom = horizon) {
        drawCircle(Brush.verticalGradient(listOf(Color(0xFFFFE066), Color(0xFFFF8A3C), Color(0xFFFF2BD6)), startY = sun.y - r, endY = sun.y + r), r, sun)
        for (k in 0 until 6) {   // the sun's stripes
            val y = sun.y + r * (0.08f + k * 0.15f)
            drawRect(look.theme.sky[2], Offset(0f, y), Size(w, (1.5f + k * 1.6f) * density))
        }
    }
    drawRect(Color(0xFF0B0014), Offset(0f, horizon), Size(w, h - horizon))
    val grid = Color(0xFFFF2BD6)
    for (k in -14..14) {
        drawLine(grid.copy(alpha = 0.55f), Offset(w / 2 + k * w * 0.03f, horizon), Offset(w / 2 + k * w * 0.2f, h), 1.2f * density)
    }
    val off = (s * 0.3f) % 1f
    for (j in 0 until 14) {
        val z = (j + off) / 14f
        val y = horizon + (h - horizon) * z * z
        drawLine(grid.copy(alpha = (0.15f + 0.7f * z).coerceAtMost(1f)), Offset(0f, y), Offset(w, y), 1.2f * density)
    }
    drawLine(Color(0xFF00F0FF).copy(alpha = 0.7f), Offset(0f, horizon), Offset(w, horizon), 1.5f * density)
    drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color(0xAA0B0014)), startY = horizon, endY = h))
}

private fun DrawScope.drawOver(look: Look, s: Float, colors: List<Color>, showArt: Boolean, splash: Float) {
    val t = look.theme
    val w = size.width
    val h = size.height
    if (showArt) {
        when (t.fx) {
            Fx.GLOSSY -> {
                drawRect(Color(0x660C0E1E))
                if (look.liquidOn && !look.calm) colors.take(3).forEachIndexed { i, c ->
                    val ph = i * 2.1f
                    glow(c.copy(alpha = 0.35f), Offset(w * (0.5f + 0.45f * sin(s * 0.15f + ph)), h * (0.5f + 0.4f * cos(s * 0.12f + ph))), w * 0.7f)
                }
            }
            Fx.CRIMSON -> drawRect(Color(0x8C1F1F1F))
            Fx.VINYL -> drawRect(Color(0x991C120B))
            else -> {}
        }
    }
    when (t.fx) {
        Fx.LOFI -> if (!look.calm) {
            val rain = Color(0x26C9C2FF)
            for (i in 0 until 70) {
                val speed = 0.5f + hash01(i, 5) * 0.4f
                val y = ((hash01(i, 6) + s * speed) % 1f) * (h + 160f) - 80f
                val x = hash01(i, 7) * (w + 120f) - y * 0.1f
                val len = (22f + hash01(i, 8) * 20f) * density
                drawLine(rain, Offset(x, y), Offset(x - len * 0.1f, y + len), 1f * density, StrokeCap.Round)
            }
        }
        Fx.GLOSSY -> if (splash < 1f) {
            val r = max(w, h) * 0.9f * splash
            drawCircle(look.accent.copy(alpha = 0.32f * (1f - splash)), r, Offset(w / 2, h * 0.38f), style = Stroke(width = 70f * density * (1f - splash)))
        }
        Fx.TERMINAL -> {
            val step = 3f * density
            var y = 0f
            while (y < h) {
                drawRect(Color(0x40000000), Offset(0f, y), Size(w, step / 2))
                y += step
            }
            if (!look.calm) drawRect(Color(0x0A4DFF88), Offset(0f, ((s * 0.12f) % 1f) * h), Size(w, 90f * density))
        }
        Fx.VINYL -> {
            val grain = Color(0x0DE8A85A)
            for (i in 0 until 32) {
                val y0 = h * i / 32f
                val p = Path().apply {
                    moveTo(0f, y0)
                    quadraticTo(w * 0.25f, y0 + 10f * sin(i * 1.3f) * density, w * 0.5f, y0)
                    quadraticTo(w * 0.75f, y0 - 10f * cos(i * 0.9f) * density, w, y0)
                }
                drawPath(p, grain, style = Stroke(1f * density))
            }
        }
        else -> {}
    }
}

/** The cover as each theme frames it; with [spin], Lofi and Vinyl turn it into a spinning record. */
@Composable
fun Cover(art: ImageBitmap?, look: Look, modifier: Modifier = Modifier, big: Boolean = false, spin: Boolean = false, playing: Boolean = false) {
    val t = look.theme
    if (spin && (t.fx == Fx.VINYL || t.fx == Fx.LOFI)) {
        Record(art, playing, look, modifier)
        return
    }
    val shape = RoundedCornerShape(if (big) t.radius * 1.4f else t.radius * 0.7f)
    val framed = when (t.fx) {
        Fx.NEON -> if (big) Modifier.shadow(28.dp, shape, ambientColor = look.accent, spotColor = look.accent) else Modifier
        Fx.TERMINAL, Fx.PAPER -> Modifier
        else -> if (big) Modifier.shadow(20.dp, shape) else Modifier
    }
    val outlined = t.fx == Fx.TERMINAL || t.fx == Fx.NEON || t.fx == Fx.PAPER
    Box(modifier.aspectRatio(1f).then(framed).clip(shape).background(t.solid).then(if (outlined) Modifier.border(1.dp, t.line, shape) else Modifier)) {
        if (art != null) {
            Image(art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(look.accent.copy(alpha = 0.55f), t.accent2.copy(alpha = 0.55f)))))
            Icon(ChillIcons.Note, null, Modifier.size(if (big) 64.dp else 22.dp).align(Alignment.Center), tint = t.ink.copy(alpha = 0.7f))
        }
        if (t.fx == Fx.GLOSSY && big) {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.18f), Color.Transparent), endY = 260f)))
        }
    }
}

@Composable
private fun Record(art: ImageBitmap?, playing: Boolean, look: Look, modifier: Modifier) {
    var angle by remember { mutableStateOf(0f) }
    val vinyl = look.theme.fx == Fx.VINYL
    val speed = if (vinyl) 48f else 12f   // degrees a second
    LaunchedEffect(playing, look.calm) {
        if (!playing || look.calm) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) withFrameNanos { now ->
            angle = (angle + (now - last) / 1_000_000_000f * speed) % 360f
            last = now
        }
    }
    Box(modifier.aspectRatio(1f)) {
        Box(Modifier.fillMaxSize().shadow(24.dp, CircleShape).graphicsLayer { rotationZ = angle }) {
            if (vinyl) {
                Canvas(Modifier.fillMaxSize()) {
                    val r = size.minDimension / 2
                    drawCircle(Color(0xFF121010), r)
                    for (i in 0 until 30) drawCircle(Color.White.copy(alpha = 0.03f + (i % 3) * 0.012f), r * (0.97f - i * 0.018f), style = Stroke(1f))
                }
                val label = Modifier.fillMaxSize(0.4f).align(Alignment.Center).clip(CircleShape)
                if (art != null) Image(art, null, label, contentScale = ContentScale.Crop) else Box(label.background(look.accent))
            } else {
                // Lofi: the cover itself becomes the record
                val disc = Modifier.fillMaxSize().clip(CircleShape)
                if (art != null) Image(art, null, disc, contentScale = ContentScale.Crop)
                else Box(disc.background(Brush.linearGradient(listOf(look.accent, look.theme.accent2))))
                Canvas(Modifier.fillMaxSize()) {
                    val r = size.minDimension / 2
                    for (i in 0 until 18) drawCircle(Color.Black.copy(alpha = 0.10f), r * (0.98f - i * 0.035f), style = Stroke(1.2f))
                    drawCircle(Color(0xCC0D0B16), r * 0.17f)
                    drawCircle(look.accent.copy(alpha = 0.8f), r * 0.17f, style = Stroke(2f * density))
                }
            }
            Box(Modifier.size(10.dp).align(Alignment.Center).clip(CircleShape).background(Color(0xFF0B0B0B)))
        }
        // the light sweep stays put while the record turns under it
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(
                Brush.sweepGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.10f), Color.Transparent, Color.White.copy(alpha = 0.07f), Color.Transparent)),
                size.minDimension / 2,
            )
        }
    }
}

/** A themed seek bar (Terminal draws it in blocks). */
@Composable
fun SeekBar(position: Long, duration: Long, look: Look, onSeek: (Long) -> Unit, modifier: Modifier = Modifier, tint: Color? = null) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val frac = drag ?: if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val t = look.theme
    val accent = tint ?: look.accent
    Canvas(
        modifier.fillMaxWidth().height(30.dp)
            .pointerInput(duration) {
                detectTapGestures { if (duration > 0) onSeek(((it.x / size.width).coerceIn(0f, 1f) * duration).toLong()) }
            }
            .pointerInput(duration) {
                detectHorizontalDragGestures(
                    onDragStart = { drag = (it.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = {
                        drag?.let { if (duration > 0) onSeek((it * duration).toLong()) }
                        drag = null
                    },
                    onDragCancel = { drag = null },
                ) { change, _ -> drag = (change.position.x / size.width).coerceIn(0f, 1f) }
            }
    ) {
        val y = size.height / 2
        val w = size.width
        if (t.fx == Fx.TERMINAL) {
            val cell = 7f * density
            val n = (w / cell).toInt().coerceAtLeast(1)
            val on = (frac * n).toInt()
            for (i in 0 until n) {
                drawRect(if (i < on) accent else accent.copy(alpha = 0.16f), Offset(i * cell, y - 5f * density), Size(cell - 2f * density, 10f * density))
            }
            return@Canvas
        }
        val track = if (t.light) Color.Black.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.22f)
        val thick = if (t.fx == Fx.GLOSSY) 6f * density else 4f * density
        drawLine(track, Offset(0f, y), Offset(w, y), thick, StrokeCap.Round)
        if (t.fx == Fx.NEON) drawLine(accent.copy(alpha = 0.35f), Offset(0f, y), Offset(w * frac, y), thick * 3f, StrokeCap.Round)
        drawLine(accent, Offset(0f, y), Offset(w * frac, y), thick, StrokeCap.Round)
        drawCircle(if (t.fx == Fx.GLOSSY) Color.White else accent, (if (drag != null) 9f else 7f) * density, Offset(w * frac, y))
    }
}

/** A thumbnail of a theme for the Theme Studio: its sky, a card, a cover and the accent. */
@Composable
fun ThemePreview(theme: ChillTheme, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRect(Brush.verticalGradient(theme.sky))
        when (theme.fx) {
            Fx.LOFI -> {
                glow(Color(0x55FF8A5B), Offset(w * 0.1f, h), w * 0.8f)
                for (i in 0 until 14) drawCircle(Color.White.copy(alpha = 0.7f), 1.2f * density, Offset(hash01(i, 1) * w, hash01(i, 2) * h * 0.5f))
            }
            Fx.GLOSSY -> {
                glow(theme.accent.copy(alpha = 0.7f), Offset(w * 0.25f, h * 0.3f), w * 0.6f)
                glow(theme.accent2.copy(alpha = 0.6f), Offset(w * 0.8f, h * 0.75f), w * 0.6f)
            }
            Fx.NEON -> {
                val horizon = h * 0.62f
                drawCircle(Brush.verticalGradient(listOf(Color(0xFFFFE066), Color(0xFFFF2BD6)), startY = horizon - w * 0.3f, endY = horizon), w * 0.18f, Offset(w / 2, horizon - w * 0.06f))
                drawRect(Color(0xFF0B0014), Offset(0f, horizon), Size(w, h - horizon))
                for (k in -6..6) drawLine(theme.accent.copy(alpha = 0.6f), Offset(w / 2 + k * w * 0.04f, horizon), Offset(w / 2 + k * w * 0.22f, h), density)
                for (j in 1..4) drawLine(theme.accent.copy(alpha = 0.6f), Offset(0f, horizon + (h - horizon) * (j / 4f) * (j / 4f)), Offset(w, horizon + (h - horizon) * (j / 4f) * (j / 4f)), density)
            }
            Fx.TERMINAL -> {
                var y = 0f
                while (y < h) {
                    drawRect(Color(0x40000000), Offset(0f, y), Size(w, 1.5f * density)); y += 3f * density
                }
            }
            Fx.VINYL -> glow(Color(0x44FFB347), Offset(w * 0.85f, 0f), w * 0.8f)
            Fx.MIDNIGHT -> drawRect(Brush.verticalGradient(listOf(Color(0x662A6B45), Color.Transparent), endY = h * 0.5f))
            else -> {}
        }
        // a card with a cover, two lines of text and a play button
        val pad = w * 0.08f
        val cardTop = h * 0.5f
        val radius = androidx.compose.ui.geometry.CornerRadius(theme.radius.toPx() * 0.5f)
        drawRoundRect(if (theme.fx == Fx.GLOSSY) Color.White.copy(alpha = 0.2f) else theme.panel, Offset(pad, cardTop), Size(w - pad * 2, h * 0.38f), radius)
        drawRoundRect(theme.line, Offset(pad, cardTop), Size(w - pad * 2, h * 0.38f), radius, style = Stroke(density))
        val cs = h * 0.26f
        drawRoundRect(Brush.linearGradient(listOf(theme.accent, theme.accent2)), Offset(pad * 1.6f, cardTop + h * 0.06f), Size(cs, cs), radius)
        drawRoundRect(theme.text.copy(alpha = 0.85f), Offset(pad * 2.2f + cs, cardTop + h * 0.09f), Size(w * 0.32f, h * 0.05f), androidx.compose.ui.geometry.CornerRadius(4f))
        drawRoundRect(theme.sub.copy(alpha = 0.8f), Offset(pad * 2.2f + cs, cardTop + h * 0.19f), Size(w * 0.22f, h * 0.04f), androidx.compose.ui.geometry.CornerRadius(4f))
        drawCircle(theme.accent, h * 0.07f, Offset(w - pad * 2.4f, cardTop + h * 0.19f))
    }
}
