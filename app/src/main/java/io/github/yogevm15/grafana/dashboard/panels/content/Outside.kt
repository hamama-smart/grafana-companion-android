package io.github.yogevm15.grafana.dashboard.panels.content

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.data.SessionHttp
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer

// Pictures and feeds, which may live on any server. Only Grafana itself gets the session.

/** Knows no cookies at all. */
private val outside: OkHttpClient by lazy { SessionHttp.defaultClient().newBuilder().callTimeout(20, TimeUnit.SECONDS).build() }

private const val MAX_BYTES = 8L * 1024 * 1024
private const val MAX_SIDE = 2048

private val pictures = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
}

/** The address of [src] as written in a panel, or null when it leads nowhere. */
internal fun fullAddress(src: String, rest: GrafanaRest?): String? = when {
    src.startsWith("data:", ignoreCase = true) -> src
    src.startsWith("//") -> "https:$src"
    src.toHttpUrlOrNull() != null -> src
    Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(src) -> null
    // Pages name files from the top of the server, also when Grafana lives below a path.
    else -> rest?.session?.baseUrl?.let { base -> base.resolve(if (src.startsWith(base.encodedPath)) src else "./" + src.trimStart('/', '.'))?.toString() }
}

/** Some may be only for the user who signs out. */
internal fun forgetPictures() = pictures.evictAll()

internal fun cachedPicture(address: String): ImageBitmap? = pictures.get(address)?.asImageBitmap()

/** Null when it can't be loaded, or is of a kind Android can't draw. */
internal suspend fun loadPicture(address: String, rest: GrafanaRest?): ImageBitmap? = try {
    val bytes = if (address.startsWith("data:", ignoreCase = true)) decodeData(address) else fetchOutside(address, rest)
    withContext(Dispatchers.Default) { bytes?.let(::decode) }?.also { pictures.put(address, it) }?.asImageBitmap()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

private fun decodeData(address: String): ByteArray? =
    if (";base64," !in address) null else Base64.decode(address.substringAfter(','), Base64.DEFAULT)

private fun decode(bytes: ByteArray): Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    var sample = 1
    while (maxOf(options.outWidth, options.outHeight) / sample > MAX_SIDE) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}

/** Reads a file from anywhere. Throws [IOException] when it can't. */
internal suspend fun fetchOutside(address: String, rest: GrafanaRest?): ByteArray {
    val url = address.toHttpUrlOrNull() ?: throw IOException("Not an address")
    val request = Request.Builder().url(url).build()
    val base = rest?.session?.baseUrl
    if (base != null && url.scheme == base.scheme && url.host == base.host && url.port == base.port) {
        return withContext(Dispatchers.IO) { rest.session.open(request).use(::read) }
    }
    return runInterruptible(Dispatchers.IO) { outside.newCall(request).execute().use(::read) }
}

private fun read(response: Response): ByteArray {
    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
    val body = Buffer()
    val source = response.body.source()
    while (source.read(body, 64 * 1024) >= 0) if (body.size > MAX_BYTES) throw IOException("Too large")
    return body.readByteArray()
}
