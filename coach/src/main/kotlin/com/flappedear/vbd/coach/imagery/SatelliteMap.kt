package com.flappedear.vbd.coach.imagery

import com.flappedear.betterdriver.timing.geo.GeoPoint
import com.flappedear.betterdriver.timing.geo.LocalFrame
import com.flappedear.betterdriver.timing.geo.Xy
import com.flappedear.betterdriver.timing.map.TileSize
import com.flappedear.betterdriver.timing.map.WebMercator
import com.flappedear.betterdriver.timing.venue.VenuePackage
import com.flappedear.betterdriver.timing.venue.map.VenueRaster
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.log2

/** One tile of the Web Mercator grid: zoom [z], column [x], row [y]. */
data class TileId(val z: Int, val x: Int, val y: Int)

/**
 * Satellite tiles of the Web Mercator grid at [zoom], each an image [imagePx] pixels square
 * (FBBD-529). [cached] gives a tile already on this PC, as colours 0xRRGGBB row by row, or null;
 * [fetch] gets one from the service and keeps it, and throws when it cannot.
 */
interface SatelliteTiles {
    /** The service, for the venue's sources. */
    val provider: String
    val zoom: Int
    val imagePx: Int

    fun cached(id: TileId): IntArray?

    fun fetch(id: TileId)
}

/**
 * A sim track's edges from satellite images (FBBD-529), as on the phone from the orthophoto
 * (FBBD-515): iRacing's tracks are scans of real places and its .ibt files give the car's latitude
 * and longitude, so the laps lie on the images of the place. Here are the tiles a lap needs, the
 * images as one raster in the venue's metres for venueFromTrace, and how well the laps driven fit
 * the edges read: the images and iRacing's positions may not be placed alike, and nothing says how
 * far apart until it is measured.
 */
object SatelliteMap {
    /** Images reach this far beyond the lap either way: past the widest track's edge. */
    const val MarginMeters = 40.0

    /** Half a metre a pixel: an edge to within a tyre's width, a 5 km track in under 100 MB. */
    const val MetersPerPixel = 0.5

    /** The tiles of [tiles]' grid within [margin] of any point of [trace], in [origin]'s metres. */
    fun tilesFor(origin: GeoPoint, trace: List<Xy>, tiles: SatelliteTiles, margin: Double = MarginMeters): Set<TileId> {
        val frame = LocalFrame(origin)
        val zoom = zoomOf(tiles)
        val out = HashSet<TileId>()
        for (p in trace) {
            for (dx in listOf(-margin, 0.0, margin)) {
                for (dy in listOf(-margin, 0.0, margin)) {
                    val px = WebMercator.toPx(frame.toGeo(Xy(p.x + dx, p.y + dy)), zoom)
                    out += TileId(tiles.zoom, floor(px.x / tiles.imagePx).toInt(), floor(px.y / tiles.imagePx).toInt())
                }
            }
        }
        return out
    }

    /**
     * The images round [trace] as one raster in [origin]'s metres, north up, [metersPerPixel] a
     * pixel; a pixel whose tile is not on this PC is black, never track. Null when no tile is.
     */
    fun raster(
        origin: GeoPoint,
        trace: List<Xy>,
        tiles: SatelliteTiles,
        margin: Double = MarginMeters,
        metersPerPixel: Double = MetersPerPixel,
    ): VenueRaster? {
        if (trace.isEmpty()) return null
        val frame = LocalFrame(origin)
        val zoom = zoomOf(tiles)
        val west = trace.minOf { it.x } - margin
        val north = trace.maxOf { it.y } + margin
        val width = ceil((trace.maxOf { it.x } + margin - west) / metersPerPixel).toInt()
        val height = ceil((north - (trace.minOf { it.y } - margin)) / metersPerPixel).toInt()
        val images = HashMap<TileId, IntArray?>()
        val rgb = IntArray(width * height)
        var any = false
        for (row in 0 until height) {
            val y = north - (row + 0.5) * metersPerPixel
            for (col in 0 until width) {
                val px = WebMercator.toPx(frame.toGeo(Xy(west + (col + 0.5) * metersPerPixel, y)), zoom)
                val tx = floor(px.x / tiles.imagePx).toInt()
                val ty = floor(px.y / tiles.imagePx).toInt()
                val id = TileId(tiles.zoom, tx, ty)
                // A tile not on this PC is looked for once, not once a pixel (Codex review of #24).
                if (id !in images) images[id] = tiles.cached(id)
                val image = images[id] ?: continue
                val ix = (px.x - tx * tiles.imagePx).toInt().coerceIn(0, tiles.imagePx - 1)
                val iy = (px.y - ty * tiles.imagePx).toInt().coerceIn(0, tiles.imagePx - 1)
                rgb[row * width + col] = image[iy * tiles.imagePx + ix]
                any = true
            }
        }
        return if (any) VenueRaster(width, height, rgb, west, north, metersPerPixel) else null
    }

    /**
     * How [laps] fit the edges of [venue]: the share of their points (every [stride]th) between the
     * edges, and how far outside the 95th in a hundred of them is (0 when that many are inside).
     */
    fun fit(venue: VenuePackage, laps: List<List<Xy>>, stride: Int = FitStride): Fit {
        val stations = venue.corridors.flatMap { c ->
            c.xs.indices.map { i ->
                val a = maxOf(0, i - 1)
                val b = minOf(c.xs.size - 1, i + 1)
                val d = hypot(c.xs[b] - c.xs[a], c.ys[b] - c.ys[a]).coerceAtLeast(MinChord)
                Station(c.xs[i], c.ys[i], -(c.ys[b] - c.ys[a]) / d, (c.xs[b] - c.xs[a]) / d, c.left[i], c.right[i])
            }
        }
        val outside = ArrayList<Double>()
        for (lap in laps) {
            for (k in lap.indices step stride) {
                val p = lap[k]
                val s = stations.minByOrNull { hypot(p.x - it.x, p.y - it.y) } ?: continue
                val off = (p.x - s.x) * s.nx + (p.y - s.y) * s.ny
                outside += maxOf(0.0, off - s.left, -off - s.right)
            }
        }
        if (outside.isEmpty()) return Fit(0.0, Double.NaN)
        outside.sort()
        return Fit(outside.count { it == 0.0 }.toDouble() / outside.size, outside[(outside.size * P95).toInt().coerceAtMost(outside.size - 1)])
    }

    /** How driven laps fit an image's edges: [inside] share of points between them, [outside95] metres. */
    data class Fit(val inside: Double, val outside95: Double) {
        /** The image's edges are the track's, as far as the laps tell: nearly every point inside. */
        val good: Boolean get() = inside >= MinInside

        override fun toString() = "inside=${"%.3f".format(inside)} outside95=${"%.1f".format(outside95)}m"
    }

    private class Station(val x: Double, val y: Double, val nx: Double, val ny: Double, val left: Double, val right: Double)

    /** The fractional zoom whose world pixels are the tiles' image pixels: a 512 px tile is a zoom deeper. */
    private fun zoomOf(tiles: SatelliteTiles) = tiles.zoom + log2(tiles.imagePx.toDouble() / TileSize)

    private const val FitStride = 10
    private const val MinChord = 1e-6
    private const val P95 = 0.95

    /**
     * A car off the image's track for at most this share of a lap, wheels over a kerb or a moment
     * wide, still fits; a whole stretch off is images and positions placed apart.
     */
    private const val MinInside = 0.95
}
