package io.github.yogevm15.grafana.dashboard.panels.geomap

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.LruCache
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.yogevm15.grafana.data.APP_USER_AGENT
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer

/** Who made a map, and where to read more. */
internal data class Credit(val text: String, val url: String?)

/** Where the pictures of a map come from. Equal ones share what's loaded. */
internal sealed interface TileSource {
    val credits: List<Credit>
    /** Levels below and above don't exist. Closer in, the last one is enlarged. */
    val levels: IntRange
}

/** Finished pictures from a server. [url] has {z}, {x} and {y} in it. */
internal data class PictureTiles(
    val url: String, override val credits: List<Credit>, override val levels: IntRange = 0..19,
    /** The pictures are made for screens with many pixels. */ val isRetina: Boolean = false,
) : TileSource {
    fun address(z: Int, x: Int, y: Int): HttpUrl? = url.replace("{z}", "$z").replace("{x}", "$x").replace("{-y}", "${(1 shl z) - 1 - y}").replace("{y}", "$y")
        // One of several servers with the same content, always the same one for the sake of the cache.
        .replace(Regex("\\{(\\w)-(\\w)\\}")) { m -> val (a, b) = m.destructured; (a[0] + (x + y) % (b[0] - a[0] + 1).coerceAtLeast(1)).toString() }
        .replace("{s}", "abc"[(x + y) % 3].toString()).replace("{r}", if (isRetina) "@2x" else "").toHttpUrlOrNull()
}

/** OpenStreetMap's data, painted here: sharp on every screen, in colors that suit the app and names in the user's language. */
internal data class PaintedTiles(val colors: MapColors, val hasNames: Boolean, val language: String) : TileSource {
    override val credits get() = listOf(OPEN_STREET_MAP)
    override val levels get() = 0..20
}

internal val OPEN_STREET_MAP = Credit("© OpenStreetMap", "https://www.openstreetmap.org/copyright")

internal data class Tile(val level: Int, val x: Int, val y: Int)

/** The server has none for this place, which asking again won't change. */
internal class NoSuchTile : IOException("No such tile")

/** Loads tiles and keeps them, for all maps together. */
internal class TileStore(
    cacheDir: File?, /** Takes the place of the network in tests. */ private val source: (suspend (HttpUrl) -> ByteArray)? = null,
) {
    /** Knows no cookies. Providers ask for few requests at once, a name of the app, and a cache. */
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).callTimeout(40, TimeUnit.SECONDS)
            .dispatcher(Dispatcher().apply { maxRequestsPerHost = 4; maxRequests = 12 })
            .cache(cacheDir?.let { Cache(it, 80L * 1024 * 1024) }).build()
    }
    private val pictures = object : LruCache<Any, Bitmap>((Runtime.getRuntime().maxMemory() / 6).coerceIn(24L shl 20, 96L shl 20).toInt()) {
        override fun sizeOf(key: Any, value: Bitmap) = value.allocationByteCount
    }
    private val maps = object : LruCache<Any, TileMap>(24 shl 20) {
        override fun sizeOf(key: Any, value: TileMap) = value.bytes
    }
    private val locks = Array(64) { Mutex() }

    /** Whether something is on its way. */
    val isBusy: Boolean get() = http.dispatcher.runningCallsCount() + http.dispatcher.queuedCallsCount() > 0

    private data class Key(val source: TileSource, val tile: Tile, val size: Int)

    fun cached(source: TileSource, tile: Tile, size: Int): Bitmap? = pictures.get(Key(source, tile, size))

    /** Throws [IOException] when it can't be had. */
    suspend fun load(source: TileSource, tile: Tile, size: Int, density: Float) {
        val picture = when (source) {
            is PictureTiles -> {
                val bytes = fetch(source.address(tile.level, tile.x, tile.y) ?: throw IOException("Not an address"))
                withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) } ?: throw IOException("Not a picture")
            }
            is PaintedTiles -> {
                val map = map(coarser(tile), source.language)
                withContext(Dispatchers.Default) { paintTile(
                    map, source.colors, coarser(tile).level, tile.level, tile.x, tile.y, size, density,
                ) }
            }
        }
        pictures.put(Key(source, tile, size), picture)
    }

    /** Only what is already here. */
    fun names(tile: Tile, language: String): List<PlaceName>? = maps.get(tile to language)?.names

    /** Several pictures are painted from one tile, which is fetched by the first that needs it. */
    private suspend fun map(tile: Tile, language: String): TileMap {
        val key = tile to language
        return locks[(key.hashCode() and Int.MAX_VALUE) % locks.size].withLock {
            maps.get(key) ?: run {
                val bytes = fetch("https://vector.openstreetmap.org/shortbread_v1/${tile.level}/${tile.x}/${tile.y}.mvt".toHttpUrlOrNull()!!)
                withContext(Dispatchers.Default) {
                    try { TileMap.read(bytes, language) } catch (e: RuntimeException) { throw IOException("Not a tile", e) }
                }.also { maps.put(key, it) }
            }
        }
    }

    private suspend fun fetch(url: HttpUrl): ByteArray {
        if (source != null) return source.invoke(url)
        // The world changes slowly: a week old is good enough, and spares the servers.
        val request = Request.Builder().url(url).header("User-Agent", APP_USER_AGENT).cacheControl(CacheControl.Builder().maxStale(7, TimeUnit.DAYS).build()).build()
        return try {
            call(request)
        } catch (e: IOException) {
            // Offline, an old one is better than none.
            try { call(request.newBuilder().cacheControl(CacheControl.FORCE_CACHE).build()) } catch (_: IOException) { throw e }
        }
    }

    private suspend fun call(request: Request): ByteArray = suspendCancellableCoroutine { waiting ->
        val call = http.newCall(request)
        waiting.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = waiting.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) {
                try {
                    val bytes = response.use {
                        if (it.code == 404 || it.code == 410) throw NoSuchTile()
                        if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
                        val body = Buffer()
                        val source = it.body.source()
                        while (source.read(body, 64 * 1024) >= 0) if (body.size > MAX_BYTES) throw IOException("Too large")
                        body.readByteArray()
                    }
                    waiting.resume(bytes)
                } catch (e: IOException) {
                    waiting.resumeWithException(e)
                }
            }
        })
    }

    companion object {
        private const val MAX_BYTES = 8L * 1024 * 1024

        /** The finest tiles with data are those of level 14. Further out, each holds as much as fits well on four pictures. */
        fun coarser(tile: Tile): Tile {
            val level = (tile.level - 1).coerceIn(0, 14)
            val shift = tile.level - level
            return Tile(level, tile.x shr shift, tile.y shr shift)
        }

        @Volatile private var shared: TileStore? = null

        fun of(context: Context): TileStore = shared ?: synchronized(this) { shared ?: TileStore(File(context.cacheDir, "map-tiles")).also { shared = it } }

        /** For tests. */
        fun use(store: TileStore?) { shared = store }
    }
}

/** Lets things that were missing appear softly. Times are those of frames, in ms; 0 while nothing moves. */
internal class Fades<T : Any> {
    /** When each was first drawn; [WAITING] until then. */
    private val since = HashMap<T, Long>()

    fun start(thing: T) { since[thing] = WAITING }

    fun at(thing: T, now: Long): Float {
        val start = since[thing] ?: return 1f
        if (start == WAITING) {
            if (now > 0) since[thing] = now
            return 0f
        }
        return if (now == 0L) 1f else ((now - start) / MS).coerceIn(0f, 1f)
    }

    /** What nobody has looked at so far is simply there. */
    fun end() = since.clear()

    companion object {
        const val MS = 220f
        private const val WAITING = -1L
    }
}

/** The tiles of one layer of one map. Reading [version] while drawing brings another frame when a tile has come. */
@Stable
internal class TileLayer(
    val source: TileSource, private val store: TileStore, private val scope: CoroutineScope, private val density: Float,
    val opacity: Float = 1f,
) {
    var version by mutableIntStateOf(0)
        private set
    /** Nothing could be loaded. */
    var isOffline by mutableStateOf(false)
        private set
    private val jobs = HashMap<Tile, Job>()
    /** When each failed last, or null when it may be tried again at once. */
    private val failedAt = HashMap<Tile, Long?>()
    private val missing = HashSet<Tile>()
    private val fades = Fades<Tile>()
    private var hasLoaded = false

    /** How wide a picture is made, in pixels. */
    val size: Int = if (source is PaintedTiles) (256 * density).toInt().coerceIn(128, 768) else 256

    /** The level whose pictures look best when the map is at [zoom]. */
    fun level(zoom: Double): Int {
        // Pictures for plain screens are shown a little smaller, else they'd be all blur.
        val finer = if (source is PictureTiles && !source.isRetina && density > 1.5f) 0.5 else 0.0
        return Math.round(zoom + finer).toInt().coerceIn(source.levels.first, maxOf(source.levels.first, source.levels.last))
    }

    fun picture(tile: Tile): Bitmap? = store.cached(source, tile, size)

    /** Names of places on [tile], when they're wanted and loaded. */
    fun names(tile: Tile): List<PlaceName>? = (source as? PaintedTiles)?.let { store.names(tile, it.language) }

    /** How visible a tile is that came a moment ago. */
    fun fade(tile: Tile, now: Long): Float = fades.at(tile, now)
    fun endFades() = fades.end()

    /** Loads [tiles], the most important first, and forgets about others that were on their way. */
    fun want(tiles: List<Tile>) {
        val wanted = tiles.toSet()
        val gone = jobs.keys - wanted
        gone.forEach { jobs.remove(it)?.cancel() }
        failedAt.entries.removeAll { it.value == null && it.key !in wanted }
        val now = SystemClock.elapsedRealtime()
        for (tile in tiles) {
            if (tile in jobs || tile in missing || picture(tile) != null || failedAt[tile]?.let { now - it < RETRY_MS } == true) continue
            // It must be in the list before it can be done.
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    store.load(source, tile, size, density)
                    fades.start(tile)
                    hasLoaded = true
                    // The way there is open again, so the others needn't wait. They aren't forgotten, or their places would stay empty.
                    failedAt.remove(tile)
                    failedAt.keys.forEach { failedAt[it] = null }
                    isOffline = false
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    if (e is NoSuchTile) missing += tile else failedAt[tile] = SystemClock.elapsedRealtime()
                    isOffline = !hasLoaded
                }
                jobs.remove(tile)
                version++
            }
            jobs[tile] = job
            job.start()
        }
    }

    val hasFailed: Boolean get() = failedAt.isNotEmpty()

    companion object {
        const val RETRY_MS = 10_000L
    }
}
