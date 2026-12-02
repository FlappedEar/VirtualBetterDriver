package com.flappedear.vbd.coach.imagery

import com.flappedear.betterdriver.timing.map.TileSources
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import javax.imageio.ImageIO

/**
 * MapTiler's satellite tiles (FBBD-529), with the driver's own key, typed in the app ([MapKeyStore]).
 * Tiles are kept in [cacheDir] for this PC's user only (MapTiler Cloud terms 5.7, a personal cache);
 * the edges read from them are a non-commercial derived dataset (terms 5.5). The key is in the
 * address of each request and nowhere else: never in a message, a log or a file name.
 */
class MapTilerTiles(
    private val key: String,
    private val cacheDir: File,
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(TimeoutSeconds)).build(),
) : SatelliteTiles {
    private val source = TileSources.mapTiler(key)

    override val provider = "MapTiler Satellite"
    override val zoom = Zoom
    override val imagePx = source.imagePx

    override fun cached(id: TileId): IntArray? {
        val file = fileOf(id)
        if (!file.isFile) return null
        val image = runCatching { ImageIO.read(file) }.getOrNull() ?: return null
        if (image.width != imagePx || image.height != imagePx) return null
        return image.getRGB(0, 0, imagePx, imagePx, null, 0, imagePx).also { px -> px.indices.forEach { px[it] = px[it] and Rgb } }
    }

    override fun fetch(id: TileId) {
        val request = HttpRequest.newBuilder(URI.create(source.url(id.z, id.x, id.y)))
            .timeout(Duration.ofSeconds(TimeoutSeconds)).GET().build()
        // Only the tile's place in a message: the address carries the key.
        val response = try {
            http.send(request, HttpResponse.BodyHandlers.ofByteArray())
        } catch (e: IOException) {
            throw IOException("tile ${id.z}/${id.x}/${id.y}: ${e.javaClass.simpleName}")
        }
        if (response.statusCode() != HttpOk) throw IOException("tile ${id.z}/${id.x}/${id.y}: HTTP ${response.statusCode()}")
        val bytes = response.body()
        if (runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull() == null) {
            throw IOException("tile ${id.z}/${id.x}/${id.y}: not an image")
        }
        val file = fileOf(id)
        file.parentFile.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeBytes(bytes)
        file.delete()
        if (!tmp.renameTo(file)) throw IOException("tile ${id.z}/${id.x}/${id.y}: not kept")
    }

    private fun fileOf(id: TileId) = File(cacheDir, "${id.z}/${id.x}/${id.y}.jpg")

    companion object {
        /**
         * Zoom 17 in 512 px images: about 0.4 m a pixel at 50° north, a 7 km track in about a
         * hundred tiles.
         */
        const val Zoom = 17

        private const val TimeoutSeconds = 20L
        private const val HttpOk = 200
        private const val Rgb = 0xFFFFFF
    }
}
