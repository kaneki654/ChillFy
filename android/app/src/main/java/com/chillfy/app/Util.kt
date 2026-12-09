package com.chillfy.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.sin

object Http {
    const val MOBILE_UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
    const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"
    const val APP_UA = "ChillFy/1.0 (Android)"

    fun open(url: String, ua: String = MOBILE_UA, timeoutMs: Int = 15000): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("User-Agent", ua)
            setRequestProperty("Accept-Language", "en")
        }

    fun bytes(url: String, ua: String = MOBILE_UA, timeoutMs: Int = 15000): ByteArray {
        val c = open(url, ua, timeoutMs)
        try {
            val code = c.responseCode
            if (code !in 200..299) throw HttpError(code)
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    fun text(url: String, ua: String = MOBILE_UA, timeoutMs: Int = 15000): String = String(bytes(url, ua, timeoutMs), Charsets.UTF_8)

    class HttpError(val code: Int) : IOException("HTTP $code")
}

fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { optString(it) }.filter { it.isNotEmpty() }

fun md5(s: String): String = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

/** A file name piece: no path separators or characters Android/FAT storage refuses. */
fun safeName(s: String): String =
    s.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").trim().trimEnd('.').take(80).ifEmpty { "Unknown" }

fun formatTime(ms: Long): String {
    if (ms <= 0) return "0:00"
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** Repeatable pseudo-random numbers in [0, 1) for the backdrops (stars, rain). */
fun hash01(i: Int, k: Int): Float {
    val v = sin(i * 12.9898f + k * 78.233f) * 43758.547f
    return abs(v - v.toInt())
}

/**
 * Cover-art loader: URLs and local files, downsampled, cached in memory and on disk (so pages you've
 * seen keep their pictures offline). Covers of downloaded songs are kept for good.
 */
object Images {
    private val cache = object : LruCache<String, ImageBitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }
    private var cacheDir: File? = null
    private var keepDir: File? = null

    fun init(context: android.content.Context) {
        cacheDir = File(context.cacheDir, "img").apply { mkdirs() }
        keepDir = File(context.filesDir, "art").apply { mkdirs() }
    }

    private fun name(url: String) = md5(url) + ".img"

    /** The picture's bytes: the kept copy, the cached copy, or the network (then cached). Blocking. */
    fun bytes(src: String): ByteArray? {
        if (!src.startsWith("http")) return File(src).takeIf { it.exists() }?.readBytes()
        val n = name(src)
        keepDir?.let { File(it, n) }?.takeIf { it.exists() && it.length() > 0 }?.let { return it.readBytes() }
        val cached = cacheDir?.let { File(it, n) }
        if (cached != null && cached.exists() && cached.length() > 0) return cached.readBytes()
        val data = Http.bytes(src)
        if (cached != null) write(cached, data)
        return data
    }

    /** Keeps a picture on the phone for good (for downloaded songs). Blocking. */
    fun keep(src: String) {
        if (!src.startsWith("http")) return
        val dir = keepDir ?: return
        val f = File(dir, name(src))
        if (f.exists() && f.length() > 0) return
        try {
            bytes(src)?.let { write(f, it) }
        } catch (_: Exception) {
        }
    }

    private fun write(f: File, data: ByteArray) {
        try {
            val tmp = File(f.parentFile, f.name + "." + Thread.currentThread().id + ".part")
            tmp.writeBytes(data)
            if (!tmp.renameTo(f)) tmp.delete()
        } catch (_: Exception) {
        }
    }

    /** Keeps the disk cache under [maxBytes], oldest pictures first. Blocking. */
    fun trim(maxBytes: Long = 200L * 1024 * 1024) {
        val files = cacheDir?.listFiles()?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= maxBytes) break
            total -= f.length()
            f.delete()
        }
    }

    fun clearCache() {
        cache.evictAll()
        cacheDir?.listFiles()?.forEach { it.delete() }
    }

    fun peek(src: String?, maxPx: Int): ImageBitmap? = src?.let { cache.get("$it@$maxPx") }

    suspend fun load(src: String, maxPx: Int): ImageBitmap? = withContext(Dispatchers.IO) {
        val key = "$src@$maxPx"
        cache.get(key)?.let { return@withContext it }
        val bytes = try {
            bytes(src)
        } catch (e: Exception) {
            null
        } ?: return@withContext null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxPx && bounds.outHeight / (sample * 2) >= maxPx) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return@withContext null
        bmp.asImageBitmap().also { cache.put(key, it) }
    }
}

@Composable
fun rememberImage(src: String?, maxPx: Int = 600): ImageBitmap? {
    val img by produceState(Images.peek(src, maxPx), src, maxPx) {
        value = Images.peek(src, maxPx)
        value = src?.let { Images.load(it, maxPx) }
    }
    return img
}

/** The cover's main colours, most striking first (for Glossy's liquid and the art-driven accent). */
object ArtColors {
    fun palette(img: ImageBitmap): List<Color> {
        val small = Bitmap.createScaledBitmap(img.asAndroidBitmap(), 24, 24, true)
        val weight = FloatArray(12)
        val r = FloatArray(12)
        val g = FloatArray(12)
        val b = FloatArray(12)
        val hsv = FloatArray(3)
        var grey = 0f
        var gr = 0f
        var gg = 0f
        var gb = 0f
        for (y in 0 until 24) for (x in 0 until 24) {
            val p = small.getPixel(x, y)
            android.graphics.Color.colorToHSV(p, hsv)
            val pr = android.graphics.Color.red(p) / 255f
            val pg = android.graphics.Color.green(p) / 255f
            val pb = android.graphics.Color.blue(p) / 255f
            if (hsv[1] < 0.18f || hsv[2] < 0.12f) {
                grey += 1f; gr += pr; gg += pg; gb += pb
                continue
            }
            val w = hsv[1] * hsv[2] * hsv[2] + 0.02f
            val bucket = (hsv[0] / 30f).toInt().coerceIn(0, 11)
            weight[bucket] += w
            r[bucket] += pr * w; g[bucket] += pg * w; b[bucket] += pb * w
        }
        val out = (0 until 12).filter { weight[it] > 0.4f }.sortedByDescending { weight[it] }.take(4)
            .map { Color(r[it] / weight[it], g[it] / weight[it], b[it] / weight[it]) }
        return if (out.isNotEmpty()) out else if (grey > 0) listOf(Color(gr / grey, gg / grey, gb / grey)) else emptyList()
    }

    private val headers = LruCache<String, Color>(200)

    /** The colour Spotify-style headers fade from: the cover's main colour, deepened so white text reads on it. */
    fun header(img: ImageBitmap, key: String? = null): Color {
        key?.let { headers.get(it) }?.let { return it }
        val c = palette(img).firstOrNull() ?: Color(0xFF535353)
        val hsv = FloatArray(3)
        android.graphics.Color.RGBToHSV((c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt(), hsv)
        hsv[1] = hsv[1].coerceAtMost(0.75f)
        hsv[2] = hsv[2].coerceIn(0.32f, 0.55f)
        val out = Color(android.graphics.Color.HSVToColor(hsv))
        key?.let { headers.put(it, out) }
        return out
    }

    /** A readable accent from the palette: bright and soft on dark themes, deeper on light ones. */
    fun accent(colors: List<Color>, light: Boolean): Color? {
        val c = colors.firstOrNull() ?: return null
        val hsv = FloatArray(3)
        android.graphics.Color.RGBToHSV((c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt(), hsv)
        if (hsv[1] < 0.15f) return null
        if (light) {
            hsv[1] = hsv[1].coerceIn(0.55f, 0.9f); hsv[2] = hsv[2].coerceIn(0.45f, 0.62f)
        } else {
            hsv[1] = hsv[1].coerceIn(0.35f, 0.62f); hsv[2] = hsv[2].coerceAtLeast(0.92f)
        }
        return Color(android.graphics.Color.HSVToColor(hsv))
    }
}
