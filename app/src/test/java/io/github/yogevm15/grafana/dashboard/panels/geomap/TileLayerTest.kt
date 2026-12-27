package io.github.yogevm15.grafana.dashboard.panels.geomap

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TileLayerTest {
    private val picture = ByteArrayOutputStream().also { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

    @Test fun `a tile that failed is asked for again, also when others came after it`(): Unit = runBlocking {
        var asked = 0
        val store = TileStore(null) { url -> if (url.pathSegments[1] == "0" && asked++ == 0) throw IOException("Too slow") else picture }
        val jobs = Job()
        val layer = TileLayer(PictureTiles("https://tiles.example.com/{z}/{x}/{y}.png", emptyList()), store, CoroutineScope(coroutineContext + jobs), 1f)
        val first = Tile(1, 0, 0)
        val second = Tile(1, 1, 0)
        suspend fun want(vararg tiles: Tile) {
            layer.want(tiles.toList())
            jobs.children.forEach { it.join() }
        }
        want(first)
        want(first, second)
        assertNotNull(layer.picture(second))
        assertNull(layer.picture(first))
        // By this the map knows that it has to ask again.
        assertTrue(layer.hasFailed)
        want(first, second)
        assertNotNull(layer.picture(first))
        assertFalse(layer.hasFailed)
    }

    @Test fun `a tile the server doesn't have is asked for once`(): Unit = runBlocking {
        var asked = 0
        val jobs = Job()
        val layer = TileLayer(
            PictureTiles("https://tiles.example.com/{z}/{x}/{y}.png", emptyList()), TileStore(null) { asked++; throw NoSuchTile() }, CoroutineScope(coroutineContext + jobs), 1f,
        )
        repeat(2) {
            layer.want(listOf(Tile(0, 0, 0)))
            jobs.children.forEach { it.join() }
        }
        assertEquals(1, asked)
        assertFalse(layer.hasFailed)
    }
}
